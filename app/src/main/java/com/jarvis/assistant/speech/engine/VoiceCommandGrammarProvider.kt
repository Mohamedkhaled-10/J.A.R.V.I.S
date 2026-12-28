package com.jarvis.assistant.speech.engine

import com.jarvis.assistant.companion.voice.CompanionVoiceCommandMatchers
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.domain.interpreter.TextNormalizer
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.voice.NotificationCommandMatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.Locale

/**
 * Active Vosk decoding mode for a recognition session.
 */
enum class RecognitionMode(val displayLabel: String) {
    COMMAND_GRAMMAR("COMMAND_GRAMMAR"),
    UNRESTRICTED_FALLBACK("UNRESTRICTED_FALLBACK"),
}

/**
 * Explicit outcome of building or validating the dynamic command grammar.
 */
enum class GrammarBuildStatus(val displayLabel: String) {
    READY("READY"),
    EMPTY("EMPTY"),
    LIMIT_EXCEEDED("LIMIT_EXCEEDED"),
    INIT_FAILED("INIT_FAILED"),
    ERROR("ERROR"),
}

/**
 * Immutable snapshot of the deduplicated, normalized offline Vosk command grammar.
 *
 * [phrases] contains the exact entries serialized into [grammarJson], including a single
 * trailing `[unk]` token when [includesUnknownToken] is true.
 * [uniquePhraseCount] counts command & app phrases excluding `[unk]`.
 */
data class VoiceCommandGrammarSnapshot(
    val phrases: List<String> = emptyList(),
    val grammarJson: String? = null,
    val uniquePhraseCount: Int = 0,
    val commandPhraseCount: Int = 0,
    val appPhraseCount: Int = 0,
    val includesUnknownToken: Boolean = false,
    val status: GrammarBuildStatus = GrammarBuildStatus.EMPTY,
    val reason: String? = null,
    val enabledCommandCount: Int = 0,
    val launchableAppCount: Int = 0,
    val ambiguousAppLabels: List<String> = emptyList(),
    val generatedAtMs: Long = System.currentTimeMillis(),
    val isCompactGrammar: Boolean = false,
) {
    val isUsableForGrammar: Boolean
        get() = status == GrammarBuildStatus.READY && !grammarJson.isNullOrBlank() && uniquePhraseCount > 0

    val grammarJsonBytes: Int
        get() = grammarJson?.toByteArray(Charsets.UTF_8)?.size ?: 0
}

/**
 * Shared dynamic command grammar provider consumed by both Foreground Voice Test and
 * Background Assistant command capture.
 *
 * Rules:
 * - Always executes blocking Room & PackageManager work on [ioDispatcher] (defaults to `Dispatchers.IO`).
 * - Serializes concurrent refresh operations via [refreshMutex] and reuses cached app catalog
 *   data when only commands changed or within [appCatalogCacheTtlMs].
 * - Reads enabled commands & aliases exclusively from [CommandRepository] (Room).
 * - Reads launchable installed apps exclusively from [InstalledAppResolver]
 *   (narrow ACTION_MAIN + CATEGORY_LAUNCHER query; zero QUERY_ALL_PACKAGES).
 * - Uses only verbs already supported by [com.jarvis.assistant.domain.interpreter.IntentResolver]:
 *   `open`, `launch`, `start` (plus optional `the`). Does NOT introduce unsupported verbs like `run`.
 * - Normalizes phrases with [TextNormalizer] + `Locale.ROOT` and deduplicates cleanly.
 * - Appends `[unk]` exactly once when [includeUnknownToken] is true.
 * - Enforces explicit [maxUniquePhrases] and [maxGrammarJsonBytes] limits without silent truncation.
 *   When preferred grammar (with optional `"the"`) exceeds limits, retries with a compact grammar
 *   omitting only optional `"the"` variants for installed-app-generated phrases while keeping ALL
 *   installed apps and ALL enabled database aliases.
 */
class VoiceCommandGrammarProvider(
    private val commandRepository: CommandRepository? = null,
    private val installedAppResolver: InstalledAppResolver? = null,
    private val normalizer: TextNormalizer = TextNormalizer(),
    private val includeUnknownToken: Boolean = true,
    private val includeOptionalTheForApps: Boolean = true,
    private val maxUniquePhrases: Int = DEFAULT_MAX_UNIQUE_PHRASES,
    private val maxGrammarJsonBytes: Int = DEFAULT_MAX_GRAMMAR_JSON_BYTES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val appCatalogCacheTtlMs: Long = DEFAULT_APP_CATALOG_CACHE_TTL_MS,
    private val notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    private val companionCommandsEnabled: Boolean = false,
) {
    private val refreshMutex = Mutex()

    @Volatile
    private var cachedSnapshot: VoiceCommandGrammarSnapshot? = null

    @Volatile
    private var cachedCommands: List<CommandItem>? = null

    @Volatile
    private var cachedApps: List<InstalledAppModel>? = null

    @Volatile
    private var cachedAppsAtMs: Long = 0L

    @Volatile
    private var commandsDirty: Boolean = true

    fun currentSnapshot(): VoiceCommandGrammarSnapshot? = cachedSnapshot

    /**
     * Marks command data dirty so the next [refreshIfNeeded] rebuilds the grammar
     * while reusing the cached app catalog if still fresh.
     */
    fun invalidateCommands() {
        commandsDirty = true
    }

    /**
     * Updates the in-memory command cache (e.g. from a reactive Room collector) without
     * blocking the caller, so subsequent snapshots reflect newly saved/edited/toggled commands.
     */
    fun updateCommandsCache(commands: List<CommandItem>) {
        cachedCommands = commands
        commandsDirty = true
    }

    /**
     * Refreshes the grammar only if no READY snapshot exists, commands were invalidated,
     * or the cached installed-app catalog TTL has expired. Always runs on [ioDispatcher].
     */
    suspend fun refreshIfNeeded(forceAppRefresh: Boolean = false): VoiceCommandGrammarSnapshot =
        withContext(ioDispatcher) {
            refreshMutex.withLock {
                val existing = cachedSnapshot
                val now = clockMs()
                val appsFresh = cachedApps != null &&
                    appCatalogCacheTtlMs > 0L &&
                    (now - cachedAppsAtMs) < appCatalogCacheTtlMs
                if (!forceAppRefresh &&
                    existing != null &&
                    existing.status == GrammarBuildStatus.READY &&
                    !commandsDirty &&
                    appsFresh
                ) {
                    return@withLock existing
                }
                refreshSnapshotLocked(forceAppRefresh = forceAppRefresh || !appsFresh)
            }
        }

    /**
     * Refreshes the dynamic grammar snapshot on [ioDispatcher] with mutex serialization.
     * When [forceAppRefresh] is true (default), queries [InstalledAppResolver] fresh.
     * When false, reuses the cached app catalog when available and within [appCatalogCacheTtlMs].
     */
    suspend fun refreshSnapshot(forceAppRefresh: Boolean = true): VoiceCommandGrammarSnapshot =
        withContext(ioDispatcher) {
            refreshMutex.withLock {
                refreshSnapshotLocked(forceAppRefresh = forceAppRefresh)
            }
        }

    private suspend fun refreshSnapshotLocked(forceAppRefresh: Boolean): VoiceCommandGrammarSnapshot {
        val commands = try {
            commandRepository?.observeCommands()?.first() ?: cachedCommands.orEmpty()
        } catch (t: Throwable) {
            val errorSnapshot = VoiceCommandGrammarSnapshot(
                status = GrammarBuildStatus.ERROR,
                reason = "Failed to load commands for grammar: ${t.message ?: t.javaClass.simpleName}",
                generatedAtMs = clockMs(),
            )
            cachedSnapshot = errorSnapshot
            return errorSnapshot
        }
        cachedCommands = commands
        commandsDirty = false

        val now = clockMs()
        val canReuseCachedApps = !forceAppRefresh &&
            cachedApps != null &&
            appCatalogCacheTtlMs > 0L &&
            (now - cachedAppsAtMs) < appCatalogCacheTtlMs

        val apps = if (canReuseCachedApps) {
            cachedApps.orEmpty()
        } else {
            try {
                installedAppResolver?.listLaunchableApps().orEmpty().also { loaded ->
                    cachedApps = loaded
                    cachedAppsAtMs = clockMs()
                }
            } catch (t: Throwable) {
                val errorSnapshot = VoiceCommandGrammarSnapshot(
                    status = GrammarBuildStatus.ERROR,
                    reason = "Failed to query launchable apps for grammar: ${t.message ?: t.javaClass.simpleName}",
                    enabledCommandCount = commands.count { it.isEnabled },
                    generatedAtMs = clockMs(),
                )
                cachedSnapshot = errorSnapshot
                return errorSnapshot
            }
        }

        return buildFromData(commands = commands, launchableApps = apps).also {
            cachedSnapshot = it
        }
    }

    /**
     * Pure deterministic builder suitable for both runtime use and JVM unit testing.
     */
    fun buildFromData(
        commands: List<CommandItem>,
        launchableApps: List<InstalledAppModel>,
    ): VoiceCommandGrammarSnapshot {
        val now = clockMs()
        val enabledCommands = commands.filter { it.isEnabled }
        val commandPhrases = linkedSetOf<String>()

        // 1. Enabled Room command aliases only (disabled commands are strictly excluded).
        for (command in enabledCommands) {
            for (alias in command.aliases) {
                val normalizedPhrase = sanitizeGrammarPhrase(alias.originalPhrase)
                if (normalizedPhrase != null) {
                    commandPhrases.add(normalizedPhrase)
                }
            }
        }

        // 1b. Phase 09 conversation control & local time phrases + Phase 10 notification query/stop
        // phrases (only when grammar has real commands or apps, preserving EMPTY status on empty input).
        if (commandPhrases.isNotEmpty() || launchableApps.isNotEmpty()) {
            for (controlPhrase in CONVERSATION_CONTROL_PHRASES) {
                sanitizeGrammarPhrase(controlPhrase)?.let { commandPhrases.add(it) }
            }
            if (notificationPreferencesRepository != null) {
                for (notifPhrase in NotificationCommandMatchers.STATIC_GRAMMAR_PHRASES) {
                    sanitizeGrammarPhrase(notifPhrase)?.let { commandPhrases.add(it) }
                }
            }
            if (companionCommandsEnabled) {
                for (companionPhrase in CompanionVoiceCommandMatchers.STATIC_GRAMMAR_PHRASES) {
                    sanitizeGrammarPhrase(companionPhrase)?.let { commandPhrases.add(it) }
                }
            }
        }

        // 2. Launchable installed app labels combined with supported IntentResolver prefixes.
        val labelCounts = mutableMapOf<String, Int>()
        val validAppLabels = linkedSetOf<String>()
        val notificationRules = notificationPreferencesRepository?.currentAppRules().orEmpty()
        var notifAppPhraseAppsAdded = 0
        for (app in launchableApps) {
            val normalizedLabel = sanitizeAppLabel(app.label.ifBlank { app.normalizedLabel })
                ?: sanitizeAppLabel(app.normalizedLabel)
                ?: continue
            labelCounts[normalizedLabel] = (labelCounts[normalizedLabel] ?: 0) + 1
            if (isSafeDynamicAppLabel(normalizedLabel)) {
                validAppLabels.add(normalizedLabel)
                if (notificationRules[app.packageName]?.processNotifications == true &&
                    notifAppPhraseAppsAdded < MAX_NOTIFICATION_GRAMMAR_APPS
                ) {
                    notifAppPhraseAppsAdded++
                    sanitizeGrammarPhrase("read $normalizedLabel notifications")?.let { commandPhrases.add(it) }
                    sanitizeGrammarPhrase("notifications from $normalizedLabel")?.let { commandPhrases.add(it) }
                }
            }
        }
        val ambiguousLabels = labelCounts
            .filterValues { it > 1 }
            .keys
            .sorted()

        val preferred = assembleSnapshot(
            now = now,
            enabledCommandCount = enabledCommands.size,
            launchableAppCount = launchableApps.size,
            commandPhrases = commandPhrases,
            validAppLabels = validAppLabels,
            ambiguousLabels = ambiguousLabels,
            includeOptionalThe = includeOptionalTheForApps,
            isCompact = false,
        )

        if (preferred.status != GrammarBuildStatus.LIMIT_EXCEEDED || !includeOptionalTheForApps || validAppLabels.isEmpty()) {
            return preferred
        }

        // Retry with compact grammar: keep ALL enabled database aliases and ALL installed app labels
        // with core verbs (open/launch/start), omitting only optional "the" app variants.
        val compact = assembleSnapshot(
            now = now,
            enabledCommandCount = enabledCommands.size,
            launchableAppCount = launchableApps.size,
            commandPhrases = commandPhrases,
            validAppLabels = validAppLabels,
            ambiguousLabels = ambiguousLabels,
            includeOptionalThe = false,
            isCompact = true,
        )
        return compact
    }

    private fun assembleSnapshot(
        now: Long,
        enabledCommandCount: Int,
        launchableAppCount: Int,
        commandPhrases: Set<String>,
        validAppLabels: Set<String>,
        ambiguousLabels: List<String>,
        includeOptionalThe: Boolean,
        isCompact: Boolean,
    ): VoiceCommandGrammarSnapshot {
        val appPhrases = linkedSetOf<String>()
        for (label in validAppLabels) {
            for (prefix in SUPPORTED_APP_PREFIXES) {
                val phrase = sanitizeGrammarPhrase("$prefix $label")
                if (phrase != null && DYNAMIC_COMPATIBILITY_REGEX.matches(phrase)) {
                    appPhrases.add(phrase)
                }
                if (includeOptionalThe) {
                    val withThe = sanitizeGrammarPhrase("$prefix the $label")
                    if (withThe != null && DYNAMIC_COMPATIBILITY_REGEX.matches(withThe)) {
                        appPhrases.add(withThe)
                    }
                }
            }
        }

        // Deduplicate across both sources while tracking unique contributions.
        val combined = linkedSetOf<String>()
        combined.addAll(commandPhrases)
        val commandUniqueCount = combined.size
        combined.addAll(appPhrases)
        val appUniqueAddedCount = combined.size - commandUniqueCount
        val uniquePhraseCount = combined.size

        if (uniquePhraseCount == 0) {
            return VoiceCommandGrammarSnapshot(
                phrases = emptyList(),
                grammarJson = null,
                uniquePhraseCount = 0,
                commandPhraseCount = 0,
                appPhraseCount = 0,
                includesUnknownToken = false,
                status = GrammarBuildStatus.EMPTY,
                reason = "No enabled command aliases or launchable app phrases available.",
                enabledCommandCount = enabledCommandCount,
                launchableAppCount = launchableAppCount,
                ambiguousAppLabels = ambiguousLabels,
                generatedAtMs = now,
                isCompactGrammar = false,
            )
        }

        if (uniquePhraseCount > maxUniquePhrases) {
            val modeLabel = if (isCompact) "Compact grammar" else "Grammar"
            return VoiceCommandGrammarSnapshot(
                phrases = emptyList(),
                grammarJson = null,
                uniquePhraseCount = uniquePhraseCount,
                commandPhraseCount = commandUniqueCount,
                appPhraseCount = appUniqueAddedCount,
                includesUnknownToken = false,
                status = GrammarBuildStatus.LIMIT_EXCEEDED,
                reason = "$modeLabel has $uniquePhraseCount unique phrases (limit $maxUniquePhrases); falling back without silent truncation.",
                enabledCommandCount = enabledCommandCount,
                launchableAppCount = launchableAppCount,
                ambiguousAppLabels = ambiguousLabels,
                generatedAtMs = now,
                isCompactGrammar = false,
            )
        }

        val finalEntries = combined.toMutableList()
        if (includeUnknownToken) {
            finalEntries.add(UNKNOWN_TOKEN)
        }

        val jsonArray = JSONArray()
        for (entry in finalEntries) {
            jsonArray.put(entry)
        }
        val grammarJson = jsonArray.toString()
        val jsonBytes = grammarJson.toByteArray(Charsets.UTF_8).size
        if (jsonBytes > maxGrammarJsonBytes) {
            val modeLabel = if (isCompact) "Compact grammar JSON" else "Grammar JSON"
            return VoiceCommandGrammarSnapshot(
                phrases = emptyList(),
                grammarJson = null,
                uniquePhraseCount = uniquePhraseCount,
                commandPhraseCount = commandUniqueCount,
                appPhraseCount = appUniqueAddedCount,
                includesUnknownToken = false,
                status = GrammarBuildStatus.LIMIT_EXCEEDED,
                reason = "$modeLabel is $jsonBytes bytes (limit $maxGrammarJsonBytes); falling back without silent truncation.",
                enabledCommandCount = enabledCommandCount,
                launchableAppCount = launchableAppCount,
                ambiguousAppLabels = ambiguousLabels,
                generatedAtMs = now,
                isCompactGrammar = false,
            )
        }

        return VoiceCommandGrammarSnapshot(
            phrases = finalEntries,
            grammarJson = grammarJson,
            uniquePhraseCount = uniquePhraseCount,
            commandPhraseCount = commandUniqueCount,
            appPhraseCount = appUniqueAddedCount,
            includesUnknownToken = includeUnknownToken,
            status = GrammarBuildStatus.READY,
            reason = if (isCompact) {
                "Compact grammar active: omitted optional \"the\" app variants ($uniquePhraseCount/$maxUniquePhrases phrases, $jsonBytes/$maxGrammarJsonBytes bytes)."
            } else {
                null
            },
            enabledCommandCount = enabledCommandCount,
            launchableAppCount = launchableAppCount,
            ambiguousAppLabels = ambiguousLabels,
            generatedAtMs = now,
            isCompactGrammar = isCompact,
        )
    }

    private fun sanitizeGrammarPhrase(raw: String): String? {
        if (raw.isBlank()) return null
        val cleaned = normalizer.normalize(raw).basic
            .replace(DISALLOWED_GRAMMAR_CHARS, " ")
            .replace(REPEATED_SPACES, " ")
            .trim()
        if (cleaned.isEmpty() || cleaned == UNKNOWN_TOKEN || cleaned == "unk") return null
        if (cleaned.length > MAX_PHRASE_LENGTH) return null
        if (cleaned.any { it.isISOControl() }) return null
        return cleaned
    }

    private fun sanitizeAppLabel(raw: String): String? {
        if (raw.isBlank()) return null
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace('-', ' ')
            .replace(NON_APP_LABEL_CHARS, " ")
            .replace(REPEATED_SPACES, " ")
            .trim()
        if (cleaned.isEmpty() || cleaned.length > MAX_APP_LABEL_LENGTH) return null
        if (!cleaned.first().isLetterOrDigit()) return null
        return cleaned
    }

    private fun isSafeDynamicAppLabel(label: String): Boolean {
        if (label in IGNORED_DYNAMIC_TARGETS) return false
        if (SYSTEM_PHRASE_TOKENS.any { token -> label.contains(token) }) return false
        return true
    }

    companion object {
        const val UNKNOWN_TOKEN = "[unk]"
        const val DEFAULT_MAX_UNIQUE_PHRASES = 1_200
        const val DEFAULT_MAX_GRAMMAR_JSON_BYTES = 65_536
        const val DEFAULT_APP_CATALOG_CACHE_TTL_MS = 30_000L
        const val MAX_PHRASE_LENGTH = 80
        const val MAX_APP_LABEL_LENGTH = 40
        const val MAX_NOTIFICATION_GRAMMAR_APPS = 25

        // Matches IntentResolver.DYNAMIC_OPEN_APP_REGEX strictly (does NOT include "run").
        val SUPPORTED_APP_PREFIXES: List<String> = listOf("open", "launch", "start")

        val CONVERSATION_CONTROL_PHRASES: List<String> = listOf(
            "stand by",
            "standby",
            "go to standby",
            "wait for wake word",
            "what time is it",
        )

        private val DYNAMIC_COMPATIBILITY_REGEX =
            Regex("^(open|launch|start)\\s+(?:the\\s+)?([a-z0-9][a-z0-9+._\\- ]{0,40})$")
        private val DISALLOWED_GRAMMAR_CHARS = Regex("[^a-z0-9'\\s]+")
        private val NON_APP_LABEL_CHARS = Regex("[^a-z0-9+._\\s]+")
        private val REPEATED_SPACES = Regex("\\s+")

        private val IGNORED_DYNAMIC_TARGETS = setOf(
            "it",
            "this",
            "that",
            "app",
            "application",
            "something",
            "menu",
            "phone",
            "screen",
            "device",
            "home",
        )

        private val SYSTEM_PHRASE_TOKENS = listOf(
            "power menu",
            "home screen",
            "lock screen",
            "my phone",
            "the phone",
            "my screen",
            "the screen",
        )
    }
}

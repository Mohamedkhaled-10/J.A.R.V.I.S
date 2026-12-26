package com.jarvis.assistant.domain.interpreter

import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandMatch
import com.jarvis.assistant.domain.model.DynamicResolutionStatus
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.domain.model.MatchConfidence
import com.jarvis.assistant.domain.model.MatchStrategy
import java.util.Locale

/**
 * Houses domain safety disambiguation and dynamic open-app pattern extraction.
 */
class IntentResolver {

    /**
     * Checks phrases like "turn off the phone" that lack context to safely
     * distinguish between locking the screen vs opening the power menu.
     */
    fun checkAmbiguousPowerPhrase(
        normalized: NormalizedInput,
        enabledCommands: List<CommandItem>,
    ): InterpretationResult.Ambiguous? {
        if (normalized.refined !in AMBIGUOUS_PHONE_OFF_PHRASES) return null

        val powerMenu = enabledCommands.firstOrNull { it.actionType == CommandActionType.SHOW_POWER_MENU }
        val lockScreen = enabledCommands.firstOrNull { it.actionType == CommandActionType.LOCK_SCREEN }

        val candidates = buildList {
            if (powerMenu != null) {
                add(
                    CommandMatch(
                        commandId = powerMenu.id,
                        intentId = powerMenu.intentId,
                        displayName = powerMenu.displayName,
                        description = powerMenu.description,
                        category = powerMenu.category,
                        actionType = powerMenu.actionType,
                        matchedAlias = "power off / power menu",
                        normalizedAlias = "power off the phone",
                        strategy = MatchStrategy.SYSTEM_SAFETY_DISAMBIGUATION,
                        confidence = MatchConfidence.LOW,
                        similarityScore = 0.70,
                        requiresConfirmation = true,
                    ),
                )
            }
            if (lockScreen != null) {
                add(
                    CommandMatch(
                        commandId = lockScreen.id,
                        intentId = lockScreen.intentId,
                        displayName = lockScreen.displayName,
                        description = lockScreen.description,
                        category = lockScreen.category,
                        actionType = lockScreen.actionType,
                        matchedAlias = "turn off the screen",
                        normalizedAlias = "turn off the screen",
                        strategy = MatchStrategy.SYSTEM_SAFETY_DISAMBIGUATION,
                        confidence = MatchConfidence.LOW,
                        similarityScore = 0.65,
                        requiresConfirmation = lockScreen.requiresConfirmation,
                    ),
                )
            }
        }

        if (candidates.isEmpty()) return null

        return InterpretationResult.Ambiguous(
            originalInput = normalized.original,
            normalizedInput = normalized.refined,
            candidates = candidates,
            explanation = "Phrase \"${normalized.refined}\" is ambiguous. It will NOT silently lock the screen or shut down the phone. Clarify whether you want to show the power menu (manual confirmation required) or lock the screen.",
            requiresClarification = true,
        )
    }

    /**
     * Detects clearly unsupported close / turn-off application intents so
     * they never fall through to fuzzy app-open suggestions.
     */
    fun isUnsupportedCloseOrStopPhrase(refined: String): Boolean =
        UNSUPPORTED_CLOSE_PREFIXES.any { prefix -> refined.startsWith("$prefix ") }

    /**
     * Dynamic fallback extracting an unregistered app name from open/launch/start requests.
     * Never guesses package names, launches apps, or modifies the database.
     */
    fun resolveDynamicOpenApp(normalized: NormalizedInput): InterpretationResult.DynamicIntent? {
        val match = DYNAMIC_OPEN_APP_REGEX.matchEntire(normalized.refined) ?: return null
        val extractedLower = match.groupValues[2].trim()
        if (extractedLower.isEmpty()) return null
        if (extractedLower in IGNORED_DYNAMIC_TARGETS) return null
        if (SYSTEM_PHRASE_TOKENS.any { token -> extractedLower.contains(token) }) return null

        val displayAppName = extractOriginalCasing(normalized.original, extractedLower)
            ?: toTitleCase(extractedLower)

        return InterpretationResult.DynamicIntent(
            originalInput = normalized.original,
            normalizedInput = normalized.refined,
            actionType = CommandActionType.OPEN_APP,
            requestedAppName = displayAppName,
            resolutionStatus = DynamicResolutionStatus.NOT_RESOLVED,
            explanation = "Recognized open-application request for \"$displayAppName\", which is not registered in the local database yet. Package resolution and app launching are not implemented in Phase 03.",
        )
    }

    private fun extractOriginalCasing(original: String, extractedLower: String): String? {
        val trimmedOriginal = original.trim()
        val lowerOriginal = trimmedOriginal.lowercase(Locale.ROOT)
        val idx = lowerOriginal.lastIndexOf(extractedLower)
        if (idx < 0) return null
        val slice = trimmedOriginal.substring(idx, idx + extractedLower.length)
        return slice.trim().takeIf { it.isNotEmpty() && !it.all { ch -> ch.isLowerCase() } }
    }

    private fun toTitleCase(phrase: String): String =
        phrase.split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            }

    companion object {
        private val AMBIGUOUS_PHONE_OFF_PHRASES = setOf(
            "turn off the phone",
            "turn off my phone",
            "turn off phone",
            "switch off the phone",
            "switch off my phone",
            "switch off phone",
            "shut phone",
        )

        private val UNSUPPORTED_CLOSE_PREFIXES = listOf(
            "turn off",
            "switch off",
            "close",
            "stop",
            "kill",
            "force stop",
            "exit",
            "quit",
            "uninstall",
            "remove",
        )

        private val DYNAMIC_OPEN_APP_REGEX =
            Regex("^(open|launch|start)\\s+(?:the\\s+)?([a-z0-9][a-z0-9+._\\- ]{0,40})$")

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

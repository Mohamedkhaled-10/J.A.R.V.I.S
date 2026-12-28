package com.jarvis.assistant.companion.mode

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

interface UsageModeStore {
    fun load(): UsageModeSettings
    fun save(settings: UsageModeSettings)
}

class InMemoryUsageModeStore(
    initial: UsageModeSettings = UsageModeSettings(),
) : UsageModeStore {
    private var current = initial
    override fun load(): UsageModeSettings = current
    override fun save(settings: UsageModeSettings) {
        current = settings
    }
}

class SharedPrefsUsageModeStore(
    context: Context,
) : UsageModeStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): UsageModeSettings {
        val activeName = prefs.getString(KEY_ACTIVE_MODE, AssistantUsageMode.HOME.name)
        val active = AssistantUsageMode.entries.firstOrNull { it.name == activeName }
            ?: AssistantUsageMode.HOME
        val prevName = prefs.getString(KEY_PREV_MODE, AssistantUsageMode.HOME.name)
        val prev = AssistantUsageMode.entries.firstOrNull { it.name == prevName }
            ?.takeIf { it != AssistantUsageMode.DISCREET }
            ?: AssistantUsageMode.HOME

        return UsageModeSettings(
            activeMode = active,
            autoCommuteOnHeadset = prefs.getBoolean(KEY_AUTO_COMMUTE, false),
            campusWakeWordAllowed = prefs.getBoolean(KEY_CAMPUS_WAKE, false),
            previousNonDiscreetMode = prev,
        )
    }

    override fun save(settings: UsageModeSettings) {
        val safePrev = settings.previousNonDiscreetMode
            .takeIf { it != AssistantUsageMode.DISCREET }
            ?: AssistantUsageMode.HOME
        prefs.edit()
            .putString(KEY_ACTIVE_MODE, settings.activeMode.name)
            .putBoolean(KEY_AUTO_COMMUTE, settings.autoCommuteOnHeadset)
            .putBoolean(KEY_CAMPUS_WAKE, settings.campusWakeWordAllowed)
            .putString(KEY_PREV_MODE, safePrev.name)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "jarvis_companion_mode_prefs"
        private const val KEY_ACTIVE_MODE = "active_mode"
        private const val KEY_AUTO_COMMUTE = "auto_commute_on_headset"
        private const val KEY_CAMPUS_WAKE = "campus_wake_word_allowed"
        private const val KEY_PREV_MODE = "previous_non_discreet_mode"
    }
}

/**
 * Controls daily usage modes (`MORNING`, `COMMUTE`, `CAMPUS`, `DISCREET`, `HOME`)
 * and enforces strict public-place privacy etiquette:
 * - Never auto-starts microphone listening on mode switch or headset connect.
 * - Immediately pauses wake/Vosk listening and silences spoken output in `DISCREET` mode.
 * - Suppresses notification speech when headphones disconnect in `COMMUTE` or `CAMPUS` mode.
 */
class AssistantUsageModeManager(
    private val store: UsageModeStore = InMemoryUsageModeStore(),
    private val initialHeadphonesConnected: Boolean = false,
    private val liveHeadphonesConnectedProvider: (() -> Boolean)? = null,
) {
    private val lock = Any()

    @Volatile
    private var headphonesConnected: Boolean = initialHeadphonesConnected

    var onStopListeningRequired: ((reason: String) -> Unit)? = null
    var onDiscreetModeActivated: ((reason: String) -> Unit)? = null
    var onSilenceNotificationAudioRequired: (() -> Unit)? = null
    var onSilenceAllSpokenOutputRequired: (() -> Unit)? = null

    private val _settings = MutableStateFlow(store.load())
    val settings: StateFlow<UsageModeSettings> = _settings.asStateFlow()

    private val _policy = MutableStateFlow(computePolicy(_settings.value, headphonesConnected))
    val policy: StateFlow<SpokenOutputPolicy> = _policy.asStateFlow()

    fun currentSettings(): UsageModeSettings = _settings.value

    fun currentPolicy(): SpokenOutputPolicy = _policy.value

    fun selectMode(mode: AssistantUsageMode): UsageModeSettings {
        val updated = synchronized(lock) {
            val prev = _settings.value
            val prevNonDiscreet = if (mode == AssistantUsageMode.DISCREET) {
                prev.activeMode.takeIf { it != AssistantUsageMode.DISCREET }
                    ?: prev.previousNonDiscreetMode
            } else {
                mode
            }
            val next = prev.copy(
                activeMode = mode,
                previousNonDiscreetMode = prevNonDiscreet,
            )
            store.save(next)
            _settings.value = next
            _policy.value = computePolicy(next, headphonesConnected)
            next
        }

        when (mode) {
            AssistantUsageMode.DISCREET -> {
                val reason = "Paused — Discreet Mode enabled"
                onSilenceAllSpokenOutputRequired?.invoke()
                onDiscreetModeActivated?.invoke(reason)
                onStopListeningRequired?.invoke(reason)
            }
            AssistantUsageMode.CAMPUS -> {
                if (!headphonesConnected) {
                    onSilenceAllSpokenOutputRequired?.invoke()
                    onSilenceNotificationAudioRequired?.invoke()
                }
                if (!updated.campusWakeWordAllowed) {
                    onStopListeningRequired?.invoke("Paused — Campus Mode keeps wake listening off")
                }
            }
            AssistantUsageMode.COMMUTE -> {
                if (!headphonesConnected) {
                    onSilenceAllSpokenOutputRequired?.invoke()
                    onSilenceNotificationAudioRequired?.invoke()
                }
            }
            AssistantUsageMode.MORNING,
            AssistantUsageMode.HOME,
            -> Unit
        }
        return updated
    }

    /**
     * Exits Discreet Mode back to the previous non-discreet mode (or [AssistantUsageMode.HOME])
     * WITHOUT starting listening on its own. Caller may subsequently run explicit foreground start
     * ONLY on direct user tap.
     */
    fun exitDiscreetMode(): UsageModeSettings {
        val current = _settings.value
        val target = current.previousNonDiscreetMode.takeIf { it != AssistantUsageMode.DISCREET }
            ?: AssistantUsageMode.HOME
        return selectMode(target)
    }

    fun setAutoCommuteOnHeadset(enabled: Boolean): UsageModeSettings = synchronized(lock) {
        val next = _settings.value.copy(autoCommuteOnHeadset = enabled)
        store.save(next)
        _settings.value = next
        _policy.value = computePolicy(next, headphonesConnected)
        next
    }

    fun setCampusWakeWordAllowed(allowed: Boolean): UsageModeSettings {
        val next = synchronized(lock) {
            val updated = _settings.value.copy(campusWakeWordAllowed = allowed)
            store.save(updated)
            _settings.value = updated
            _policy.value = computePolicy(updated, headphonesConnected)
            updated
        }
        if (next.activeMode == AssistantUsageMode.CAMPUS && !allowed) {
            onStopListeningRequired?.invoke("Paused — Campus Mode wake listening disabled")
        }
        return next
    }

    fun onHeadsetConnectionChanged(connected: Boolean) {
        val shouldSwitchToCommute: Boolean
        val shouldSilenceAudio: Boolean
        synchronized(lock) {
            if (headphonesConnected == connected) return
            headphonesConnected = connected
            val current = _settings.value
            shouldSwitchToCommute = connected &&
                current.autoCommuteOnHeadset &&
                current.activeMode != AssistantUsageMode.DISCREET &&
                current.activeMode != AssistantUsageMode.COMMUTE
            shouldSilenceAudio = !connected &&
                (current.activeMode == AssistantUsageMode.COMMUTE || current.activeMode == AssistantUsageMode.CAMPUS)
            _policy.value = computePolicy(current, connected)
        }

        if (shouldSilenceAudio) {
            onSilenceNotificationAudioRequired?.invoke()
            onSilenceAllSpokenOutputRequired?.invoke()
        }
        if (shouldSwitchToCommute) {
            // Mode switches safely WITHOUT auto-starting microphone capture.
            selectMode(AssistantUsageMode.COMMUTE)
        }
    }

    fun canStartBackgroundListening(): Pair<Boolean, String?> {
        val policyNow = _policy.value
        return when {
            policyNow.mode == AssistantUsageMode.DISCREET ->
                false to "Discreet Mode is active. Exit Discreet Mode or tap Resume Listening first."
            !policyNow.allowWakeWordListening ->
                false to "Campus Mode has wake word listening off. Enable Campus Wake Word or switch modes to start."
            else -> true to null
        }
    }

    fun canSpeak(category: SpeechOutputCategory): Boolean {
        val provider = liveHeadphonesConnectedProvider
        if (provider != null) {
            val liveConnected = try {
                provider()
            } catch (_: Throwable) {
                false
            }
            onHeadsetConnectionChanged(liveConnected)
        }
        return _policy.value.canSpeak(category)
    }

    /**
     * Checks live audio routing without mutating mode or starting microphones.
     */
    fun isHeadphonesConnectedLive(): Boolean {
        val provider = liveHeadphonesConnectedProvider
        return if (provider != null) {
            val liveConnected = try {
                provider()
            } catch (_: Throwable) {
                false
            }
            onHeadsetConnectionChanged(liveConnected)
            liveConnected
        } else {
            headphonesConnected
        }
    }

    companion object {
        fun computePolicy(
            settings: UsageModeSettings,
            headphonesConnected: Boolean,
        ): SpokenOutputPolicy = when (settings.activeMode) {
            AssistantUsageMode.DISCREET -> SpokenOutputPolicy(
                mode = AssistantUsageMode.DISCREET,
                headphonesConnected = headphonesConnected,
                allowWakeWordListening = false,
                allowNotificationAnnouncements = false,
                requireHeadphonesForNotifications = true,
                allowUnexpectedSpeakerOutput = false,
                blockAllSpokenOutput = true,
                etiquetteSummary = "Discreet: mics stopped, all spoken audio muted (notifications saved silently).",
            )
            AssistantUsageMode.CAMPUS -> SpokenOutputPolicy(
                mode = AssistantUsageMode.CAMPUS,
                headphonesConnected = headphonesConnected,
                allowWakeWordListening = settings.campusWakeWordAllowed,
                allowNotificationAnnouncements = headphonesConnected,
                requireHeadphonesForNotifications = true,
                allowUnexpectedSpeakerOutput = false,
                blockAllSpokenOutput = false,
                etiquetteSummary = if (headphonesConnected) {
                    "Campus (Headphones): alerts routed privately; wake listening ${if (settings.campusWakeWordAllowed) "allowed" else "off"}."
                } else {
                    "Campus (No Headphones): speaker announcements muted; wake listening ${if (settings.campusWakeWordAllowed) "allowed" else "off"}."
                },
            )
            AssistantUsageMode.COMMUTE -> SpokenOutputPolicy(
                mode = AssistantUsageMode.COMMUTE,
                headphonesConnected = headphonesConnected,
                allowWakeWordListening = true,
                allowNotificationAnnouncements = headphonesConnected,
                requireHeadphonesForNotifications = true,
                allowUnexpectedSpeakerOutput = false,
                blockAllSpokenOutput = false,
                etiquetteSummary = if (headphonesConnected) {
                    "Commute (Headphones connected): alerts, briefing & media responses routed privately."
                } else {
                    "Commute (No headphones): all private spoken output suppressed — zero speaker fallback."
                },
            )
            AssistantUsageMode.MORNING -> SpokenOutputPolicy(
                mode = AssistantUsageMode.MORNING,
                headphonesConnected = headphonesConnected,
                allowWakeWordListening = true,
                allowNotificationAnnouncements = true,
                requireHeadphonesForNotifications = false,
                allowUnexpectedSpeakerOutput = true,
                blockAllSpokenOutput = false,
                etiquetteSummary = "Morning: weather briefing & normal offline announcements enabled.",
            )
            AssistantUsageMode.HOME -> SpokenOutputPolicy(
                mode = AssistantUsageMode.HOME,
                headphonesConnected = headphonesConnected,
                allowWakeWordListening = true,
                allowNotificationAnnouncements = true,
                requireHeadphonesForNotifications = false,
                allowUnexpectedSpeakerOutput = true,
                blockAllSpokenOutput = false,
                etiquetteSummary = "Home: normal offline voice & local notification policy.",
            )
        }
    }
}

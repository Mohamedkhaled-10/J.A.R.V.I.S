package com.jarvis.assistant.companion.mode

/**
 * Daily usage modes tailoring privacy, audio routing, and assistant readiness.
 * Mode changes NEVER silently start microphone capture or bypass user permissions.
 */
enum class AssistantUsageMode(
    val displayName: String,
    val shortLabel: String,
    val description: String,
) {
    MORNING(
        displayName = "Morning Mode",
        shortLabel = "Morning",
        description = "Morning weather, clothing advice, and local briefing ready.",
    ),
    COMMUTE(
        displayName = "Commute Mode",
        shortLabel = "Commute",
        description = "Headphone-first speech & media alerts; silences alerts if headphones unplug.",
    ),
    CAMPUS(
        displayName = "Campus Mode",
        shortLabel = "Campus",
        description = "Public-place etiquette: no speaker notifications, wake listening off by default.",
    ),
    DISCREET(
        displayName = "Discreet Mode",
        shortLabel = "Discreet",
        description = "Stops wake & command listening and blocks all spoken speaker output.",
    ),
    HOME(
        displayName = "Home Mode",
        shortLabel = "Home",
        description = "Balanced offline assistant with normal local notifications.",
    ),
}

enum class SpeechOutputCategory {
    GREETING,
    WAKE_ACKNOWLEDGEMENT,
    COMMAND_RESPONSE,
    NOTIFICATION_ANNOUNCEMENT,
    MORNING_BRIEFING,
    MEDIA_RESPONSE,
}

data class UsageModeSettings(
    val activeMode: AssistantUsageMode = AssistantUsageMode.HOME,
    val autoCommuteOnHeadset: Boolean = false,
    val campusWakeWordAllowed: Boolean = false,
    val previousNonDiscreetMode: AssistantUsageMode = AssistantUsageMode.HOME,
)

data class SpokenOutputPolicy(
    val mode: AssistantUsageMode,
    val headphonesConnected: Boolean,
    val allowWakeWordListening: Boolean,
    val allowNotificationAnnouncements: Boolean,
    val requireHeadphonesForNotifications: Boolean,
    val allowUnexpectedSpeakerOutput: Boolean,
    val blockAllSpokenOutput: Boolean,
    val etiquetteSummary: String,
) {
    fun canSpeak(category: SpeechOutputCategory): Boolean {
        if (blockAllSpokenOutput) return false
        return when (category) {
            SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT -> {
                if (!allowNotificationAnnouncements) return false
                if (requireHeadphonesForNotifications && !headphonesConnected) return false
                true
            }
            SpeechOutputCategory.GREETING,
            SpeechOutputCategory.WAKE_ACKNOWLEDGEMENT,
            -> {
                if ((mode == AssistantUsageMode.CAMPUS || mode == AssistantUsageMode.COMMUTE) && !headphonesConnected) {
                    return false
                }
                true
            }
            SpeechOutputCategory.COMMAND_RESPONSE,
            SpeechOutputCategory.MORNING_BRIEFING,
            SpeechOutputCategory.MEDIA_RESPONSE,
            -> {
                // In both Campus and Commute modes without an active headphone route, suppress
                // all private spoken output so nothing falls back to the phone loudspeaker.
                if ((mode == AssistantUsageMode.CAMPUS || mode == AssistantUsageMode.COMMUTE) && !headphonesConnected) {
                    return false
                }
                true
            }
        }
    }
}

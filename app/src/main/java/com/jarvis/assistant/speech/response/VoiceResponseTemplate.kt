package com.jarvis.assistant.speech.response

import com.jarvis.assistant.device.control.ControlResult
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.domain.model.CommandActionType

/**
 * Deterministic local English response templates mapped strictly from real [ControlResult] outcomes.
 * Never claims success when an action failed, and NEVER generates a TTS "Welcome, sir." greeting.
 */
object VoiceResponseTemplate {

    const val UNKNOWN_COMMAND = "I didn't catch that, sir."
    const val AMBIGUOUS_COMMAND = "I found more than one matching command. Please open JARVIS to choose one."
    const val AMBIGUOUS_APP = "I found more than one matching application. Please open JARVIS to choose one."
    const val APP_NOT_INSTALLED = "That application is not installed, sir."
    const val APP_DISABLED = "That application is currently disabled, sir."
    const val NO_LAUNCHABLE_ACTIVITY = "That application has no launchable screen, sir."
    const val INVALID_APP_NAME = "I didn't recognize a valid application name, sir."
    const val PERMISSION_REQUIRED = "I need additional permission to complete that action, sir."
    const val ACTION_FAILURE = "I couldn't complete that request, sir."
    const val COMMAND_SUCCESS = "Done, sir."
    const val RETURN_HOME_SUCCESS = "Returning to the home screen, sir."
    const val SCREEN_LOCK_SUCCESS = "Locking the screen, sir."
    const val POWER_MENU_CONFIRMATION =
        "Sir, do you want me to open the Android power menu? Please confirm using the notification."
    const val POWER_MENU_OPEN_SUCCESS = "The power menu is now open, sir."
    const val POWER_MENU_CANCELLED = "Power menu request cancelled, sir."
    const val POWER_MENU_EXPIRED = "Confirmation expired. Power menu was not opened, sir."
    const val COMMAND_DISABLED = "That command is currently disabled, sir."
    const val STAND_BY_RESPONSE = "Standing by, sir."
    const val CONVERSATION_TIMEOUT_RESPONSE = "Returning to standby, sir."
    const val TEST_TTS_PREVIEW = "All local speech systems are ready, sir."

    val SUBSEQUENT_WAKE_ACKNOWLEDGEMENTS: List<String> = listOf(
        "Yes, sir.",
        "I'm here for you, sir.",
        "At your service, sir.",
        "How may I assist you, sir?",
        "Certainly, sir.",
        "I'm listening, sir.",
    )

    fun forAppOpenSuccess(applicationName: String): String {
        val cleanName = applicationName.trim().ifBlank { "the application" }
        return "Opening $cleanName, sir."
    }

    fun forAppLaunchDispatched(applicationName: String): String {
        val cleanName = applicationName.trim().ifBlank { "the application" }
        return "Attempting to open $cleanName, sir."
    }

    fun forAppLaunchBlocked(applicationName: String): String {
        val cleanName = applicationName.trim().ifBlank { "that application" }
        return "Android blocked opening $cleanName from the background. Tap the notification to open it, sir."
    }

    fun formatLocalTime(nowMs: Long = System.currentTimeMillis()): String {
        val formatter = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US)
        return "It is ${formatter.format(java.util.Date(nowMs))}, sir."
    }

    fun forControlResult(result: ControlResult): String = when (result.status) {
        ControlResultStatus.SUCCESS -> when (result.actionType) {
            CommandActionType.OPEN_APP -> forAppOpenSuccess(
                extractAppName(result.displayName),
            )
            CommandActionType.RETURN_HOME -> RETURN_HOME_SUCCESS
            CommandActionType.LOCK_SCREEN -> SCREEN_LOCK_SUCCESS
            CommandActionType.SHOW_POWER_MENU -> POWER_MENU_OPEN_SUCCESS
            CommandActionType.MEDIA_PLAY_PAUSE -> COMMAND_SUCCESS
            CommandActionType.CUSTOM -> COMMAND_SUCCESS
        }
        ControlResultStatus.LAUNCH_REQUEST_DISPATCHED -> forAppLaunchDispatched(
            extractAppName(result.displayName),
        )
        ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE -> forAppLaunchBlocked(
            extractAppName(result.displayName),
        )
        ControlResultStatus.APP_DISABLED -> APP_DISABLED
        ControlResultStatus.NO_LAUNCHABLE_ACTIVITY -> NO_LAUNCHABLE_ACTIVITY
        ControlResultStatus.INVALID_APP_NAME -> INVALID_APP_NAME
        ControlResultStatus.LAUNCH_FAILED -> ACTION_FAILURE
        ControlResultStatus.CONFIRMATION_REQUIRED -> when (result.actionType) {
            CommandActionType.SHOW_POWER_MENU -> POWER_MENU_CONFIRMATION
            else -> "Please confirm ${result.displayName} in the notification, sir."
        }
        ControlResultStatus.AMBIGUOUS_APP -> AMBIGUOUS_APP
        ControlResultStatus.APP_NOT_INSTALLED -> APP_NOT_INSTALLED
        ControlResultStatus.SERVICE_DISABLED,
        ControlResultStatus.SERVICE_NOT_CONNECTED,
        ControlResultStatus.PERMISSION_REQUIRED,
        -> PERMISSION_REQUIRED
        ControlResultStatus.COMMAND_DISABLED -> COMMAND_DISABLED
        ControlResultStatus.NEEDS_FOREGROUND_INTERACTION ->
            "Please open JARVIS to complete that action, sir."
        ControlResultStatus.UNSUPPORTED_ACTION,
        ControlResultStatus.UNSUPPORTED_API,
        ControlResultStatus.COMMAND_NOT_FOUND,
        ControlResultStatus.EXECUTION_FAILED,
        -> ACTION_FAILURE
    }

    private fun extractAppName(displayName: String): String =
        displayName
            .removePrefix("Open ")
            .removePrefix("open ")
            .removePrefix("Launch ")
            .removePrefix("launch ")
            .trim()
            .ifBlank { displayName }
}

/**
 * Selects a randomized offline TTS wake acknowledgement for subsequent wakes inside
 * the same background session without repeating the same phrase consecutively.
 */
class WakeAcknowledgementProvider(
    private val phrases: List<String> = VoiceResponseTemplate.SUBSEQUENT_WAKE_ACKNOWLEDGEMENTS,
    private val nextIndex: (bound: Int) -> Int = { bound -> kotlin.random.Random.nextInt(bound) },
) {
    @Volatile
    private var lastPhrase: String? = null

    fun next(): String {
        if (phrases.isEmpty()) return "Yes, sir."
        if (phrases.size == 1) {
            return phrases.first().also { lastPhrase = it }
        }
        val previous = lastPhrase
        val candidates = if (previous != null) phrases.filter { it != previous } else phrases
        val chosen = if (candidates.isNotEmpty()) {
            candidates[nextIndex(candidates.size).coerceIn(0, candidates.lastIndex)]
        } else {
            phrases.first()
        }
        lastPhrase = chosen
        return chosen
    }

    fun reset() {
        lastPhrase = null
    }
}

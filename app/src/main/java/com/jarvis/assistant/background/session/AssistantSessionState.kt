package com.jarvis.assistant.background.session

import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.domain.model.InterpretationResult

/**
 * Exact lifecycle states for the Phase 07 microphone Foreground Service.
 */
enum class AssistantServiceState(
    val displayLabel: String,
    val isActive: Boolean = false,
) {
    STOPPED("STOPPED"),
    STARTING("STARTING", isActive = true),
    LOADING_MODELS("LOADING MODELS", isActive = true),
    STARTING_WAKE_DETECTION("STARTING WAKE", isActive = true),
    STANDBY_LISTENING("STANDBY LISTENING", isActive = true),
    WAKE_DETECTED("WAKE DETECTED", isActive = true),
    PLAYING_GREETING("PLAYING GREETING", isActive = true),
    COMMAND_LISTENING("COMMAND LISTENING", isActive = true),
    COMMAND_PROCESSING("PROCESSING COMMAND", isActive = true),
    COMMAND_EXECUTING("EXECUTING COMMAND", isActive = true),
    AWAITING_CONFIRMATION("AWAITING CONFIRMATION", isActive = true),
    VOICE_RESPONSE_ACTIVE("VOICE_RESPONSE_ACTIVE", isActive = true),
    RETURNING_TO_STANDBY("RETURNING TO STANDBY", isActive = true),
    PAUSED("PAUSED", isActive = true),
    ERROR("ERROR"),
}

/**
 * Explicit hardware microphone ownership states exposed by [com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController].
 */
enum class BackgroundMicOwnershipState(val displayLabel: String) {
    MICROPHONE_RELEASED("MICROPHONE_RELEASED"),
    WAKE_WORD_OWNS_MICROPHONE("WAKE_WORD_OWNS_MICROPHONE"),
    TRANSFERRING_TO_VOSK("TRANSFERRING_TO_VOSK"),
    VOSK_OWNS_MICROPHONE("VOSK_OWNS_MICROPHONE"),
    TRANSFERRING_TO_WAKE_WORD("TRANSFERRING_TO_WAKE_WORD"),
    AUDIO_ERROR("AUDIO_ERROR"),
}

/**
 * Single-use, expiring confirmation token for dangerous background commands (e.g. SHOW_POWER_MENU).
 */
data class PendingConfirmation(
    val sessionId: String,
    val token: String,
    val interpretation: InterpretationResult.ConfirmedMatch,
    val displayName: String,
    val message: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val consumed: Boolean = false,
) {
    fun isExpired(nowMs: Long): Boolean = nowMs >= expiresAtMs

    fun matches(sessionId: String?, token: String?): Boolean =
        !sessionId.isNullOrBlank() &&
            !token.isNullOrBlank() &&
            this.sessionId == sessionId &&
            this.token == token
}

/**
 * User-controlled background listening settings persisted locally via SharedPreferences.
 */
data class BackgroundAssistantSettings(
    val continueListeningWithScreenOff: Boolean = false,
    val stopOnCriticalBattery: Boolean = true,
    val criticalBatteryPercent: Int = DEFAULT_CRITICAL_BATTERY_PERCENT,
) {
    companion object {
        const val DEFAULT_CRITICAL_BATTERY_PERCENT = 15
    }
}

/**
 * Real-time snapshot shared between the Foreground Service, Home screen, and Settings screen.
 */
data class BackgroundAssistantSnapshot(
    val serviceState: AssistantServiceState = AssistantServiceState.STOPPED,
    val micOwnership: BackgroundMicOwnershipState = BackgroundMicOwnershipState.MICROPHONE_RELEASED,
    val wakeWordStateLabel: String = "STOPPED",
    val speechEngineStateLabel: String = "IDLE",
    val currentModeLabel: String = "INACTIVE",
    val notificationText: String = "Assistant stopped",
    val wakeModelAvailable: Boolean = false,
    val voskModelAvailable: Boolean = false,
    val wakeModelLoaded: Boolean = false,
    val voskModelLoaded: Boolean = false,
    val notificationPermissionGranted: Boolean = false,
    val microphonePermissionGranted: Boolean = false,
    val lastWakeScore: Float? = null,
    val lastRecognizedCommand: String? = null,
    val lastActionResult: String? = null,
    val lastActionStatus: ControlResultStatus? = null,
    val needsForegroundAction: Boolean = false,
    val startedAtMs: Long = 0L,
    val runtimeDurationMs: Long = 0L,
    val wakeSessionCount: Int = 0,
    val screenOff: Boolean = false,
    val wakeLockHeld: Boolean = false,
    val wakeLockError: String? = null,
    val batteryPercent: Int? = null,
    val lowBatteryPaused: Boolean = false,
    val pendingConfirmation: PendingConfirmation? = null,
    val greetingStatusLabel: String = "UNCHECKED",
    val voiceResponseStateLabel: String = "IDLE",
    val lastSpokenResponse: String? = null,
    val lastErrorMessage: String? = null,
    val statusDetail: String? = null,
)

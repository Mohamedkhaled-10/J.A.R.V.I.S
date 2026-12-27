package com.jarvis.assistant.background.session

import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.PendingAppLaunch
import com.jarvis.assistant.domain.model.InterpretationResult

/**
 * Exact lifecycle states for the microphone Foreground Service.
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
 * Phase 09 service-owned continuous conversation state machine.
 */
enum class ConversationState(val displayLabel: String) {
    SERVICE_STOPPED("Stopped"),
    WAKE_WORD_STANDBY("Standby"),
    INITIAL_GREETING("Initial Greeting"),
    CONVERSATION_ACTIVE("Conversation Active"),
    LISTENING_FOR_COMMAND("Listening"),
    PROCESSING_COMMAND("Processing"),
    SPEAKING_RESPONSE("Speaking"),
    RETURNING_TO_STANDBY("Returning to Standby"),
}

/**
 * User-selectable inactivity timeout options for continuous conversation mode.
 * Default is [SECONDS_60]. [NEVER] disables automatic standby timeout.
 */
enum class ConversationTimeoutOption(
    val label: String,
    val timeoutMs: Long?,
) {
    SECONDS_30("30s", 30_000L),
    SECONDS_60("60s", 60_000L),
    SECONDS_90("90s", 90_000L),
    SECONDS_120("120s", 120_000L),
    NEVER("Never", null),
    ;

    companion object {
        fun fromStoredName(raw: String?): ConversationTimeoutOption =
            entries.firstOrNull { it.name == raw } ?: SECONDS_60
    }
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
    val conversationTimeoutOption: ConversationTimeoutOption = ConversationTimeoutOption.SECONDS_60,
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
    val conversationState: ConversationState = ConversationState.SERVICE_STOPPED,
    val hasPlayedInitialGreeting: Boolean = false,
    val lastWakeAcknowledgement: String? = null,
    val conversationTimeoutOption: ConversationTimeoutOption = ConversationTimeoutOption.SECONDS_60,
    val pendingAppLaunch: PendingAppLaunch? = null,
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
    val lastErrorCategory: CommandCaptureErrorCategory = CommandCaptureErrorCategory.NONE,
    val statusDetail: String? = null,
)

/**
 * Privacy-safe typed error categories for background command capture and wake-to-Vosk handoff.
 */
enum class CommandCaptureErrorCategory(val displayLabel: String) {
    NONE("NONE"),
    WAKE_RELEASE_FAILED("WAKE_RELEASE_FAILED"),
    MODEL_UNAVAILABLE("MODEL_UNAVAILABLE"),
    PERMISSION_DENIED("PERMISSION_DENIED"),
    MIC_OWNERSHIP_FAILED("MIC_OWNERSHIP_FAILED"),
    AUDIO_RECORD_UNAVAILABLE("AUDIO_RECORD_UNAVAILABLE"),
    AUDIO_RECORD_INIT_FAILED("AUDIO_RECORD_INIT_FAILED"),
    AUDIO_RECORD_START_FAILED("AUDIO_RECORD_START_FAILED"),
    AUDIO_READ_ERROR("AUDIO_READ_ERROR"),
    RECOGNIZER_INIT_FAILED("RECOGNIZER_INIT_FAILED"),
    ALREADY_CAPTURING("ALREADY_CAPTURING"),
    GREETING_ERROR("GREETING_ERROR"),
    UNEXPECTED_ERROR("UNEXPECTED_ERROR"),
}

/**
 * Privacy-safe diagnostic event types for wake-to-Vosk handoff tracing.
 * Never records raw PCM, speech transcripts, or notification contents.
 */
enum class HandoffDiagnosticEventType {
    SESSION_STARTED,
    ENTER_STANDBY,
    STANDBY_SKIPPED_STALE,
    WAKE_DETECTED,
    WAKE_RELEASE_OK,
    WAKE_RELEASE_FAILED,
    MIC_OWNER_CHANGED,
    GREETING_STARTED,
    GREETING_COMPLETED,
    GREETING_FAILED,
    GREETING_CANCELLED,
    ACK_STARTED,
    ACK_COMPLETED,
    VOSK_STARTING,
    VOSK_LISTENING,
    VOSK_CAPTURE_RESULT,
    VOSK_CAPTURE_FAILED,
    NOTIF_DRAIN_STARTED,
    NOTIF_DRAIN_COMPLETED,
    NOTIF_DRAIN_CANCELLED,
    NOTIF_DRAIN_ABORTED_STALE,
    STAND_BY_REQUESTED,
    CONVERSATION_TIMEOUT,
    SESSION_STOPPED,
    SESSION_ERROR,
}

data class HandoffDiagnosticEvent(
    val timestampMs: Long,
    val sessionGen: Long,
    val convGen: Long,
    val eventType: HandoffDiagnosticEventType,
    val serviceState: AssistantServiceState,
    val conversationState: ConversationState,
    val micOwner: BackgroundMicOwnershipState,
    val errorCategory: CommandCaptureErrorCategory = CommandCaptureErrorCategory.NONE,
    val resourceReleased: Boolean? = null,
    val detail: String? = null,
)


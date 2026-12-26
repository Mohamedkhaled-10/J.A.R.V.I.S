package com.jarvis.assistant.device.control

import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.device.apps.InstalledAppModel

/**
 * Strongly typed outcomes for every device control execution attempt.
 * An attempted action is NEVER reported as [SUCCESS] unless the platform confirmed it.
 */
enum class ControlResultStatus(
    val label: String,
    val isSuccess: Boolean = false,
) {
    SUCCESS("Success", isSuccess = true),
    PERMISSION_REQUIRED("Permission Required"),
    SERVICE_NOT_CONNECTED("Service Disconnected"),
    SERVICE_DISABLED("Service Disabled"),
    APP_NOT_INSTALLED("App Not Installed"),
    AMBIGUOUS_APP("Ambiguous App"),
    UNSUPPORTED_API("Unsupported API"),
    UNSUPPORTED_ACTION("Unsupported Action"),
    NEEDS_FOREGROUND_INTERACTION("Needs Foreground"),
    CONFIRMATION_REQUIRED("Confirmation Required"),
    COMMAND_DISABLED("Command Disabled"),
    COMMAND_NOT_FOUND("Command Not Found"),
    EXECUTION_FAILED("Execution Failed"),
}

/**
 * Origin of a recorded device execution.
 * Historical [TEXT_TEST] and [VOICE_FUTURE] entries remain compatible without schema changes.
 */
enum class ExecutionSource(val label: String) {
    TEXT_TEST("Text Test"),
    VOICE_FOREGROUND_TEST("Voice Test (FG)"),
    VOICE_BACKGROUND("Voice (Background)"),
    VOICE_FUTURE("Voice (Future)"),
}

/**
 * Structured result returned by [CommandExecutionCoordinator].
 */
data class ControlResult(
    val commandId: Long?,
    val intentId: String,
    val displayName: String,
    val actionType: CommandActionType,
    val originalInput: String,
    val timestamp: Long,
    val status: ControlResultStatus,
    val explanation: String,
    val source: ExecutionSource = ExecutionSource.TEXT_TEST,
    val ambiguousApps: List<InstalledAppModel> = emptyList(),
)

/**
 * Read-only persisted execution history entry exposed to the Activity screen.
 */
data class ExecutionLogRecord(
    val id: Long,
    val commandId: Long?,
    val intentId: String,
    val displayName: String,
    val actionType: CommandActionType,
    val originalInput: String,
    val status: ControlResultStatus,
    val source: ExecutionSource,
    val errorExplanation: String?,
    val timestamp: Long,
)

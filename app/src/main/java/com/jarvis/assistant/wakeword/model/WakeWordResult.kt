package com.jarvis.assistant.wakeword.model

import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus

/**
 * Error categories reported honestly by the local wake word subsystem.
 */
enum class WakeWordErrorCode(val label: String) {
    MODEL_FILE_MISSING("Model Missing"),
    MODEL_INVALID("Invalid Model"),
    MODEL_INIT_FAILED("Init Failed"),
    PERMISSION_DENIED("Permission Denied"),
    PERMISSION_PERMANENTLY_DENIED("Permission Blocked"),
    AUDIO_IN_USE("Microphone Busy"),
    RUNTIME_ERROR("Runtime Error"),
    INVALID_CONFIGURATION("Invalid Config"),
}

data class WakeWordError(
    val code: WakeWordErrorCode,
    val message: String,
)

/**
 * Result of checking and validating `assets/wakeword/jarvis.onnx` before initializing openWakeWord.
 */
sealed interface WakeWordValidationResult {
    data class Valid(
        val assetPath: String,
        val byteSize: Long,
        val inputShape: List<Long>,
        val outputShape: List<Long>,
        val sha256: String? = null,
        val inputName: String? = null,
        val outputName: String? = null,
    ) : WakeWordValidationResult

    data class Missing(
        val assetPath: String,
        val message: String,
    ) : WakeWordValidationResult

    data class Invalid(
        val assetPath: String,
        val reason: String,
    ) : WakeWordValidationResult
}

/**
 * Immutable UI/domain snapshot of the foreground wake word engine.
 */
data class WakeWordEngineSnapshot(
    val state: WakeWordState = WakeWordState.NOT_INITIALIZED,
    val config: WakeWordConfiguration = WakeWordConfiguration(),
    val modelFilePresent: Boolean = false,
    val isModelLoaded: Boolean = false,
    val modelByteSize: Long? = null,
    val validatedInputShape: List<Long>? = null,
    val validatedOutputShape: List<Long>? = null,
    val permissionStatus: MicrophonePermissionStatus = MicrophonePermissionStatus.DENIED,
    val isMicOwnedByWakeWord: Boolean = false,
    val sessionDurationMs: Long = 0L,
    val detectionCount: Int = 0,
    val lastEvent: WakeWordDetectionEvent? = null,
    val lastError: WakeWordError? = null,
    val backgroundServiceConfigured: Boolean = false,
    val greetingVisible: Boolean = false,
) {
    val isListening: Boolean get() = state == WakeWordState.LISTENING_FOREGROUND
    val modelStatusLabel: String
        get() = when {
            isModelLoaded -> "LOADED"
            !modelFilePresent || state == WakeWordState.MODEL_FILE_MISSING -> "NOT INSTALLED"
            state == WakeWordState.INITIALIZING -> "VALIDATING"
            state == WakeWordState.ERROR -> "ERROR"
            else -> "NOT LOADED"
        }
}

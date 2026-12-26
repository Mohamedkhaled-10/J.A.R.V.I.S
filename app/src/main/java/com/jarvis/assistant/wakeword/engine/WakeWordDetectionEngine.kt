package com.jarvis.assistant.wakeword.engine

import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordDetectionEvent
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot
import com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode
import com.jarvis.assistant.wakeword.diagnostic.WakeWordAudioSourceOption
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticReportFormatter
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Low-level wake word detector handle abstracted for unit testing without binary `.onnx` models.
 */
interface WakeWordDetectorHandle {
    fun start(onDetected: (score: Float) -> Unit)
    fun stop()
    fun release()
}

fun interface WakeWordDetectorFactory {
    fun create(config: WakeWordConfiguration): WakeWordDetectorHandle

    fun create(
        config: WakeWordConfiguration,
        audioSourceOption: WakeWordAudioSourceOption,
        melExtractionMode: MelExtractionMode,
    ): WakeWordDetectorHandle = create(config)
}

/**
 * Contract for the foreground-only local wake word engine.
 */
interface WakeWordDetectionEngine {
    val snapshot: StateFlow<WakeWordEngineSnapshot>
    val detectionEvents: SharedFlow<WakeWordDetectionEvent>

    val diagnosticSnapshot: StateFlow<WakeWordDiagnosticSnapshot>
        get() = MutableStateFlow(WakeWordDiagnosticSnapshot())

    fun refreshStatus()
    fun recordPermissionDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus
    fun openAppPermissionSettings()

    suspend fun loadModel(): Boolean
    fun unloadModel()

    fun startListening(): Boolean
    fun stopListening()
    fun resetTest()

    fun updateThreshold(threshold: Float)
    fun updateDebounceMs(debounceMs: Long)
    fun resetConfigurationDefaults()

    fun setDiagnosticAudioSource(option: WakeWordAudioSourceOption) = Unit
    fun setDiagnosticMelExtractionMode(mode: MelExtractionMode) = Unit
    fun setObservationOnlyMode(enabled: Boolean) = Unit
    fun exportDiagnosticReport(): String = WakeWordDiagnosticReportFormatter.format(
        snapshot = diagnosticSnapshot.value,
        permissionStatus = snapshot.value.permissionStatus,
    )

    fun onAppBackgrounded()
}

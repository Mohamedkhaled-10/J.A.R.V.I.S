package com.jarvis.assistant.speech.engine

import com.jarvis.assistant.core.common.AppConstants
import com.jarvis.assistant.speech.audio.AudioCaptureConfiguration
import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.AvailableSpeechModelInfo
import com.jarvis.assistant.speech.farfield.CaptureStartupError
import com.jarvis.assistant.speech.farfield.ModelSwitchResult
import com.jarvis.assistant.speech.farfield.SpeechModelTier
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import kotlinx.coroutines.flow.StateFlow

data class SpeechEngineSnapshot(
    val engineState: SpeechEngineState = SpeechEngineState.NOT_INITIALIZED,
    val modelId: String = AppConstants.VOICE_MODEL_ID,
    val modelAssetsPresent: Boolean = false,
    val isModelLoaded: Boolean = false,
    val permissionStatus: MicrophonePermissionStatus = MicrophonePermissionStatus.DENIED,
    val partialTranscript: String = "",
    val finalResult: SpeechRecognitionResult? = null,
    val lastError: SpeechRecognitionError? = null,
    val audioLevel: Float = 0f,
    val elapsedMs: Long = 0L,
    val maxDurationMs: Long = AudioCaptureConfiguration.MAX_RECORDING_DURATION_MS,
    val silenceWarning: Boolean = false,
    val recognitionMode: RecognitionMode = RecognitionMode.UNRESTRICTED_FALLBACK,
    val grammarStatus: GrammarBuildStatus = GrammarBuildStatus.EMPTY,
    val grammarPhraseCount: Int = 0,
    val grammarError: String? = null,
    val isCompactGrammar: Boolean = false,
    val telemetry: AudioCaptureTelemetry = AudioCaptureTelemetry(),
    val availableModels: List<AvailableSpeechModelInfo> = emptyList(),
    val activeModelTier: SpeechModelTier = SpeechModelTier.STANDARD,
    val lastModelSwitchNote: String? = null,
    val lastCaptureStartupError: CaptureStartupError? = null,
)

/**
 * Contract for foreground-only offline English speech recognition.
 * Implementations must never stream audio externally or run in the background.
 */
interface SpeechRecognitionEngine {
    val snapshot: StateFlow<SpeechEngineSnapshot>
    fun refreshPermissionStatus(): MicrophonePermissionStatus
    fun recordPermissionDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus
    fun openAppPermissionSettings()
    suspend fun loadModel(): Boolean
    fun unloadModel()
    fun startListening(): Boolean
    fun stopListening()
    fun cancelListening()
    fun clearTranscript()
    fun onAppBackgrounded()
    suspend fun refreshGrammar() = refreshGrammar(forceAppRefresh = true)
    suspend fun refreshGrammar(forceAppRefresh: Boolean) = Unit
    suspend fun refreshGrammarIfNeeded() = Unit
    fun invalidateCommandGrammar() = Unit
    suspend fun switchModelTier(tier: SpeechModelTier): ModelSwitchResult? = null
}

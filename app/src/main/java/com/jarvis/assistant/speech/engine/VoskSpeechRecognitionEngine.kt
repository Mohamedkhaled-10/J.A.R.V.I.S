package com.jarvis.assistant.speech.engine

import com.jarvis.assistant.speech.audio.AudioCaptureConfiguration
import com.jarvis.assistant.speech.audio.AudioCaptureController
import com.jarvis.assistant.speech.audio.AudioCaptureResult
import com.jarvis.assistant.speech.audio.AudioOwner
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.audio.AudioRecordingState
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Production foreground offline English speech recognition engine backed by Vosk.
 *
 * Strictly enforces:
 * - Lazy single-model initialization (never loads on app startup).
 * - [SpeechEngineState.LISTENING] only while AudioRecord is actively recording.
 * - Single active recording session at a time.
 * - Immediate stop & cleanup on cancel, max duration (15s), or app backgrounding.
 * - Zero cloud/network streaming and zero automatic command execution.
 */
class VoskSpeechRecognitionEngine<M>(
    private val modelManager: SpeechModelManager<M>,
    private val audioCaptureController: AudioCaptureController,
    private val permissionManager: MicrophonePermissionManager,
    private val sessionFactory: (M, Float) -> SpeechRecognizerSession,
    private val config: AudioCaptureConfiguration = AudioCaptureConfiguration(),
    private val engineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val audioOwnershipCoordinator: AudioOwnershipCoordinator = AudioOwnershipCoordinator(),
) : SpeechRecognitionEngine {

    private val _snapshot = MutableStateFlow(
        SpeechEngineSnapshot(
            engineState = if (modelManager.isLoaded) SpeechEngineState.READY else SpeechEngineState.NOT_INITIALIZED,
            modelId = modelManager.modelId,
            modelAssetsPresent = modelManager.isAssetModelPresent(),
            isModelLoaded = modelManager.isLoaded,
            permissionStatus = permissionManager.getStatus(),
            maxDurationMs = config.maxDurationMs,
        ),
    )
    override val snapshot: StateFlow<SpeechEngineSnapshot> = _snapshot.asStateFlow()

    private val loadingInProgress = AtomicBoolean(false)

    @Volatile
    private var activeSession: SpeechRecognizerSession? = null

    init {
        engineScope.launch {
            audioCaptureController.snapshot.collect { audio ->
                _snapshot.update { current ->
                    val updatedState = when {
                        audio.state == AudioRecordingState.RECORDING && current.engineState != SpeechEngineState.LISTENING ->
                            SpeechEngineState.LISTENING
                        else -> current.engineState
                    }
                    current.copy(
                        engineState = updatedState,
                        audioLevel = audio.audioLevel,
                        elapsedMs = audio.elapsedMs,
                        maxDurationMs = audio.maxDurationMs,
                        silenceWarning = audio.silenceWarning,
                    )
                }
            }
        }
    }

    override fun refreshPermissionStatus(): MicrophonePermissionStatus {
        val status = permissionManager.getStatus()
        _snapshot.update { current ->
            current.copy(
                permissionStatus = status,
                modelAssetsPresent = modelManager.isAssetModelPresent(),
                isModelLoaded = modelManager.isLoaded,
                engineState = if (status == MicrophonePermissionStatus.GRANTED &&
                    current.engineState == SpeechEngineState.REQUESTING_PERMISSION
                ) {
                    if (modelManager.isLoaded) SpeechEngineState.READY else SpeechEngineState.NOT_INITIALIZED
                } else {
                    current.engineState
                },
            )
        }
        return status
    }

    override fun recordPermissionDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus {
        val status = permissionManager.recordDenial(shouldShowRationale)
        val errorCode = if (status == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
            SpeechErrorCode.PERMISSION_PERMANENTLY_DENIED
        } else {
            SpeechErrorCode.PERMISSION_DENIED
        }
        val msg = if (status == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
            "Microphone permission is blocked. Open Android App Settings to allow RECORD_AUDIO."
        } else {
            "Microphone permission denied. Voice testing cannot start until permission is granted."
        }
        _snapshot.update {
            it.copy(
                permissionStatus = status,
                engineState = SpeechEngineState.ERROR,
                lastError = SpeechRecognitionError(errorCode, msg),
            )
        }
        return status
    }

    override fun openAppPermissionSettings() {
        permissionManager.openAppSettings()
    }

    override suspend fun loadModel(): Boolean {
        if (modelManager.isLoaded) {
            _snapshot.update {
                it.copy(
                    isModelLoaded = true,
                    modelAssetsPresent = modelManager.isAssetModelPresent(),
                    engineState = if (audioCaptureController.isRecording) SpeechEngineState.LISTENING else SpeechEngineState.READY,
                    lastError = null,
                )
            }
            return true
        }
        if (!loadingInProgress.compareAndSet(false, true)) {
            return false
        }
        _snapshot.update {
            it.copy(
                engineState = SpeechEngineState.LOADING_MODEL,
                lastError = null,
                modelAssetsPresent = modelManager.isAssetModelPresent(),
            )
        }
        return try {
            when (val result = modelManager.loadModel()) {
                is ModelLoadResult.Loaded -> {
                    _snapshot.update {
                        it.copy(
                            engineState = SpeechEngineState.READY,
                            isModelLoaded = true,
                            modelAssetsPresent = true,
                            lastError = null,
                        )
                    }
                    true
                }
                is ModelLoadResult.Failed -> {
                    _snapshot.update {
                        it.copy(
                            engineState = SpeechEngineState.ERROR,
                            isModelLoaded = false,
                            lastError = result.error,
                        )
                    }
                    false
                }
            }
        } finally {
            loadingInProgress.set(false)
        }
    }

    override fun unloadModel() {
        if (audioCaptureController.isRecording) {
            audioCaptureController.cancelCapture()
        }
        closeActiveSession()
        audioOwnershipCoordinator.release(AudioOwner.VOSK_STT)
        modelManager.unloadModel()
        _snapshot.update {
            it.copy(
                engineState = SpeechEngineState.UNLOADED,
                isModelLoaded = false,
                partialTranscript = "",
                audioLevel = 0f,
                elapsedMs = 0L,
                silenceWarning = false,
            )
        }
    }

    override fun startListening(): Boolean {
        val perm = refreshPermissionStatus()
        if (perm != MicrophonePermissionStatus.GRANTED) {
            _snapshot.update {
                it.copy(
                    engineState = SpeechEngineState.REQUESTING_PERMISSION,
                    lastError = SpeechRecognitionError(
                        code = if (perm == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
                            SpeechErrorCode.PERMISSION_PERMANENTLY_DENIED
                        } else {
                            SpeechErrorCode.PERMISSION_DENIED
                        },
                        message = "Microphone permission is required for foreground voice testing.",
                    ),
                )
            }
            return false
        }

        val model = modelManager.loadedModel
        if (model == null) {
            _snapshot.update {
                it.copy(
                    engineState = SpeechEngineState.ERROR,
                    isModelLoaded = false,
                    lastError = SpeechRecognitionError(
                        code = SpeechErrorCode.MODEL_INIT_FAILED,
                        message = "Load the offline Vosk model before starting voice recording.",
                    ),
                )
            }
            return false
        }

        if (audioCaptureController.isRecording) {
            return false
        }

        if (!audioOwnershipCoordinator.tryAcquire(AudioOwner.VOSK_STT)) {
            val holder = audioOwnershipCoordinator.activeOwner().displayLabel
            _snapshot.update {
                it.copy(
                    engineState = SpeechEngineState.ERROR,
                    lastError = SpeechRecognitionError(
                        code = SpeechErrorCode.AUDIO_IN_USE,
                        message = "Microphone is currently in use by $holder. Stop it before starting Voice Test.",
                    ),
                )
            }
            return false
        }

        val session = try {
            sessionFactory(model, config.sampleRateHz.toFloat())
        } catch (t: Throwable) {
            _snapshot.update {
                it.copy(
                    engineState = SpeechEngineState.ERROR,
                    lastError = SpeechRecognitionError(
                        code = SpeechErrorCode.RECOGNITION_FAILED,
                        message = "Unable to create speech recognizer session: ${t.message ?: "error"}",
                    ),
                )
            }
            audioOwnershipCoordinator.release(AudioOwner.VOSK_STT)
            return false
        }
        activeSession = session

        _snapshot.update {
            it.copy(
                partialTranscript = "",
                finalResult = null,
                lastError = null,
                audioLevel = 0f,
                elapsedMs = 0L,
                silenceWarning = false,
            )
        }

        val started = audioCaptureController.startCapture(
            onAudioChunk = { data, length ->
                val partial = activeSession?.acceptAudioChunk(data, length).orEmpty()
                if (partial.isNotEmpty() && audioCaptureController.isRecording) {
                    _snapshot.update { current ->
                        current.copy(partialTranscript = partial)
                    }
                }
            },
            onCompleted = { result ->
                handleCaptureCompletion(result)
            },
        )

        if (!started) {
            closeActiveSession()
            audioOwnershipCoordinator.release(AudioOwner.VOSK_STT)
            return false
        }
        return true
    }

    override fun stopListening() {
        if (!audioCaptureController.isRecording) return
        _snapshot.update { it.copy(engineState = SpeechEngineState.PROCESSING) }
        audioCaptureController.stopCapture()
    }

    override fun cancelListening() {
        if (audioCaptureController.isRecording) {
            audioCaptureController.cancelCapture()
        } else {
            closeActiveSession()
            audioOwnershipCoordinator.release(AudioOwner.VOSK_STT)
            _snapshot.update {
                it.copy(
                    partialTranscript = "",
                    audioLevel = 0f,
                    elapsedMs = 0L,
                    silenceWarning = false,
                    engineState = if (modelManager.isLoaded) SpeechEngineState.READY else SpeechEngineState.NOT_INITIALIZED,
                )
            }
        }
    }

    override fun clearTranscript() {
        _snapshot.update {
            it.copy(
                partialTranscript = "",
                finalResult = null,
                lastError = null,
                audioLevel = 0f,
                elapsedMs = 0L,
                silenceWarning = false,
                engineState = if (modelManager.isLoaded) SpeechEngineState.READY else SpeechEngineState.NOT_INITIALIZED,
            )
        }
    }

    override fun onAppBackgrounded() {
        if (audioCaptureController.isRecording) {
            audioCaptureController.cancelCapture()
        } else {
            closeActiveSession()
            audioOwnershipCoordinator.release(AudioOwner.VOSK_STT)
        }
    }

    private fun handleCaptureCompletion(result: AudioCaptureResult) {
        when (result) {
            is AudioCaptureResult.Completed -> {
                _snapshot.update { it.copy(engineState = SpeechEngineState.PROCESSING) }
                val recognized = try {
                    activeSession?.finalizeResult(
                        durationMs = result.durationMs,
                        reachedMaxDuration = result.reachedMaxDuration,
                    )
                } catch (t: Throwable) {
                    closeActiveSession()
                    _snapshot.update {
                        it.copy(
                            engineState = SpeechEngineState.ERROR,
                            audioLevel = 0f,
                            lastError = SpeechRecognitionError(
                                code = SpeechErrorCode.RECOGNITION_FAILED,
                                message = t.message ?: "Failed to finalize speech transcript.",
                            ),
                        )
                    }
                    return
                } finally {
                    closeActiveSession()
                }
                _snapshot.update {
                    it.copy(
                        engineState = if (recognized != null && !recognized.isEmpty) {
                            SpeechEngineState.RESULT_AVAILABLE
                        } else {
                            if (modelManager.isLoaded) SpeechEngineState.READY else SpeechEngineState.NOT_INITIALIZED
                        },
                        partialTranscript = "",
                        finalResult = recognized,
                        audioLevel = 0f,
                        elapsedMs = result.durationMs,
                        silenceWarning = false,
                        lastError = null,
                    )
                }
            }
            is AudioCaptureResult.Cancelled -> {
                closeActiveSession()
                _snapshot.update {
                    it.copy(
                        engineState = if (modelManager.isLoaded) SpeechEngineState.READY else SpeechEngineState.NOT_INITIALIZED,
                        partialTranscript = "",
                        finalResult = null,
                        audioLevel = 0f,
                        elapsedMs = 0L,
                        silenceWarning = false,
                        lastError = null,
                    )
                }
            }
            is AudioCaptureResult.Failed -> {
                closeActiveSession()
                _snapshot.update {
                    it.copy(
                        engineState = SpeechEngineState.ERROR,
                        partialTranscript = "",
                        audioLevel = 0f,
                        silenceWarning = false,
                        lastError = result.error,
                    )
                }
            }
        }
    }

    private fun closeActiveSession() {
        val current = activeSession
        activeSession = null
        current?.close()
        audioOwnershipCoordinator.release(AudioOwner.VOSK_STT)
    }
}

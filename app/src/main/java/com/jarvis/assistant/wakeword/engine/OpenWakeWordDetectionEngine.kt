package com.jarvis.assistant.wakeword.engine

import android.content.Context
import android.util.Log
import com.jarvis.assistant.wakeword.audio.WakeWordAudioAcquireResult
import com.jarvis.assistant.wakeword.audio.WakeWordAudioController
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordDetectionEvent
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot
import com.jarvis.assistant.wakeword.model.WakeWordError
import com.jarvis.assistant.wakeword.model.WakeWordErrorCode
import com.jarvis.assistant.wakeword.model.WakeWordResponseHandler
import com.jarvis.assistant.wakeword.model.WakeWordState
import com.jarvis.assistant.wakeword.model.WakeWordValidationResult
import com.jarvis.assistant.wakeword.repository.WakeWordSettingsRepository
import com.jarvis.assistant.wakeword.diagnostic.InstrumentedOpenWakeWordDetector
import com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode
import com.jarvis.assistant.wakeword.diagnostic.WakeWordAudioSourceOption
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticReportFormatter
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticSnapshot
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticStage
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticTracker
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Production wrapper using the maintained, instrumented openWakeWord ONNX runtime pipeline.
 * Strictly loads `config.modelAssetPath` (`wakeword/jarvis.onnx`).
 * Never uses `BuiltInModel.HEY_JARVIS`, `ALEXA`, or `HEY_MYCROFT`.
 */
class AndroidOpenWakeWordDetectorFactory(
    context: Context,
    private val diagnosticTracker: WakeWordDiagnosticTracker,
) : WakeWordDetectorFactory {
    private val appContext = context.applicationContext

    override fun create(config: WakeWordConfiguration): WakeWordDetectorHandle {
        return create(
            config = config,
            audioSourceOption = diagnosticTracker.current().selectedAudioSource,
            melExtractionMode = diagnosticTracker.current().melExtractionMode,
        )
    }

    override fun create(
        config: WakeWordConfiguration,
        audioSourceOption: WakeWordAudioSourceOption,
        melExtractionMode: MelExtractionMode,
    ): WakeWordDetectorHandle {
        return InstrumentedOpenWakeWordDetector(
            context = appContext,
            config = config,
            tracker = diagnosticTracker,
            audioSourceOption = audioSourceOption,
            melExtractionMode = melExtractionMode,
        )
    }
}

/**
 * Foreground-only local wake word detection engine backed by openWakeWord.
 *
 * Guarantees:
 * - Zero auto-load on app startup.
 * - Honest [WakeWordState.MODEL_FILE_MISSING] when `assets/wakeword/jarvis.onnx` is absent.
 * - Validates ONNX metadata on background dispatcher before constructing detector.
 * - Enforces exclusive microphone ownership via [WakeWordAudioController].
 * - Suppresses duplicate triggers within [WakeWordConfiguration.debounceMs].
 * - Immediately stops detector and releases microphone BEFORE emitting [WakeWordState.WAKE_DETECTED].
 * - Never calls `stop()` synchronously inside the detector's main-thread callback (avoids join ANR).
 * - Never executes commands or speaks TTS audio.
 */
class OpenWakeWordDetectionEngine(
    private val modelManager: WakeWordModelManager,
    private val audioController: WakeWordAudioController,
    private val settingsRepository: WakeWordSettingsRepository,
    private val detectorFactory: WakeWordDetectorFactory,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val engineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val responseHandler: WakeWordResponseHandler? = null,
    private val diagnosticTracker: WakeWordDiagnosticTracker = WakeWordDiagnosticTracker(clockMs = clockMs),
    private val listeningAllowedChecker: (() -> Pair<Boolean, String?>)? = null,
) : WakeWordDetectionEngine {

    private val initialConfig = settingsRepository.loadConfiguration()
    private val initialFilePresent = modelManager.isModelFilePresent(initialConfig.modelAssetPath)

    init {
        diagnosticTracker.updateConfiguration(
            threshold = initialConfig.threshold,
            debounceMs = initialConfig.debounceMs,
        )
    }

    private val _snapshot = MutableStateFlow(
        WakeWordEngineSnapshot(
            state = if (initialFilePresent) WakeWordState.NOT_INITIALIZED else WakeWordState.MODEL_FILE_MISSING,
            config = initialConfig,
            modelFilePresent = initialFilePresent,
            isModelLoaded = false,
            permissionStatus = audioController.permissionStatus(),
            isMicOwnedByWakeWord = false,
            backgroundServiceConfigured = false,
        ),
    )
    override val snapshot: StateFlow<WakeWordEngineSnapshot> = _snapshot.asStateFlow()

    override val diagnosticSnapshot: StateFlow<WakeWordDiagnosticSnapshot> = diagnosticTracker.snapshot

    private val _detectionEvents = MutableSharedFlow<WakeWordDetectionEvent>(extraBufferCapacity = 8)
    override val detectionEvents: SharedFlow<WakeWordDetectionEvent> = _detectionEvents.asSharedFlow()

    private val initializing = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val lastDetectionMs = AtomicLong(0L)

    @Volatile
    private var activeDetector: WakeWordDetectorHandle? = null

    @Volatile
    private var sessionStartMs: Long = 0L

    private var timerJob: Job? = null
    private var cooldownJob: Job? = null

    override fun refreshStatus() {
        val currentConfig = _snapshot.value.config
        val present = modelManager.isModelFilePresent(currentConfig.modelAssetPath)
        val perm = audioController.permissionStatus()
        _snapshot.update { current ->
            val nextState = when {
                !present && !current.isModelLoaded -> WakeWordState.MODEL_FILE_MISSING
                present && current.state == WakeWordState.MODEL_FILE_MISSING -> WakeWordState.NOT_INITIALIZED
                else -> current.state
            }
            current.copy(
                state = nextState,
                modelFilePresent = present,
                permissionStatus = perm,
                isMicOwnedByWakeWord = audioController.isOwnedByWakeWord(),
            )
        }
    }

    override fun recordPermissionDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus {
        val status = audioController.recordPermissionDenial(shouldShowRationale)
        val errorCode = if (status == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
            WakeWordErrorCode.PERMISSION_PERMANENTLY_DENIED
        } else {
            WakeWordErrorCode.PERMISSION_DENIED
        }
        val msg = if (status == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
            "Microphone permission is blocked. Open Android App Settings to allow RECORD_AUDIO."
        } else {
            "Microphone permission denied. Foreground wake word testing cannot start."
        }
        _snapshot.update {
            it.copy(
                permissionStatus = status,
                state = WakeWordState.ERROR,
                lastError = WakeWordError(errorCode, msg),
            )
        }
        return status
    }

    override fun openAppPermissionSettings() {
        audioController.openAppSettings()
    }

    override suspend fun loadModel(): Boolean {
        val current = _snapshot.value
        if (current.isModelLoaded && activeDetector != null) {
            return true
        }
        if (!initializing.compareAndSet(false, true)) {
            return false
        }

        val config = _snapshot.value.config
        _snapshot.update {
            it.copy(
                state = WakeWordState.INITIALIZING,
                lastError = null,
            )
        }

        return try {
            val validation = withContext(ioDispatcher) {
                modelManager.validateModel(config.modelAssetPath)
            }
            when (validation) {
                is WakeWordValidationResult.Missing -> {
                    _snapshot.update {
                        it.copy(
                            state = WakeWordState.MODEL_FILE_MISSING,
                            modelFilePresent = false,
                            isModelLoaded = false,
                            modelByteSize = null,
                            validatedInputShape = null,
                            validatedOutputShape = null,
                            lastError = WakeWordError(
                                code = WakeWordErrorCode.MODEL_FILE_MISSING,
                                message = validation.message,
                            ),
                        )
                    }
                    false
                }
                is WakeWordValidationResult.Invalid -> {
                    diagnosticTracker.recordError(
                        stage = WakeWordDiagnosticStage.MODEL_LOAD,
                        throwable = null,
                        message = validation.reason,
                    )
                    _snapshot.update {
                        it.copy(
                            state = WakeWordState.ERROR,
                            modelFilePresent = modelManager.isModelFilePresent(config.modelAssetPath),
                            isModelLoaded = false,
                            modelByteSize = null,
                            validatedInputShape = null,
                            validatedOutputShape = null,
                            lastError = WakeWordError(
                                code = WakeWordErrorCode.MODEL_INVALID,
                                message = validation.reason,
                            ),
                        )
                    }
                    false
                }
                is WakeWordValidationResult.Valid -> {
                    diagnosticTracker.recordModelValidated(
                        assetPath = validation.assetPath,
                        byteSize = validation.byteSize,
                        sha256 = validation.sha256,
                        inputName = validation.inputName,
                        inputShape = validation.inputShape,
                        outputName = validation.outputName,
                        outputShape = validation.outputShape,
                        onnxInitialized = false,
                    )
                    val diagSnap = diagnosticTracker.current()
                    val detector = withContext(ioDispatcher) {
                        detectorFactory.create(
                            config = config,
                            audioSourceOption = diagSnap.selectedAudioSource,
                            melExtractionMode = diagSnap.melExtractionMode,
                        )
                    }
                    activeDetector = detector
                    diagnosticTracker.recordModelValidated(
                        assetPath = validation.assetPath,
                        byteSize = validation.byteSize,
                        sha256 = validation.sha256,
                        inputName = validation.inputName,
                        inputShape = validation.inputShape,
                        outputName = validation.outputName,
                        outputShape = validation.outputShape,
                        onnxInitialized = true,
                    )
                    _snapshot.update {
                        it.copy(
                            state = WakeWordState.READY,
                            modelFilePresent = true,
                            isModelLoaded = true,
                            modelByteSize = validation.byteSize,
                            validatedInputShape = validation.inputShape,
                            validatedOutputShape = validation.outputShape,
                            lastError = null,
                        )
                    }
                    true
                }
            }
        } catch (t: Throwable) {
            releaseDetectorSafely()
            diagnosticTracker.recordError(
                stage = WakeWordDiagnosticStage.MODEL_LOAD,
                throwable = t,
                message = "Failed to initialize openWakeWord",
            )
            _snapshot.update {
                it.copy(
                    state = WakeWordState.ERROR,
                    isModelLoaded = false,
                    lastError = WakeWordError(
                        code = WakeWordErrorCode.MODEL_INIT_FAILED,
                        message = "Failed to initialize openWakeWord: ${t.message ?: t.javaClass.simpleName}",
                    ),
                )
            }
            false
        } finally {
            initializing.set(false)
        }
    }

    override fun unloadModel() {
        stopTimerAndCooldown()
        releaseDetectorAndMic()
        diagnosticTracker.recordModelUnloaded()
        val present = modelManager.isModelFilePresent(_snapshot.value.config.modelAssetPath)
        _snapshot.update {
            it.copy(
                state = if (present) WakeWordState.NOT_INITIALIZED else WakeWordState.MODEL_FILE_MISSING,
                modelFilePresent = present,
                isModelLoaded = false,
                modelByteSize = null,
                validatedInputShape = null,
                validatedOutputShape = null,
                isMicOwnedByWakeWord = false,
                sessionDurationMs = 0L,
                greetingVisible = false,
                lastError = null,
            )
        }
    }

    override fun startListening(): Boolean {
        val gate = listeningAllowedChecker?.invoke()
        if (gate != null && !gate.first) {
            val msg = gate.second ?: "Wake word listening is blocked by active usage mode."
            _snapshot.update {
                it.copy(
                    state = WakeWordState.ERROR,
                    isMicOwnedByWakeWord = false,
                    lastError = WakeWordError(
                        code = WakeWordErrorCode.AUDIO_IN_USE,
                        message = msg,
                    ),
                )
            }
            return false
        }

        val current = _snapshot.value
        if (current.state == WakeWordState.LISTENING_FOREGROUND ||
            current.state == WakeWordState.STARTING ||
            current.state == WakeWordState.STOPPING
        ) {
            return false
        }

        if (!current.modelFilePresent && !current.isModelLoaded) {
            _snapshot.update {
                it.copy(
                    state = WakeWordState.MODEL_FILE_MISSING,
                    lastError = WakeWordError(
                        code = WakeWordErrorCode.MODEL_FILE_MISSING,
                        message = "JARVIS WAKE WORD MODEL NOT INSTALLED. Place ${WakeWordConfiguration.MODEL_FILE_NAME} in ${WakeWordConfiguration.MODEL_PROJECT_PATH}.",
                    ),
                )
            }
            return false
        }

        val detector = activeDetector
        if (!current.isModelLoaded || detector == null) {
            _snapshot.update {
                it.copy(
                    state = WakeWordState.ERROR,
                    isModelLoaded = false,
                    lastError = WakeWordError(
                        code = WakeWordErrorCode.MODEL_INIT_FAILED,
                        message = "Load and validate jarvis.onnx before starting wake word detection.",
                    ),
                )
            }
            return false
        }

        when (val acquired = audioController.tryAcquireMicrophone()) {
            is WakeWordAudioAcquireResult.PermissionRequired -> {
                val code = if (acquired.status == MicrophonePermissionStatus.PERMANENTLY_DENIED) {
                    WakeWordErrorCode.PERMISSION_PERMANENTLY_DENIED
                } else {
                    WakeWordErrorCode.PERMISSION_DENIED
                }
                _snapshot.update {
                    it.copy(
                        permissionStatus = acquired.status,
                        state = WakeWordState.ERROR,
                        lastError = WakeWordError(
                            code = code,
                            message = "Microphone permission is required for foreground wake word testing.",
                        ),
                    )
                }
                return false
            }
            is WakeWordAudioAcquireResult.Busy -> {
                _snapshot.update {
                    it.copy(
                        state = WakeWordState.ERROR,
                        isMicOwnedByWakeWord = false,
                        lastError = WakeWordError(
                            code = WakeWordErrorCode.AUDIO_IN_USE,
                            message = "Microphone is currently in use by ${acquired.currentOwner.displayLabel}. Stop it first.",
                        ),
                    )
                }
                return false
            }
            WakeWordAudioAcquireResult.Acquired -> Unit
        }

        _snapshot.update {
            it.copy(
                state = WakeWordState.STARTING,
                permissionStatus = MicrophonePermissionStatus.GRANTED,
                isMicOwnedByWakeWord = true,
                greetingVisible = false,
                sessionDurationMs = 0L,
                lastError = null,
            )
        }

        return try {
            sessionStartMs = clockMs()
            detector.start { score ->
                handleRawDetection(score)
            }
            _snapshot.update {
                it.copy(
                    state = WakeWordState.LISTENING_FOREGROUND,
                    isMicOwnedByWakeWord = true,
                    sessionDurationMs = 0L,
                )
            }
            startSessionTimer()
            true
        } catch (t: Throwable) {
            stopTimerAndCooldown()
            try {
                detector.stop()
            } catch (_: Throwable) {
                // Safe cleanup
            }
            audioController.releaseMicrophone()
            diagnosticTracker.recordError(
                stage = WakeWordDiagnosticStage.AUDIO_INIT,
                throwable = t,
                message = "Failed to start wake word listener",
            )
            _snapshot.update {
                it.copy(
                    state = WakeWordState.ERROR,
                    isMicOwnedByWakeWord = false,
                    lastError = WakeWordError(
                        code = WakeWordErrorCode.RUNTIME_ERROR,
                        message = "Failed to start wake word listener: ${t.message ?: t.javaClass.simpleName}",
                    ),
                )
            }
            false
        }
    }

    override fun stopListening() {
        val currentState = _snapshot.value.state
        if (currentState != WakeWordState.LISTENING_FOREGROUND &&
            currentState != WakeWordState.STARTING
        ) {
            return
        }
        if (!stopping.compareAndSet(false, true)) return

        stopTimerAndCooldown()
        val elapsed = (clockMs() - sessionStartMs).coerceAtLeast(0L)
        _snapshot.update { it.copy(state = WakeWordState.STOPPING) }

        engineScope.launch(ioDispatcher) {
            try {
                activeDetector?.stop()
            } catch (t: Throwable) {
                Log.w(TAG, "Error stopping wake word detector", t)
            } finally {
                audioController.releaseMicrophone()
                stopping.set(false)
                _snapshot.update { current ->
                    current.copy(
                        state = if (current.isModelLoaded) WakeWordState.STOPPED else WakeWordState.NOT_INITIALIZED,
                        isMicOwnedByWakeWord = false,
                        sessionDurationMs = elapsed,
                    )
                }
            }
        }
    }

    override fun resetTest() {
        stopTimerAndCooldown()
        val wasListening = _snapshot.value.isListening
        lastDetectionMs.set(0L)
        val present = modelManager.isModelFilePresent(_snapshot.value.config.modelAssetPath)
        val applyResetState = {
            _snapshot.update { current ->
                current.copy(
                    state = when {
                        current.isModelLoaded -> WakeWordState.READY
                        present -> WakeWordState.NOT_INITIALIZED
                        else -> WakeWordState.MODEL_FILE_MISSING
                    },
                    modelFilePresent = present,
                    isMicOwnedByWakeWord = false,
                    sessionDurationMs = 0L,
                    detectionCount = 0,
                    lastEvent = null,
                    lastError = null,
                    greetingVisible = false,
                )
            }
        }
        if (wasListening) {
            _snapshot.update { it.copy(state = WakeWordState.STOPPING) }
            engineScope.launch(ioDispatcher) {
                try {
                    activeDetector?.stop()
                } catch (_: Throwable) {
                    // Safe cleanup
                } finally {
                    audioController.releaseMicrophone()
                    diagnosticTracker.resetSessionCounters(keepModelInfo = true)
                    applyResetState()
                }
            }
        } else {
            audioController.releaseMicrophone()
            diagnosticTracker.resetSessionCounters(keepModelInfo = true)
            applyResetState()
        }
    }

    override fun updateThreshold(threshold: Float) {
        val clamped = WakeWordConfiguration.clampThreshold(threshold)
        val updated = settingsRepository.saveThreshold(clamped)
        diagnosticTracker.updateConfiguration(updated.threshold, updated.debounceMs)
        reconfigureDetectorIfIdle(updated)
    }

    override fun updateDebounceMs(debounceMs: Long) {
        val clamped = WakeWordConfiguration.clampDebounceMs(debounceMs)
        val updated = settingsRepository.saveDebounceMs(clamped)
        diagnosticTracker.updateConfiguration(updated.threshold, updated.debounceMs)
        reconfigureDetectorIfIdle(updated)
    }

    override fun resetConfigurationDefaults() {
        val updated = settingsRepository.resetDefaults()
        diagnosticTracker.updateConfiguration(updated.threshold, updated.debounceMs)
        reconfigureDetectorIfIdle(updated)
    }

    override fun setDiagnosticAudioSource(option: WakeWordAudioSourceOption) {
        if (diagnosticTracker.current().selectedAudioSource == option) return
        diagnosticTracker.setSelectedAudioSource(option)
        rebuildDetectorSafelyForDiagnosticChange(_snapshot.value.config)
    }

    override fun setDiagnosticMelExtractionMode(mode: MelExtractionMode) {
        if (diagnosticTracker.current().melExtractionMode == mode) return
        diagnosticTracker.setMelExtractionMode(mode)
        rebuildDetectorSafelyForDiagnosticChange(_snapshot.value.config)
    }

    override fun setObservationOnlyMode(enabled: Boolean) {
        diagnosticTracker.setObservationOnlyMode(enabled)
    }

    override fun exportDiagnosticReport(): String {
        return WakeWordDiagnosticReportFormatter.format(
            snapshot = diagnosticTracker.current(),
            permissionStatus = audioController.permissionStatus(),
        )
    }

    override fun onAppBackgrounded() {
        val state = _snapshot.value.state
        if (state == WakeWordState.LISTENING_FOREGROUND || state == WakeWordState.STARTING) {
            stopTimerAndCooldown()
            val elapsed = (clockMs() - sessionStartMs).coerceAtLeast(0L)
            engineScope.launch(ioDispatcher) {
                try {
                    activeDetector?.stop()
                } catch (_: Throwable) {
                    // Safe cleanup
                } finally {
                    audioController.releaseMicrophone()
                    _snapshot.update { current ->
                        current.copy(
                            state = if (current.isModelLoaded) WakeWordState.STOPPED else WakeWordState.NOT_INITIALIZED,
                            isMicOwnedByWakeWord = false,
                            sessionDurationMs = elapsed,
                        )
                    }
                }
            }
        } else {
            audioController.releaseMicrophone()
        }
    }

    /**
     * Processes a raw callback from the detector.
     * Exposed internally as well so unit tests can exercise real debounce & release semantics.
     */
    internal fun handleRawDetection(rawScore: Float) {
        val current = _snapshot.value
        if (current.state != WakeWordState.LISTENING_FOREGROUND) return
        if (diagnosticTracker.current().observationOnlyMode) return

        val now = clockMs()
        val prev = lastDetectionMs.get()
        if (prev > 0L && (now - prev) < current.config.debounceMs) {
            return
        }
        if (rawScore < current.config.threshold) {
            return
        }
        if (!lastDetectionMs.compareAndSet(prev, now)) {
            return
        }

        val event = WakeWordDetectionEvent(
            phrase = current.config.phrase,
            score = rawScore,
            timestampMs = now,
            engine = current.config.engine,
        )

        stopTimerAndCooldown()
        val elapsed = (now - sessionStartMs).coerceAtLeast(0L)

        // Dispatch stop() off the callback thread to avoid deadlocking/joining on main thread.
        engineScope.launch(ioDispatcher) {
            try {
                activeDetector?.stop()
            } catch (t: Throwable) {
                Log.w(TAG, "Error stopping detector after wake event", t)
            } finally {
                // Guarantee microphone release BEFORE emitting WAKE_DETECTED state & greeting.
                audioController.releaseMicrophone()
                diagnosticTracker.recordDetectionCallback(score = rawScore, timestampMs = now)
                _snapshot.update { snap ->
                    snap.copy(
                        state = WakeWordState.WAKE_DETECTED,
                        isMicOwnedByWakeWord = false,
                        sessionDurationMs = elapsed,
                        detectionCount = snap.detectionCount + 1,
                        lastEvent = event,
                        greetingVisible = true,
                        lastError = null,
                    )
                }
                _detectionEvents.tryEmit(event)
                responseHandler?.onWakeDetected(event)
            }
        }
    }

    private fun reconfigureDetectorIfIdle(updated: WakeWordConfiguration) {
        rebuildDetectorSafelyForDiagnosticChange(updated)
    }

    private fun rebuildDetectorSafelyForDiagnosticChange(updated: WakeWordConfiguration) {
        val wasLoaded = _snapshot.value.isModelLoaded
        val wasBusy = _snapshot.value.isListening || _snapshot.value.state == WakeWordState.STARTING
        if (wasBusy) {
            stopTimerAndCooldown()
            _snapshot.update { it.copy(state = WakeWordState.STOPPING) }
        }
        _snapshot.update { it.copy(config = updated) }
        if (wasLoaded) {
            val diagSnap = diagnosticTracker.current()
            engineScope.launch(ioDispatcher) {
                if (wasBusy) {
                    try {
                        activeDetector?.stop()
                    } catch (_: Throwable) {
                        // Safe cleanup
                    }
                    audioController.releaseMicrophone()
                }
                releaseDetectorSafely()
                try {
                    val rebuilt = detectorFactory.create(
                        config = updated,
                        audioSourceOption = diagSnap.selectedAudioSource,
                        melExtractionMode = diagSnap.melExtractionMode,
                    )
                    activeDetector = rebuilt
                    _snapshot.update {
                        it.copy(
                            isModelLoaded = true,
                            isMicOwnedByWakeWord = false,
                            state = WakeWordState.READY,
                            lastError = null,
                        )
                    }
                } catch (t: Throwable) {
                    diagnosticTracker.recordError(
                        stage = WakeWordDiagnosticStage.MODEL_LOAD,
                        throwable = t,
                        message = "Unable to apply wake word config",
                    )
                    _snapshot.update {
                        it.copy(
                            isModelLoaded = false,
                            isMicOwnedByWakeWord = false,
                            state = WakeWordState.ERROR,
                            lastError = WakeWordError(
                                code = WakeWordErrorCode.MODEL_INIT_FAILED,
                                message = "Unable to apply wake word config: ${t.message ?: t.javaClass.simpleName}",
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun startSessionTimer() {
        timerJob?.cancel()
        timerJob = engineScope.launch {
            while (_snapshot.value.state == WakeWordState.LISTENING_FOREGROUND) {
                val now = clockMs()
                diagnosticTracker.recordDebounceState(now)
                val elapsed = (now - sessionStartMs).coerceAtLeast(0L)
                _snapshot.update { it.copy(sessionDurationMs = elapsed) }
                delay(250L)
            }
        }
    }

    private fun stopTimerAndCooldown() {
        timerJob?.cancel()
        timerJob = null
        cooldownJob?.cancel()
        cooldownJob = null
    }

    private fun releaseDetectorAndMic() {
        releaseDetectorSafely()
        audioController.releaseMicrophone()
    }

    private fun releaseDetectorSafely() {
        val detector = activeDetector
        activeDetector = null
        try {
            detector?.release()
        } catch (t: Throwable) {
            Log.w(TAG, "Error releasing wake word detector", t)
        }
    }

    companion object {
        private const val TAG = "JarvisWakeWord"
    }
}

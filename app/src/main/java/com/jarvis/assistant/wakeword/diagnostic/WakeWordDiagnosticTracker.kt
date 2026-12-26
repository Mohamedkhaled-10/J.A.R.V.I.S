package com.jarvis.assistant.wakeword.diagnostic

import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thread-safe diagnostic state aggregator for the foreground wake word pipeline.
 *
 * Keeps exact counters internally on every call while throttling StateFlow UI emissions
 * during high-frequency audio streaming so Jetpack Compose stays responsive.
 */
class WakeWordDiagnosticTracker(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val minEmitIntervalMs: Long = 120L,
    deviceName: String = WakeWordDiagnosticSnapshot.defaultDeviceName(),
    androidVersion: String = WakeWordDiagnosticSnapshot.defaultAndroidVersion(),
) {
    private val lock = Any()
    private var state = WakeWordDiagnosticSnapshot(
        deviceName = deviceName,
        androidVersion = androidVersion,
    )
    private var scoreSum: Double = 0.0
    private var lastEmitMs: Long = 0L

    private val _snapshot = MutableStateFlow(state)
    val snapshot: StateFlow<WakeWordDiagnosticSnapshot> = _snapshot.asStateFlow()

    fun current(): WakeWordDiagnosticSnapshot = synchronized(lock) { state }

    fun setSelectedAudioSource(option: WakeWordAudioSourceOption) {
        synchronized(lock) {
            // Clear stale active source from previous run so UI never mixes old active vs new selected.
            state = state.copy(
                selectedAudioSource = option,
                audioMetrics = state.audioMetrics.copy(
                    audioSourceLabel = null,
                    requestedSourceLabel = null,
                    audioRecordInitialized = null,
                    recordingStateLabel = null,
                ),
            )
            emitLocked(force = true)
        }
    }

    fun setMelExtractionMode(mode: MelExtractionMode) {
        synchronized(lock) {
            state = state.copy(melExtractionMode = mode)
            emitLocked(force = true)
        }
    }

    fun setObservationOnlyMode(enabled: Boolean) {
        synchronized(lock) {
            state = state.copy(observationOnlyMode = enabled)
            emitLocked(force = true)
        }
    }

    fun updateConfiguration(threshold: Float, debounceMs: Long) {
        synchronized(lock) {
            state = state.copy(
                productionThreshold = threshold,
                debounceMs = debounceMs,
            )
            emitLocked(force = true)
        }
    }

    fun resetSessionCounters(keepModelInfo: Boolean = true) {
        synchronized(lock) {
            scoreSum = 0.0
            state = WakeWordDiagnosticSnapshot(
                deviceName = state.deviceName,
                androidVersion = state.androidVersion,
                selectedAudioSource = state.selectedAudioSource,
                melExtractionMode = state.melExtractionMode,
                observationOnlyMode = state.observationOnlyMode,
                modelInfo = if (keepModelInfo) state.modelInfo else ModelDiagnosticInfo(),
                productionThreshold = state.productionThreshold,
                debounceMs = state.debounceMs,
            )
            emitLocked(force = true)
        }
    }

    fun recordWarmUpProgress(
        stage: WakeWordWarmUpStage,
        melFramesBuffered: Int,
        embeddingFramesBuffered: Int,
    ) {
        val now = clockMs()
        synchronized(lock) {
            val prevStage = state.warmUp.stage
            val readySince = when {
                stage == WakeWordWarmUpStage.CLASSIFIER_READY && prevStage != WakeWordWarmUpStage.CLASSIFIER_READY -> now
                stage == WakeWordWarmUpStage.CLASSIFIER_READY -> state.scoreStats.classifierReadySinceMs ?: now
                else -> null
            }
            val activeDuration = readySince?.let { (now - it).coerceAtLeast(0L) } ?: 0L
            state = state.copy(
                warmUp = state.warmUp.copy(
                    stage = stage,
                    melFramesBuffered = melFramesBuffered.coerceAtLeast(0),
                    embeddingFramesBuffered = embeddingFramesBuffered.coerceAtLeast(0),
                ),
                scoreStats = state.scoreStats.copy(
                    classifierReadySinceMs = readySince,
                    classifierActiveDurationMs = activeDuration,
                ),
            )
            emitLocked(force = stage != prevStage)
        }
    }

    fun recordModelValidated(
        assetPath: String = WakeWordConfiguration.MODEL_ASSET_PATH,
        byteSize: Long,
        sha256: String?,
        inputName: String? = null,
        inputShape: List<Long>,
        outputName: String? = null,
        outputShape: List<Long>,
        onnxInitialized: Boolean,
    ) {
        synchronized(lock) {
            state = state.copy(
                modelInfo = state.modelInfo.copy(
                    loaded = onnxInitialized,
                    assetPath = assetPath,
                    byteSize = byteSize,
                    sha256 = sha256 ?: state.modelInfo.sha256,
                    onnxSessionInitialized = onnxInitialized,
                    classifierInputName = inputName ?: state.modelInfo.classifierInputName,
                    classifierInputShape = inputShape,
                    classifierOutputName = outputName ?: state.modelInfo.classifierOutputName,
                    classifierOutputShape = outputShape,
                ),
            )
            emitLocked(force = true)
        }
    }

    fun recordModelSessionsInitialized(
        melInputShape: List<Long>?,
        melOutputShape: List<Long>?,
        embeddingInputShape: List<Long>?,
        embeddingOutputShape: List<Long>?,
        classifierInputName: String?,
        classifierInputShape: List<Long>?,
        classifierOutputName: String?,
        classifierOutputShape: List<Long>?,
        sha256: String?,
        byteSize: Long?,
    ) {
        synchronized(lock) {
            state = state.copy(
                modelInfo = state.modelInfo.copy(
                    loaded = true,
                    byteSize = byteSize ?: state.modelInfo.byteSize,
                    sha256 = sha256 ?: state.modelInfo.sha256,
                    onnxSessionInitialized = true,
                    classifierInputName = classifierInputName ?: state.modelInfo.classifierInputName,
                    classifierInputShape = classifierInputShape ?: state.modelInfo.classifierInputShape,
                    classifierOutputName = classifierOutputName ?: state.modelInfo.classifierOutputName,
                    classifierOutputShape = classifierOutputShape ?: state.modelInfo.classifierOutputShape,
                    melInputShape = melInputShape,
                    melOutputShape = melOutputShape,
                    embeddingInputShape = embeddingInputShape,
                    embeddingOutputShape = embeddingOutputShape,
                ),
            )
            emitLocked(force = true)
        }
    }

    fun recordModelUnloaded() {
        synchronized(lock) {
            state = state.copy(
                modelInfo = ModelDiagnosticInfo(
                    assetPath = state.modelInfo.assetPath,
                    sha256 = state.modelInfo.sha256,
                    byteSize = state.modelInfo.byteSize,
                ),
                warmUp = WarmUpProgress(),
            )
            emitLocked(force = true)
        }
    }

    fun recordAudioInit(
        initialized: Boolean,
        recordingStateLabel: String,
        audioSourceLabel: String,
        requestedSourceLabel: String = audioSourceLabel,
        bufferSizeBytes: Int?,
        error: String? = null,
    ) {
        synchronized(lock) {
            state = state.copy(
                audioMetrics = state.audioMetrics.copy(
                    audioRecordInitialized = initialized,
                    recordingStateLabel = recordingStateLabel,
                    audioSourceLabel = audioSourceLabel,
                    requestedSourceLabel = requestedSourceLabel,
                    bufferSizeBytes = bufferSizeBytes,
                    lastReadError = error,
                ),
                lastErrorStage = if (error != null) WakeWordDiagnosticStage.AUDIO_INIT else state.lastErrorStage,
                lastErrorSummary = error ?: state.lastErrorSummary,
            )
            emitLocked(force = true)
        }
    }

    fun recordAudioStopped(
        discardedTrailingSamples: Long,
        recordingStateLabel: String = "RECORDSTATE_STOPPED",
    ) {
        synchronized(lock) {
            state = state.copy(
                audioMetrics = state.audioMetrics.copy(
                    recordingStateLabel = recordingStateLabel,
                    discardedSamples = discardedTrailingSamples,
                ),
                warmUp = state.warmUp.copy(stage = WakeWordWarmUpStage.IDLE),
            )
            emitLocked(force = true)
        }
    }

    fun recordAudioRead(
        readResult: Int,
        frameSizeSamples: Int,
        totalSamplesReceived: Long,
        partialReadCount: Long,
        completeFramesEmitted: Long,
        discardedSamples: Long,
        rms: Float?,
        peak: Float?,
        errorMessage: String? = null,
    ) {
        synchronized(lock) {
            val prev = state.audioMetrics
            val isSuccess = readResult > 0
            val isPartial = isSuccess && readResult < frameSizeSamples
            val isFailed = readResult < 0 || errorMessage != null
            val silence = rms?.let { it < PcmFrameAccumulator.SILENCE_RMS_THRESHOLD }

            state = state.copy(
                audioMetrics = prev.copy(
                    readCallCount = prev.readCallCount + 1L,
                    successfulReadCount = prev.successfulReadCount + if (isSuccess) 1L else 0L,
                    partialReadCount = maxOf(partialReadCount, prev.partialReadCount + if (isPartial) 1L else 0L),
                    failedReadCount = prev.failedReadCount + if (isFailed) 1L else 0L,
                    samplesReceived = totalSamplesReceived,
                    completeFramesEmitted = completeFramesEmitted,
                    discardedSamples = discardedSamples,
                    rms = rms ?: prev.rms,
                    peak = peak ?: prev.peak,
                    silenceDetected = silence ?: prev.silenceDetected,
                    lastReadError = errorMessage ?: prev.lastReadError,
                ),
                lastErrorStage = if (errorMessage != null) WakeWordDiagnosticStage.AUDIO_READ else state.lastErrorStage,
                lastErrorSummary = errorMessage ?: state.lastErrorSummary,
            )
            emitLocked(force = errorMessage != null)
        }
    }

    fun recordStageAttempt(stage: WakeWordDiagnosticStage) {
        synchronized(lock) {
            state = updateStage(state, stage) { it.copy(attempts = it.attempts + 1L) }
            emitLocked(force = false)
        }
    }

    fun recordStageSuccess(
        stage: WakeWordDiagnosticStage,
        inputShape: List<Long>? = null,
        outputShape: List<Long>? = null,
        note: String? = null,
    ) {
        val now = clockMs()
        synchronized(lock) {
            state = updateStage(state, stage) {
                it.copy(
                    successes = it.successes + 1L,
                    lastSuccessMs = now,
                    lastInputShape = inputShape ?: it.lastInputShape,
                    lastOutputShape = outputShape ?: it.lastOutputShape,
                    lastNote = note ?: it.lastNote,
                )
            }
            emitLocked(force = false)
        }
    }

    fun recordStageFailure(
        stage: WakeWordDiagnosticStage,
        throwable: Throwable?,
        message: String? = null,
    ) {
        val detail = buildErrorSummary(throwable, message)
        synchronized(lock) {
            state = updateStage(state, stage) {
                it.copy(
                    failures = it.failures + 1L,
                    lastError = detail,
                )
            }.copy(
                lastErrorStage = stage,
                lastErrorSummary = detail,
            )
            emitLocked(force = true)
        }
    }

    /**
     * Records EVERY raw classifier output score (including scores below production threshold).
     * Never increments [WakeWordDiagnosticSnapshot.detectionCount] or [ClassifierScoreStats.callbackCount].
     */
    fun recordRawClassifierScore(score: Float, timestampMs: Long = clockMs()) {
        if (!score.isFinite()) {
            recordStageFailure(
                WakeWordDiagnosticStage.CLASSIFIER,
                throwable = null,
                message = "Classifier returned non-finite score: $score",
            )
            return
        }
        synchronized(lock) {
            val prev = state.scoreStats
            val newCount = prev.inferenceCount + 1L
            scoreSum += score.toDouble()
            val newMax = if (prev.maxScore == null || score > prev.maxScore) score else prev.maxScore
            val newAvg = (scoreSum / newCount).toFloat()
            val debounceActive = state.lastDetectionMs?.let { last ->
                (timestampMs - last) < state.debounceMs
            } ?: false
            val readySince = prev.classifierReadySinceMs ?: timestampMs
            val activeDuration = (timestampMs - readySince).coerceAtLeast(0L)

            state = state.copy(
                scoreStats = prev.copy(
                    latestScore = score,
                    maxScore = newMax,
                    avgScore = newAvg,
                    inferenceCount = newCount,
                    countLt005 = prev.countLt005 + if (score < 0.05f) 1L else 0L,
                    count005To015 = prev.count005To015 + if (score >= 0.05f && score < 0.15f) 1L else 0L,
                    count015To025 = prev.count015To025 + if (score >= 0.15f && score < 0.25f) 1L else 0L,
                    countGe025 = prev.countGe025 + if (score >= 0.25f) 1L else 0L,
                    countGe035 = prev.countGe035 + if (score >= 0.35f) 1L else 0L,
                    countGe050 = prev.countGe050 + if (score >= 0.50f) 1L else 0L,
                    lastInferenceMs = timestampMs,
                    classifierReadySinceMs = readySince,
                    classifierActiveDurationMs = activeDuration,
                ),
                debounceActive = debounceActive,
            )
            emitLocked(force = score >= 0.25f)
        }
    }

    fun recordDetectionCallback(score: Float, timestampMs: Long = clockMs()) {
        synchronized(lock) {
            state = state.copy(
                scoreStats = state.scoreStats.copy(
                    callbackCount = state.scoreStats.callbackCount + 1L,
                ),
                detectionCount = state.detectionCount + 1,
                lastDetectionMs = timestampMs,
                debounceActive = true,
            )
            emitLocked(force = true)
        }
    }

    fun recordDebounceState(nowMs: Long = clockMs()) {
        synchronized(lock) {
            val active = state.lastDetectionMs?.let { last ->
                (nowMs - last) < state.debounceMs
            } ?: false
            if (active != state.debounceActive) {
                state = state.copy(debounceActive = active)
                emitLocked(force = true)
            }
        }
    }

    fun recordError(stage: WakeWordDiagnosticStage, throwable: Throwable?, message: String? = null) {
        val detail = buildErrorSummary(throwable, message)
        synchronized(lock) {
            state = state.copy(
                lastErrorStage = stage,
                lastErrorSummary = detail,
            )
            emitLocked(force = true)
        }
    }

    fun flushSnapshot() {
        synchronized(lock) { emitLocked(force = true) }
    }

    private fun emitLocked(force: Boolean) {
        val now = clockMs()
        if (force || (now - lastEmitMs) >= minEmitIntervalMs) {
            lastEmitMs = now
            _snapshot.value = state
        }
    }

    private fun updateStage(
        snap: WakeWordDiagnosticSnapshot,
        stage: WakeWordDiagnosticStage,
        transform: (StageMetrics) -> StageMetrics,
    ): WakeWordDiagnosticSnapshot = when (stage) {
        WakeWordDiagnosticStage.MEL -> snap.copy(melStage = transform(snap.melStage))
        WakeWordDiagnosticStage.EMBEDDING -> snap.copy(embeddingStage = transform(snap.embeddingStage))
        WakeWordDiagnosticStage.CLASSIFIER -> snap.copy(classifierStage = transform(snap.classifierStage))
        else -> snap
    }

    companion object {
        fun buildErrorSummary(throwable: Throwable?, message: String?): String {
            if (throwable == null) return message?.takeIf { it.isNotBlank() } ?: "Unknown error"
            val prefix = throwable.javaClass.simpleName
            val detail = listOfNotNull(
                message?.takeIf { it.isNotBlank() },
                throwable.message?.takeIf { it.isNotBlank() },
            ).distinct().joinToString(": ")
            return if (detail.isNotEmpty()) "$prefix: $detail" else prefix
        }
    }
}

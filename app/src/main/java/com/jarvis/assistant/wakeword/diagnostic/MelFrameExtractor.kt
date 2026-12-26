package com.jarvis.assistant.wakeword.diagnostic

import com.jarvis.assistant.wakeword.model.WakeWordConfiguration

/**
 * Result of running the 3-stage wake word feature & classification pipeline on one 1280-sample chunk.
 */
data class PipelineStepOutcome(
    val melWindowSampleCount: Int = 0,
    val melFramesAdded: Int = 0,
    val melFramesBuffered: Int = 0,
    val embeddingComputed: Boolean = false,
    val embeddingFramesBuffered: Int = 0,
    val warmUpStage: WakeWordWarmUpStage = WakeWordWarmUpStage.IDLE,
    val rawScore: Float? = null,
    val triggeredThreshold: Boolean = false,
)

/**
 * Reference-aligned streaming openWakeWord pipeline processor.
 *
 * Key guarantees aligned with `dscripka/openWakeWord` (`openwakeword/utils.py`):
 * 1. **PCM scale preserved:** signed `Short` samples are converted directly to `Float` in
 *    `[-32768f, +32767f]` (NO division by `32768`).
 * 2. **Exact audio windowing:** each fresh chunk is `1280` samples (`80 ms`). Mel extraction runs
 *    on `480` preceding context samples + `1280` fresh samples = `1760` samples, without duplicating
 *    fresh samples or reading future samples.
 * 3. **All mel frames preserved in order:** extracts all 8 frames for `[1, 1, 8, 32]` and applies
 *    `melValue / 10f + 2f`.
 * 4. **One embedding per fresh 1280-sample chunk:** advances the 76-frame mel window by 8 frames
 *    and computes strictly ONE 96-dim embedding per chunk (never 8 embeddings per chunk).
 * 5. **Deterministic real-audio warm-up (zero placeholder vectors):**
 *    - `melBuffer` starts EMPTY (NO fake `1.0f` frames).
 *    - `featureBuffer` starts EMPTY (NO fake `0.0f` vectors).
 *    - `WARMING_UP_MEL`: collects real mel frames until `>= 76` exist.
 *    - `WARMING_UP_EMBEDDING`: collects real embeddings until `>= 16` consecutive embeddings exist.
 *    - `CLASSIFIER_READY`: only now runs the `16 x 96` classifier and permits threshold checks.
 */
class WakeWordPipelineProcessor(
    private val tracker: WakeWordDiagnosticTracker,
    private val melExtractionMode: MelExtractionMode = MelExtractionMode.ALL_TIME_FRAMES,
    private val threshold: Float = WakeWordConfiguration.DEFAULT_THRESHOLD,
    private val observationOnlyMode: Boolean = false,
    private val melRunner: (samples1760: FloatArray) -> Pair<List<FloatArray>, List<Long>>,
    private val embeddingRunner: (mel76x32: FloatArray) -> Pair<FloatArray, List<Long>>,
    private val classifierRunner: (embeddings16x96: FloatArray) -> Pair<Float, List<Long>>,
    private val onRawScore: ((Float) -> Unit)? = null,
) {
    private val rawBuffer = FloatArray(RAW_BUFFER_CAPACITY)
    private var rawWritePos = 0
    private var rawTotalWritten = 0L

    private val melBuffer = ArrayDeque<FloatArray>(MAX_MEL_BUFFER_FRAMES)
    private val featureBuffer = ArrayDeque<FloatArray>(MAX_FEATURE_BUFFER_FRAMES)

    var warmUpStage: WakeWordWarmUpStage = WakeWordWarmUpStage.IDLE
        private set

    init {
        resetBuffers()
    }

    fun resetBuffers() {
        rawBuffer.fill(0f)
        rawWritePos = 0
        rawTotalWritten = 0L
        // No synthetic 1.0f mel frames and no synthetic 0.0f embeddings.
        melBuffer.clear()
        featureBuffer.clear()
        warmUpStage = WakeWordWarmUpStage.WARMING_UP_MEL
        tracker.recordWarmUpProgress(
            stage = warmUpStage,
            melFramesBuffered = 0,
            embeddingFramesBuffered = 0,
        )
    }

    fun bufferedMelFrameCount(): Int = melBuffer.size
    fun bufferedEmbeddingCount(): Int = featureBuffer.size

    fun processFrame(frame1280: ShortArray): PipelineStepOutcome {
        require(frame1280.size == AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES) {
            "Expected ${AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES} fresh PCM samples, got ${frame1280.size}"
        }

        // Convert signed int16 PCM directly to float32 [-32768..32767] WITHOUT dividing by 32768.
        for (sample in frame1280) {
            rawBuffer[rawWritePos] = sample.toFloat()
            rawWritePos = (rawWritePos + 1) % rawBuffer.size
        }
        rawTotalWritten += frame1280.size

        // Wait until we have 480 preceding real samples + 1280 fresh samples = 1760 samples.
        if (rawTotalWritten < AudioInputMetrics.MEL_WINDOW_SAMPLES) {
            warmUpStage = WakeWordWarmUpStage.WARMING_UP_MEL
            tracker.recordWarmUpProgress(
                stage = warmUpStage,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
            )
            return PipelineStepOutcome(
                melWindowSampleCount = rawTotalWritten.toInt(),
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }

        // Stage A: Mel Spectrogram over exact [480 preceding + 1280 fresh] = 1760 samples.
        val melWindow = getLastNSamples(AudioInputMetrics.MEL_WINDOW_SAMPLES)
        tracker.recordStageAttempt(WakeWordDiagnosticStage.MEL)
        val (melFrames, melOutShape) = try {
            melRunner(melWindow)
        } catch (t: Throwable) {
            tracker.recordStageFailure(
                stage = WakeWordDiagnosticStage.MEL,
                throwable = t,
                message = "Mel spectrogram inference failed",
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }
        if (melFrames.isEmpty()) {
            tracker.recordStageFailure(
                stage = WakeWordDiagnosticStage.MEL,
                throwable = null,
                message = "Mel spectrogram returned 0 frames for output shape $melOutShape",
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }
        tracker.recordStageSuccess(
            stage = WakeWordDiagnosticStage.MEL,
            inputShape = listOf(1L, melWindow.size.toLong()),
            outputShape = melOutShape,
            note = "mode=${melExtractionMode.shortLabel}, frames=${melFrames.size}",
        )

        for (frame in melFrames) {
            melBuffer.addLast(frame)
            while (melBuffer.size > MAX_MEL_BUFFER_FRAMES) {
                melBuffer.removeFirst()
            }
        }

        // Stage B: Strictly ONE embedding per fresh 1280-sample chunk once >= 76 REAL mel frames exist.
        if (melBuffer.size < AudioInputMetrics.EMBEDDING_MEL_FRAMES) {
            warmUpStage = WakeWordWarmUpStage.WARMING_UP_MEL
            tracker.recordWarmUpProgress(
                stage = warmUpStage,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesAdded = melFrames.size,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }

        val flattenedMel = FloatArray(
            AudioInputMetrics.EMBEDDING_MEL_FRAMES * AudioInputMetrics.MEL_BINS,
        )
        val startIdx = melBuffer.size - AudioInputMetrics.EMBEDDING_MEL_FRAMES
        for (i in 0 until AudioInputMetrics.EMBEDDING_MEL_FRAMES) {
            val frame = melBuffer.elementAt(startIdx + i)
            System.arraycopy(
                frame,
                0,
                flattenedMel,
                i * AudioInputMetrics.MEL_BINS,
                AudioInputMetrics.MEL_BINS,
            )
        }

        tracker.recordStageAttempt(WakeWordDiagnosticStage.EMBEDDING)
        val (embedding, embOutShape) = try {
            embeddingRunner(flattenedMel)
        } catch (t: Throwable) {
            tracker.recordStageFailure(
                stage = WakeWordDiagnosticStage.EMBEDDING,
                throwable = t,
                message = "Embedding inference failed",
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesAdded = melFrames.size,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }
        if (embedding.size != AudioInputMetrics.EMBEDDING_SIZE) {
            tracker.recordStageFailure(
                stage = WakeWordDiagnosticStage.EMBEDDING,
                throwable = null,
                message = "Embedding size mismatch: got ${embedding.size}, expected ${AudioInputMetrics.EMBEDDING_SIZE}",
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesAdded = melFrames.size,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }
        tracker.recordStageSuccess(
            stage = WakeWordDiagnosticStage.EMBEDDING,
            inputShape = listOf(1L, AudioInputMetrics.EMBEDDING_MEL_FRAMES.toLong(), AudioInputMetrics.MEL_BINS.toLong(), 1L),
            outputShape = embOutShape,
        )

        featureBuffer.addLast(embedding)
        while (featureBuffer.size > MAX_FEATURE_BUFFER_FRAMES) {
            featureBuffer.removeFirst()
        }

        // Stage C: Classifier only runs once 16 CONSECUTIVE REAL embeddings exist.
        if (featureBuffer.size < AudioInputMetrics.CLASSIFIER_EMBEDDING_FRAMES) {
            warmUpStage = WakeWordWarmUpStage.WARMING_UP_EMBEDDING
            tracker.recordWarmUpProgress(
                stage = warmUpStage,
                melFramesBuffered = melBuffer.size,
                embeddingFramesBuffered = featureBuffer.size,
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesAdded = melFrames.size,
                melFramesBuffered = melBuffer.size,
                embeddingComputed = true,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }

        warmUpStage = WakeWordWarmUpStage.CLASSIFIER_READY
        tracker.recordWarmUpProgress(
            stage = warmUpStage,
            melFramesBuffered = melBuffer.size,
            embeddingFramesBuffered = featureBuffer.size,
        )

        val flattenedFeatures = FloatArray(
            AudioInputMetrics.CLASSIFIER_EMBEDDING_FRAMES * AudioInputMetrics.EMBEDDING_SIZE,
        )
        val featStart = featureBuffer.size - AudioInputMetrics.CLASSIFIER_EMBEDDING_FRAMES
        for (i in 0 until AudioInputMetrics.CLASSIFIER_EMBEDDING_FRAMES) {
            val emb = featureBuffer.elementAt(featStart + i)
            System.arraycopy(
                emb,
                0,
                flattenedFeatures,
                i * AudioInputMetrics.EMBEDDING_SIZE,
                AudioInputMetrics.EMBEDDING_SIZE,
            )
        }

        tracker.recordStageAttempt(WakeWordDiagnosticStage.CLASSIFIER)
        val (score, clsOutShape) = try {
            classifierRunner(flattenedFeatures)
        } catch (t: Throwable) {
            tracker.recordStageFailure(
                stage = WakeWordDiagnosticStage.CLASSIFIER,
                throwable = t,
                message = "Classifier inference failed",
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesAdded = melFrames.size,
                melFramesBuffered = melBuffer.size,
                embeddingComputed = true,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }
        if (!score.isFinite()) {
            tracker.recordStageFailure(
                stage = WakeWordDiagnosticStage.CLASSIFIER,
                throwable = null,
                message = "Classifier returned non-finite score: $score",
            )
            return PipelineStepOutcome(
                melWindowSampleCount = melWindow.size,
                melFramesAdded = melFrames.size,
                melFramesBuffered = melBuffer.size,
                embeddingComputed = true,
                embeddingFramesBuffered = featureBuffer.size,
                warmUpStage = warmUpStage,
            )
        }

        tracker.recordStageSuccess(
            stage = WakeWordDiagnosticStage.CLASSIFIER,
            inputShape = listOf(1L, AudioInputMetrics.CLASSIFIER_EMBEDDING_FRAMES.toLong(), AudioInputMetrics.EMBEDDING_SIZE.toLong()),
            outputShape = clsOutShape,
        )
        tracker.recordRawClassifierScore(score)
        onRawScore?.invoke(score)

        val shouldTrigger = !observationOnlyMode && score >= threshold
        return PipelineStepOutcome(
            melWindowSampleCount = melWindow.size,
            melFramesAdded = melFrames.size,
            melFramesBuffered = melBuffer.size,
            embeddingComputed = true,
            embeddingFramesBuffered = featureBuffer.size,
            warmUpStage = warmUpStage,
            rawScore = score,
            triggeredThreshold = shouldTrigger,
        )
    }

    /**
     * Reads the exact last [count] samples in chronological order from the circular buffer,
     * handling wrap-around safely without duplicating or skipping samples.
     */
    internal fun getLastNSamples(count: Int): FloatArray {
        val result = FloatArray(count)
        val available = minOf(count, rawBuffer.size, rawTotalWritten.toInt())
        var readPos = (rawWritePos - available + rawBuffer.size) % rawBuffer.size
        for (i in 0 until available) {
            result[count - available + i] = rawBuffer[readPos]
            readPos = (readPos + 1) % rawBuffer.size
        }
        return result
    }

    companion object {
        private const val RAW_BUFFER_CAPACITY = 160_000
        private const val MAX_MEL_BUFFER_FRAMES = 970
        private const val MAX_FEATURE_BUFFER_FRAMES = 120

        /**
         * Extracts normalized mel frames (`melValue / 10f + 2f`) from `melspectrogram.onnx` output.
         *
         * - [MelExtractionMode.ALL_TIME_FRAMES] (production reference): reads every time frame
         *   in chronological order (8 frames for shape `[1, 1, 8, 32]`, preserving all 32 mel bins).
         * - [MelExtractionMode.OPENWAKEWORD_AAR_SINGLE_FRAME] (legacy comparison only): reproduces
         *   the original `openwakeword-android:0.1.0` single trailing frame loop.
         */
        fun extractMelFrames(
            flatData: FloatArray,
            shape: LongArray,
            mode: MelExtractionMode,
        ): List<FloatArray> {
            val melBins = AudioInputMetrics.MEL_BINS
            if (shape.isEmpty() || flatData.size < melBins) return emptyList()
            val lastDim = shape.last().toInt()
            if (lastDim != melBins) {
                throw IllegalStateException("Unexpected mel bin count $lastDim (expected $melBins) for shape ${shape.toList()}")
            }

            return when (mode) {
                MelExtractionMode.ALL_TIME_FRAMES -> {
                    val totalFrames = flatData.size / melBins
                    val frames = ArrayList<FloatArray>(totalFrames)
                    for (t in 0 until totalFrames) {
                        val offset = t * melBins
                        val frame = FloatArray(melBins)
                        for (j in 0 until melBins) {
                            frame[j] = flatData[offset + j] / 10f + 2f
                        }
                        frames.add(frame)
                    }
                    frames
                }
                MelExtractionMode.OPENWAKEWORD_AAR_SINGLE_FRAME -> {
                    val outer = shape[0].toInt().coerceAtLeast(1)
                    val inner = if (shape.size >= 4) {
                        (shape[1] * shape[2] * shape[3]).toInt()
                    } else {
                        flatData.size / outer
                    }
                    if (inner < melBins) return emptyList()
                    val frames = ArrayList<FloatArray>(outer)
                    for (i in 0 until outer) {
                        val offset = i * inner + inner - melBins
                        if (offset < 0 || offset + melBins > flatData.size) continue
                        val frame = FloatArray(melBins)
                        for (j in 0 until melBins) {
                            frame[j] = flatData[offset + j] / 10f + 2f
                        }
                        frames.add(frame)
                    }
                    frames
                }
            }
        }
    }
}

package com.jarvis.assistant.wakeword.diagnostic

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import com.jarvis.assistant.wakeword.engine.WakeWordDetectorHandle
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Maintained, documented diagnostic wake word detector running the exact pinned openWakeWord
 * ONNX models (`openwakeword/melspectrogram.onnx`, `openwakeword/embedding_model.onnx`, and
 * the owner's custom `wakeword/jarvis.onnx`).
 *
 * Why this class exists alongside `openwakeword-android:0.1.0`:
 * 1. `OpenWakeWord.audioLoop()` silently discards partial `AudioRecord.read(...)` chunks.
 * 2. `OpenWakeWord.computeMelSpectrogram()` / `computeEmbedding()` / `runWakeWordModel()` swallow
 *    every ONNX exception to Logcat without exposing stage counters or runtime shapes.
 * 3. `OpenWakeWord` only invokes `OnDetectionListener` when `score >= threshold`, hiding raw scores.
 * 4. `OpenWakeWord` hardcodes `AudioSource.VOICE_RECOGNITION` with no diagnostic `MIC` comparison.
 *
 * Guarantees:
 * - Never modifies `jarvis.onnx` or substitutes built-in classifiers.
 * - Never lowers `config.threshold` or disables debounce.
 * - Never closes the process-wide `OrtEnvironment` singleton.
 * - Releases `AudioRecord` completely on `stop()` and `release()`.
 */
class InstrumentedOpenWakeWordDetector(
    context: Context,
    private val config: WakeWordConfiguration,
    private val tracker: WakeWordDiagnosticTracker,
    private val audioSourceOption: WakeWordAudioSourceOption = WakeWordAudioSourceOption.VOICE_RECOGNITION,
    private val melExtractionMode: MelExtractionMode = MelExtractionMode.ALL_TIME_FRAMES,
) : WakeWordDetectorHandle {

    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val released = AtomicBoolean(false)

    private var ortEnv: OrtEnvironment? = null
    private var melSession: OrtSession? = null
    private var embeddingSession: OrtSession? = null
    private var wakeWordSession: OrtSession? = null
    private var melInputName: String = "input"
    private var embeddingInputName: String = "input_1"
    private var wakeWordInputName: String = ""

    @Volatile
    private var activeAudioRecord: AudioRecord? = null

    @Volatile
    private var audioThread: Thread? = null

    private var lastAarDetectionTimeMs: Long = 0L

    init {
        initSessions()
    }

    private fun initSessions() {
        var options: OrtSession.SessionOptions? = null
        try {
            val env = OrtEnvironment.getEnvironment()
            ortEnv = env
            options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setInterOpNumThreads(1)
            }

            val melBytes = appContext.assets.open(MEL_MODEL_ASSET_PATH).use { it.readBytes() }
            val embBytes = appContext.assets.open(EMBEDDING_MODEL_ASSET_PATH).use { it.readBytes() }
            val wakeBytes = appContext.assets.open(config.modelAssetPath).use { it.readBytes() }

            val wakeSha256 = computeSha256Hex(wakeBytes)

            val mSession = env.createSession(melBytes, options)
            val eSession = env.createSession(embBytes, options)
            val wSession = env.createSession(wakeBytes, options)

            melSession = mSession
            embeddingSession = eSession
            wakeWordSession = wSession

            melInputName = mSession.inputNames.firstOrNull() ?: "input"
            embeddingInputName = eSession.inputNames.firstOrNull() ?: "input_1"
            wakeWordInputName = wSession.inputNames.firstOrNull()
                ?: throw IllegalStateException("Custom wake word model exposes no input tensor name.")

            val melInInfo = mSession.inputInfo.values.firstOrNull()?.info as? TensorInfo
            val melOutInfo = mSession.outputInfo.values.firstOrNull()?.info as? TensorInfo
            val embInInfo = eSession.inputInfo.values.firstOrNull()?.info as? TensorInfo
            val embOutInfo = eSession.outputInfo.values.firstOrNull()?.info as? TensorInfo
            val clsInInfo = wSession.inputInfo.values.firstOrNull()?.info as? TensorInfo
            val clsOutInfo = wSession.outputInfo.values.firstOrNull()?.info as? TensorInfo
            val clsOutName = wSession.outputNames.firstOrNull()

            tracker.recordModelSessionsInitialized(
                melInputShape = melInInfo?.shape?.toList(),
                melOutputShape = melOutInfo?.shape?.toList(),
                embeddingInputShape = embInInfo?.shape?.toList(),
                embeddingOutputShape = embOutInfo?.shape?.toList(),
                classifierInputName = wakeWordInputName,
                classifierInputShape = clsInInfo?.shape?.toList(),
                classifierOutputName = clsOutName,
                classifierOutputShape = clsOutInfo?.shape?.toList(),
                sha256 = wakeSha256,
                byteSize = wakeBytes.size.toLong(),
            )
        } catch (t: Throwable) {
            tracker.recordError(
                stage = WakeWordDiagnosticStage.MODEL_LOAD,
                throwable = t,
                message = "Failed to initialize ONNX sessions",
            )
            releaseSessionsSafely()
            throw t
        } finally {
            try {
                options?.close()
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun start(onDetected: (score: Float) -> Unit) {
        if (released.get()) {
            throw IllegalStateException("Detector has been released.")
        }
        if (!running.compareAndSet(false, true)) {
            return
        }

        lastAarDetectionTimeMs = 0L
        tracker.resetSessionCounters(keepModelInfo = true)

        val minBuf = AudioRecord.getMinBufferSize(
            AudioInputMetrics.REQUIRED_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE || minBuf <= 0) {
            running.set(false)
            val err = "AudioRecord.getMinBufferSize failed (code $minBuf) for 16 kHz mono PCM16."
            tracker.recordAudioInit(
                initialized = false,
                recordingStateLabel = "INVALID_FORMAT",
                audioSourceLabel = "N/A",
                requestedSourceLabel = audioSourceOption.displayLabel,
                bufferSizeBytes = null,
                error = err,
            )
            throw IllegalStateException(err)
        }

        val bufferSizeBytes = maxOf(minBuf, AudioInputMetrics.MIN_BUFFER_BYTES)
        val record = try {
            AudioRecord(
                audioSourceOption.androidSource,
                AudioInputMetrics.REQUIRED_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSizeBytes,
            )
        } catch (t: Throwable) {
            running.set(false)
            val msg = "AudioRecord creation failed (${audioSourceOption.displayLabel}): ${t.message ?: t.javaClass.simpleName}"
            tracker.recordAudioInit(
                initialized = false,
                recordingStateLabel = "CREATE_FAILED",
                audioSourceLabel = "N/A",
                requestedSourceLabel = audioSourceOption.displayLabel,
                bufferSizeBytes = bufferSizeBytes,
                error = msg,
            )
            throw t
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            running.set(false)
            try {
                record.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
            val msg = "AudioRecord not initialized (state=${record.state}, source=${audioSourceOption.displayLabel})."
            tracker.recordAudioInit(
                initialized = false,
                recordingStateLabel = "STATE_${record.state}",
                audioSourceLabel = "N/A",
                requestedSourceLabel = audioSourceOption.displayLabel,
                bufferSizeBytes = bufferSizeBytes,
                error = msg,
            )
            throw IllegalStateException(msg)
        }

        val actualOsSourceLabel = WakeWordAudioSourceOption.describeAndroidSource(record.audioSource)
        activeAudioRecord = record
        tracker.recordAudioInit(
            initialized = true,
            recordingStateLabel = "INITIALIZED",
            audioSourceLabel = actualOsSourceLabel,
            requestedSourceLabel = audioSourceOption.displayLabel,
            bufferSizeBytes = bufferSizeBytes,
            error = null,
        )

        val thread = Thread(
            { runAudioLoop(record, actualOsSourceLabel, onDetected) },
            "JarvisWakeWordDiag",
        ).apply { isDaemon = true }
        audioThread = thread
        thread.start()
    }

    private fun runAudioLoop(
        record: AudioRecord,
        actualOsSourceLabel: String,
        onDetected: (score: Float) -> Unit,
    ) {
        val accumulator = PcmFrameAccumulator(AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES)
        val observationOnly = tracker.current().observationOnlyMode
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melExtractionMode = melExtractionMode,
            threshold = config.threshold,
            observationOnlyMode = observationOnly,
            melRunner = ::runMelStage,
            embeddingRunner = ::runEmbeddingStage,
            classifierRunner = ::runClassifierStage,
        )
        val readBuffer = ShortArray(AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES)

        try {
            record.startRecording()
            val recState = record.recordingState
            val stateLabel = if (recState == AudioRecord.RECORDSTATE_RECORDING) {
                "RECORDSTATE_RECORDING"
            } else {
                "RECORDSTATE_$recState"
            }
            tracker.recordAudioInit(
                initialized = true,
                recordingStateLabel = stateLabel,
                audioSourceLabel = actualOsSourceLabel,
                requestedSourceLabel = audioSourceOption.displayLabel,
                bufferSizeBytes = tracker.current().audioMetrics.bufferSizeBytes,
                error = if (recState != AudioRecord.RECORDSTATE_RECORDING) {
                    "AudioRecord did not enter RECORDSTATE_RECORDING (actual=$stateLabel)."
                } else {
                    null
                },
            )
            if (recState != AudioRecord.RECORDSTATE_RECORDING) {
                return
            }

            while (running.get()) {
                val read = record.read(readBuffer, 0, readBuffer.size)
                when {
                    read > 0 -> {
                        val (rms, peak) = PcmFrameAccumulator.computeRmsAndPeak(readBuffer, read)
                        val completeFrames = accumulator.append(readBuffer, read)
                        tracker.recordAudioRead(
                            readResult = read,
                            frameSizeSamples = AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES,
                            totalSamplesReceived = accumulator.totalSamplesReceived,
                            partialReadCount = accumulator.partialReadCount,
                            completeFramesEmitted = accumulator.completeFramesEmitted,
                            discardedSamples = accumulator.discardedTrailingSamples,
                            rms = rms,
                            peak = peak,
                        )
                        for (frame in completeFrames) {
                            if (!running.get()) break
                            val outcome = processor.processFrame(frame)
                            val score = outcome.rawScore
                            if (!tracker.current().observationOnlyMode && score != null && outcome.triggeredThreshold) {
                                val now = System.currentTimeMillis()
                                if (now - lastAarDetectionTimeMs > config.debounceMs) {
                                    lastAarDetectionTimeMs = now
                                    onDetected(score)
                                }
                            }
                        }
                    }
                    read == 0 -> {
                        tracker.recordAudioRead(
                            readResult = 0,
                            frameSizeSamples = AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES,
                            totalSamplesReceived = accumulator.totalSamplesReceived,
                            partialReadCount = accumulator.partialReadCount,
                            completeFramesEmitted = accumulator.completeFramesEmitted,
                            discardedSamples = accumulator.discardedTrailingSamples,
                            rms = null,
                            peak = null,
                            errorMessage = "AudioRecord.read returned 0 samples",
                        )
                    }
                    else -> {
                        val errMsg = if (running.get()) {
                            "AudioRecord.read failed with code $read (${describeAudioError(read)})"
                        } else {
                            null
                        }
                        tracker.recordAudioRead(
                            readResult = read,
                            frameSizeSamples = AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES,
                            totalSamplesReceived = accumulator.totalSamplesReceived,
                            partialReadCount = accumulator.partialReadCount,
                            completeFramesEmitted = accumulator.completeFramesEmitted,
                            discardedSamples = accumulator.discardedTrailingSamples,
                            rms = null,
                            peak = null,
                            errorMessage = errMsg,
                        )
                        if (running.get()) break
                    }
                }
            }
        } catch (t: Throwable) {
            if (running.get()) {
                tracker.recordError(
                    stage = WakeWordDiagnosticStage.AUDIO_READ,
                    throwable = t,
                    message = "Wake word audio loop crashed",
                )
            }
        } finally {
            running.set(false)
            accumulator.flushTrailingOnStop()
            releaseAudioRecordSafely(record)
            tracker.recordAudioStopped(
                discardedTrailingSamples = accumulator.discardedTrailingSamples,
                recordingStateLabel = "RECORDSTATE_STOPPED",
            )
            tracker.flushSnapshot()
            audioThread = null
        }
    }

    private fun runMelStage(samples1760: FloatArray): Pair<List<FloatArray>, List<Long>> {
        val env = ortEnv ?: throw IllegalStateException("OrtEnvironment is null")
        val session = melSession ?: throw IllegalStateException("Mel OrtSession is null")
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(samples1760),
            longArrayOf(1L, samples1760.size.toLong()),
        ).use { inputTensor ->
            session.run(mapOf(melInputName to inputTensor)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val shape = outTensor.info.shape
                val floatBuf = outTensor.floatBuffer
                val flat = FloatArray(floatBuf.remaining())
                floatBuf.get(flat)
                val frames = WakeWordPipelineProcessor.extractMelFrames(flat, shape, melExtractionMode)
                return frames to shape.toList()
            }
        }
    }

    private fun runEmbeddingStage(mel76x32: FloatArray): Pair<FloatArray, List<Long>> {
        val env = ortEnv ?: throw IllegalStateException("OrtEnvironment is null")
        val session = embeddingSession ?: throw IllegalStateException("Embedding OrtSession is null")
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(mel76x32),
            longArrayOf(1L, AudioInputMetrics.EMBEDDING_MEL_FRAMES.toLong(), AudioInputMetrics.MEL_BINS.toLong(), 1L),
        ).use { inputTensor ->
            session.run(mapOf(embeddingInputName to inputTensor)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val shape = outTensor.info.shape
                val buf = outTensor.floatBuffer
                val out = FloatArray(AudioInputMetrics.EMBEDDING_SIZE)
                if (buf.remaining() < out.size) {
                    throw IllegalStateException("Embedding output too short: ${buf.remaining()} floats (expected ${out.size})")
                }
                buf.get(out)
                return out to shape.toList()
            }
        }
    }

    private fun runClassifierStage(embeddings16x96: FloatArray): Pair<Float, List<Long>> {
        val env = ortEnv ?: throw IllegalStateException("OrtEnvironment is null")
        val session = wakeWordSession ?: throw IllegalStateException("Wake word OrtSession is null")
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(embeddings16x96),
            longArrayOf(1L, AudioInputMetrics.CLASSIFIER_EMBEDDING_FRAMES.toLong(), AudioInputMetrics.EMBEDDING_SIZE.toLong()),
        ).use { inputTensor ->
            session.run(mapOf(wakeWordInputName to inputTensor)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val shape = outTensor.info.shape
                val buf = outTensor.floatBuffer
                if (!buf.hasRemaining()) {
                    throw IllegalStateException("Classifier output tensor is empty for shape ${shape.toList()}")
                }
                return buf.get(0) to shape.toList()
            }
        }
    }

    val isAudioReleased: Boolean
        get() = !running.get() && activeAudioRecord == null && (audioThread?.isAlive != true)

    override fun stop() {
        running.set(false)
        val record = activeAudioRecord
        if (record != null) {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
        val thread = audioThread
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(2_000L)
                if (thread.isAlive) {
                    // Retry once after interrupting read/sleep before declaring release failure.
                    thread.interrupt()
                    thread.join(1_000L)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        if (record != null && (thread == null || !thread.isAlive || thread === Thread.currentThread())) {
            releaseAudioRecordSafely(record)
        }
        tracker.flushSnapshot()
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        stop()
        releaseSessionsSafely()
    }

    private fun releaseAudioRecordSafely(record: AudioRecord) {
        if (activeAudioRecord === record) {
            activeAudioRecord = null
        }
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                record.stop()
            }
        } catch (_: Throwable) {
            // Safe cleanup
        }
        try {
            record.release()
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }

    private fun releaseSessionsSafely() {
        try {
            melSession?.close()
        } catch (_: Throwable) {
            // Safe cleanup
        }
        try {
            embeddingSession?.close()
        } catch (_: Throwable) {
            // Safe cleanup
        }
        try {
            wakeWordSession?.close()
        } catch (_: Throwable) {
            // Safe cleanup
        }
        melSession = null
        embeddingSession = null
        wakeWordSession = null
    }

    companion object {
        private const val MEL_MODEL_ASSET_PATH = "openwakeword/melspectrogram.onnx"
        private const val EMBEDDING_MODEL_ASSET_PATH = "openwakeword/embedding_model.onnx"

        private fun describeAudioError(code: Int): String = when (code) {
            AudioRecord.ERROR_INVALID_OPERATION -> "ERROR_INVALID_OPERATION"
            AudioRecord.ERROR_BAD_VALUE -> "ERROR_BAD_VALUE"
            AudioRecord.ERROR_DEAD_OBJECT -> "ERROR_DEAD_OBJECT"
            AudioRecord.ERROR -> "ERROR"
            else -> "UNKNOWN"
        }

        fun computeSha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02X".format(it) }
        }
    }
}

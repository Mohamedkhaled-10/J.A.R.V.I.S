package com.jarvis.assistant.background.session

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.jarvis.assistant.speech.audio.AudioCaptureConfiguration
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.engine.VoiceCommandGrammarProvider
import com.jarvis.assistant.speech.engine.VoskRecognizerFactory
import com.jarvis.assistant.speech.engine.VoskRecognizerHandle
import com.jarvis.assistant.speech.engine.VoskRecognizerSession
import com.jarvis.assistant.speech.model.SpeechAlternative
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.model.WordRecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Configuration for a single wake-triggered background Vosk command capture.
 */
data class CommandCaptureConfig(
    val sampleRateHz: Int = AudioCaptureConfiguration.DEFAULT_SAMPLE_RATE_HZ,
    val wakeToCommandDelayMs: Long = 250L,
    val maxDurationMs: Long = 10_000L,
    val initialNoSpeechTimeoutMs: Long = 5_000L,
    val silenceAfterSpeechMs: Long = 2_200L,
    val silenceRmsThreshold: Float = 0.015f,
)

/**
 * Outcome of one background Vosk command capture session.
 */
sealed interface CommandCaptureResult {
    data class Captured(
        val transcript: String,
        val durationMs: Long,
        val endpointDetected: Boolean,
        val timedOut: Boolean,
        val result: SpeechRecognitionResult? = null,
    ) : CommandCaptureResult

    data class Empty(
        val durationMs: Long,
        val reason: String,
    ) : CommandCaptureResult

    data object Cancelled : CommandCaptureResult

    data class Failed(
        val message: String,
        val errorCategory: CommandCaptureErrorCategory = CommandCaptureErrorCategory.UNEXPECTED_ERROR,
    ) : CommandCaptureResult
}

/**
 * Abstraction for one-shot background speech capture (enables deterministic JVM/Robolectric tests).
 */
interface CommandCaptureSession {
    val isModelLoaded: Boolean
    val isCapturing: Boolean
    fun isModelAssetPresent(): Boolean
    suspend fun ensureModelLoaded(): Result<Unit>
    suspend fun captureSingleCommand(
        config: CommandCaptureConfig = CommandCaptureConfig(),
        onPartialTranscript: (String) -> Unit = {},
    ): CommandCaptureResult
    suspend fun captureSingleCommand(
        config: CommandCaptureConfig,
        onPartialTranscript: (String) -> Unit,
        onListeningStarted: () -> Unit,
    ): CommandCaptureResult {
        onListeningStarted()
        return captureSingleCommand(config, onPartialTranscript)
    }
    fun cancel()
    fun releaseResources()
}

/**
 * Real local Vosk background command capture sharing the existing [SpeechModelManager] instance,
 * [VoiceCommandGrammarProvider], and [VoskRecognizerFactory] from `JarvisAppContainer`
 * (zero duplicate Vosk Model allocation and identical grammar/N-best behavior with Voice Test).
 *
 * Guarantees:
 * - Zero raw PCM saved or uploaded.
 * - Real Vosk endpoint detection + bounded silence timeout + 10s max window.
 * - Guaranteed `AudioRecord.stop()` / `release()` and `Recognizer.close()` in `finally`.
 */
class VoskBackgroundCommandCaptureSession(
    private val modelManager: SpeechModelManager<Model>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val grammarProvider: VoiceCommandGrammarProvider? = null,
    private val recognizerFactory: VoskRecognizerFactory<Model> = VoskRecognizerFactory.native(),
) : CommandCaptureSession {

    private val capturing = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var activeAudioRecord: AudioRecord? = null

    override val isModelLoaded: Boolean get() = modelManager.isLoaded
    override val isCapturing: Boolean get() = capturing.get()

    override fun isModelAssetPresent(): Boolean = modelManager.isAssetModelPresent()

    override suspend fun ensureModelLoaded(): Result<Unit> = withContext(ioDispatcher) {
        when (val result = modelManager.loadModel()) {
            is ModelLoadResult.Loaded -> Result.success(Unit)
            is ModelLoadResult.Failed -> Result.failure(IllegalStateException(result.error.message))
        }
    }

    override suspend fun captureSingleCommand(
        config: CommandCaptureConfig,
        onPartialTranscript: (String) -> Unit,
    ): CommandCaptureResult = captureSingleCommand(
        config = config,
        onPartialTranscript = onPartialTranscript,
        onListeningStarted = {},
    )

    @SuppressLint("MissingPermission")
    override suspend fun captureSingleCommand(
        config: CommandCaptureConfig,
        onPartialTranscript: (String) -> Unit,
        onListeningStarted: () -> Unit,
    ): CommandCaptureResult = withContext(ioDispatcher) {
        if (!capturing.compareAndSet(false, true)) {
            return@withContext CommandCaptureResult.Failed(
                message = "A command capture session is already active.",
                errorCategory = CommandCaptureErrorCategory.ALREADY_CAPTURING,
            )
        }
        cancelled.set(false)

        var record: AudioRecord? = null
        var recognizerHandle: VoskRecognizerHandle? = null
        try {
            if (cancelled.get() || !currentCoroutineContext().isActive) {
                return@withContext CommandCaptureResult.Cancelled
            }

            val model = modelManager.loadedModel ?: run {
                when (val load = modelManager.loadModel()) {
                    is ModelLoadResult.Loaded -> load.model
                    is ModelLoadResult.Failed -> {
                        return@withContext CommandCaptureResult.Failed(
                            message = load.error.message,
                            errorCategory = CommandCaptureErrorCategory.MODEL_UNAVAILABLE,
                        )
                    }
                }
            }

            if (config.wakeToCommandDelayMs > 0L) {
                delay(config.wakeToCommandDelayMs)
            }
            if (cancelled.get() || !currentCoroutineContext().isActive) {
                return@withContext CommandCaptureResult.Cancelled
            }

            // Refresh command grammar snapshot off the main thread right before creating recognizer.
            val grammarSnapshot = try {
                grammarProvider?.refreshSnapshot()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                null
            }
            if (cancelled.get() || !currentCoroutineContext().isActive) {
                return@withContext CommandCaptureResult.Cancelled
            }

            val minBuf = AudioRecord.getMinBufferSize(
                config.sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE || minBuf <= 0) {
                return@withContext CommandCaptureResult.Failed(
                    message = "AudioRecord does not support 16 kHz mono PCM16 (code $minBuf).",
                    errorCategory = CommandCaptureErrorCategory.AUDIO_RECORD_UNAVAILABLE,
                )
            }

            val bufferBytes = maxOf(minBuf * 2, config.sampleRateHz) // >= 500 ms buffer
            val createdRecord = createAudioRecord(config.sampleRateHz, bufferBytes)
                ?: return@withContext CommandCaptureResult.Failed(
                    message = "Unable to initialize AudioRecord for background command capture.",
                    errorCategory = CommandCaptureErrorCategory.AUDIO_RECORD_INIT_FAILED,
                )
            record = createdRecord
            activeAudioRecord = createdRecord
            if (cancelled.get() || !currentCoroutineContext().isActive) {
                return@withContext CommandCaptureResult.Cancelled
            }

            val startMs = clockMs()
            var lastActivityMs = startMs
            var heardSpeech = false
            var endpointDetected = false
            var timedOut = false
            var latestText = ""
            val segments = mutableListOf<String>()
            val words = mutableListOf<WordRecognitionResult>()
            var alternatives: List<SpeechAlternative> = emptyList()
            var parseError: String? = null

            val created = try {
                recognizerFactory.create(
                    model = model,
                    sampleRateHz = config.sampleRateHz.toFloat(),
                    grammarSnapshot = grammarSnapshot,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                return@withContext CommandCaptureResult.Failed(
                    message = "Failed to initialize Vosk recognizer: ${t.message ?: t.javaClass.simpleName}",
                    errorCategory = CommandCaptureErrorCategory.RECOGNIZER_INIT_FAILED,
                )
            }
            recognizerHandle = created.handle

            if (cancelled.get() || !currentCoroutineContext().isActive) {
                return@withContext CommandCaptureResult.Cancelled
            }

            try {
                createdRecord.startRecording()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                return@withContext CommandCaptureResult.Failed(
                    message = "AudioRecord.startRecording threw: ${t.message ?: t.javaClass.simpleName}",
                    errorCategory = CommandCaptureErrorCategory.AUDIO_RECORD_START_FAILED,
                )
            }
            if (createdRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                return@withContext CommandCaptureResult.Failed(
                    message = "AudioRecord failed to enter RECORDSTATE_RECORDING for command capture.",
                    errorCategory = CommandCaptureErrorCategory.AUDIO_RECORD_START_FAILED,
                )
            }
            if (cancelled.get() || !currentCoroutineContext().isActive) {
                return@withContext CommandCaptureResult.Cancelled
            }
            onListeningStarted()

            val pcmBytes = ByteArray(4_096)
            while (!cancelled.get() && currentCoroutineContext().isActive) {
                val elapsed = clockMs() - startMs
                if (elapsed >= config.maxDurationMs) {
                    timedOut = true
                    break
                }

                val read = createdRecord.read(pcmBytes, 0, pcmBytes.size)
                if (read < 0) {
                    return@withContext CommandCaptureResult.Failed(
                        message = "AudioRecord.read failed during command capture (code $read).",
                        errorCategory = CommandCaptureErrorCategory.AUDIO_READ_ERROR,
                    )
                }
                if (read == 0) {
                    continue
                }

                val now = clockMs()
                val rms = computePcm16LeRms(pcmBytes, read)
                if (rms >= config.silenceRmsThreshold) {
                    heardSpeech = true
                    lastActivityMs = now
                }

                val isFinalSegment = recognizerHandle.acceptWaveForm(pcmBytes, read)
                if (isFinalSegment) {
                    val parsed = VoskRecognizerSession.parseResultJson(recognizerHandle.result)
                    if (parsed.parseError != null) {
                        parseError = parsed.parseError
                    }
                    if (parsed.text.isNotBlank()) {
                        val priorPrefix = segments.joinToString(" ").trim()
                        segments.add(parsed.text)
                        words.addAll(parsed.words)
                        alternatives = VoskRecognizerSession.mergeSegmentAlternatives(
                            existingPrefix = priorPrefix,
                            existingAlternatives = alternatives,
                            newPrimary = parsed.text,
                            newAlternatives = parsed.alternatives,
                        )
                        latestText = segments.joinToString(" ").trim()
                        heardSpeech = true
                        endpointDetected = true
                        onPartialTranscript(latestText)
                        // Single-command capture completes immediately upon real Vosk phrase endpoint.
                        break
                    } else if (alternatives.isEmpty() && parsed.alternatives.isNotEmpty()) {
                        alternatives = parsed.alternatives
                    }
                } else {
                    val partial = VoskRecognizerSession.parsePartialJson(recognizerHandle.partialResult)
                    if (partial.isNotBlank()) {
                        heardSpeech = true
                        lastActivityMs = now
                        val combined = VoskRecognizerSession.combinePartial(segments, partial)
                        if (combined != latestText) {
                            latestText = combined
                            onPartialTranscript(combined)
                        }
                    }
                }

                val silentForMs = now - lastActivityMs
                if (!heardSpeech && elapsed >= config.initialNoSpeechTimeoutMs) {
                    timedOut = true
                    break
                }
                if (heardSpeech && silentForMs >= config.silenceAfterSpeechMs) {
                    endpointDetected = true
                    break
                }
            }

            if (cancelled.get() || !currentCoroutineContext().isActive) {
                return@withContext CommandCaptureResult.Cancelled
            }

            val finalParsed = VoskRecognizerSession.parseResultJson(recognizerHandle.finalResult)
            if (finalParsed.parseError != null) {
                parseError = finalParsed.parseError
            }
            if (finalParsed.text.isNotBlank()) {
                val priorPrefix = segments.joinToString(" ").trim()
                segments.add(finalParsed.text)
                words.addAll(finalParsed.words)
                alternatives = VoskRecognizerSession.mergeSegmentAlternatives(
                    existingPrefix = priorPrefix,
                    existingAlternatives = alternatives,
                    newPrimary = finalParsed.text,
                    newAlternatives = finalParsed.alternatives,
                )
            } else if (alternatives.isEmpty() && finalParsed.alternatives.isNotEmpty()) {
                alternatives = finalParsed.alternatives
            }

            val durationMs = (clockMs() - startMs).coerceAtLeast(0L)
            val recognitionResult = VoskRecognizerSession.buildRecognitionResult(
                segments = segments,
                words = words,
                durationMs = durationMs,
                reachedMaxDuration = timedOut,
                alternatives = alternatives,
                recognitionMode = created.recognitionMode,
                grammarStatus = created.grammarStatus,
                grammarPhraseCount = created.grammarPhraseCount,
                grammarError = created.errorMessage,
                parseError = parseError,
            )

            if (recognitionResult.isEmpty) {
                CommandCaptureResult.Empty(
                    durationMs = durationMs,
                    reason = if (timedOut) "No speech detected before timeout." else "Empty transcript.",
                )
            } else {
                CommandCaptureResult.Captured(
                    transcript = recognitionResult.transcript,
                    durationMs = durationMs,
                    endpointDetected = endpointDetected,
                    timedOut = timedOut,
                    result = recognitionResult,
                )
            }
        } catch (_: CancellationException) {
            CommandCaptureResult.Cancelled
        } catch (t: Throwable) {
            CommandCaptureResult.Failed(
                message = "Command capture failed: ${t.message ?: t.javaClass.simpleName}",
                errorCategory = CommandCaptureErrorCategory.UNEXPECTED_ERROR,
            )
        } finally {
            val rec = record
            if (rec != null) {
                try {
                    if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        rec.stop()
                    }
                } catch (_: Throwable) {
                    // Safe cleanup
                }
                try {
                    rec.release()
                } catch (_: Throwable) {
                    // Safe cleanup
                }
                if (activeAudioRecord === rec) {
                    activeAudioRecord = null
                }
            }
            try {
                recognizerHandle?.close()
            } catch (_: Throwable) {
                // Safe cleanup
            }
            capturing.set(false)
        }
    }

    override fun cancel() {
        cancelled.set(true)
        val active = activeAudioRecord
        if (active != null) {
            try {
                if (active.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    active.stop()
                }
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
    }

    override fun releaseResources() {
        cancel()
        // Shared Vosk Model stays managed by JarvisAppContainer so Voice Test isn't disrupted.
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(sampleRateHz: Int, bufferBytes: Int): AudioRecord? {
        val sources = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (source in sources) {
            val candidate = try {
                AudioRecord(
                    source,
                    sampleRateHz,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            } catch (_: Throwable) {
                null
            }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            try {
                candidate?.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
        return null
    }

    private fun computePcm16LeRms(bytes: ByteArray, length: Int): Float {
        val sampleCount = length / 2
        if (sampleCount <= 0) return 0f
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            val norm = sample.toDouble() / 32768.0
            sumSq += norm * norm
            i += 2
        }
        return sqrt(sumSq / sampleCount).toFloat()
    }
}

package com.jarvis.assistant.background.session

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.jarvis.assistant.speech.audio.AndroidAudioCaptureController
import com.jarvis.assistant.speech.audio.AudioCaptureConfiguration
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.engine.VoiceCommandGrammarProvider
import com.jarvis.assistant.speech.engine.VoskRecognizerFactory
import com.jarvis.assistant.speech.engine.VoskRecognizerHandle
import com.jarvis.assistant.speech.engine.VoskRecognizerSession
import com.jarvis.assistant.speech.farfield.AdaptiveSpeechEndpointDetector
import com.jarvis.assistant.speech.farfield.AndroidAudioEffectsController
import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.AudioEffectsController
import com.jarvis.assistant.speech.farfield.AudioEffectsStatus
import com.jarvis.assistant.speech.farfield.AudioInputSourceOption
import com.jarvis.assistant.speech.farfield.FarFieldSettings
import com.jarvis.assistant.speech.farfield.HeadsetMicPreference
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
    fun lastTelemetry(): AudioCaptureTelemetry? = null
}

/**
 * Real local Vosk background command capture sharing the existing [SpeechModelManager] instance,
 * [VoiceCommandGrammarProvider], and [VoskRecognizerFactory] from `JarvisAppContainer`
 * (zero duplicate Vosk Model allocation and identical grammar/N-best behavior with Voice Test).
 *
 * Guarantees:
 * - Zero raw PCM saved or uploaded.
 * - Real Vosk endpoint detection + bounded silence timeout + 10s max window.
 * - Optional Far-Field adaptive VAD, DSP AudioEffects (released in `finally`), and preferred mic routing.
 * - Guaranteed `AudioRecord.stop()` / `release()` and `Recognizer.close()` in `finally`.
 */
class VoskBackgroundCommandCaptureSession(
    private val modelManager: SpeechModelManager<Model>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val grammarProvider: VoiceCommandGrammarProvider? = null,
    private val recognizerFactory: VoskRecognizerFactory<Model> = VoskRecognizerFactory.native(),
    private val farFieldSettingsProvider: () -> FarFieldSettings = { FarFieldSettings.STABLE_DEFAULT },
    private val preferredInputDeviceProvider: (HeadsetMicPreference) -> AudioDeviceInfo? = { null },
    private val audioEffectsFactory: () -> AudioEffectsController = { AndroidAudioEffectsController() },
) : CommandCaptureSession {

    private val capturing = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var activeAudioRecord: AudioRecord? = null

    @Volatile
    private var latestTelemetry: AudioCaptureTelemetry = AudioCaptureTelemetry()

    override val isModelLoaded: Boolean get() = modelManager.isLoaded
    override val isCapturing: Boolean get() = capturing.get()

    override fun lastTelemetry(): AudioCaptureTelemetry = latestTelemetry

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
        var effectsController: AudioEffectsController? = null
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

            val settings = farFieldSettingsProvider()
            val policy = settings.resolveCapturePolicy()
            val effectiveSilenceAfterSpeechMs = if (settings.profile == com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile.STABLE) {
                config.silenceAfterSpeechMs
            } else {
                maxOf(config.silenceAfterSpeechMs, policy.silenceAfterSpeechMs)
            }
            val effectiveInitialNoSpeechTimeoutMs = if (settings.profile == com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile.STABLE) {
                config.initialNoSpeechTimeoutMs
            } else {
                maxOf(config.initialNoSpeechTimeoutMs, policy.initialNoSpeechTimeoutMs)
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
            val createdWithSource = createAudioRecord(
                sampleRateHz = config.sampleRateHz,
                bufferBytes = bufferBytes,
                sources = settings.inputSource.sourceChainWithFallback(),
            ) ?: return@withContext CommandCaptureResult.Failed(
                message = "Unable to initialize AudioRecord for background command capture.",
                errorCategory = CommandCaptureErrorCategory.AUDIO_RECORD_INIT_FAILED,
            )
            val createdRecord = createdWithSource.first
            val sourceUsed = createdWithSource.second
            record = createdRecord
            activeAudioRecord = createdRecord

            val preferredDevice = try {
                preferredInputDeviceProvider(settings.headsetMicPreference)
            } catch (_: Throwable) {
                null
            }
            if (preferredDevice != null) {
                try {
                    createdRecord.setPreferredDevice(preferredDevice)
                } catch (_: Throwable) {
                    // Best-effort mic routing preference
                }
            }

            var effectsStatus = AudioEffectsStatus()
            if (policy.requestNoiseSuppressor || policy.requestAutomaticGainControl) {
                effectsController = audioEffectsFactory()
                effectsStatus = try {
                    effectsController.attach(
                        audioSessionId = createdRecord.audioSessionId,
                        audioSource = sourceUsed,
                        requestNoiseSuppressor = policy.requestNoiseSuppressor,
                        requestAutomaticGainControl = policy.requestAutomaticGainControl,
                    )
                } catch (_: Throwable) {
                    AudioEffectsStatus(statusSummary = "DSP: Unavailable")
                }
            }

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

            val routedInfo = try {
                createdRecord.routedDevice
            } catch (_: Throwable) {
                null
            }
            val routedName = routedInfo?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "System Default"
            val routedType = AndroidAudioCaptureController.describeInputDeviceType(routedInfo)
            val detectorPolicy = if (policy.profile == com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile.STABLE &&
                !policy.useAdaptiveVad
            ) {
                policy.copy(
                    fixedSilenceThresholdRms = config.silenceRmsThreshold,
                    silenceAfterSpeechMs = effectiveSilenceAfterSpeechMs,
                    trailingWordHangoverMs = 0L,
                )
            } else {
                policy.copy(silenceAfterSpeechMs = effectiveSilenceAfterSpeechMs)
            }
            val endpointDetector = AdaptiveSpeechEndpointDetector(detectorPolicy, initialSessionStartMs = startMs)

            latestTelemetry = AudioCaptureTelemetry(
                sampleRateHz = config.sampleRateHz,
                activeAudioSource = sourceUsed,
                activeSourceLabel = AudioInputSourceOption.labelForAndroidSource(sourceUsed),
                routedInputDeviceName = routedName,
                routedInputDeviceType = routedType,
                preferredDeviceRequested = preferredDevice?.productName?.toString()?.takeIf { it.isNotBlank() }
                    ?: settings.headsetMicPreference.displayLabel,
                audioEffectsStatus = effectsStatus,
                activeSpeechThresholdRms = detectorPolicy.fixedSilenceThresholdRms,
                minBufferSizeBytes = minBuf,
                configuredBufferSizeBytes = bufferBytes,
                configuredBufferDurationMs = AudioCaptureTelemetry.bufferBytesToMs(bufferBytes, config.sampleRateHz),
            )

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
                val chunkAnalysis = endpointDetector.processChunk(pcmBytes, read, now)
                latestTelemetry = latestTelemetry.copy(
                    inputRms = chunkAnalysis.rms,
                    normalizedLevel = chunkAnalysis.normalizedLevel,
                    peakAmplitude = maxOf(latestTelemetry.peakAmplitude, chunkAnalysis.peakAmplitude),
                    ambientNoiseRms = chunkAnalysis.ambientNoiseRms,
                    activeSpeechThresholdRms = chunkAnalysis.activeThresholdRms,
                    clippingDetected = latestTelemetry.clippingDetected || chunkAnalysis.clippingDetected,
                )
                if (chunkAnalysis.isSpeechActive) {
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
                        endpointDetector.markTranscriptActivity(now)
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
                        endpointDetector.markTranscriptActivity(now)
                        val combined = VoskRecognizerSession.combinePartial(segments, partial)
                        if (combined != latestText) {
                            latestText = combined
                            onPartialTranscript(combined)
                        }
                    }
                }

                val silentForMs = now - lastActivityMs
                if (!heardSpeech && elapsed >= effectiveInitialNoSpeechTimeoutMs) {
                    timedOut = true
                    break
                }
                if (heardSpeech && (chunkAnalysis.isSilenceEndpointReached || silentForMs >= (effectiveSilenceAfterSpeechMs + detectorPolicy.trailingWordHangoverMs))) {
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
            try {
                effectsController?.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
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
    private fun createAudioRecord(
        sampleRateHz: Int,
        bufferBytes: Int,
        sources: List<Int> = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
    ): Pair<AudioRecord, Int>? {
        for (source in sources.distinct()) {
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
                return candidate to source
            }
            try {
                candidate?.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
        return null
    }
}

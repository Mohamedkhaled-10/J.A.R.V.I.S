package com.jarvis.assistant.speech.audio

import android.annotation.SuppressLint
import android.media.AudioRecord
import android.os.SystemClock
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

interface AudioCaptureController {
    val snapshot: StateFlow<AudioCaptureSnapshot>
    val isRecording: Boolean
    fun startCapture(
        onAudioChunk: (data: ByteArray, length: Int) -> Unit,
        onCompleted: (AudioCaptureResult) -> Unit,
    ): Boolean
    fun stopCapture()
    fun cancelCapture()
}

/**
 * Native Android [AudioRecord] foreground capture controller.
 *
 * Guarantees:
 * - 16 kHz, mono, PCM 16-bit input with buffer strictly larger than platform minimum.
 * - Prefers [AudioCaptureConfiguration.preferredAudioSource] (VOICE_RECOGNITION) with MIC fallback.
 * - Strictly one active session at a time via atomic guard.
 * - Runs blocking reads on a dedicated background thread (never blocks main thread).
 * - Automatically stops at [AudioCaptureConfiguration.maxDurationMs] (15 seconds).
 * - Discards cancelled audio cleanly and releases hardware immediately.
 */
class AndroidAudioCaptureController(
    private val permissionManager: MicrophonePermissionManager,
    private val config: AudioCaptureConfiguration = AudioCaptureConfiguration(),
) : AudioCaptureController {

    private val _snapshot = MutableStateFlow(AudioCaptureSnapshot(maxDurationMs = config.maxDurationMs))
    override val snapshot: StateFlow<AudioCaptureSnapshot> = _snapshot.asStateFlow()

    private val activeSession = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var captureThread: Thread? = null

    override val isRecording: Boolean get() = activeSession.get()

    override fun startCapture(
        onAudioChunk: (data: ByteArray, length: Int) -> Unit,
        onCompleted: (AudioCaptureResult) -> Unit,
    ): Boolean {
        if (!permissionManager.isGranted()) {
            _snapshot.value = AudioCaptureSnapshot(
                state = AudioRecordingState.ERROR,
                maxDurationMs = config.maxDurationMs,
            )
            onCompleted(
                AudioCaptureResult.Failed(
                    SpeechRecognitionError(
                        code = SpeechErrorCode.PERMISSION_DENIED,
                        message = "Microphone permission is required before recording.",
                    ),
                ),
            )
            return false
        }

        if (!activeSession.compareAndSet(false, true)) {
            return false
        }

        stopRequested.set(false)
        cancelRequested.set(false)
        _snapshot.value = AudioCaptureSnapshot(
            state = AudioRecordingState.STARTING,
            maxDurationMs = config.maxDurationMs,
        )

        val thread = Thread(
            { runCaptureLoop(onAudioChunk = onAudioChunk, onCompleted = onCompleted) },
            "JarvisAudioCapture",
        ).apply { isDaemon = true }
        captureThread = thread
        thread.start()
        return true
    }

    override fun stopCapture() {
        stopRequested.set(true)
    }

    override fun cancelCapture() {
        cancelRequested.set(true)
        stopRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    private fun runCaptureLoop(
        onAudioChunk: (data: ByteArray, length: Int) -> Unit,
        onCompleted: (AudioCaptureResult) -> Unit,
    ) {
        var audioRecord: AudioRecord? = null
        var sourceUsed = config.preferredAudioSource
        val startMs = SystemClock.elapsedRealtime()
        var totalBytesRead = 0L
        var reachedMaxDuration = false
        var sawNonSilentChunk = false

        try {
            val minBuffer = AudioRecord.getMinBufferSize(
                config.sampleRateHz,
                config.channelConfig,
                config.audioFormat,
            )
            if (minBuffer == AudioRecord.ERROR || minBuffer == AudioRecord.ERROR_BAD_VALUE || minBuffer <= 0) {
                finishWithError(
                    SpeechErrorCode.AUDIO_INIT_FAILED,
                    "This device does not support 16 kHz mono PCM 16-bit audio capture.",
                    onCompleted,
                )
                return
            }

            val bufferSize = config.computeBufferSizeBytes(minBuffer)
            val created = createAudioRecordWithFallback(bufferSize)
            if (created == null) {
                finishWithError(
                    SpeechErrorCode.AUDIO_INIT_FAILED,
                    "Unable to initialize AudioRecord. The microphone may be unavailable or disabled.",
                    onCompleted,
                )
                return
            }
            audioRecord = created.first
            sourceUsed = created.second

            try {
                audioRecord.startRecording()
            } catch (e: SecurityException) {
                finishWithError(
                    SpeechErrorCode.PERMISSION_DENIED,
                    "Microphone permission was revoked before recording started.",
                    onCompleted,
                )
                return
            } catch (e: IllegalStateException) {
                finishWithError(
                    SpeechErrorCode.AUDIO_IN_USE,
                    "Microphone could not start. Another app may be using it.",
                    onCompleted,
                )
                return
            }

            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                finishWithError(
                    SpeechErrorCode.AUDIO_IN_USE,
                    "Microphone failed to enter recording state (check privacy toggle or other apps).",
                    onCompleted,
                )
                return
            }

            _snapshot.value = AudioCaptureSnapshot(
                state = AudioRecordingState.RECORDING,
                elapsedMs = 0L,
                maxDurationMs = config.maxDurationMs,
                audioLevel = 0f,
                activeAudioSource = sourceUsed,
            )

            val chunkBuffer = ByteArray(config.chunkSizeBytes)
            val sessionStart = SystemClock.elapsedRealtime()

            while (!stopRequested.get()) {
                val elapsed = SystemClock.elapsedRealtime() - sessionStart
                if (elapsed >= config.maxDurationMs) {
                    reachedMaxDuration = true
                    break
                }

                val read = audioRecord.read(chunkBuffer, 0, chunkBuffer.size)
                when {
                    read > 0 -> {
                        totalBytesRead += read
                        val level = computeNormalizedRms(chunkBuffer, read)
                        if (level > 0.02f) {
                            sawNonSilentChunk = true
                        }
                        if (!cancelRequested.get()) {
                            onAudioChunk(chunkBuffer, read)
                        }
                        val updatedElapsed = SystemClock.elapsedRealtime() - sessionStart
                        _snapshot.value = AudioCaptureSnapshot(
                            state = AudioRecordingState.RECORDING,
                            elapsedMs = updatedElapsed.coerceAtMost(config.maxDurationMs),
                            maxDurationMs = config.maxDurationMs,
                            audioLevel = level,
                            activeAudioSource = sourceUsed,
                            silenceWarning = !sawNonSilentChunk && updatedElapsed >= 2_500L,
                        )
                    }
                    read == AudioRecord.ERROR_INVALID_OPERATION ||
                        read == AudioRecord.ERROR_BAD_VALUE ||
                        read == AudioRecord.ERROR_DEAD_OBJECT ||
                        read == AudioRecord.ERROR -> {
                        if (!stopRequested.get()) {
                            finishWithError(
                                SpeechErrorCode.AUDIO_HARDWARE_ERROR,
                                "Microphone read interrupted (code $read). Recording stopped safely.",
                                onCompleted,
                            )
                            return
                        }
                        break
                    }
                }
            }

            val totalDuration = (SystemClock.elapsedRealtime() - sessionStart).coerceAtMost(config.maxDurationMs)
            _snapshot.value = AudioCaptureSnapshot(
                state = AudioRecordingState.STOPPING,
                elapsedMs = totalDuration,
                maxDurationMs = config.maxDurationMs,
                audioLevel = 0f,
                activeAudioSource = sourceUsed,
            )

            if (cancelRequested.get()) {
                onCompleted(AudioCaptureResult.Cancelled(totalDuration))
            } else {
                onCompleted(
                    AudioCaptureResult.Completed(
                        durationMs = totalDuration,
                        reachedMaxDuration = reachedMaxDuration,
                        audioSourceUsed = sourceUsed,
                        totalBytesRead = totalBytesRead,
                    ),
                )
            }
        } catch (e: SecurityException) {
            finishWithError(
                SpeechErrorCode.PERMISSION_DENIED,
                "Microphone permission was denied or revoked during capture.",
                onCompleted,
            )
        } catch (t: Throwable) {
            finishWithError(
                SpeechErrorCode.AUDIO_HARDWARE_ERROR,
                t.message ?: "Unexpected audio capture error.",
                onCompleted,
            )
        } finally {
            try {
                if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            } catch (_: Throwable) {
                // Safe cleanup
            }
            try {
                audioRecord?.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
            captureThread = null
            activeSession.set(false)
            if (_snapshot.value.state != AudioRecordingState.ERROR) {
                _snapshot.value = AudioCaptureSnapshot(
                    state = AudioRecordingState.IDLE,
                    elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtMost(config.maxDurationMs),
                    maxDurationMs = config.maxDurationMs,
                    audioLevel = 0f,
                    activeAudioSource = null,
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(bufferSize: Int): Pair<AudioRecord, Int>? {
        val sources = listOf(config.preferredAudioSource, config.fallbackAudioSource).distinct()
        for (source in sources) {
            try {
                val candidate = AudioRecord(
                    source,
                    config.sampleRateHz,
                    config.channelConfig,
                    config.audioFormat,
                    bufferSize,
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return candidate to source
                }
                candidate.release()
            } catch (_: Throwable) {
                // Try fallback source
            }
        }
        return null
    }

    private fun finishWithError(
        code: SpeechErrorCode,
        message: String,
        onCompleted: (AudioCaptureResult) -> Unit,
    ) {
        _snapshot.value = AudioCaptureSnapshot(
            state = AudioRecordingState.ERROR,
            maxDurationMs = config.maxDurationMs,
            audioLevel = 0f,
        )
        onCompleted(AudioCaptureResult.Failed(SpeechRecognitionError(code = code, message = message)))
    }

    companion object {
        /**
         * Computes real normalized RMS amplitude from PCM 16-bit little-endian samples.
         * Returns exact `0f` for silence — never simulates audio movement.
         */
        fun computeNormalizedRms(buffer: ByteArray, length: Int): Float {
            val sampleCount = length / 2
            if (sampleCount <= 0) return 0f
            var sumSquares = 0.0
            var i = 0
            while (i + 1 < length) {
                val lo = buffer[i].toInt() and 0xFF
                val hi = buffer[i + 1].toInt()
                val sample = (hi shl 8) or lo
                val normalized = sample / 32768.0
                sumSquares += normalized * normalized
                i += 2
            }
            val rms = sqrt(sumSquares / sampleCount)
            return if (rms < 0.002) 0f else (rms * 4.5).toFloat().coerceIn(0f, 1f)
        }
    }
}

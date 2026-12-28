package com.jarvis.assistant.speech.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioRecord
import android.os.SystemClock
import com.jarvis.assistant.speech.farfield.AdaptiveSpeechEndpointDetector
import com.jarvis.assistant.speech.farfield.AndroidAudioEffectsController
import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.AudioEffectsController
import com.jarvis.assistant.speech.farfield.AudioEffectsStatus
import com.jarvis.assistant.speech.farfield.AudioInputSourceOption
import com.jarvis.assistant.speech.farfield.CaptureStartupError
import com.jarvis.assistant.speech.farfield.CaptureStartupErrorKind
import com.jarvis.assistant.speech.farfield.FarFieldSettings
import com.jarvis.assistant.speech.farfield.HeadsetMicPreference
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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
 * - Prefers configured [AudioInputSourceOption] (default VOICE_RECOGNITION) with safe fallback.
 * - Optional preferred microphone device routing + actual `routedDevice` reporting.
 * - Per-session [AudioEffectsController] (NoiseSuppressor / AGC) safely released in `finally`.
 * - Strictly one active session at a time via atomic guard.
 * - Runs blocking reads on a dedicated background thread (never blocks main thread).
 * - Automatically stops at [AudioCaptureConfiguration.maxDurationMs] (15 seconds).
 * - Discards cancelled audio cleanly and releases hardware immediately.
 */
class AndroidAudioCaptureController(
    private val permissionManager: MicrophonePermissionManager,
    private val config: AudioCaptureConfiguration = AudioCaptureConfiguration(),
    private val farFieldSettingsProvider: () -> FarFieldSettings = { FarFieldSettings.STABLE_DEFAULT },
    private val preferredInputDeviceProvider: (HeadsetMicPreference) -> AudioDeviceInfo? = { null },
    private val audioEffectsFactory: () -> AudioEffectsController = { AndroidAudioEffectsController() },
) : AudioCaptureController {

    private val _snapshot = MutableStateFlow(AudioCaptureSnapshot(maxDurationMs = config.maxDurationMs))
    override val snapshot: StateFlow<AudioCaptureSnapshot> = _snapshot.asStateFlow()

    private val activeSession = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val sessionToken = AtomicLong(0L)

    @Volatile
    private var captureThread: Thread? = null

    @Volatile
    private var activeAudioRecord: AudioRecord? = null

    @Volatile
    private var activeEffectsController: AudioEffectsController? = null

    override val isRecording: Boolean get() = activeSession.get()

    override fun startCapture(
        onAudioChunk: (data: ByteArray, length: Int) -> Unit,
        onCompleted: (AudioCaptureResult) -> Unit,
    ): Boolean {
        if (!permissionManager.isGranted()) {
            val startupError = CaptureStartupError(
                kind = CaptureStartupErrorKind.PERMISSION_UNAVAILABLE,
                message = "Microphone permission is required before recording.",
            )
            _snapshot.value = AudioCaptureSnapshot(
                state = AudioRecordingState.ERROR,
                maxDurationMs = config.maxDurationMs,
                lastCaptureStartupError = startupError,
            )
            onCompleted(
                AudioCaptureResult.Failed(
                    error = SpeechRecognitionError(
                        code = SpeechErrorCode.PERMISSION_DENIED,
                        message = startupError.message,
                    ),
                    startupError = startupError,
                ),
            )
            return false
        }

        if (!activeSession.compareAndSet(false, true)) {
            return false
        }

        val myToken = sessionToken.incrementAndGet()
        stopRequested.set(false)
        cancelRequested.set(false)
        _snapshot.value = AudioCaptureSnapshot(
            state = AudioRecordingState.STARTING,
            maxDurationMs = config.maxDurationMs,
            lastCaptureStartupError = null,
        )

        val thread = Thread(
            { runCaptureLoop(myToken = myToken, onAudioChunk = onAudioChunk, onCompleted = onCompleted) },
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
        val effects = activeEffectsController
        if (effects != null) {
            try {
                effects.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
        val rec = activeAudioRecord
        if (rec != null) {
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
        try {
            captureThread?.interrupt()
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }

    @SuppressLint("MissingPermission")
    private fun runCaptureLoop(
        myToken: Long,
        onAudioChunk: (data: ByteArray, length: Int) -> Unit,
        onCompleted: (AudioCaptureResult) -> Unit,
    ) {
        var audioRecord: AudioRecord? = null
        var effectsController: AudioEffectsController? = null
        val settings = farFieldSettingsProvider()
        val policy = settings.resolveCapturePolicy()
        var sourceUsed = settings.inputSource.androidSource
        val startMs = SystemClock.elapsedRealtime()
        var totalBytesRead = 0L
        var reachedMaxDuration = false
        var sawNonSilentChunk = false
        var minBuffer = 0
        var bufferSize = 0
        var lastTelemetry = AudioCaptureTelemetry(
            sampleRateHz = config.sampleRateHz,
            preferredDeviceRequested = settings.headsetMicPreference.displayLabel,
        )

        fun isStale(): Boolean = sessionToken.get() != myToken

        try {
            if (cancelRequested.get() || stopRequested.get() || isStale()) {
                finishWithError(
                    code = SpeechErrorCode.CANCELLED,
                    message = "Capture cancelled before startup completed.",
                    startupErrorKind = CaptureStartupErrorKind.CANCELLED_BEFORE_START,
                    onCompleted = onCompleted,
                )
                return
            }

            minBuffer = AudioRecord.getMinBufferSize(
                config.sampleRateHz,
                config.channelConfig,
                config.audioFormat,
            )
            if (minBuffer == AudioRecord.ERROR || minBuffer == AudioRecord.ERROR_BAD_VALUE || minBuffer <= 0) {
                finishWithError(
                    code = SpeechErrorCode.AUDIO_INIT_FAILED,
                    message = "This device does not support 16 kHz mono PCM 16-bit audio capture (code $minBuffer).",
                    startupErrorKind = CaptureStartupErrorKind.INVALID_CONFIGURATION,
                    onCompleted = onCompleted,
                )
                return
            }

            bufferSize = config.computeBufferSizeBytes(minBuffer)
            val bufferDurationMs = AudioCaptureTelemetry.bufferBytesToMs(bufferSize, config.sampleRateHz)
            lastTelemetry = lastTelemetry.copy(
                minBufferSizeBytes = minBuffer,
                configuredBufferSizeBytes = bufferSize,
                configuredBufferDurationMs = bufferDurationMs,
            )

            val sourceCandidates = buildList {
                if (settings.inputSource != AudioInputSourceOption.VOICE_RECOGNITION) {
                    addAll(settings.inputSource.sourceChainWithFallback())
                } else {
                    add(config.preferredAudioSource)
                    add(config.fallbackAudioSource)
                }
            }.distinct()

            if (cancelRequested.get() || stopRequested.get() || isStale()) {
                finishWithError(
                    code = SpeechErrorCode.CANCELLED,
                    message = "Capture cancelled before AudioRecord initialization.",
                    startupErrorKind = CaptureStartupErrorKind.CANCELLED_BEFORE_START,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            }

            val created = createAudioRecordWithFallback(bufferSize, sourceCandidates)
            if (created == null) {
                finishWithError(
                    code = SpeechErrorCode.AUDIO_INIT_FAILED,
                    message = "Unable to initialize AudioRecord. The microphone or requested audio source may be unavailable.",
                    startupErrorKind = CaptureStartupErrorKind.AUDIO_RECORD_INIT_FAILED,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            }
            audioRecord = created.first
            activeAudioRecord = audioRecord
            sourceUsed = created.second

            val preferredDevice = try {
                preferredInputDeviceProvider(settings.headsetMicPreference)
            } catch (_: Throwable) {
                null
            }
            if (settings.headsetMicPreference == HeadsetMicPreference.HEADSET_MICROPHONE && preferredDevice == null) {
                // Report honestly that requested headset mic route was unavailable; Android picks system default.
                lastTelemetry = lastTelemetry.copy(
                    preferredDeviceRequested = "${settings.headsetMicPreference.displayLabel} (unavailable)",
                )
            }
            if (preferredDevice != null) {
                try {
                    audioRecord.setPreferredDevice(preferredDevice)
                } catch (_: Throwable) {
                    // Best-effort routing preference; always query actual routedDevice below.
                }
            }

            var effectsStatus = AudioEffectsStatus()
            if (policy.requestNoiseSuppressor || policy.requestAutomaticGainControl) {
                effectsController = audioEffectsFactory()
                activeEffectsController = effectsController
                effectsStatus = try {
                    effectsController.attach(
                        audioSessionId = audioRecord.audioSessionId,
                        audioSource = sourceUsed,
                        requestNoiseSuppressor = policy.requestNoiseSuppressor,
                        requestAutomaticGainControl = policy.requestAutomaticGainControl,
                    )
                } catch (_: Throwable) {
                    AudioEffectsStatus(statusSummary = "DSP: Unavailable")
                }
            }

            if (cancelRequested.get() || stopRequested.get() || isStale()) {
                finishWithError(
                    code = SpeechErrorCode.CANCELLED,
                    message = "Capture cancelled before AudioRecord.startRecording().",
                    startupErrorKind = CaptureStartupErrorKind.CANCELLED_BEFORE_START,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            }

            if ((SystemClock.elapsedRealtime() - startMs) >= STARTUP_TIMEOUT_MS) {
                finishWithError(
                    code = SpeechErrorCode.AUDIO_INIT_FAILED,
                    message = "Microphone startup timed out before recording began.",
                    startupErrorKind = CaptureStartupErrorKind.STARTUP_TIMEOUT,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            }

            try {
                audioRecord.startRecording()
            } catch (e: SecurityException) {
                finishWithError(
                    code = SpeechErrorCode.PERMISSION_DENIED,
                    message = "Microphone permission was revoked before recording started.",
                    startupErrorKind = CaptureStartupErrorKind.PERMISSION_UNAVAILABLE,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            } catch (e: IllegalStateException) {
                finishWithError(
                    code = SpeechErrorCode.AUDIO_IN_USE,
                    message = "Microphone could not start. Another app may be using it.",
                    startupErrorKind = CaptureStartupErrorKind.FAILED_TO_ENTER_RECORDING,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            }

            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                finishWithError(
                    code = SpeechErrorCode.AUDIO_IN_USE,
                    message = "Microphone failed to enter recording state (check privacy toggle or other apps).",
                    startupErrorKind = CaptureStartupErrorKind.FAILED_TO_ENTER_RECORDING,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            }

            if (cancelRequested.get() || stopRequested.get() || isStale()) {
                finishWithError(
                    code = SpeechErrorCode.CANCELLED,
                    message = "Capture cancelled right after startup.",
                    startupErrorKind = CaptureStartupErrorKind.CANCELLED_BEFORE_START,
                    telemetry = lastTelemetry,
                    onCompleted = onCompleted,
                )
                return
            }

            val routedInfo = try {
                audioRecord.routedDevice
            } catch (_: Throwable) {
                null
            }
            val routedName = routedInfo?.productName?.toString()?.takeIf { it.isNotBlank() } ?: "System Default"
            val routedType = describeInputDeviceType(routedInfo)

            val endpointDetector = AdaptiveSpeechEndpointDetector(policy, initialSessionStartMs = 0L)
            lastTelemetry = AudioCaptureTelemetry(
                sampleRateHz = config.sampleRateHz,
                activeAudioSource = sourceUsed,
                activeSourceLabel = AudioInputSourceOption.labelForAndroidSource(sourceUsed),
                routedInputDeviceName = routedName,
                routedInputDeviceType = routedType,
                preferredDeviceRequested = preferredDevice?.productName?.toString()?.takeIf { it.isNotBlank() }
                    ?: lastTelemetry.preferredDeviceRequested,
                audioEffectsStatus = effectsStatus,
                activeSpeechThresholdRms = policy.fixedSilenceThresholdRms,
                minBufferSizeBytes = minBuffer,
                configuredBufferSizeBytes = bufferSize,
                configuredBufferDurationMs = bufferDurationMs,
            )

            _snapshot.value = AudioCaptureSnapshot(
                state = AudioRecordingState.RECORDING,
                elapsedMs = 0L,
                maxDurationMs = config.maxDurationMs,
                audioLevel = 0f,
                activeAudioSource = sourceUsed,
                telemetry = lastTelemetry,
                lastCaptureStartupError = null,
            )

            val chunkBuffer = ByteArray(config.chunkSizeBytes)
            val sessionStart = SystemClock.elapsedRealtime()
            endpointDetector.reset(sessionStart)

            var peakObserved = 0
            var clippingObserved = false
            var maxRmsObserved = 0f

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
                        val updatedElapsed = SystemClock.elapsedRealtime() - sessionStart
                        val analysis = endpointDetector.processChunk(chunkBuffer, read, SystemClock.elapsedRealtime())
                        val legacyNormalized = if (settings.profile == com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile.STABLE &&
                            !settings.adaptiveVadEnabled
                        ) {
                            computeNormalizedRms(chunkBuffer, read)
                        } else {
                            analysis.normalizedLevel
                        }
                        if (analysis.peakAmplitude > peakObserved) {
                            peakObserved = analysis.peakAmplitude
                        }
                        if (analysis.clippingDetected) {
                            clippingObserved = true
                        }
                        if (analysis.rms > maxRmsObserved) {
                            maxRmsObserved = analysis.rms
                        }
                        if (legacyNormalized > 0.02f || analysis.isSpeechActive) {
                            sawNonSilentChunk = true
                        }
                        if (!cancelRequested.get()) {
                            onAudioChunk(chunkBuffer, read)
                        }

                        lastTelemetry = lastTelemetry.copy(
                            inputRms = analysis.rms,
                            normalizedLevel = legacyNormalized,
                            peakAmplitude = analysis.peakAmplitude,
                            ambientNoiseRms = analysis.ambientNoiseRms,
                            activeSpeechThresholdRms = analysis.activeThresholdRms,
                            clippingDetected = analysis.clippingDetected,
                        )

                        _snapshot.value = AudioCaptureSnapshot(
                            state = AudioRecordingState.RECORDING,
                            elapsedMs = updatedElapsed.coerceAtMost(config.maxDurationMs),
                            maxDurationMs = config.maxDurationMs,
                            audioLevel = legacyNormalized,
                            activeAudioSource = sourceUsed,
                            silenceWarning = !sawNonSilentChunk && updatedElapsed >= 2_500L,
                            telemetry = lastTelemetry,
                        )
                    }
                    read == AudioRecord.ERROR_INVALID_OPERATION ||
                        read == AudioRecord.ERROR_BAD_VALUE ||
                        read == AudioRecord.ERROR_DEAD_OBJECT ||
                        read == AudioRecord.ERROR -> {
                        if (!stopRequested.get()) {
                            finishWithError(
                                code = SpeechErrorCode.AUDIO_HARDWARE_ERROR,
                                message = "Microphone read interrupted (code $read). Recording stopped safely.",
                                startupErrorKind = null,
                                telemetry = lastTelemetry,
                                onCompleted = onCompleted,
                            )
                            return
                        }
                        break
                    }
                }
            }

            val totalDuration = (SystemClock.elapsedRealtime() - sessionStart).coerceAtMost(config.maxDurationMs)
            val finalTelemetry = lastTelemetry.copy(
                inputRms = maxRmsObserved,
                peakAmplitude = peakObserved,
                clippingDetected = clippingObserved,
            )
            if (!isStale()) {
                _snapshot.value = AudioCaptureSnapshot(
                    state = AudioRecordingState.STOPPING,
                    elapsedMs = totalDuration,
                    maxDurationMs = config.maxDurationMs,
                    audioLevel = 0f,
                    activeAudioSource = sourceUsed,
                    telemetry = finalTelemetry,
                    lastCaptureStartupError = null,
                )
            }

            if (cancelRequested.get()) {
                onCompleted(AudioCaptureResult.Cancelled(totalDuration))
            } else {
                onCompleted(
                    AudioCaptureResult.Completed(
                        durationMs = totalDuration,
                        reachedMaxDuration = reachedMaxDuration,
                        audioSourceUsed = sourceUsed,
                        totalBytesRead = totalBytesRead,
                        telemetry = finalTelemetry,
                    ),
                )
            }
        } catch (e: SecurityException) {
            finishWithError(
                code = SpeechErrorCode.PERMISSION_DENIED,
                message = "Microphone permission was denied or revoked during capture.",
                startupErrorKind = CaptureStartupErrorKind.PERMISSION_UNAVAILABLE,
                telemetry = lastTelemetry,
                onCompleted = onCompleted,
            )
        } catch (t: Throwable) {
            finishWithError(
                code = SpeechErrorCode.AUDIO_HARDWARE_ERROR,
                message = t.message ?: "Unexpected audio capture error.",
                startupErrorKind = null,
                telemetry = lastTelemetry,
                onCompleted = onCompleted,
            )
        } finally {
            try {
                effectsController?.release()
            } catch (_: Throwable) {
                // Safe cleanup
            }
            if (activeEffectsController === effectsController) {
                activeEffectsController = null
            }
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
            if (activeAudioRecord === audioRecord) {
                activeAudioRecord = null
            }
            if (sessionToken.get() == myToken) {
                captureThread = null
                activeSession.set(false)
                if (_snapshot.value.state != AudioRecordingState.ERROR) {
                    _snapshot.value = AudioCaptureSnapshot(
                        state = AudioRecordingState.IDLE,
                        elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtMost(config.maxDurationMs),
                        maxDurationMs = config.maxDurationMs,
                        audioLevel = 0f,
                        activeAudioSource = null,
                        telemetry = lastTelemetry.copy(inputRms = 0f, normalizedLevel = 0f),
                        lastCaptureStartupError = _snapshot.value.lastCaptureStartupError,
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(
        bufferSize: Int,
        sources: List<Int>,
    ): Pair<AudioRecord, Int>? {
        for (source in sources.distinct()) {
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
        startupErrorKind: CaptureStartupErrorKind? = null,
        telemetry: AudioCaptureTelemetry = _snapshot.value.telemetry,
        onCompleted: (AudioCaptureResult) -> Unit,
    ) {
        val startupError = startupErrorKind?.let { CaptureStartupError(kind = it, message = message) }
        _snapshot.value = AudioCaptureSnapshot(
            state = AudioRecordingState.ERROR,
            maxDurationMs = config.maxDurationMs,
            audioLevel = 0f,
            telemetry = telemetry,
            lastCaptureStartupError = startupError,
        )
        onCompleted(
            AudioCaptureResult.Failed(
                error = SpeechRecognitionError(code = code, message = message),
                startupError = startupError,
            ),
        )
    }

    companion object {
        const val STARTUP_TIMEOUT_MS = 5_000L

        fun describeInputDeviceType(device: AudioDeviceInfo?): String = when (device?.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in Mic"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Headset"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB Audio"
            null -> "Unknown"
            else -> "Device(${device.type})"
        }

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

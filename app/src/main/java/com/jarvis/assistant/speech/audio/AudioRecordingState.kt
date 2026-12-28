package com.jarvis.assistant.speech.audio

import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.CaptureStartupError

enum class AudioRecordingState {
    IDLE,
    STARTING,
    RECORDING,
    STOPPING,
    ERROR,
}

/**
 * Live telemetry derived strictly from actual captured PCM samples (never simulated).
 */
data class AudioCaptureSnapshot(
    val state: AudioRecordingState = AudioRecordingState.IDLE,
    val elapsedMs: Long = 0L,
    val maxDurationMs: Long = AudioCaptureConfiguration.MAX_RECORDING_DURATION_MS,
    val audioLevel: Float = 0f,
    val activeAudioSource: Int? = null,
    val silenceWarning: Boolean = false,
    val telemetry: AudioCaptureTelemetry = AudioCaptureTelemetry(),
    val lastCaptureStartupError: CaptureStartupError? = null,
)

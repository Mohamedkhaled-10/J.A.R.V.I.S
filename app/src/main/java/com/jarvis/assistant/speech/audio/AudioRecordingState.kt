package com.jarvis.assistant.speech.audio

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
)

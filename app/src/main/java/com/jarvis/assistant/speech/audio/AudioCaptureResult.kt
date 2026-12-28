package com.jarvis.assistant.speech.audio

import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.CaptureStartupError
import com.jarvis.assistant.speech.model.SpeechRecognitionError

sealed interface AudioCaptureResult {
    data class Completed(
        val durationMs: Long,
        val reachedMaxDuration: Boolean,
        val audioSourceUsed: Int,
        val totalBytesRead: Long,
        val telemetry: AudioCaptureTelemetry = AudioCaptureTelemetry(),
    ) : AudioCaptureResult

    data class Cancelled(val durationMs: Long) : AudioCaptureResult

    data class Failed(
        val error: SpeechRecognitionError,
        val startupError: CaptureStartupError? = null,
    ) : AudioCaptureResult
}

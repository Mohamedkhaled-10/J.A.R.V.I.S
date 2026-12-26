package com.jarvis.assistant.speech.audio

import com.jarvis.assistant.speech.model.SpeechRecognitionError

sealed interface AudioCaptureResult {
    data class Completed(
        val durationMs: Long,
        val reachedMaxDuration: Boolean,
        val audioSourceUsed: Int,
        val totalBytesRead: Long,
    ) : AudioCaptureResult

    data class Cancelled(val durationMs: Long) : AudioCaptureResult

    data class Failed(val error: SpeechRecognitionError) : AudioCaptureResult
}

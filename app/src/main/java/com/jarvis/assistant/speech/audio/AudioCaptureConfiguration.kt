package com.jarvis.assistant.speech.audio

import android.media.AudioFormat
import android.media.MediaRecorder

/**
 * Audio capture configuration tuned for offline Vosk English speech recognition.
 * - 16 kHz sample rate
 * - Mono channel
 * - PCM 16-bit encoding
 * - Foreground push-to-talk capped at 15 seconds
 */
data class AudioCaptureConfiguration(
    val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    val channelConfig: Int = AudioFormat.CHANNEL_IN_MONO,
    val audioFormat: Int = AudioFormat.ENCODING_PCM_16BIT,
    val maxDurationMs: Long = MAX_RECORDING_DURATION_MS,
    val bufferMultiplier: Int = 2,
    val preferredAudioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION,
    val fallbackAudioSource: Int = MediaRecorder.AudioSource.MIC,
    val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
) {
    /**
     * Ensures capture buffer is strictly larger than the platform minimum buffer size.
     */
    fun computeBufferSizeBytes(minBufferSizeBytes: Int): Int {
        val safeMin = minBufferSizeBytes.coerceAtLeast(chunkSizeBytes)
        return (safeMin * bufferMultiplier).coerceAtLeast(safeMin + chunkSizeBytes)
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 16_000
        const val MAX_RECORDING_DURATION_MS = 15_000L
        const val DEFAULT_CHUNK_SIZE_BYTES = 4_096
    }
}

package com.jarvis.assistant.speech.farfield

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class AudioChunkAnalysis(
    val rms: Float,
    val normalizedLevel: Float,
    val peakAmplitude: Int,
    val clippingDetected: Boolean,
    val ambientNoiseRms: Float,
    val activeThresholdRms: Float,
    val isSpeechActive: Boolean,
    val isSilenceEndpointReached: Boolean,
    val heardSpeech: Boolean,
)

/**
 * Stateful PCM 16-bit LE analyzer and adaptive endpoint/VAD detector.
 *
 * - Never writes PCM data to disk or network.
 * - Tracks real peak amplitude & clipping (`peak >= 32_760`).
 * - Smoothly estimates ambient background noise floor without letting loud speech pull it up.
 * - Extends trailing-word protection via [FarFieldCapturePolicy.trailingWordHangoverMs]
 *   so far-field phrase endings are not cut off prematurely.
 */
class AdaptiveSpeechEndpointDetector(
    private val policy: FarFieldCapturePolicy,
    initialSessionStartMs: Long = 0L,
) {
    private var sessionStartMs: Long = initialSessionStartMs
    private var lastVoiceActivityMs: Long = initialSessionStartMs
    private var ambientNoiseFloorRms: Float = 0.003f
    private var floorInitialized: Boolean = false
    private var heardSpeech: Boolean = false
    private var anyClippingSeen: Boolean = false
    private var chunkCount: Int = 0

    fun reset(nowMs: Long) {
        sessionStartMs = nowMs
        lastVoiceActivityMs = nowMs
        ambientNoiseFloorRms = 0.003f
        floorInitialized = false
        heardSpeech = false
        anyClippingSeen = false
        chunkCount = 0
    }

    fun markTranscriptActivity(nowMs: Long) {
        heardSpeech = true
        lastVoiceActivityMs = max(lastVoiceActivityMs, nowMs)
    }

    fun processChunk(
        pcmBytes: ByteArray,
        length: Int,
        nowMs: Long,
    ): AudioChunkAnalysis {
        if (sessionStartMs == 0L) {
            sessionStartMs = nowMs
            lastVoiceActivityMs = nowMs
        }

        val metrics = computeChunkMetrics(pcmBytes, length)
        if (metrics.clipping) {
            anyClippingSeen = true
        }
        chunkCount++

        if (!floorInitialized) {
            ambientNoiseFloorRms = metrics.rms.coerceIn(0.0005f, policy.maxAdaptiveThresholdRms)
            floorInitialized = true
        } else {
            // Update noise floor primarily from quieter frames so speech doesn't inflate it.
            val updateCeiling = ambientNoiseFloorRms * 1.45f
            val alpha = when {
                chunkCount <= 4 -> 0.30f
                metrics.rms <= updateCeiling -> 0.14f
                !heardSpeech && metrics.rms < policy.minAdaptiveThresholdRms -> 0.08f
                else -> 0.015f
            }
            ambientNoiseFloorRms = ((1f - alpha) * ambientNoiseFloorRms + alpha * metrics.rms)
                .coerceIn(0.0005f, policy.maxAdaptiveThresholdRms)
        }

        val activeThreshold = if (policy.useAdaptiveVad) {
            (ambientNoiseFloorRms * policy.adaptiveNoiseMultiplier)
                .coerceIn(policy.minAdaptiveThresholdRms, policy.maxAdaptiveThresholdRms)
        } else {
            policy.fixedSilenceThresholdRms
        }

        val speechFrame = metrics.rms >= activeThreshold
        if (speechFrame) {
            heardSpeech = true
            lastVoiceActivityMs = nowMs
        }

        val normalizedLevel = if (metrics.rms < 0.0015f) {
            0f
        } else {
            val gain = when (policy.profile) {
                VoiceRecognitionProfile.STABLE -> 4.5f
                VoiceRecognitionProfile.CLEAR_SPEECH -> 5.5f
                VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL -> 7.0f
            }
            (metrics.rms * gain).coerceIn(0f, 1f)
        }

        val silentDurationMs = (nowMs - lastVoiceActivityMs).coerceAtLeast(0L)
        val effectiveSilenceWindowMs = policy.silenceAfterSpeechMs + policy.trailingWordHangoverMs
        val endpointReached = heardSpeech && silentDurationMs >= effectiveSilenceWindowMs

        return AudioChunkAnalysis(
            rms = metrics.rms,
            normalizedLevel = normalizedLevel,
            peakAmplitude = metrics.peakAmplitude,
            clippingDetected = anyClippingSeen || metrics.clipping,
            ambientNoiseRms = ambientNoiseFloorRms,
            activeThresholdRms = activeThreshold,
            isSpeechActive = speechFrame,
            isSilenceEndpointReached = endpointReached,
            heardSpeech = heardSpeech,
        )
    }

    data class RawChunkMetrics(
        val rms: Float,
        val peakAmplitude: Int,
        val clipping: Boolean,
    )

    companion object {
        private const val CLIPPING_THRESHOLD_SAMPLE = 32_760

        fun computeChunkMetrics(bytes: ByteArray, length: Int): RawChunkMetrics {
            val sampleCount = length / 2
            if (sampleCount <= 0) return RawChunkMetrics(0f, 0, false)
            var sumSq = 0.0
            var peak = 0
            var i = 0
            while (i + 1 < length) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toInt()
                val absSample = abs(sample)
                if (absSample > peak) peak = absSample
                val norm = sample.toDouble() / 32768.0
                sumSq += norm * norm
                i += 2
            }
            val rms = sqrt(sumSq / sampleCount).toFloat()
            val boundedPeak = min(peak, 32_768)
            return RawChunkMetrics(
                rms = rms,
                peakAmplitude = boundedPeak,
                clipping = boundedPeak >= CLIPPING_THRESHOLD_SAMPLE,
            )
        }
    }
}

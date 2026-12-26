package com.jarvis.assistant.wakeword.diagnostic

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure-Kotlin PCM 16-bit frame assembler that accumulates partial `AudioRecord.read(...)`
 * chunks until complete [frameSizeSamples] (1280-sample) frames are ready.
 *
 * Guarantees no partial reads are silently dropped during active recording.
 */
class PcmFrameAccumulator(
    val frameSizeSamples: Int = AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES,
) {
    init {
        require(frameSizeSamples > 0) { "frameSizeSamples must be positive." }
    }

    private val pending = ShortArray(frameSizeSamples)
    private var pendingCount: Int = 0

    var totalSamplesReceived: Long = 0L
        private set
    var partialReadCount: Long = 0L
        private set
    var completeFramesEmitted: Long = 0L
        private set
    var discardedTrailingSamples: Long = 0L
        private set

    fun bufferedSampleCount(): Int = pendingCount

    /**
     * Appends [count] samples from [source] and emits zero or more complete [frameSizeSamples] frames.
     */
    fun append(source: ShortArray, count: Int): List<ShortArray> {
        if (count <= 0) return emptyList()
        val safeCount = count.coerceAtMost(source.size)
        totalSamplesReceived += safeCount
        if (safeCount < frameSizeSamples) {
            partialReadCount++
        }

        val emitted = mutableListOf<ShortArray>()
        var offset = 0
        while (offset < safeCount) {
            val needed = frameSizeSamples - pendingCount
            val available = safeCount - offset
            val toCopy = minOf(needed, available)
            System.arraycopy(source, offset, pending, pendingCount, toCopy)
            pendingCount += toCopy
            offset += toCopy

            if (pendingCount == frameSizeSamples) {
                emitted.add(pending.copyOf())
                completeFramesEmitted++
                pendingCount = 0
            }
        }
        return emitted
    }

    /**
     * Called when recording stops. Explicitly reports any incomplete trailing samples that
     * could not form a full frame instead of dropping them silently.
     */
    fun flushTrailingOnStop(): Int {
        val trailing = pendingCount
        if (trailing > 0) {
            discardedTrailingSamples += trailing
            pendingCount = 0
        }
        return trailing
    }

    fun reset() {
        pendingCount = 0
        totalSamplesReceived = 0L
        partialReadCount = 0L
        completeFramesEmitted = 0L
        discardedTrailingSamples = 0L
    }

    companion object {
        const val SILENCE_RMS_THRESHOLD = 0.002f

        /**
         * Computes real normalized RMS and peak amplitude from signed PCM16 samples in [-32768, 32767].
         * Returns exact `(0f, 0f)` for empty or all-zero input.
         */
        fun computeRmsAndPeak(samples: ShortArray, count: Int = samples.size): Pair<Float, Float> {
            val safeCount = count.coerceAtMost(samples.size)
            if (safeCount <= 0) return 0f to 0f
            var sumSquares = 0.0
            var peakAbs = 0
            for (i in 0 until safeCount) {
                val raw = samples[i].toInt()
                val absVal = abs(raw)
                if (absVal > peakAbs) peakAbs = absVal
                val norm = raw / 32768.0
                sumSquares += norm * norm
            }
            val rms = sqrt(sumSquares / safeCount).toFloat()
            val peak = (peakAbs / 32768f).coerceIn(0f, 1f)
            return rms to peak
        }
    }
}

package com.jarvis.assistant.speech.farfield

import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor

/**
 * Abstraction for per-session Android hardware/platform AudioEffects (NoiseSuppressor, AGC)
 * attached to an AudioRecord session ID. Always releases native effects in [release].
 */
interface AudioEffectsController : AutoCloseable {
    fun attach(
        audioSessionId: Int,
        audioSource: Int,
        requestNoiseSuppressor: Boolean,
        requestAutomaticGainControl: Boolean,
    ): AudioEffectsStatus

    fun release()

    override fun close() {
        release()
    }
}

class AndroidAudioEffectsController(
    private val isNsAvailableFn: () -> Boolean = {
        try {
            NoiseSuppressor.isAvailable()
        } catch (_: Throwable) {
            false
        }
    },
    private val isAgcAvailableFn: () -> Boolean = {
        try {
            AutomaticGainControl.isAvailable()
        } catch (_: Throwable) {
            false
        }
    },
) : AudioEffectsController {

    private var noiseSuppressor: NoiseSuppressor? = null
    private var automaticGainControl: AutomaticGainControl? = null

    @Synchronized
    override fun attach(
        audioSessionId: Int,
        audioSource: Int,
        requestNoiseSuppressor: Boolean,
        requestAutomaticGainControl: Boolean,
    ): AudioEffectsStatus {
        release()

        val nsAvail = isNsAvailableFn()
        val agcAvail = isAgcAvailableFn()
        val avoidDoubleNs = requestNoiseSuppressor && shouldAvoidDoubleProcessingNs(audioSource)
        val avoidDoubleAgc = requestAutomaticGainControl && shouldAvoidDoubleProcessingAgc(audioSource)

        var nsControl = false
        var nsEnabled = false
        if (requestNoiseSuppressor && nsAvail && !avoidDoubleNs && audioSessionId > 0) {
            try {
                val created = NoiseSuppressor.create(audioSessionId)
                if (created != null) {
                    noiseSuppressor = created
                    created.enabled = true
                    nsControl = created.hasControl()
                    nsEnabled = created.enabled
                }
            } catch (_: Throwable) {
                noiseSuppressor?.release()
                noiseSuppressor = null
            }
        }

        var agcControl = false
        var agcEnabled = false
        if (requestAutomaticGainControl && agcAvail && !avoidDoubleAgc && audioSessionId > 0) {
            try {
                val created = AutomaticGainControl.create(audioSessionId)
                if (created != null) {
                    automaticGainControl = created
                    created.enabled = true
                    agcControl = created.hasControl()
                    agcEnabled = created.enabled
                }
            } catch (_: Throwable) {
                automaticGainControl?.release()
                automaticGainControl = null
            }
        }

        val doubleProcessingAvoided = avoidDoubleNs || avoidDoubleAgc
        val summary = buildSummary(
            nsRequested = requestNoiseSuppressor,
            nsEnabled = nsEnabled,
            nsAvailable = nsAvail,
            agcRequested = requestAutomaticGainControl,
            agcEnabled = agcEnabled,
            agcAvailable = agcAvail,
            doubleProcessingAvoided = doubleProcessingAvoided,
        )

        return AudioEffectsStatus(
            noiseSuppressorAvailable = nsAvail,
            noiseSuppressorRequested = requestNoiseSuppressor,
            noiseSuppressorHasControl = nsControl,
            noiseSuppressorEnabled = nsEnabled,
            automaticGainControlAvailable = agcAvail,
            automaticGainControlRequested = requestAutomaticGainControl,
            automaticGainControlHasControl = agcControl,
            automaticGainControlEnabled = agcEnabled,
            doubleProcessingAvoided = doubleProcessingAvoided,
            statusSummary = summary,
        )
    }

    @Synchronized
    override fun release() {
        try {
            noiseSuppressor?.release()
        } catch (_: Throwable) {
            // Safe cleanup
        } finally {
            noiseSuppressor = null
        }

        try {
            automaticGainControl?.release()
        } catch (_: Throwable) {
            // Safe cleanup
        } finally {
            automaticGainControl = null
        }
    }

    companion object {
        /**
         * Avoid stacking extra NoiseSuppressor on VOICE_COMMUNICATION where Android HAL already
         * applies aggressive voice-call AEC + NS + AGC.
         */
        fun shouldAvoidDoubleProcessingNs(audioSource: Int): Boolean =
            audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION

        fun shouldAvoidDoubleProcessingAgc(audioSource: Int): Boolean =
            audioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION

        fun buildSummary(
            nsRequested: Boolean,
            nsEnabled: Boolean,
            nsAvailable: Boolean,
            agcRequested: Boolean,
            agcEnabled: Boolean,
            agcAvailable: Boolean,
            doubleProcessingAvoided: Boolean,
        ): String {
            if (!nsRequested && !agcRequested) return "DSP: Off"
            val parts = mutableListOf<String>()
            if (nsRequested) {
                parts += when {
                    nsEnabled -> "NS:ON"
                    !nsAvailable -> "NS:UNSUPPORTED"
                    doubleProcessingAvoided -> "NS:SKIPPED(HAL)"
                    else -> "NS:OFF"
                }
            }
            if (agcRequested) {
                parts += when {
                    agcEnabled -> "AGC:ON"
                    !agcAvailable -> "AGC:UNSUPPORTED"
                    doubleProcessingAvoided -> "AGC:SKIPPED(HAL)"
                    else -> "AGC:OFF"
                }
            }
            return parts.joinToString(" • ")
        }
    }
}

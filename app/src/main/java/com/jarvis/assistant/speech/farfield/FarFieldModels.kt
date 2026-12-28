package com.jarvis.assistant.speech.farfield

import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import com.jarvis.assistant.core.common.AppConstants
import java.util.Locale

enum class VoiceRecognitionProfile(
    val displayLabel: String,
    val description: String,
) {
    STABLE(
        displayLabel = "Stable Default",
        description = "Baseline VOICE_RECOGNITION + MIC fallback, fixed silence threshold, zero extra DSP.",
    ),
    CLEAR_SPEECH(
        displayLabel = "Clear Speech",
        description = "Adaptive ambient floor + gentle trailing-word protection and optional Noise Suppressor.",
    ),
    FAR_FIELD_EXPERIMENTAL(
        displayLabel = "Far-Field Experimental",
        description = "Higher sensitivity for 1m–3m speech: adaptive floor, AGC & Noise Suppressor (where supported), extended trailing margin.",
    ),
}

enum class AudioInputSourceOption(
    val displayLabel: String,
    val androidSource: Int,
) {
    VOICE_RECOGNITION("Voice Recognition", MediaRecorder.AudioSource.VOICE_RECOGNITION),
    MIC("Default Microphone (MIC)", MediaRecorder.AudioSource.MIC),
    VOICE_COMMUNICATION("Voice Communication", MediaRecorder.AudioSource.VOICE_COMMUNICATION),
    UNPROCESSED("Unprocessed (RAW)", MediaRecorder.AudioSource.UNPROCESSED),
    ;

    fun isSupportedOnDevice(context: Context): Boolean {
        if (this != UNPROCESSED) return true
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        } else {
            false
        }
    }

    fun sourceChainWithFallback(): List<Int> = when (this) {
        VOICE_RECOGNITION -> listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        MIC -> listOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
        )
        VOICE_COMMUNICATION -> listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        UNPROCESSED -> listOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
    }

    companion object {
        fun labelForAndroidSource(source: Int?): String = when (source) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.MIC -> "MIC"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
            MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
            null -> "NONE"
            else -> "SOURCE_$source"
        }
    }
}

enum class HeadsetMicPreference(val displayLabel: String) {
    AUTO("Auto (System Route)"),
    PHONE_MICROPHONE("Phone Microphone"),
    HEADSET_MICROPHONE("Headset Microphone"),
}

enum class SpeechModelTier(
    val modelId: String,
    val displayName: String,
) {
    STANDARD(
        modelId = AppConstants.VOICE_MODEL_ID,
        displayName = "Standard (${AppConstants.VOICE_MODEL_ID})",
    ),
    HIGH_ACCURACY(
        modelId = "vosk-model-en-us-0.22-lgraph",
        displayName = "High Accuracy (vosk-model-en-us-0.22-lgraph)",
    ),
}

data class AvailableSpeechModelInfo(
    val tier: SpeechModelTier,
    val modelId: String,
    val displayName: String,
    val isAvailableLocally: Boolean,
    val isActive: Boolean,
    val statusNote: String,
)

data class FarFieldCapturePolicy(
    val profile: VoiceRecognitionProfile,
    val useAdaptiveVad: Boolean,
    val fixedSilenceThresholdRms: Float,
    val minAdaptiveThresholdRms: Float,
    val maxAdaptiveThresholdRms: Float,
    val adaptiveNoiseMultiplier: Float,
    val silenceAfterSpeechMs: Long,
    val initialNoSpeechTimeoutMs: Long,
    val trailingWordHangoverMs: Long,
    val maxAlternatives: Int,
    val requestNoiseSuppressor: Boolean,
    val requestAutomaticGainControl: Boolean,
)

data class FarFieldSettings(
    val profile: VoiceRecognitionProfile = VoiceRecognitionProfile.STABLE,
    val inputSource: AudioInputSourceOption = AudioInputSourceOption.VOICE_RECOGNITION,
    val headsetMicPreference: HeadsetMicPreference = HeadsetMicPreference.AUTO,
    val preferredModelTier: SpeechModelTier = SpeechModelTier.STANDARD,
    val noiseSuppressorEnabled: Boolean = false,
    val automaticGainControlEnabled: Boolean = false,
    val adaptiveVadEnabled: Boolean = false,
) {
    fun resolveCapturePolicy(): FarFieldCapturePolicy = when (profile) {
        VoiceRecognitionProfile.STABLE -> FarFieldCapturePolicy(
            profile = profile,
            useAdaptiveVad = adaptiveVadEnabled,
            fixedSilenceThresholdRms = 0.015f,
            minAdaptiveThresholdRms = 0.010f,
            maxAdaptiveThresholdRms = 0.045f,
            adaptiveNoiseMultiplier = 2.4f,
            silenceAfterSpeechMs = 2_200L,
            initialNoSpeechTimeoutMs = 5_000L,
            trailingWordHangoverMs = 250L,
            maxAlternatives = 3,
            requestNoiseSuppressor = noiseSuppressorEnabled,
            requestAutomaticGainControl = automaticGainControlEnabled,
        )
        VoiceRecognitionProfile.CLEAR_SPEECH -> FarFieldCapturePolicy(
            profile = profile,
            useAdaptiveVad = true,
            fixedSilenceThresholdRms = 0.011f,
            minAdaptiveThresholdRms = 0.008f,
            maxAdaptiveThresholdRms = 0.038f,
            adaptiveNoiseMultiplier = 2.1f,
            silenceAfterSpeechMs = 2_400L,
            initialNoSpeechTimeoutMs = 5_500L,
            trailingWordHangoverMs = 380L,
            maxAlternatives = 4,
            requestNoiseSuppressor = noiseSuppressorEnabled,
            requestAutomaticGainControl = automaticGainControlEnabled,
        )
        VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL -> FarFieldCapturePolicy(
            profile = profile,
            useAdaptiveVad = true,
            fixedSilenceThresholdRms = 0.0075f,
            minAdaptiveThresholdRms = 0.0055f,
            maxAdaptiveThresholdRms = 0.030f,
            adaptiveNoiseMultiplier = 1.85f,
            silenceAfterSpeechMs = 2_700L,
            initialNoSpeechTimeoutMs = 6_500L,
            trailingWordHangoverMs = 520L,
            maxAlternatives = 5,
            requestNoiseSuppressor = noiseSuppressorEnabled,
            requestAutomaticGainControl = automaticGainControlEnabled,
        )
    }

    companion object {
        val STABLE_DEFAULT = FarFieldSettings()
    }
}

data class AudioEffectsStatus(
    val noiseSuppressorAvailable: Boolean = false,
    val noiseSuppressorRequested: Boolean = false,
    val noiseSuppressorHasControl: Boolean = false,
    val noiseSuppressorEnabled: Boolean = false,
    val automaticGainControlAvailable: Boolean = false,
    val automaticGainControlRequested: Boolean = false,
    val automaticGainControlHasControl: Boolean = false,
    val automaticGainControlEnabled: Boolean = false,
    val doubleProcessingAvoided: Boolean = false,
    val statusSummary: String = "DSP: Off (Stable)",
)

enum class CaptureStartupErrorKind(val label: String) {
    NONE("None"),
    INVALID_CONFIGURATION("Invalid Audio Configuration"),
    PERMISSION_UNAVAILABLE("Microphone Permission Unavailable"),
    AUDIO_RECORD_INIT_FAILED("AudioRecord Init Failed"),
    AUDIO_SOURCE_UNAVAILABLE("Audio Source / Route Unavailable"),
    FAILED_TO_ENTER_RECORDING("Failed to Enter Recording State"),
    STARTUP_TIMEOUT("Capture Startup Timeout"),
    CANCELLED_BEFORE_START("Cancelled Before Startup"),
}

data class CaptureStartupError(
    val kind: CaptureStartupErrorKind,
    val message: String,
)

data class AudioCaptureTelemetry(
    val sampleRateHz: Int = 16_000,
    val inputRms: Float = 0f,
    val normalizedLevel: Float = 0f,
    val peakAmplitude: Int = 0,
    val ambientNoiseRms: Float = 0f,
    val activeSpeechThresholdRms: Float = 0.015f,
    val clippingDetected: Boolean = false,
    val activeAudioSource: Int? = null,
    val activeSourceLabel: String = "NONE",
    val routedInputDeviceName: String = "Default",
    val routedInputDeviceType: String = "Unknown",
    val preferredDeviceRequested: String = HeadsetMicPreference.AUTO.displayLabel,
    val audioEffectsStatus: AudioEffectsStatus = AudioEffectsStatus(),
    val minBufferSizeBytes: Int = 0,
    val configuredBufferSizeBytes: Int = 0,
    val configuredBufferDurationMs: Int = 0,
) {
    fun formatRmsLabel(): String = String.format(Locale.US, "%.4f", inputRms)
    fun formatAmbientLabel(): String = String.format(Locale.US, "%.4f", ambientNoiseRms)

    fun formatBufferSizeLabel(): String {
        if (configuredBufferSizeBytes <= 0) return "Not measured"
        val minPart = if (minBufferSizeBytes > 0) "Min $minBufferSizeBytes B • " else ""
        val msPart = if (configuredBufferDurationMs > 0) " ($configuredBufferDurationMs ms)" else ""
        return "${minPart}Configured $configuredBufferSizeBytes B$msPart"
    }

    companion object {
        /**
         * Computes PCM 16-bit mono buffer duration in milliseconds for the given sample rate.
         */
        fun bufferBytesToMs(bufferBytes: Int, sampleRateHz: Int): Int {
            if (bufferBytes <= 0 || sampleRateHz <= 0) return 0
            val bytesPerSecond = sampleRateHz.toLong() * 2L
            return ((bufferBytes.toLong() * 1_000L) / bytesPerSecond).toInt()
        }
    }
}

package com.jarvis.assistant.speech.farfield

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface FarFieldSettingsStore {
    fun load(): FarFieldSettings
    fun save(settings: FarFieldSettings)
}

class SharedPrefsFarFieldSettingsStore(
    context: Context,
) : FarFieldSettingsStore {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): FarFieldSettings {
        val profile = parseEnum(prefs.getString(KEY_PROFILE, null), VoiceRecognitionProfile.STABLE)
        val inputSource = parseEnum(prefs.getString(KEY_INPUT_SOURCE, null), AudioInputSourceOption.VOICE_RECOGNITION)
        val micPref = parseEnum(prefs.getString(KEY_HEADSET_MIC_PREF, null), HeadsetMicPreference.AUTO)
        val modelTier = parseEnum(prefs.getString(KEY_MODEL_TIER, null), SpeechModelTier.STANDARD)
        val nsEnabled = prefs.getBoolean(KEY_NOISE_SUPPRESSOR, false)
        val agcEnabled = prefs.getBoolean(KEY_AUTOMATIC_GAIN_CONTROL, false)
        val adaptiveVad = prefs.getBoolean(KEY_ADAPTIVE_VAD, profile != VoiceRecognitionProfile.STABLE)
        return FarFieldSettings(
            profile = profile,
            inputSource = inputSource,
            headsetMicPreference = micPref,
            preferredModelTier = modelTier,
            noiseSuppressorEnabled = nsEnabled,
            automaticGainControlEnabled = agcEnabled,
            adaptiveVadEnabled = adaptiveVad,
        )
    }

    override fun save(settings: FarFieldSettings) {
        prefs.edit()
            .putString(KEY_PROFILE, settings.profile.name)
            .putString(KEY_INPUT_SOURCE, settings.inputSource.name)
            .putString(KEY_HEADSET_MIC_PREF, settings.headsetMicPreference.name)
            .putString(KEY_MODEL_TIER, settings.preferredModelTier.name)
            .putBoolean(KEY_NOISE_SUPPRESSOR, settings.noiseSuppressorEnabled)
            .putBoolean(KEY_AUTOMATIC_GAIN_CONTROL, settings.automaticGainControlEnabled)
            .putBoolean(KEY_ADAPTIVE_VAD, settings.adaptiveVadEnabled)
            .apply()
    }

    private fun <T : Enum<T>> parseEnum(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return try {
            java.lang.Enum.valueOf(fallback.declaringJavaClass, raw)
        } catch (_: IllegalArgumentException) {
            fallback
        }
    }

    companion object {
        const val PREFS_NAME = "jarvis_far_field_voice_prefs"
        private const val KEY_PROFILE = "voice_profile"
        private const val KEY_INPUT_SOURCE = "audio_input_source"
        private const val KEY_HEADSET_MIC_PREF = "headset_mic_preference"
        private const val KEY_MODEL_TIER = "preferred_model_tier"
        private const val KEY_NOISE_SUPPRESSOR = "noise_suppressor_enabled"
        private const val KEY_AUTOMATIC_GAIN_CONTROL = "automatic_gain_control_enabled"
        private const val KEY_ADAPTIVE_VAD = "adaptive_vad_enabled"
    }
}

class InMemoryFarFieldSettingsStore(
    initial: FarFieldSettings = FarFieldSettings.STABLE_DEFAULT,
) : FarFieldSettingsStore {
    private var current = initial
    override fun load(): FarFieldSettings = current
    override fun save(settings: FarFieldSettings) {
        current = settings
    }
}

/**
 * Thread-safe repository managing far-field speech recognition settings and safe revert-to-stable.
 */
class FarFieldSettingsRepository(
    private val store: FarFieldSettingsStore = InMemoryFarFieldSettingsStore(),
) {
    private val _settings = MutableStateFlow(store.load())
    val settings: StateFlow<FarFieldSettings> = _settings.asStateFlow()

    fun current(): FarFieldSettings = _settings.value

    fun selectProfile(profile: VoiceRecognitionProfile) {
        val updated = when (profile) {
            VoiceRecognitionProfile.STABLE -> FarFieldSettings.STABLE_DEFAULT.copy(
                headsetMicPreference = _settings.value.headsetMicPreference,
            )
            VoiceRecognitionProfile.CLEAR_SPEECH -> _settings.value.copy(
                profile = VoiceRecognitionProfile.CLEAR_SPEECH,
                adaptiveVadEnabled = true,
                noiseSuppressorEnabled = true,
                automaticGainControlEnabled = false,
            )
            VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL -> _settings.value.copy(
                profile = VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL,
                adaptiveVadEnabled = true,
                noiseSuppressorEnabled = true,
                automaticGainControlEnabled = true,
            )
        }
        persist(updated)
    }

    fun selectInputSource(option: AudioInputSourceOption) {
        persist(_settings.value.copy(inputSource = option))
    }

    fun selectHeadsetMicPreference(preference: HeadsetMicPreference) {
        persist(_settings.value.copy(headsetMicPreference = preference))
    }

    fun setNoiseSuppressorEnabled(enabled: Boolean) {
        persist(_settings.value.copy(noiseSuppressorEnabled = enabled))
    }

    fun setAutomaticGainControlEnabled(enabled: Boolean) {
        persist(_settings.value.copy(automaticGainControlEnabled = enabled))
    }

    fun setAdaptiveVadEnabled(enabled: Boolean) {
        persist(_settings.value.copy(adaptiveVadEnabled = enabled))
    }

    fun selectPreferredModelTier(tier: SpeechModelTier) {
        persist(_settings.value.copy(preferredModelTier = tier))
    }

    fun resetToStableDefault() {
        persist(FarFieldSettings.STABLE_DEFAULT)
    }

    private fun persist(next: FarFieldSettings) {
        _settings.value = next
        store.save(next)
    }
}

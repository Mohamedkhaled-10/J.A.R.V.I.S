package com.jarvis.assistant.speech.response

import android.content.Context
import android.content.SharedPreferences

/**
 * User-configurable local TTS & audio playback preferences.
 * Note: speechRate and pitch apply ONLY to TTS — NEVER to the owner's original welcome_sir.wav clip.
 */
data class VoiceConfiguration(
    val spokenResponsesEnabled: Boolean = true,
    val speechRate: Float = DEFAULT_SPEECH_RATE,
    val pitch: Float = DEFAULT_PITCH,
    val masterVolume: Float = DEFAULT_MASTER_VOLUME,
    val selectedVoiceId: String? = null,
    val respectSystemVolume: Boolean = true,
    val duckOtherMedia: Boolean = true,
    val stopSpeechOnShutdown: Boolean = true,
    val localeTag: String = DEFAULT_LOCALE_TAG,
) {
    fun validated(): VoiceConfiguration = copy(
        speechRate = speechRate.takeIf { it.isFinite() }?.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)
            ?: DEFAULT_SPEECH_RATE,
        pitch = pitch.takeIf { it.isFinite() }?.coerceIn(MIN_PITCH, MAX_PITCH)
            ?: DEFAULT_PITCH,
        masterVolume = masterVolume.takeIf { it.isFinite() }?.coerceIn(MIN_VOLUME, MAX_VOLUME)
            ?: DEFAULT_MASTER_VOLUME,
    )

    companion object {
        const val DEFAULT_LOCALE_TAG = "en-US"
        const val DEFAULT_SPEECH_RATE = 0.95f
        const val MIN_SPEECH_RATE = 0.70f
        const val MAX_SPEECH_RATE = 1.30f
        const val DEFAULT_PITCH = 1.00f
        const val MIN_PITCH = 0.80f
        const val MAX_PITCH = 1.20f
        const val DEFAULT_MASTER_VOLUME = 0.90f
        const val MIN_VOLUME = 0.0f
        const val MAX_VOLUME = 1.0f

        fun isValidSpeechRate(rate: Float): Boolean = rate.isFinite() && rate in MIN_SPEECH_RATE..MAX_SPEECH_RATE
        fun isValidPitch(pitch: Float): Boolean = pitch.isFinite() && pitch in MIN_PITCH..MAX_PITCH
        fun isValidVolume(volume: Float): Boolean = volume.isFinite() && volume in MIN_VOLUME..MAX_VOLUME
    }
}

interface VoiceConfigurationStore {
    fun load(): VoiceConfiguration
    fun save(config: VoiceConfiguration): VoiceConfiguration
}

class SharedPrefsVoiceConfigurationStore(context: Context) : VoiceConfigurationStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun load(): VoiceConfiguration = VoiceConfiguration(
        spokenResponsesEnabled = prefs.getBoolean(KEY_ENABLED, true),
        speechRate = prefs.getFloat(KEY_SPEECH_RATE, VoiceConfiguration.DEFAULT_SPEECH_RATE),
        pitch = prefs.getFloat(KEY_PITCH, VoiceConfiguration.DEFAULT_PITCH),
        masterVolume = prefs.getFloat(KEY_MASTER_VOLUME, VoiceConfiguration.DEFAULT_MASTER_VOLUME),
        selectedVoiceId = prefs.getString(KEY_VOICE_ID, null),
        respectSystemVolume = prefs.getBoolean(KEY_RESPECT_SYSTEM_VOL, true),
        duckOtherMedia = prefs.getBoolean(KEY_DUCK_MEDIA, true),
        stopSpeechOnShutdown = prefs.getBoolean(KEY_STOP_ON_SHUTDOWN, true),
    ).validated()

    override fun save(config: VoiceConfiguration): VoiceConfiguration {
        val valid = config.validated()
        prefs.edit()
            .putBoolean(KEY_ENABLED, valid.spokenResponsesEnabled)
            .putFloat(KEY_SPEECH_RATE, valid.speechRate)
            .putFloat(KEY_PITCH, valid.pitch)
            .putFloat(KEY_MASTER_VOLUME, valid.masterVolume)
            .putString(KEY_VOICE_ID, valid.selectedVoiceId)
            .putBoolean(KEY_RESPECT_SYSTEM_VOL, valid.respectSystemVolume)
            .putBoolean(KEY_DUCK_MEDIA, valid.duckOtherMedia)
            .putBoolean(KEY_STOP_ON_SHUTDOWN, valid.stopSpeechOnShutdown)
            .apply()
        return valid
    }

    companion object {
        private const val PREFS_NAME = "jarvis_voice_response_prefs"
        private const val KEY_ENABLED = "spoken_responses_enabled"
        private const val KEY_SPEECH_RATE = "speech_rate"
        private const val KEY_PITCH = "pitch"
        private const val KEY_MASTER_VOLUME = "master_volume"
        private const val KEY_VOICE_ID = "selected_offline_voice_id"
        private const val KEY_RESPECT_SYSTEM_VOL = "respect_system_volume"
        private const val KEY_DUCK_MEDIA = "duck_other_media"
        private const val KEY_STOP_ON_SHUTDOWN = "stop_speech_on_shutdown"
    }
}

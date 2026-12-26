package com.jarvis.assistant.wakeword.repository

import android.content.Context
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration

/**
 * Local-only persistence for wake word threshold and debounce settings.
 * No Room database migration is required for these client preferences.
 */
interface WakeWordSettingsRepository {
    fun loadConfiguration(): WakeWordConfiguration
    fun saveThreshold(threshold: Float): WakeWordConfiguration
    fun saveDebounceMs(debounceMs: Long): WakeWordConfiguration
    fun resetDefaults(): WakeWordConfiguration
}

class SharedPrefsWakeWordSettingsRepository(
    context: Context,
) : WakeWordSettingsRepository {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun loadConfiguration(): WakeWordConfiguration {
        val rawThreshold = prefs.getFloat(KEY_THRESHOLD, WakeWordConfiguration.DEFAULT_THRESHOLD)
        val rawDebounce = prefs.getLong(KEY_DEBOUNCE_MS, WakeWordConfiguration.DEFAULT_DEBOUNCE_MS)
        return WakeWordConfiguration(
            threshold = WakeWordConfiguration.clampThreshold(rawThreshold),
            debounceMs = WakeWordConfiguration.clampDebounceMs(rawDebounce),
        )
    }

    override fun saveThreshold(threshold: Float): WakeWordConfiguration {
        val clamped = WakeWordConfiguration.clampThreshold(threshold)
        prefs.edit().putFloat(KEY_THRESHOLD, clamped).apply()
        return loadConfiguration()
    }

    override fun saveDebounceMs(debounceMs: Long): WakeWordConfiguration {
        val clamped = WakeWordConfiguration.clampDebounceMs(debounceMs)
        prefs.edit().putLong(KEY_DEBOUNCE_MS, clamped).apply()
        return loadConfiguration()
    }

    override fun resetDefaults(): WakeWordConfiguration {
        prefs.edit()
            .putFloat(KEY_THRESHOLD, WakeWordConfiguration.DEFAULT_THRESHOLD)
            .putLong(KEY_DEBOUNCE_MS, WakeWordConfiguration.DEFAULT_DEBOUNCE_MS)
            .apply()
        return loadConfiguration()
    }

    companion object {
        private const val PREFS_NAME = "jarvis_wake_word_prefs"
        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_DEBOUNCE_MS = "debounce_ms"
    }
}

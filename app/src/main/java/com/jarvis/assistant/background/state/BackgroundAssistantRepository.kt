package com.jarvis.assistant.background.state

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.ConversationTimeoutOption
import com.jarvis.assistant.background.session.HandoffDiagnosticEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Checks runtime notification permission accurately across API levels.
 * Returns true automatically below Android 13 (API 33).
 */
interface NotificationPermissionChecker {
    fun isGranted(): Boolean
    fun requiresRuntimePermission(): Boolean
}

class AndroidNotificationPermissionChecker(
    context: Context,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : NotificationPermissionChecker {
    private val appContext = context.applicationContext

    override fun requiresRuntimePermission(): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    override fun isGranted(): Boolean {
        if (!requiresRuntimePermission()) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Local SharedPreferences repository for background settings and shared runtime state.
 * Note: screen-off listening defaults to FALSE until explicitly approved by the user.
 */
interface BackgroundSettingsStore {
    fun load(): BackgroundAssistantSettings
    fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings
}

class SharedPrefsBackgroundSettingsStore(context: Context) : BackgroundSettingsStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun load(): BackgroundAssistantSettings {
        val screenOff = prefs.getBoolean(KEY_SCREEN_OFF_LISTENING, false)
        val stopOnCritical = prefs.getBoolean(KEY_STOP_ON_CRITICAL_BATTERY, true)
        val pct = prefs.getInt(
            KEY_CRITICAL_BATTERY_PCT,
            BackgroundAssistantSettings.DEFAULT_CRITICAL_BATTERY_PERCENT,
        ).coerceIn(5, 30)
        val timeout = ConversationTimeoutOption.fromStoredName(
            prefs.getString(KEY_CONVERSATION_TIMEOUT, ConversationTimeoutOption.SECONDS_60.name),
        )
        return BackgroundAssistantSettings(
            continueListeningWithScreenOff = screenOff,
            stopOnCriticalBattery = stopOnCritical,
            criticalBatteryPercent = pct,
            conversationTimeoutOption = timeout,
        )
    }

    override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
        val clamped = settings.copy(
            criticalBatteryPercent = settings.criticalBatteryPercent.coerceIn(5, 30),
        )
        prefs.edit()
            .putBoolean(KEY_SCREEN_OFF_LISTENING, clamped.continueListeningWithScreenOff)
            .putBoolean(KEY_STOP_ON_CRITICAL_BATTERY, clamped.stopOnCriticalBattery)
            .putInt(KEY_CRITICAL_BATTERY_PCT, clamped.criticalBatteryPercent)
            .putString(KEY_CONVERSATION_TIMEOUT, clamped.conversationTimeoutOption.name)
            .apply()
        return clamped
    }

    companion object {
        private const val PREFS_NAME = "jarvis_background_assistant_prefs"
        private const val KEY_SCREEN_OFF_LISTENING = "continue_listening_screen_off"
        private const val KEY_STOP_ON_CRITICAL_BATTERY = "stop_on_critical_battery"
        private const val KEY_CRITICAL_BATTERY_PCT = "critical_battery_percent"
        private const val KEY_CONVERSATION_TIMEOUT = "conversation_timeout_option"
    }
}

class BackgroundAssistantRepository(
    private val settingsStore: BackgroundSettingsStore,
) {
    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<BackgroundAssistantSettings> = _settings.asStateFlow()

    private val _snapshot = MutableStateFlow(
        BackgroundAssistantSnapshot(
            conversationTimeoutOption = _settings.value.conversationTimeoutOption,
        ),
    )
    val snapshot: StateFlow<BackgroundAssistantSnapshot> = _snapshot.asStateFlow()

    private val _diagnosticEvents = MutableStateFlow<List<HandoffDiagnosticEvent>>(emptyList())
    val diagnosticEvents: StateFlow<List<HandoffDiagnosticEvent>> = _diagnosticEvents.asStateFlow()

    fun updateSnapshot(transform: (BackgroundAssistantSnapshot) -> BackgroundAssistantSnapshot) {
        _snapshot.update(transform)
    }

    fun setSnapshot(value: BackgroundAssistantSnapshot) {
        _snapshot.value = value
    }

    fun recordDiagnosticEvent(event: HandoffDiagnosticEvent) {
        _diagnosticEvents.update { current ->
            if (current.size >= MAX_DIAGNOSTIC_EVENTS) {
                current.drop(current.size - MAX_DIAGNOSTIC_EVENTS + 1) + event
            } else {
                current + event
            }
        }
    }

    fun currentDiagnosticEvents(): List<HandoffDiagnosticEvent> = _diagnosticEvents.value

    fun clearDiagnosticEvents() {
        _diagnosticEvents.value = emptyList()
    }

    fun setContinueListeningWithScreenOff(enabled: Boolean): BackgroundAssistantSettings {
        val updated = settingsStore.save(
            _settings.value.copy(continueListeningWithScreenOff = enabled),
        )
        _settings.value = updated
        return updated
    }

    fun setStopOnCriticalBattery(enabled: Boolean): BackgroundAssistantSettings {
        val updated = settingsStore.save(
            _settings.value.copy(stopOnCriticalBattery = enabled),
        )
        _settings.value = updated
        return updated
    }

    @Volatile
    var onConversationTimeoutChanged: ((ConversationTimeoutOption) -> Unit)? = null

    fun setConversationTimeout(option: ConversationTimeoutOption): BackgroundAssistantSettings {
        val updated = settingsStore.save(
            _settings.value.copy(conversationTimeoutOption = option),
        )
        _settings.value = updated
        _snapshot.update { it.copy(conversationTimeoutOption = option) }
        onConversationTimeoutChanged?.invoke(option)
        return updated
    }

    fun currentSnapshot(): BackgroundAssistantSnapshot = _snapshot.value
    fun currentSettings(): BackgroundAssistantSettings = _settings.value

    companion object {
        const val MAX_DIAGNOSTIC_EVENTS = 64
    }
}

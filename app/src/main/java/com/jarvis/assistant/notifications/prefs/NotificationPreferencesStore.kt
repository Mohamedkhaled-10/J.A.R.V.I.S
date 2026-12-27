package com.jarvis.assistant.notifications.prefs

import android.content.Context
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.LockScreenPrivacyPolicy
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.notifications.model.NotificationRetentionOption
import com.jarvis.assistant.notifications.model.QuietHoursConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

interface NotificationPreferencesStore {
    fun loadGlobal(): NotificationGlobalSettings
    fun saveGlobal(settings: NotificationGlobalSettings): NotificationGlobalSettings
    fun loadAppRules(): Map<String, AppNotificationRule>
    fun saveAppRules(rules: Map<String, AppNotificationRule>): Map<String, AppNotificationRule>
}

class InMemoryNotificationPreferencesStore : NotificationPreferencesStore {
    private var global = NotificationGlobalSettings()
    private var rules = emptyMap<String, AppNotificationRule>()

    override fun loadGlobal(): NotificationGlobalSettings = global

    override fun saveGlobal(settings: NotificationGlobalSettings): NotificationGlobalSettings {
        global = settings.copy(quietHours = settings.quietHours.validated())
        return global
    }

    override fun loadAppRules(): Map<String, AppNotificationRule> = rules

    override fun saveAppRules(rules: Map<String, AppNotificationRule>): Map<String, AppNotificationRule> {
        this.rules = rules.mapValues { (_, rule) -> rule.enforceDependencies() }
        return this.rules
    }
}

class SharedPrefsNotificationPreferencesStore(
    context: Context,
) : NotificationPreferencesStore {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun loadGlobal(): NotificationGlobalSettings {
        val retention = NotificationRetentionOption.fromDays(
            prefs.getInt(KEY_RETENTION_DAYS, NotificationRetentionOption.DAYS_3.days),
        )
        val lockPolicy = LockScreenPrivacyPolicy.fromStoredName(
            prefs.getString(KEY_LOCK_SCREEN_POLICY, LockScreenPrivacyPolicy.SILENCE.name),
        )
        val quietHours = QuietHoursConfig(
            enabled = prefs.getBoolean(KEY_QUIET_ENABLED, false),
            startHour = prefs.getInt(KEY_QUIET_START_HOUR, 22),
            startMinute = prefs.getInt(KEY_QUIET_START_MINUTE, 0),
            endHour = prefs.getInt(KEY_QUIET_END_HOUR, 7),
            endMinute = prefs.getInt(KEY_QUIET_END_MINUTE, 0),
        ).validated()

        return NotificationGlobalSettings(
            masterEnabled = prefs.getBoolean(KEY_MASTER_ENABLED, false),
            autoAnnounceEnabled = prefs.getBoolean(KEY_AUTO_ANNOUNCE_ENABLED, false),
            groupRapidEnabled = prefs.getBoolean(KEY_GROUP_RAPID_ENABLED, true),
            historyEnabled = prefs.getBoolean(KEY_HISTORY_ENABLED, true),
            retentionOption = retention,
            lockScreenPolicy = lockPolicy,
            quietHours = quietHours,
        )
    }

    override fun saveGlobal(settings: NotificationGlobalSettings): NotificationGlobalSettings {
        val qh = settings.quietHours.validated()
        val validated = settings.copy(quietHours = qh)
        prefs.edit()
            .putBoolean(KEY_MASTER_ENABLED, validated.masterEnabled)
            .putBoolean(KEY_AUTO_ANNOUNCE_ENABLED, validated.autoAnnounceEnabled)
            .putBoolean(KEY_GROUP_RAPID_ENABLED, validated.groupRapidEnabled)
            .putBoolean(KEY_HISTORY_ENABLED, validated.historyEnabled)
            .putInt(KEY_RETENTION_DAYS, validated.retentionOption.days)
            .putString(KEY_LOCK_SCREEN_POLICY, validated.lockScreenPolicy.name)
            .putBoolean(KEY_QUIET_ENABLED, qh.enabled)
            .putInt(KEY_QUIET_START_HOUR, qh.startHour)
            .putInt(KEY_QUIET_START_MINUTE, qh.startMinute)
            .putInt(KEY_QUIET_END_HOUR, qh.endHour)
            .putInt(KEY_QUIET_END_MINUTE, qh.endMinute)
            .apply()
        return validated
    }

    override fun loadAppRules(): Map<String, AppNotificationRule> {
        val raw = prefs.getString(KEY_APP_RULES_JSON, null) ?: return emptyMap()
        return try {
            val array = JSONArray(raw)
            val result = linkedMapOf<String, AppNotificationRule>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val pkg = obj.optString("packageName").trim()
                if (pkg.isEmpty()) continue
                val rule = AppNotificationRule(
                    packageName = pkg,
                    appLabel = obj.optString("appLabel", pkg).ifBlank { pkg },
                    processNotifications = obj.optBoolean("process", false),
                    automaticAnnouncement = obj.optBoolean("auto", false),
                    readContent = obj.optBoolean("read", false),
                    saveFullContent = obj.optBoolean("save", false),
                ).enforceDependencies()
                result[pkg] = rule
            }
            result
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    override fun saveAppRules(rules: Map<String, AppNotificationRule>): Map<String, AppNotificationRule> {
        val normalized = rules.mapValues { (_, rule) -> rule.enforceDependencies() }
        val array = JSONArray()
        normalized.values.sortedBy { it.packageName }.forEach { rule ->
            array.put(
                JSONObject().apply {
                    put("packageName", rule.packageName)
                    put("appLabel", rule.appLabel)
                    put("process", rule.processNotifications)
                    put("auto", rule.automaticAnnouncement)
                    put("read", rule.readContent)
                    put("save", rule.saveFullContent)
                },
            )
        }
        prefs.edit().putString(KEY_APP_RULES_JSON, array.toString()).apply()
        return normalized
    }

    companion object {
        const val PREFS_NAME = "jarvis_notification_intelligence_prefs"
        private const val KEY_MASTER_ENABLED = "master_enabled"
        private const val KEY_AUTO_ANNOUNCE_ENABLED = "auto_announce_enabled"
        private const val KEY_GROUP_RAPID_ENABLED = "group_rapid_enabled"
        private const val KEY_HISTORY_ENABLED = "history_enabled"
        private const val KEY_RETENTION_DAYS = "retention_days"
        private const val KEY_LOCK_SCREEN_POLICY = "lock_screen_policy"
        private const val KEY_QUIET_ENABLED = "quiet_enabled"
        private const val KEY_QUIET_START_HOUR = "quiet_start_hour"
        private const val KEY_QUIET_START_MINUTE = "quiet_start_minute"
        private const val KEY_QUIET_END_HOUR = "quiet_end_hour"
        private const val KEY_QUIET_END_MINUTE = "quiet_end_minute"
        private const val KEY_APP_RULES_JSON = "app_rules_json"
    }
}

class NotificationPreferencesRepository(
    private val store: NotificationPreferencesStore,
    private val excludedSelfPackageName: String = SELF_PACKAGE_NAME,
    private val onRulesChanged: () -> Unit = {},
) {
    private val lock = Any()

    private val _globalSettings = MutableStateFlow(store.loadGlobal())
    val globalSettings: StateFlow<NotificationGlobalSettings> = _globalSettings.asStateFlow()

    private val _appRules = MutableStateFlow(filterExcluded(store.loadAppRules()))
    val appRules: StateFlow<Map<String, AppNotificationRule>> = _appRules.asStateFlow()

    fun currentGlobalSettings(): NotificationGlobalSettings = _globalSettings.value

    fun currentAppRules(): Map<String, AppNotificationRule> = _appRules.value

    fun ruleFor(packageName: String, fallbackLabel: String = packageName): AppNotificationRule {
        if (isSelfPackage(packageName)) {
            return AppNotificationRule(packageName = packageName, appLabel = fallbackLabel)
        }
        return _appRules.value[packageName]
            ?: AppNotificationRule(packageName = packageName, appLabel = fallbackLabel)
    }

    fun isSelfPackage(packageName: String): Boolean =
        packageName.equals(excludedSelfPackageName, ignoreCase = true)

    fun updateGlobalSettings(
        transform: (NotificationGlobalSettings) -> NotificationGlobalSettings,
    ): NotificationGlobalSettings = synchronized(lock) {
        val next = store.saveGlobal(transform(_globalSettings.value))
        _globalSettings.value = next
        onRulesChanged()
        next
    }

    fun setAppRule(rule: AppNotificationRule): AppNotificationRule = synchronized(lock) {
        if (isSelfPackage(rule.packageName)) {
            return AppNotificationRule(
                packageName = rule.packageName,
                appLabel = rule.appLabel,
            )
        }
        val enforced = rule.enforceDependencies()
        val updatedMap = _appRules.value.toMutableMap()
        if (!enforced.processNotifications &&
            !enforced.automaticAnnouncement &&
            !enforced.readContent &&
            !enforced.saveFullContent
        ) {
            updatedMap.remove(enforced.packageName)
        } else {
            updatedMap[enforced.packageName] = enforced
        }
        val saved = store.saveAppRules(updatedMap)
        _appRules.value = filterExcluded(saved)
        onRulesChanged()
        enforced
    }

    fun updateAppToggle(
        packageName: String,
        appLabel: String,
        transform: (AppNotificationRule) -> AppNotificationRule,
    ): AppNotificationRule = synchronized(lock) {
        val current = ruleFor(packageName, appLabel)
        val updated = transform(current).copy(packageName = packageName, appLabel = appLabel)
        setAppRule(updated)
    }

    private fun filterExcluded(raw: Map<String, AppNotificationRule>): Map<String, AppNotificationRule> =
        raw.filterKeys { !isSelfPackage(it) }.mapValues { (_, r) -> r.enforceDependencies() }

    companion object {
        const val SELF_PACKAGE_NAME = "com.jarvis.assistant"
    }
}

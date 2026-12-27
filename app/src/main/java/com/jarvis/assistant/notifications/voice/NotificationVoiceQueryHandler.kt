package com.jarvis.assistant.notifications.voice

import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository

/**
 * Handles explicit user voice queries for notifications while strictly enforcing:
 * - Notification Access granted check
 * - Global Master & History settings
 * - Per-app process/read/save privacy toggles
 * - OS redaction transparency
 * - Isolation of STOP_NOTIFICATION_READING from Background Assistant shutdown
 */
class NotificationVoiceQueryHandler(
    private val accessChecker: NotificationAccessChecker,
    private val preferencesRepository: NotificationPreferencesRepository,
    private val historyRepository: NotificationHistoryRepository,
    private val installedAppResolver: InstalledAppResolver,
    private val onStopNotificationSpeechOnly: () -> Unit,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun handle(command: NotificationVoiceCommand): String {
        if (command is NotificationVoiceCommand.StopNotificationReading) {
            onStopNotificationSpeechOnly()
            return NotificationAnnouncementFormatter.STOP_READING_RESPONSE
        }

        val global = preferencesRepository.currentGlobalSettings()
        if (!accessChecker.isNotificationAccessGranted()) {
            return NotificationAnnouncementFormatter.ACCESS_REQUIRED_RESPONSE
        }
        if (!global.masterEnabled) {
            return NotificationAnnouncementFormatter.FEATURE_DISABLED_RESPONSE
        }
        if (!global.historyEnabled) {
            return NotificationAnnouncementFormatter.HISTORY_DISABLED_RESPONSE
        }

        val nowMs = clockMs()
        val rules = preferencesRepository.currentAppRules()

        return when (command) {
            NotificationVoiceCommand.CountNotifications -> {
                val count = historyRepository.countActiveWithinRetention(nowMs)
                NotificationAnnouncementFormatter.formatCountResponse(count)
            }
            NotificationVoiceCommand.ReadLatestNotifications -> {
                val records = historyRepository.getRecentForVoiceQuery(
                    packageName = null,
                    limit = 3,
                    nowMs = nowMs,
                )
                NotificationAnnouncementFormatter.formatReadHistoryResponse(
                    records = records,
                    rulesByPackage = rules,
                )
            }
            is NotificationVoiceCommand.ReadAppNotifications -> {
                when (val resolution = installedAppResolver.resolve(targetAppName = command.rawAppName)) {
                    is AppResolutionResult.Resolved -> {
                        val app = resolution.app
                        val rule = preferencesRepository.ruleFor(app.packageName, app.label)
                        if (!rule.processNotifications) {
                            return NotificationAnnouncementFormatter.formatReadHistoryResponse(
                                records = emptyList(),
                                rulesByPackage = rules,
                                requestedAppLabel = app.label,
                                requestedAppRule = rule,
                            )
                        }
                        val records = historyRepository.getRecentForVoiceQuery(
                            packageName = app.packageName,
                            limit = 3,
                            nowMs = nowMs,
                        )
                        NotificationAnnouncementFormatter.formatReadHistoryResponse(
                            records = records,
                            rulesByPackage = rules,
                            requestedAppLabel = app.label,
                            requestedAppRule = rule,
                        )
                    }
                    is AppResolutionResult.Ambiguous -> {
                        "Multiple apps match ${command.rawAppName}. Please check Notification History in JARVIS, sir."
                    }
                    else -> {
                        "I couldn't find an installed application named ${command.rawAppName}, sir."
                    }
                }
            }
            NotificationVoiceCommand.StopNotificationReading ->
                NotificationAnnouncementFormatter.STOP_READING_RESPONSE
        }
    }
}

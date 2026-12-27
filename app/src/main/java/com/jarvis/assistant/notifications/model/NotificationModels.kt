package com.jarvis.assistant.notifications.model

import java.util.Locale

enum class NotificationAccessStatus(val displayLabel: String) {
    GRANTED_CONNECTED("GRANTED • LISTENER CONNECTED"),
    GRANTED_DISCONNECTED("GRANTED • DISCONNECTED"),
    DENIED("ACCESS DENIED"),
    CHECK_UNAVAILABLE("CHECK UNAVAILABLE"),
    ;

    val isAccessible: Boolean
        get() = this == GRANTED_CONNECTED || this == GRANTED_DISCONNECTED
}

enum class LockScreenPrivacyPolicy(
    val displayLabel: String,
    val description: String,
) {
    SILENCE(
        displayLabel = "Silence on Lock Screen",
        description = "Never speak notification announcements while the device is locked.",
    ),
    APP_NAME_ONLY(
        displayLabel = "App Name Only",
        description = "Announce only the app name on lock screen; never reveal content.",
    ),
    ALLOW_CONTENT(
        displayLabel = "Allow Content",
        description = "Speak permitted content even when locked (unless OS-redacted).",
    ),
    ;

    companion object {
        fun fromStoredName(raw: String?): LockScreenPrivacyPolicy =
            entries.firstOrNull { it.name == raw } ?: SILENCE
    }
}

enum class NotificationRetentionOption(
    val days: Int,
    val label: String,
) {
    DAYS_1(1, "1 Day"),
    DAYS_3(3, "3 Days"),
    DAYS_7(7, "7 Days"),
    ;

    val retentionMs: Long
        get() = days.toLong() * 24L * 60L * 60L * 1_000L

    companion object {
        fun fromDays(days: Int): NotificationRetentionOption =
            entries.firstOrNull { it.days == days } ?: DAYS_3
    }
}

enum class ContentAvailability(val displayLabel: String) {
    UNAVAILABLE("UNAVAILABLE"),
    REDACTED("REDACTED BY OS"),
    AVAILABLE("AVAILABLE"),
}

data class QuietHoursConfig(
    val enabled: Boolean = false,
    val startHour: Int = 22,
    val startMinute: Int = 0,
    val endHour: Int = 7,
    val endMinute: Int = 0,
) {
    fun validated(): QuietHoursConfig = copy(
        startHour = startHour.coerceIn(0, 23),
        startMinute = startMinute.coerceIn(0, 59),
        endHour = endHour.coerceIn(0, 23),
        endMinute = endMinute.coerceIn(0, 59),
    )

    fun formattedRange(): String = String.format(
        Locale.US,
        "%02d:%02d – %02d:%02d",
        startHour.coerceIn(0, 23),
        startMinute.coerceIn(0, 59),
        endHour.coerceIn(0, 23),
        endMinute.coerceIn(0, 59),
    )
}

data class NotificationGlobalSettings(
    val masterEnabled: Boolean = false,
    val autoAnnounceEnabled: Boolean = false,
    val groupRapidEnabled: Boolean = true,
    val historyEnabled: Boolean = true,
    val retentionOption: NotificationRetentionOption = NotificationRetentionOption.DAYS_3,
    val lockScreenPolicy: LockScreenPrivacyPolicy = LockScreenPrivacyPolicy.SILENCE,
    val quietHours: QuietHoursConfig = QuietHoursConfig(),
)

/**
 * Per-application privacy rule. All toggles default strictly OFF.
 *
 * Dependency rule:
 * [automaticAnnouncement], [readContent], and [saveFullContent] strictly require [processNotifications].
 * Turning [processNotifications] OFF immediately disables all three dependent toggles.
 */
data class AppNotificationRule(
    val packageName: String,
    val appLabel: String = packageName,
    val processNotifications: Boolean = false,
    val automaticAnnouncement: Boolean = false,
    val readContent: Boolean = false,
    val saveFullContent: Boolean = false,
) {
    fun enforceDependencies(): AppNotificationRule = if (!processNotifications) {
        copy(
            automaticAnnouncement = false,
            readContent = false,
            saveFullContent = false,
        )
    } else {
        this
    }
}

/**
 * Combined UI & domain state for a launchable installed app and its rule.
 */
data class AppNotificationConfigItem(
    val packageName: String,
    val appLabel: String,
    val normalizedLabel: String,
    val rule: AppNotificationRule,
    val hasStoredEncryptedContent: Boolean = false,
)

/**
 * Immutable, binder-free extracted notification snapshot.
 * Holds NO live StatusBarNotification, RemoteViews, or PendingIntent references.
 */
data class NotificationPayloadSnapshot(
    val packageName: String,
    val appLabel: String,
    val notificationKey: String,
    val postTimeMs: Long,
    val category: String?,
    val isOngoing: Boolean,
    val isGroupSummary: Boolean,
    val contentAvailability: ContentAvailability,
    val title: String?,
    val body: String?,
    val conversationTitle: String? = null,
    val senderName: String? = null,
    val isInitialSync: Boolean = false,
    val dedupFingerprint: String,
)

data class NotificationHistoryRecord(
    val id: Long,
    val packageName: String,
    val appLabel: String,
    val timestampMs: Long,
    val notificationKey: String,
    val dedupFingerprint: String,
    val category: String?,
    val contentAvailability: ContentAvailability,
    val hasStoredEncryptedContent: Boolean,
    val wasAnnounced: Boolean,
    val wasRemoved: Boolean,
    val title: String? = null,
    val body: String? = null,
)

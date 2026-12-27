package com.jarvis.assistant.notifications.voice

import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.NotificationHistoryRecord
import com.jarvis.assistant.notifications.model.NotificationPayloadSnapshot

/**
 * Deterministic, privacy-respecting spoken templates for automatic notification announcements
 * and voice-triggered notification queries. Never claims content when unavailable or redacted.
 */
object NotificationAnnouncementFormatter {

    const val MAX_SPOKEN_SNIPPET_CHARS = 160
    const val ACCESS_REQUIRED_RESPONSE =
        "Notification access is not enabled yet. Please grant notification access in Settings, sir."
    const val FEATURE_DISABLED_RESPONSE =
        "Notification intelligence is currently turned off in Settings, sir."
    const val HISTORY_DISABLED_RESPONSE =
        "Local notification history is turned off, sir."
    const val NO_RECENT_NOTIFICATIONS_RESPONSE =
        "You have no recent permitted notifications, sir."
    const val STOP_READING_RESPONSE =
        "Stopped reading notifications, sir."

    fun formatSingleAnnouncement(
        snapshot: NotificationPayloadSnapshot,
        includeContent: Boolean,
    ): String {
        val app = snapshot.appLabel.trim().ifBlank { "an app" }
        if (!includeContent || snapshot.contentAvailability != ContentAvailability.AVAILABLE) {
            return "You have a new notification from $app, sir."
        }
        val snippet = buildSpokenContent(
            title = snapshot.title,
            body = snapshot.body,
            sender = snapshot.senderName,
        )
        return if (snippet.isNullOrBlank()) {
            "You have a new notification from $app, sir."
        } else {
            "New notification from $app. $snippet, sir."
        }
    }

    fun formatGroupedAnnouncement(
        snapshots: List<NotificationPayloadSnapshot>,
        includeContentFlags: Map<String, Boolean>,
    ): String {
        if (snapshots.isEmpty()) return ""
        if (snapshots.size == 1) {
            val single = snapshots.first()
            val allowContent = includeContentFlags[single.packageName] == true
            return formatSingleAnnouncement(single, allowContent)
        }
        val distinctApps = snapshots.map { it.appLabel.trim().ifBlank { it.packageName } }.distinct()
        return when {
            distinctApps.size == 1 -> {
                "You have ${snapshots.size} new notifications from ${distinctApps.first()}, sir."
            }
            distinctApps.size == 2 -> {
                "You have ${snapshots.size} new notifications from ${distinctApps[0]} and ${distinctApps[1]}, sir."
            }
            else -> {
                "You have ${snapshots.size} new notifications across ${distinctApps.size} apps, sir."
            }
        }
    }

    fun formatCountResponse(count: Int, appLabel: String? = null): String {
        val target = appLabel?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            target != null && count == 0 -> "You have no saved notifications from $target, sir."
            target != null && count == 1 -> "You have 1 saved notification from $target, sir."
            target != null -> "You have $count saved notifications from $target, sir."
            count == 0 -> "You have no saved notifications, sir."
            count == 1 -> "You have 1 saved notification, sir."
            else -> "You have $count saved notifications, sir."
        }
    }

    fun formatReadHistoryResponse(
        records: List<NotificationHistoryRecord>,
        rulesByPackage: Map<String, AppNotificationRule>,
        requestedAppLabel: String? = null,
        requestedAppRule: AppNotificationRule? = null,
    ): String {
        if (requestedAppLabel != null && requestedAppRule != null && !requestedAppRule.processNotifications) {
            return "Notifications for ${requestedAppLabel.trim()} are disabled in your privacy settings, sir."
        }
        if (records.isEmpty()) {
            return if (requestedAppLabel != null) {
                "You have no recent notifications from ${requestedAppLabel.trim()}, sir."
            } else {
                NO_RECENT_NOTIFICATIONS_RESPONSE
            }
        }

        val items = records.take(3).map { rec ->
            val app = rec.appLabel.trim().ifBlank { rec.packageName }
            val rule = rulesByPackage[rec.packageName]
            val allowContent = rule != null && rule.processNotifications && rule.readContent && rule.saveFullContent
            when {
                !allowContent -> {
                    if (rule?.readContent == false) {
                        "From $app, metadata only because content reading is disabled"
                    } else if (rule?.saveFullContent == false) {
                        "From $app, metadata only because saving full content is disabled"
                    } else {
                        "Notification from $app"
                    }
                }
                rec.contentAvailability == ContentAvailability.REDACTED ->
                    "Notification from $app, content was redacted by Android"
                rec.contentAvailability == ContentAvailability.UNAVAILABLE ->
                    "Notification from $app, text unavailable"
                else -> {
                    val snippet = buildSpokenContent(rec.title, rec.body, sender = null)
                    if (snippet.isNullOrBlank()) {
                        "Notification from $app"
                    } else {
                        "From $app: $snippet"
                    }
                }
            }
        }
        val prefix = if (records.size == 1) {
            "Here is your latest notification."
        } else {
            "Here are your ${items.size} latest notifications."
        }
        return "$prefix ${items.joinToString(". ")}, sir."
    }

    private fun buildSpokenContent(
        title: String?,
        body: String?,
        sender: String?,
    ): String? {
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        val cleanBody = body?.trim()?.takeIf { it.isNotEmpty() }
        val cleanSender = sender?.trim()?.takeIf { it.isNotEmpty() }
        val raw = when {
            cleanSender != null && cleanBody != null -> "$cleanSender says $cleanBody"
            cleanTitle != null && cleanBody != null && !cleanTitle.equals(cleanBody, ignoreCase = true) ->
                "$cleanTitle, $cleanBody"
            cleanBody != null -> cleanBody
            cleanTitle != null -> cleanTitle
            else -> null
        } ?: return null
        return if (raw.length > MAX_SPOKEN_SNIPPET_CHARS) {
            raw.take(MAX_SPOKEN_SNIPPET_CHARS).trimEnd()
        } else {
            raw
        }
    }
}

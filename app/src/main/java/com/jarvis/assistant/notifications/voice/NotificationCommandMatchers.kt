package com.jarvis.assistant.notifications.voice

import com.jarvis.assistant.background.session.ConversationMatchers

sealed interface NotificationVoiceCommand {
    data object StopNotificationReading : NotificationVoiceCommand
    data object CountNotifications : NotificationVoiceCommand
    data object ReadLatestNotifications : NotificationVoiceCommand
    data class ReadAppNotifications(val rawAppName: String) : NotificationVoiceCommand
}

/**
 * Deterministic, exact-phrase matchers for Phase 10 notification voice commands.
 * Uses zero fuzzy matching so arbitrary phrases never trigger notification reads unexpectedly.
 */
object NotificationCommandMatchers {

    val STOP_READING_PHRASES: Set<String> = setOf(
        "stop reading notifications",
        "stop reading notification",
        "stop notification reading",
        "stop notifications",
        "silence notifications",
        "cancel notification reading",
    )

    val COUNT_NOTIFICATIONS_PHRASES: Set<String> = setOf(
        "how many new notifications do i have",
        "how many notifications do i have",
        "how many notifications",
        "count notifications",
        "count my notifications",
        "notification count",
    )

    val READ_LATEST_PHRASES: Set<String> = setOf(
        "read my latest notifications",
        "read my recent notifications",
        "read latest notifications",
        "read recent notifications",
        "read my notifications",
        "read notifications",
        "what notifications do i have",
        "what are my latest notifications",
        "check my notifications",
    )

    val STATIC_GRAMMAR_PHRASES: List<String> = listOf(
        "read my latest notifications",
        "read my recent notifications",
        "what notifications do i have",
        "how many new notifications do i have",
        "how many notifications do i have",
        "stop reading notifications",
        "stop notification reading",
    )

    private val READ_APP_PATTERN_1 =
        Regex("^(?:read|check)(?: my)?(?: latest| recent| new)? ([a-z0-9][a-z0-9+._\\s]{0,35}) notifications?$")
    private val READ_APP_PATTERN_2 =
        Regex("^(?:read|check|any)? ?notifications from ([a-z0-9][a-z0-9+._\\s]{0,35})$")

    private val RESERVED_WORDS = setOf(
        "my",
        "latest",
        "recent",
        "new",
        "all",
        "the",
        "any",
        "saved",
    )

    fun match(rawTranscript: String): NotificationVoiceCommand? {
        val norm = ConversationMatchers.normalizeExact(rawTranscript)
        if (norm.isEmpty()) return null

        if (norm in STOP_READING_PHRASES) {
            return NotificationVoiceCommand.StopNotificationReading
        }
        if (norm in COUNT_NOTIFICATIONS_PHRASES) {
            return NotificationVoiceCommand.CountNotifications
        }
        if (norm in READ_LATEST_PHRASES) {
            return NotificationVoiceCommand.ReadLatestNotifications
        }

        val m1 = READ_APP_PATTERN_1.matchEntire(norm)
        if (m1 != null) {
            val candidate = m1.groupValues[1].trim()
            if (candidate.isNotEmpty() && candidate !in RESERVED_WORDS) {
                return NotificationVoiceCommand.ReadAppNotifications(candidate)
            }
        }
        val m2 = READ_APP_PATTERN_2.matchEntire(norm)
        if (m2 != null) {
            val candidate = m2.groupValues[1].trim()
            if (candidate.isNotEmpty() && candidate !in RESERVED_WORDS) {
                return NotificationVoiceCommand.ReadAppNotifications(candidate)
            }
        }
        return null
    }
}

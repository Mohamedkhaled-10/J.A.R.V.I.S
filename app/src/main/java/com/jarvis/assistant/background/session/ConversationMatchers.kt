package com.jarvis.assistant.background.session

import java.util.Locale

/**
 * Pure, deterministic high-priority exact phrase matchers for Phase 09 continuous conversation.
 *
 * Rules:
 * - Zero fuzzy matching: ONLY exact normalized English phrases are accepted so accidental
 *   similarity (e.g. "stand up", "go to settings") can NEVER prematurely end a conversation.
 */
object ConversationMatchers {

    val STAND_BY_PHRASES: Set<String> = setOf(
        "stand by",
        "standby",
        "go to standby",
        "wait for wake word",
    )

    val LOCAL_TIME_PHRASES: Set<String> = setOf(
        "what time is it",
        "tell me the time",
        "what is the time",
        "current time",
    )

    private val NON_ALNUM = Regex("[^a-z0-9\\s]+")
    private val SPACES = Regex("\\s+")

    fun normalizeExact(raw: String): String {
        val stripped = raw.replace("[unk]", " ")
            .lowercase(Locale.ROOT)
        return NON_ALNUM.replace(stripped, " ")
            .trim()
            .replace(SPACES, " ")
            .removePrefix("jarvis ")
            .removePrefix("hey jarvis ")
            .removePrefix("please ")
            .removeSuffix(" please")
            .removeSuffix(" sir")
            .trim()
    }

    fun isStandByCommand(rawTranscript: String): Boolean {
        val normalized = normalizeExact(rawTranscript)
        return normalized.isNotEmpty() && normalized in STAND_BY_PHRASES
    }

    fun isLocalTimeQuery(rawTranscript: String): Boolean {
        val normalized = normalizeExact(rawTranscript)
        return normalized.isNotEmpty() && normalized in LOCAL_TIME_PHRASES
    }
}

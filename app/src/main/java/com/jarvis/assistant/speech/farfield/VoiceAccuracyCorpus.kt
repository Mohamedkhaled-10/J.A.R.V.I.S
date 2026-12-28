package com.jarvis.assistant.speech.farfield

enum class BenchmarkDistanceBand(val displayLabel: String) {
    NEAR_0_5M("0.5 m"),
    MID_1_0M("1.0 m"),
    FAR_2_0M("2.0 m"),
    VERY_FAR_3_0M("3.0 m"),
}

enum class BenchmarkAcousticCondition(val displayLabel: String) {
    QUIET("Quiet"),
    MODERATE_NOISE("Moderate Noise"),
    FAN_AC("Fan / AC"),
    NORMAL_SPEECH("Normal Speech"),
    QUIET_SPEECH("Quiet Speech"),
}

data class VoiceCorpusPhrase(
    val id: String,
    val phrase: String,
    val category: String,
    val variations: List<String> = emptyList(),
)

/**
 * Fixed local evaluation corpus covering J.A.R.V.I.S device, app, media, weather,
 * usage mode, notification, and conversation control utterances.
 */
object VoiceAccuracyCorpus {
    val PHRASES: List<VoiceCorpusPhrase> = listOf(
        VoiceCorpusPhrase(
            id = "app_whatsapp",
            phrase = "open whatsapp",
            category = "Apps",
            variations = listOf("launch whatsapp", "start whatsapp"),
        ),
        VoiceCorpusPhrase(
            id = "app_spotify",
            phrase = "open spotify",
            category = "Apps",
            variations = listOf("launch spotify"),
        ),
        VoiceCorpusPhrase(
            id = "app_google",
            phrase = "open google",
            category = "Apps",
            variations = listOf("launch google"),
        ),
        VoiceCorpusPhrase(
            id = "weather_briefing",
            phrase = "good morning jarvis",
            category = "Morning",
            variations = listOf("give me my morning briefing"),
        ),
        VoiceCorpusPhrase(
            id = "weather_now",
            phrase = "what is the weather",
            category = "Weather",
            variations = listOf("what's the weather", "will it rain during my commute"),
        ),
        VoiceCorpusPhrase(
            id = "mode_commute",
            phrase = "enable commute mode",
            category = "Modes",
            variations = listOf("activate campus mode", "enable discreet mode"),
        ),
        VoiceCorpusPhrase(
            id = "media_pause",
            phrase = "pause music",
            category = "Media",
            variations = listOf("resume music", "play music"),
        ),
        VoiceCorpusPhrase(
            id = "media_next",
            phrase = "next track",
            category = "Media",
            variations = listOf("previous track", "what's playing"),
        ),
        VoiceCorpusPhrase(
            id = "notif_read",
            phrase = "any new notifications",
            category = "Notifications",
            variations = listOf("read last notification"),
        ),
        VoiceCorpusPhrase(
            id = "conv_time",
            phrase = "what time is it",
            category = "General",
        ),
        VoiceCorpusPhrase(
            id = "conv_standby",
            phrase = "stand by",
            category = "Conversation",
            variations = listOf("go to standby"),
        ),
        VoiceCorpusPhrase(
            id = "sys_home",
            phrase = "go home",
            category = "System",
            variations = listOf("return home"),
        ),
    )

    fun allPhraseStrings(): List<String> = PHRASES.map { it.phrase }
}

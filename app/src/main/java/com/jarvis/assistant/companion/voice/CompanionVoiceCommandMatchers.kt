package com.jarvis.assistant.companion.voice

import com.jarvis.assistant.companion.mode.AssistantUsageMode
import java.util.Locale

sealed interface CompanionVoiceCommand {
    // Weather & Morning Briefing
    data object MorningBriefing : CompanionVoiceCommand
    data object WeatherHome : CompanionVoiceCommand
    data object WeatherUniversity : CompanionVoiceCommand
    data object ClothingAdvice : CompanionVoiceCommand
    data object CommuteRain : CompanionVoiceCommand
    data object MorningTemperature : CompanionVoiceCommand

    // Daily Usage Modes
    data class SwitchMode(val mode: AssistantUsageMode) : CompanionVoiceCommand
    data object ResumeListening : CompanionVoiceCommand
    data object CurrentModeStatus : CompanionVoiceCommand

    // Media & Music Volume Controls
    data object PauseMusic : CompanionVoiceCommand
    data object ResumeMusic : CompanionVoiceCommand
    data object NextTrack : CompanionVoiceCommand
    data object PreviousTrack : CompanionVoiceCommand
    data object WhatIsPlaying : CompanionVoiceCommand
    data object VolumeUp : CompanionVoiceCommand
    data object VolumeDown : CompanionVoiceCommand

    // Far-Field Diagnostic-Only Commands (never auto-execute device actions)
    data object StartVoiceAccuracyTest : CompanionVoiceCommand
    data object ShowMicrophoneStatus : CompanionVoiceCommand
}

/**
 * Exact deterministic matchers for Phase 11 companion, weather, mode, media, and diagnostic voice phrases.
 * Zero fuzzy guessing so unintended side-effects never fire.
 */
object CompanionVoiceCommandMatchers {

    private val PUNCTUATION = Regex("[^a-z0-9'\\s]+")
    private val SPACES = Regex("\\s+")

    private val EXACT_COMMAND_MAP: Map<String, CompanionVoiceCommand> = mapOf(
        // Morning / Weather
        "good morning jarvis" to CompanionVoiceCommand.MorningBriefing,
        "give me my morning briefing" to CompanionVoiceCommand.MorningBriefing,
        "morning briefing" to CompanionVoiceCommand.MorningBriefing,
        "read my morning briefing" to CompanionVoiceCommand.MorningBriefing,
        "what's the weather" to CompanionVoiceCommand.WeatherHome,
        "what is the weather" to CompanionVoiceCommand.WeatherHome,
        "whats the weather" to CompanionVoiceCommand.WeatherHome,
        "what's the weather at home" to CompanionVoiceCommand.WeatherHome,
        "what is the weather at home" to CompanionVoiceCommand.WeatherHome,
        "whats the weather at home" to CompanionVoiceCommand.WeatherHome,
        "weather at home" to CompanionVoiceCommand.WeatherHome,
        "what's the weather at university" to CompanionVoiceCommand.WeatherUniversity,
        "what is the weather at university" to CompanionVoiceCommand.WeatherUniversity,
        "whats the weather at university" to CompanionVoiceCommand.WeatherUniversity,
        "weather at university" to CompanionVoiceCommand.WeatherUniversity,
        "what's the weather on campus" to CompanionVoiceCommand.WeatherUniversity,
        "what is the weather on campus" to CompanionVoiceCommand.WeatherUniversity,
        "what should i wear today" to CompanionVoiceCommand.ClothingAdvice,
        "what should i wear" to CompanionVoiceCommand.ClothingAdvice,
        "will it rain during my commute" to CompanionVoiceCommand.CommuteRain,
        "will it rain today" to CompanionVoiceCommand.CommuteRain,
        "is it going to rain" to CompanionVoiceCommand.CommuteRain,
        "what's the temperature this morning" to CompanionVoiceCommand.MorningTemperature,
        "what is the temperature this morning" to CompanionVoiceCommand.MorningTemperature,
        "whats the temperature this morning" to CompanionVoiceCommand.MorningTemperature,

        // Usage Modes
        "enable commute mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.COMMUTE),
        "activate commute mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.COMMUTE),
        "commute mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.COMMUTE),
        "enable campus mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.CAMPUS),
        "activate campus mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.CAMPUS),
        "campus mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.CAMPUS),
        "enable discreet mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.DISCREET),
        "activate discreet mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.DISCREET),
        "discreet mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.DISCREET),
        "enable morning mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.MORNING),
        "activate morning mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.MORNING),
        "morning mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.MORNING),
        "activate home mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.HOME),
        "enable home mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.HOME),
        "home mode" to CompanionVoiceCommand.SwitchMode(AssistantUsageMode.HOME),
        "resume listening" to CompanionVoiceCommand.ResumeListening,
        "what's my current mode" to CompanionVoiceCommand.CurrentModeStatus,
        "what is my current mode" to CompanionVoiceCommand.CurrentModeStatus,
        "whats my current mode" to CompanionVoiceCommand.CurrentModeStatus,

        // Media & Volume
        "pause music" to CompanionVoiceCommand.PauseMusic,
        "pause the music" to CompanionVoiceCommand.PauseMusic,
        "resume music" to CompanionVoiceCommand.ResumeMusic,
        "play music" to CompanionVoiceCommand.ResumeMusic,
        "play the music" to CompanionVoiceCommand.ResumeMusic,
        "next track" to CompanionVoiceCommand.NextTrack,
        "skip track" to CompanionVoiceCommand.NextTrack,
        "previous track" to CompanionVoiceCommand.PreviousTrack,
        "last track" to CompanionVoiceCommand.PreviousTrack,
        "what's playing" to CompanionVoiceCommand.WhatIsPlaying,
        "what is playing" to CompanionVoiceCommand.WhatIsPlaying,
        "whats playing" to CompanionVoiceCommand.WhatIsPlaying,
        "volume up" to CompanionVoiceCommand.VolumeUp,
        "turn the volume up" to CompanionVoiceCommand.VolumeUp,
        "volume down" to CompanionVoiceCommand.VolumeDown,
        "turn the volume down" to CompanionVoiceCommand.VolumeDown,

        // Far-Field Diagnostics Only
        "start voice accuracy test" to CompanionVoiceCommand.StartVoiceAccuracyTest,
        "show microphone status" to CompanionVoiceCommand.ShowMicrophoneStatus,
    )

    val STATIC_GRAMMAR_PHRASES: List<String> = EXACT_COMMAND_MAP.keys.toList()

    fun match(transcript: String): CompanionVoiceCommand? {
        val cleaned = transcript.lowercase(Locale.ROOT)
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace(PUNCTUATION, " ")
            .replace(SPACES, " ")
            .trim()
        if (cleaned.isEmpty()) return null
        return EXACT_COMMAND_MAP[cleaned]
    }
}

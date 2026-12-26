package com.jarvis.assistant.speech.response

import kotlinx.coroutines.flow.StateFlow

/**
 * Result of a single TTS utterance attempt.
 */
sealed interface SpeechPlaybackResult {
    data class Completed(val utteranceId: String) : SpeechPlaybackResult
    data object Cancelled : SpeechPlaybackResult
    data object Disabled : SpeechPlaybackResult
    data object OfflineVoiceUnavailable : SpeechPlaybackResult
    data class Failed(val message: String) : SpeechPlaybackResult
}

/**
 * Contract for the local-only spoken response TTS engine.
 */
interface JarvisVoiceResponseEngine {
    val snapshot: StateFlow<VoiceResponseSnapshot>
    val configuration: StateFlow<VoiceConfiguration>

    suspend fun initialize(): Boolean
    suspend fun refreshVoices(): List<OfflineVoiceInfo>
    suspend fun speakAndWait(
        text: String,
        utteranceId: String,
        volume: Float = configuration.value.masterVolume,
    ): SpeechPlaybackResult

    fun stopSpeaking()
    fun updateConfiguration(config: VoiceConfiguration): VoiceConfiguration
    fun shutdown()
}

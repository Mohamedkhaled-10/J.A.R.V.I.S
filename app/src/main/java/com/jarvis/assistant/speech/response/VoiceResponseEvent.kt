package com.jarvis.assistant.speech.response

/**
 * Strongly typed lifecycle events emitted by greeting playback and offline TTS.
 */
sealed interface VoiceResponseEvent {
    data class GreetingStarted(val fileName: String) : VoiceResponseEvent
    data class GreetingCompleted(val durationMs: Long) : VoiceResponseEvent
    data class GreetingFailed(val status: GreetingAssetStatus, val message: String) : VoiceResponseEvent
    data object GreetingCancelled : VoiceResponseEvent

    data class SpeechStarted(val utteranceId: String, val text: String) : VoiceResponseEvent
    data class SpeechCompleted(val utteranceId: String) : VoiceResponseEvent
    data class SpeechFailed(val utteranceId: String, val message: String) : VoiceResponseEvent
    data class SpeechCancelled(val utteranceId: String) : VoiceResponseEvent

    data class OfflineVoiceChanged(val voice: OfflineVoiceInfo?) : VoiceResponseEvent
}

/**
 * Queued output request ordered deterministically by [PlaybackPriority].
 */
data class VoiceOutputRequest(
    val id: String,
    val text: String,
    val priority: PlaybackPriority,
    val isGreeting: Boolean = false,
)

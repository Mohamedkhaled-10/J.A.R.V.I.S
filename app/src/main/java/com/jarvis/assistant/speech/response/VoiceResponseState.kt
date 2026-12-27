package com.jarvis.assistant.speech.response

/**
 * Status of the owner-provided greeting audio clip (`assets/audio/welcome_sir.wav`).
 */
enum class GreetingAssetStatus(val displayLabel: String) {
    READY("INSTALLED & READY"),
    WELCOME_CLIP_MISSING("WELCOME_CLIP_MISSING"),
    WELCOME_PLAYBACK_ERROR("WELCOME_PLAYBACK_ERROR"),
    INVALID_FORMAT("INVALID_AUDIO_FORMAT"),
}

/**
 * Playback & TTS lifecycle states surfaced honestly to Settings, Test Console, and Home.
 * VOICE_RESPONSE_ACTIVE is ONLY set while real audio playback is occurring.
 */
enum class VoiceResponseState(
    val displayLabel: String,
    val isPlaying: Boolean = false,
) {
    UNINITIALIZED("UNINITIALIZED"),
    INITIALIZING("INITIALIZING"),
    READY("READY"),
    VOICE_RESPONSE_ACTIVE("VOICE_RESPONSE_ACTIVE", isPlaying = true),
    PLAYING_GREETING("PLAYING GREETING", isPlaying = true),
    OFFLINE_VOICE_UNAVAILABLE("OFFLINE_VOICE_UNAVAILABLE"),
    DISABLED("DISABLED"),
    ERROR("ERROR"),
    SHUT_DOWN("SHUT DOWN"),
}

/**
 * Explicit playback priority order (higher numeric value wins):
 * USER_STOP > EMERGENCY_SHUTDOWN > GREETING > COMMAND_RESPONSE > NOTIFICATION_ANNOUNCEMENT > PREVIEW.
 */
enum class PlaybackPriority(val level: Int) {
    PREVIEW(1),
    NOTIFICATION_ANNOUNCEMENT(2),
    COMMAND_RESPONSE(3),
    GREETING(4),
    EMERGENCY_SHUTDOWN(5),
    USER_STOP(6),
}

/**
 * Metadata describing an installed local offline TTS voice (never network-required).
 */
data class OfflineVoiceInfo(
    val id: String,
    val displayName: String,
    val localeTag: String,
    val networkConnectionRequired: Boolean,
    val quality: Int = 0,
    val latency: Int = 0,
)

/**
 * Metadata read directly from the actual `welcome_sir.wav` header without modifying bytes.
 */
data class GreetingAssetInfo(
    val status: GreetingAssetStatus = GreetingAssetStatus.WELCOME_CLIP_MISSING,
    val fileName: String = "welcome_sir.wav",
    val assetPath: String = "app/src/main/assets/audio/welcome_sir.wav",
    val formatLabel: String = "Unavailable",
    val sampleRateHz: Int = 0,
    val channels: Int = 0,
    val bitsPerSample: Int = 0,
    val sizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val errorDetail: String? = null,
)

/**
 * Complete observable snapshot for Phase 08 Voice Response & Audio Experience UI.
 */
data class VoiceResponseSnapshot(
    val state: VoiceResponseState = VoiceResponseState.UNINITIALIZED,
    val greetingInfo: GreetingAssetInfo = GreetingAssetInfo(),
    val selectedVoice: OfflineVoiceInfo? = null,
    val availableOfflineVoices: List<OfflineVoiceInfo> = emptyList(),
    val ttsInitialized: Boolean = false,
    val activePlaybackLabel: String = "IDLE",
    val activePriority: PlaybackPriority? = null,
    val lastSpokenText: String? = null,
    val lastPlaybackResult: String? = null,
    val lastError: String? = null,
    val enginePackageName: String? = null,
)

package com.jarvis.assistant.speech.response

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Abstraction for AudioFocus handling so output coordination is cleanly testable on JVM/Robolectric.
 */
interface AudioFocusController {
    fun requestAssistantFocus(duckOtherMedia: Boolean): Boolean
    fun abandonFocus()
}

class AndroidAudioFocusController(
    context: Context,
) : AudioFocusController {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var activeRequest: AudioFocusRequest? = null

    override fun requestAssistantFocus(duckOtherMedia: Boolean): Boolean {
        val manager = audioManager ?: return true
        val focusGain = if (duckOtherMedia) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        } else {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(focusGain)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { /* handled cleanly by transient focus */ }
                .build()
            activeRequest = request
            manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                focusGain,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    override fun abandonFocus() {
        val manager = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeRequest?.let { manager.abandonAudioFocusRequest(it) }
                activeRequest = null
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(null)
            }
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }
}

/**
 * Shared single-output audio coordinator guaranteeing:
 * - Greeting audio (`welcome_sir.wav`) and Android TTS NEVER play simultaneously.
 * - Deterministic priority order: USER_STOP > EMERGENCY_SHUTDOWN > GREETING > COMMAND_RESPONSE > PREVIEW.
 * - Controlled AudioFocus with optional ducking (never forces max volume).
 * - Immediate stop & cleanup on user STOP or service shutdown.
 * - Honest `VOICE_RESPONSE_ACTIVE` / `PLAYING_GREETING` state only during actual playback.
 */
class JarvisAudioOutputCoordinator(
    private val greetingAudioManager: GreetingAudioManager,
    private val ttsEngine: JarvisVoiceResponseEngine,
    private val audioFocusController: AudioFocusController,
) {
    private val outputMutex = Mutex()
    private val responseQueue = VoiceResponseQueue()

    @Volatile
    private var currentPriority: PlaybackPriority? = null

    private val _snapshot = MutableStateFlow(
        VoiceResponseSnapshot(
            greetingInfo = greetingAudioManager.inspectAsset(),
            state = ttsEngine.snapshot.value.state,
        ),
    )
    val snapshot: StateFlow<VoiceResponseSnapshot> = _snapshot.asStateFlow()

    val configuration: StateFlow<VoiceConfiguration> get() = ttsEngine.configuration

    fun isAnyOutputActive(): Boolean =
        greetingAudioManager.isPlaying() ||
            ttsEngine.snapshot.value.state.isPlaying ||
            currentPriority != null

    suspend fun initializeTts(): Boolean {
        val ok = ttsEngine.initialize()
        syncFromEngines()
        return ok
    }

    suspend fun refreshGreetingAndVoices() {
        val greeting = greetingAudioManager.inspectAsset()
        val voices = if (ttsEngine.snapshot.value.ttsInitialized) {
            ttsEngine.refreshVoices()
        } else {
            ttsEngine.snapshot.value.availableOfflineVoices
        }
        syncFromEngines(greetingOverride = greeting, voicesOverride = voices)
    }

    suspend fun playOriginalGreeting(
        priority: PlaybackPriority = PlaybackPriority.GREETING,
    ): GreetingPlaybackResult {
        if (currentPriority != null && priority.level < currentPriority!!.level) {
            return GreetingPlaybackResult.Failed(
                GreetingAssetStatus.WELCOME_PLAYBACK_ERROR,
                "Skipped because higher-priority playback is active.",
            )
        }
        if (currentPriority != null) {
            stopAllOutput()
        }

        return outputMutex.withLock {
            currentPriority = priority
            val cfg = ttsEngine.configuration.value
            val focusGranted = audioFocusController.requestAssistantFocus(cfg.duckOtherMedia)
            if (!focusGranted) {
                // Respect OS focus denial (e.g. phone call / DND) gently without crashing.
                val msg = "Audio focus denied by system (call or media priority)."
                currentPriority = null
                _snapshot.update {
                    it.copy(
                        activePlaybackLabel = "IDLE",
                        activePriority = null,
                        lastPlaybackResult = msg,
                        lastError = msg,
                    )
                }
                return@withLock GreetingPlaybackResult.Failed(
                    GreetingAssetStatus.WELCOME_PLAYBACK_ERROR,
                    msg,
                )
            }

            _snapshot.update {
                it.copy(
                    state = VoiceResponseState.PLAYING_GREETING,
                    activePlaybackLabel = "PLAYING GREETING",
                    activePriority = priority,
                    lastError = null,
                )
            }

            try {
                val result = greetingAudioManager.playGreeting(volume = cfg.masterVolume)
                val info = greetingAudioManager.cachedInfo()
                val label = when (result) {
                    is GreetingPlaybackResult.Completed -> "Greeting completed (${result.durationMs} ms)"
                    GreetingPlaybackResult.Cancelled -> "Greeting cancelled"
                    GreetingPlaybackResult.AlreadyPlaying -> "Greeting already playing"
                    is GreetingPlaybackResult.Failed -> result.message
                }
                _snapshot.update {
                    it.copy(
                        greetingInfo = info,
                        state = ttsEngine.snapshot.value.state,
                        activePlaybackLabel = "IDLE",
                        activePriority = null,
                        lastPlaybackResult = label,
                        lastError = (result as? GreetingPlaybackResult.Failed)?.message,
                    )
                }
                result
            } finally {
                currentPriority = null
                audioFocusController.abandonFocus()
            }
        }
    }

    suspend fun speakTextAndWait(
        text: String,
        priority: PlaybackPriority = PlaybackPriority.COMMAND_RESPONSE,
        utteranceId: String = "jarvis-${UUID.randomUUID()}",
    ): SpeechPlaybackResult {
        val cfg = ttsEngine.configuration.value
        if (!cfg.spokenResponsesEnabled) {
            return SpeechPlaybackResult.Disabled
        }
        val active = currentPriority
        if (active != null && priority.level < active.level) {
            // Never interrupt greeting or command response with lower-priority preview.
            responseQueue.enqueue(VoiceOutputRequest(utteranceId, text, priority), active)
            return SpeechPlaybackResult.Cancelled
        }
        if (active != null) {
            stopAllOutput()
        }

        return outputMutex.withLock {
            currentPriority = priority
            val focusGranted = audioFocusController.requestAssistantFocus(cfg.duckOtherMedia)
            if (!focusGranted) {
                val msg = "Audio focus denied by system."
                currentPriority = null
                _snapshot.update {
                    it.copy(
                        activePlaybackLabel = "IDLE",
                        activePriority = null,
                        lastPlaybackResult = msg,
                        lastError = msg,
                    )
                }
                return@withLock SpeechPlaybackResult.Failed(msg)
            }

            _snapshot.update {
                it.copy(
                    state = VoiceResponseState.VOICE_RESPONSE_ACTIVE,
                    activePlaybackLabel = "SPEAKING",
                    activePriority = priority,
                    lastSpokenText = text,
                    lastError = null,
                )
            }

            try {
                val result = ttsEngine.speakAndWait(
                    text = text,
                    utteranceId = utteranceId,
                    volume = cfg.masterVolume,
                )
                val label = when (result) {
                    is SpeechPlaybackResult.Completed -> "Spoken: \"$text\""
                    SpeechPlaybackResult.Cancelled -> "Speech cancelled"
                    SpeechPlaybackResult.Disabled -> "Spoken responses disabled"
                    SpeechPlaybackResult.OfflineVoiceUnavailable -> "Offline English (US) voice unavailable"
                    is SpeechPlaybackResult.Failed -> result.message
                }
                syncFromEngines(lastResultOverride = label, lastErrorOverride = when (result) {
                    is SpeechPlaybackResult.Failed -> result.message
                    SpeechPlaybackResult.OfflineVoiceUnavailable -> "Offline English (US) voice unavailable."
                    else -> null
                })
                result
            } finally {
                currentPriority = null
                audioFocusController.abandonFocus()
            }
        }
    }

    fun stopAllOutput() {
        responseQueue.clear()
        currentPriority = null
        greetingAudioManager.cancelPlayback()
        ttsEngine.stopSpeaking()
        audioFocusController.abandonFocus()
        syncFromEngines(lastResultOverride = "Playback stopped")
    }

    fun updateConfiguration(config: VoiceConfiguration): VoiceConfiguration {
        val saved = ttsEngine.updateConfiguration(config)
        syncFromEngines()
        return saved
    }

    fun shutdown() {
        responseQueue.clear()
        currentPriority = null
        greetingAudioManager.release()
        if (ttsEngine.configuration.value.stopSpeechOnShutdown) {
            ttsEngine.stopSpeaking()
        }
        ttsEngine.shutdown()
        audioFocusController.abandonFocus()
        syncFromEngines()
    }

    private fun syncFromEngines(
        greetingOverride: GreetingAssetInfo? = null,
        voicesOverride: List<OfflineVoiceInfo>? = null,
        lastResultOverride: String? = null,
        lastErrorOverride: String? = null,
    ) {
        val ttsSnap = ttsEngine.snapshot.value
        val greeting = greetingOverride ?: greetingAudioManager.cachedInfo()
        _snapshot.update { prev ->
            prev.copy(
                state = if (greetingAudioManager.isPlaying()) VoiceResponseState.PLAYING_GREETING else ttsSnap.state,
                greetingInfo = greeting,
                selectedVoice = ttsSnap.selectedVoice,
                availableOfflineVoices = voicesOverride ?: ttsSnap.availableOfflineVoices,
                ttsInitialized = ttsSnap.ttsInitialized,
                activePlaybackLabel = if (isAnyOutputActive()) prev.activePlaybackLabel else "IDLE",
                activePriority = currentPriority,
                lastSpokenText = ttsSnap.lastSpokenText ?: prev.lastSpokenText,
                lastPlaybackResult = lastResultOverride ?: ttsSnap.lastPlaybackResult ?: prev.lastPlaybackResult,
                lastError = lastErrorOverride ?: ttsSnap.lastError,
                enginePackageName = ttsSnap.enginePackageName,
            )
        }
    }
}

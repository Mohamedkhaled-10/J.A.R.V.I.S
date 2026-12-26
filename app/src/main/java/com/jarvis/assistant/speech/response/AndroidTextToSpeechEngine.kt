package com.jarvis.assistant.speech.response

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Abstraction over Android [TextToSpeech] for clean JVM/Robolectric unit testing.
 */
interface TtsPlatformAdapter {
    val enginePackageName: String?
    fun initialize(onInitStatus: (Int) -> Unit)
    fun getVoiceCandidates(): List<OfflineVoiceResolver.VoiceCandidate>
    fun selectVoiceById(voiceId: String): Boolean
    fun setSpeechRate(rate: Float)
    fun setPitch(pitch: Float)
    fun setAudioAttributes(attributes: AudioAttributes)
    fun setListener(
        onStart: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (String, String) -> Unit,
        onStop: (String) -> Unit,
    )
    fun speak(text: String, utteranceId: String, volume: Float): Int
    fun stop(): Int
    fun shutdown()
}

class AndroidTtsPlatformAdapter(
    context: Context,
) : TtsPlatformAdapter {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var tts: TextToSpeech? = null

    override val enginePackageName: String?
        get() = try {
            tts?.defaultEngine
        } catch (_: Throwable) {
            null
        }

    override fun initialize(onInitStatus: (Int) -> Unit) {
        val createBlock = Runnable {
            try {
                tts?.shutdown()
                tts = TextToSpeech(appContext) { status ->
                    onInitStatus(status)
                }
            } catch (_: Throwable) {
                onInitStatus(TextToSpeech.ERROR)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            createBlock.run()
        } else {
            mainHandler.post(createBlock)
        }
    }

    override fun getVoiceCandidates(): List<OfflineVoiceResolver.VoiceCandidate> {
        val engine = tts ?: return emptyList()
        return try {
            engine.voices.orEmpty().map { OfflineVoiceResolver.fromAndroidVoice(it) }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override fun selectVoiceById(voiceId: String): Boolean {
        val engine = tts ?: return false
        return try {
            val target = engine.voices.orEmpty().firstOrNull { it.name == voiceId } ?: return false
            if (target.isNetworkConnectionRequired) return false
            val langResult = engine.setLanguage(Locale.US)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                return false
            }
            engine.setVoice(target) == TextToSpeech.SUCCESS
        } catch (_: Throwable) {
            false
        }
    }

    override fun setSpeechRate(rate: Float) {
        try {
            tts?.setSpeechRate(rate)
        } catch (_: Throwable) {
            // Ignored
        }
    }

    override fun setPitch(pitch: Float) {
        try {
            tts?.setPitch(pitch)
        } catch (_: Throwable) {
            // Ignored
        }
    }

    override fun setAudioAttributes(attributes: AudioAttributes) {
        try {
            tts?.setAudioAttributes(attributes)
        } catch (_: Throwable) {
            // Ignored
        }
    }

    override fun setListener(
        onStart: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (String, String) -> Unit,
        onStop: (String) -> Unit,
    ) {
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId != null) onStart(utteranceId)
            }

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null) onDone(utteranceId)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) onError(utteranceId, "TextToSpeech synthesis error.")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId != null) onError(utteranceId, "TextToSpeech error code $errorCode.")
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId != null) onStop(utteranceId)
            }
        })
    }

    override fun speak(text: String, utteranceId: String, volume: Float): Int {
        val engine = tts ?: return TextToSpeech.ERROR
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f))
        }
        return engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
    }

    override fun stop(): Int = try {
        tts?.stop() ?: TextToSpeech.SUCCESS
    } catch (_: Throwable) {
        TextToSpeech.ERROR
    }

    override fun shutdown() {
        val engine = tts
        tts = null
        try {
            engine?.stop()
            engine?.shutdown()
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }
}

/**
 * Local-only Android TextToSpeech engine enforcing:
 * - Asynchronous initialization (never calls speak() prior to init success).
 * - Strict offline English (US) voice selection via [OfflineVoiceResolver] (`isNetworkConnectionRequired == false`).
 * - Actual completion/error tracking via [UtteranceProgressListener].
 * - Zero cloud TTS, zero INTERNET permission, graceful `OFFLINE_VOICE_UNAVAILABLE` handling.
 */
class AndroidTextToSpeechEngine(
    private val context: Context,
    private val configStore: VoiceConfigurationStore,
    private val adapter: TtsPlatformAdapter = AndroidTtsPlatformAdapter(context),
    private val onEvent: (VoiceResponseEvent) -> Unit = {},
) : JarvisVoiceResponseEngine {

    private val _configuration = MutableStateFlow(configStore.load().validated())
    override val configuration: StateFlow<VoiceConfiguration> = _configuration.asStateFlow()

    private val _snapshot = MutableStateFlow(
        VoiceResponseSnapshot(
            state = if (_configuration.value.spokenResponsesEnabled) {
                VoiceResponseState.UNINITIALIZED
            } else {
                VoiceResponseState.DISABLED
            },
        ),
    )
    override val snapshot: StateFlow<VoiceResponseSnapshot> = _snapshot.asStateFlow()

    private val initialized = AtomicBoolean(false)
    private val pendingUtterances = ConcurrentHashMap<String, CompletableDeferred<SpeechPlaybackResult>>()

    @Volatile
    private var initDeferred: CompletableDeferred<Boolean>? = null

    override suspend fun initialize(): Boolean {
        if (initialized.get() && _snapshot.value.selectedVoice != null) {
            return true
        }
        initDeferred?.let { return it.await() }

        val deferred = CompletableDeferred<Boolean>()
        initDeferred = deferred
        _snapshot.update {
            it.copy(
                state = VoiceResponseState.INITIALIZING,
                lastError = null,
            )
        }

        adapter.initialize { status ->
            if (status != TextToSpeech.SUCCESS) {
                initialized.set(false)
                _snapshot.update {
                    it.copy(
                        ttsInitialized = false,
                        state = VoiceResponseState.ERROR,
                        lastError = "Android TextToSpeech failed to initialize (status $status).",
                        lastPlaybackResult = "TTS initialization failed",
                    )
                }
                deferred.complete(false)
                initDeferred = null
                return@initialize
            }

            initialized.set(true)
            adapter.setAudioAttributes(GreetingAudioManager.defaultAudioAttributes())
            adapter.setListener(
                onStart = { id ->
                    val text = _snapshot.value.lastSpokenText.orEmpty()
                    _snapshot.update {
                        it.copy(
                            state = VoiceResponseState.VOICE_RESPONSE_ACTIVE,
                            activePlaybackLabel = "SPEAKING",
                        )
                    }
                    onEvent(VoiceResponseEvent.SpeechStarted(id, text))
                },
                onDone = { id ->
                    onEvent(VoiceResponseEvent.SpeechCompleted(id))
                    pendingUtterances.remove(id)?.complete(SpeechPlaybackResult.Completed(id))
                    resetStateAfterPlayback("Completed")
                },
                onError = { id, err ->
                    onEvent(VoiceResponseEvent.SpeechFailed(id, err))
                    pendingUtterances.remove(id)?.complete(SpeechPlaybackResult.Failed(err))
                    _snapshot.update {
                        it.copy(
                            state = if (it.selectedVoice != null) VoiceResponseState.READY else VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE,
                            activePlaybackLabel = "IDLE",
                            lastError = err,
                            lastPlaybackResult = "Speech error",
                        )
                    }
                },
                onStop = { id ->
                    onEvent(VoiceResponseEvent.SpeechCancelled(id))
                    pendingUtterances.remove(id)?.complete(SpeechPlaybackResult.Cancelled)
                    resetStateAfterPlayback("Cancelled")
                },
            )

            val selected = applyOfflineVoiceSelection()
            applyProsody(_configuration.value)
            _snapshot.update {
                it.copy(
                    ttsInitialized = true,
                    enginePackageName = adapter.enginePackageName,
                    lastError = if (selected == null) {
                        "No installed offline English (US) TTS voice found. Network voices are rejected."
                    } else {
                        null
                    },
                )
            }
            deferred.complete(selected != null)
            initDeferred = null
        }

        return deferred.await()
    }

    override suspend fun refreshVoices(): List<OfflineVoiceInfo> {
        if (!initialized.get()) {
            initialize()
        }
        val candidates = adapter.getVoiceCandidates()
        val eligible = OfflineVoiceResolver.filterEligible(candidates)
        val selected = OfflineVoiceResolver.resolvePreferred(candidates, _configuration.value.selectedVoiceId)
        val applied = if (selected != null) adapter.selectVoiceById(selected.id) else false
        val activeVoice = if (applied) selected else null
        _snapshot.update {
            it.copy(
                availableOfflineVoices = eligible,
                selectedVoice = activeVoice,
                state = when {
                    !_configuration.value.spokenResponsesEnabled -> VoiceResponseState.DISABLED
                    !initialized.get() -> VoiceResponseState.ERROR
                    activeVoice == null -> VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE
                    else -> VoiceResponseState.READY
                },
                lastError = if (activeVoice == null) {
                    "No offline English (US) voice installed on device."
                } else {
                    null
                },
                enginePackageName = adapter.enginePackageName,
            )
        }
        onEvent(VoiceResponseEvent.OfflineVoiceChanged(activeVoice))
        return eligible
    }

    override suspend fun speakAndWait(
        text: String,
        utteranceId: String,
        volume: Float,
    ): SpeechPlaybackResult {
        val cfg = _configuration.value
        if (!cfg.spokenResponsesEnabled) {
            return SpeechPlaybackResult.Disabled
        }
        if (text.isBlank()) {
            return SpeechPlaybackResult.Failed("Speech text is blank.")
        }
        if (!initialized.get()) {
            val ok = initialize()
            if (!ok) {
                return if (_snapshot.value.state == VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE) {
                    SpeechPlaybackResult.OfflineVoiceUnavailable
                } else {
                    SpeechPlaybackResult.Failed(_snapshot.value.lastError ?: "TTS unavailable.")
                }
            }
        }
        val voice = _snapshot.value.selectedVoice
        if (voice == null || voice.networkConnectionRequired) {
            _snapshot.update { it.copy(state = VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE) }
            return SpeechPlaybackResult.OfflineVoiceUnavailable
        }

        applyProsody(cfg)
        val deferred = CompletableDeferred<SpeechPlaybackResult>()
        pendingUtterances[utteranceId] = deferred
        _snapshot.update {
            it.copy(
                lastSpokenText = text,
                lastError = null,
            )
        }

        val queueResult = adapter.speak(text, utteranceId, volume.coerceIn(0f, 1f))
        if (queueResult != TextToSpeech.SUCCESS) {
            pendingUtterances.remove(utteranceId)
            val err = "TextToSpeech.speak() returned error ($queueResult)."
            _snapshot.update {
                it.copy(
                    state = VoiceResponseState.READY,
                    activePlaybackLabel = "IDLE",
                    lastError = err,
                    lastPlaybackResult = err,
                )
            }
            onEvent(VoiceResponseEvent.SpeechFailed(utteranceId, err))
            return SpeechPlaybackResult.Failed(err)
        }

        return try {
            deferred.await()
        } catch (_: CancellationException) {
            stopSpeaking()
            pendingUtterances.remove(utteranceId)
            SpeechPlaybackResult.Cancelled
        }
    }

    override fun stopSpeaking() {
        adapter.stop()
        pendingUtterances.entries.forEach { (id, deferred) ->
            if (!deferred.isCompleted) {
                onEvent(VoiceResponseEvent.SpeechCancelled(id))
                deferred.complete(SpeechPlaybackResult.Cancelled)
            }
        }
        pendingUtterances.clear()
        resetStateAfterPlayback("Stopped")
    }

    override fun updateConfiguration(config: VoiceConfiguration): VoiceConfiguration {
        val saved = configStore.save(config)
        _configuration.value = saved
        if (initialized.get()) {
            applyProsody(saved)
            if (saved.selectedVoiceId != _snapshot.value.selectedVoice?.id) {
                applyOfflineVoiceSelection()
            }
        }
        _snapshot.update {
            it.copy(
                state = when {
                    !saved.spokenResponsesEnabled -> VoiceResponseState.DISABLED
                    !initialized.get() -> it.state
                    it.selectedVoice == null -> VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE
                    it.state.isPlaying -> it.state
                    else -> VoiceResponseState.READY
                },
            )
        }
        return saved
    }

    override fun shutdown() {
        stopSpeaking()
        initialized.set(false)
        adapter.shutdown()
        _snapshot.update {
            it.copy(
                ttsInitialized = false,
                state = VoiceResponseState.SHUT_DOWN,
                activePlaybackLabel = "IDLE",
            )
        }
    }

    private fun applyOfflineVoiceSelection(): OfflineVoiceInfo? {
        val candidates = adapter.getVoiceCandidates()
        val eligible = OfflineVoiceResolver.filterEligible(candidates)
        val preferred = OfflineVoiceResolver.resolvePreferred(candidates, _configuration.value.selectedVoiceId)
        val applied = preferred != null && adapter.selectVoiceById(preferred.id)
        val active = if (applied) preferred else null
        _snapshot.update {
            it.copy(
                availableOfflineVoices = eligible,
                selectedVoice = active,
                state = when {
                    !_configuration.value.spokenResponsesEnabled -> VoiceResponseState.DISABLED
                    active == null -> VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE
                    else -> VoiceResponseState.READY
                },
            )
        }
        onEvent(VoiceResponseEvent.OfflineVoiceChanged(active))
        return active
    }

    private fun applyProsody(cfg: VoiceConfiguration) {
        adapter.setSpeechRate(cfg.speechRate)
        adapter.setPitch(cfg.pitch)
    }

    private fun resetStateAfterPlayback(resultLabel: String) {
        _snapshot.update {
            it.copy(
                state = when {
                    !_configuration.value.spokenResponsesEnabled -> VoiceResponseState.DISABLED
                    !initialized.get() -> VoiceResponseState.SHUT_DOWN
                    it.selectedVoice == null -> VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE
                    else -> VoiceResponseState.READY
                },
                activePlaybackLabel = "IDLE",
                lastPlaybackResult = resultLabel,
            )
        }
    }

    companion object {
        fun openInstallTtsDataScreen(context: Context): Boolean {
            val installIntent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(installIntent)
                true
            } catch (_: Throwable) {
                openTtsSettingsScreen(context)
            }
        }

        fun openTtsSettingsScreen(context: Context): Boolean {
            val settingsIntent = Intent("com.android.settings.TTS_SETTINGS").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(settingsIntent)
                true
            } catch (_: Throwable) {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }
}

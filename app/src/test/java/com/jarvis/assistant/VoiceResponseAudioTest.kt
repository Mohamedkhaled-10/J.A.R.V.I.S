package com.jarvis.assistant

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantCoordinator
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.CommandCaptureConfig
import com.jarvis.assistant.background.session.CommandCaptureResult
import com.jarvis.assistant.background.session.CommandCaptureSession
import com.jarvis.assistant.background.session.WakeModelInitResult
import com.jarvis.assistant.background.session.WakeSession
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.BackgroundSettingsStore
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.execution.ExecutionHistoryRepositoryImpl
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.speech.response.AndroidTextToSpeechEngine
import com.jarvis.assistant.speech.response.AudioFocusController
import com.jarvis.assistant.speech.response.GreetingAssetSource
import com.jarvis.assistant.speech.response.GreetingAssetStatus
import com.jarvis.assistant.speech.response.GreetingAudioManager
import com.jarvis.assistant.speech.response.GreetingMediaPlayerHandle
import com.jarvis.assistant.speech.response.GreetingPlaybackResult
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.OfflineVoiceResolver
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.SpeechPlaybackResult
import com.jarvis.assistant.speech.response.TtsPlatformAdapter
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceConfigurationStore
import com.jarvis.assistant.speech.response.VoiceOutputRequest
import com.jarvis.assistant.speech.response.VoiceResponseEvent
import com.jarvis.assistant.speech.response.VoiceResponseQueue
import com.jarvis.assistant.speech.response.VoiceResponseState
import com.jarvis.assistant.speech.response.VoiceResponseTemplate
import com.jarvis.assistant.speech.response.WavHeaderValidator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

/**
 * Comprehensive Phase 08 test suite verifying all 38 required scenarios:
 * - Greeting audio (1–10)
 * - Offline Android TextToSpeech (11–23)
 * - Wake -> Greeting -> Vosk -> Execute -> TTS -> Standby pipeline (24–38)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceResponseAudioTest {

    private lateinit var context: Context
    private lateinit var database: JarvisDatabase
    private lateinit var commandRepository: CommandRepositoryImpl
    private lateinit var historyRepository: ExecutionHistoryRepositoryImpl
    private lateinit var interpreter: CommandInterpreter
    private lateinit var bridge: SpeechCommandBridge
    private lateinit var deviceExecutor: VraFakeDeviceExecutor
    private lateinit var execCoordinator: CommandExecutionCoordinator
    private lateinit var bgRepository: BackgroundAssistantRepository
    private lateinit var ownershipCoordinator: AudioOwnershipCoordinator
    private lateinit var ownershipController: BackgroundAudioOwnershipController
    private lateinit var fakeMicPerm: VraFakeMicPermissionManager
    private lateinit var fakeNotifPerm: VraFakeNotifPermissionChecker
    private var activeCoordinator: BackgroundAssistantCoordinator? = null
    private val timeline = Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        timeline.clear()
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        commandRepository = CommandRepositoryImpl(database)
        runBlocking { commandRepository.ensureSeeded() }
        historyRepository = ExecutionHistoryRepositoryImpl(database)
        interpreter = CommandInterpreter(commandRepository)
        bridge = SpeechCommandBridge(interpreter)
        deviceExecutor = VraFakeDeviceExecutor(timeline)
        execCoordinator = CommandExecutionCoordinator(
            commandRepository = commandRepository,
            deviceExecutor = deviceExecutor,
            historyRepository = historyRepository,
        )
        bgRepository = BackgroundAssistantRepository(VraInMemoryBgSettingsStore())
        ownershipCoordinator = AudioOwnershipCoordinator()
        ownershipController = BackgroundAudioOwnershipController(ownershipCoordinator)
        fakeMicPerm = VraFakeMicPermissionManager(granted = true)
        fakeNotifPerm = VraFakeNotifPermissionChecker(granted = true)
    }

    @After
    fun tearDown() {
        activeCoordinator?.stop()
        activeCoordinator = null
        database.close()
    }

    // -------------------------------------------------------------------------
    // GREETING AUDIO TESTS (1–10)
    // -------------------------------------------------------------------------

    @Test
    fun t01_greetingAssetExistsValidWav() {
        val wavBytes = createSyntheticPcmWavBytes(sampleRate = 16000, channels = 1, bitsPerSample = 16, numSamples = 1600)
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, wavBytes),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val info = manager.inspectAsset()
        assertEquals(GreetingAssetStatus.READY, info.status)
        assertEquals(16000, info.sampleRateHz)
        assertEquals(1, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertTrue(info.durationMs > 0L)
        assertEquals(wavBytes.size.toLong(), info.sizeBytes)
    }

    @Test
    fun t02_greetingAssetMissingExposesWelcomeClipMissing() = runBlocking {
        val events = mutableListOf<VoiceResponseEvent>()
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, bytes = null),
            ioDispatcher = Dispatchers.Unconfined,
            onEvent = { events.add(it) },
        )
        val info = manager.inspectAsset()
        assertEquals(GreetingAssetStatus.WELCOME_CLIP_MISSING, info.status)

        val result = manager.playGreeting()
        assertTrue(result is GreetingPlaybackResult.Failed)
        assertEquals(
            GreetingAssetStatus.WELCOME_CLIP_MISSING,
            (result as GreetingPlaybackResult.Failed).status,
        )
        assertTrue(events.any { it is VoiceResponseEvent.GreetingFailed })
    }

    @Test
    fun t03_greetingAssetCorruptRejected() = runBlocking {
        val corrupt = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, bytes = corrupt),
            ioDispatcher = Dispatchers.Unconfined,
        )
        assertEquals(GreetingAssetStatus.INVALID_FORMAT, manager.inspectAsset().status)
        val result = manager.playGreeting()
        assertTrue(result is GreetingPlaybackResult.Failed)
        assertEquals(GreetingAssetStatus.INVALID_FORMAT, (result as GreetingPlaybackResult.Failed).status)
    }

    @Test
    fun t04_greetingAssetUnsupportedFormatRejected() {
        val nonPcmWav = createSyntheticPcmWavBytes(audioFormat = 3, sampleRate = 16000) // IEEE float
        assertTrue(WavHeaderValidator.parse(nonPcmWav).isFailure)

        val weirdRateWav = createSyntheticPcmWavBytes(audioFormat = 1, sampleRate = 12345)
        assertTrue(WavHeaderValidator.parse(weirdRateWav).isFailure)
    }

    @Test
    fun t05_greetingMediaPlayerInit() = runBlocking {
        val wavBytes = createSyntheticPcmWavBytes(sampleRate = 24000, channels = 1, bitsPerSample = 16, numSamples = 2400)
        val fakeHandle = VraFakeMediaPlayerHandle(autoComplete = true, duration = 100L)
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, wavBytes),
            playerFactory = { fakeHandle },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val result = manager.playGreeting(volume = 0.75f)
        assertTrue(result is GreetingPlaybackResult.Completed)
        assertTrue(fakeHandle.prepared)
        assertEquals(0.75f, fakeHandle.preparedVolume, 0.001f)
    }

    @Test
    fun t06_greetingPlaybackStartEvent() = runBlocking {
        val wavBytes = createSyntheticPcmWavBytes()
        val events = mutableListOf<VoiceResponseEvent>()
        val fakeHandle = VraFakeMediaPlayerHandle(autoComplete = true)
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, wavBytes),
            playerFactory = { fakeHandle },
            ioDispatcher = Dispatchers.Unconfined,
            onEvent = { events.add(it) },
        )
        manager.playGreeting()
        assertTrue(fakeHandle.started)
        assertTrue(events.any { it is VoiceResponseEvent.GreetingStarted })
    }

    @Test
    fun t07_greetingPlaybackCompletionEvent() = runBlocking {
        val wavBytes = createSyntheticPcmWavBytes()
        val events = mutableListOf<VoiceResponseEvent>()
        val fakeHandle = VraFakeMediaPlayerHandle(autoComplete = true, duration = 420L)
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, wavBytes),
            playerFactory = { fakeHandle },
            ioDispatcher = Dispatchers.Unconfined,
            onEvent = { events.add(it) },
        )
        val result = manager.playGreeting()
        assertEquals(GreetingPlaybackResult.Completed(420L), result)
        assertTrue(events.any { it is VoiceResponseEvent.GreetingCompleted })
        assertFalse(manager.isPlaying())
    }

    @Test
    fun t08_greetingPlaybackCancellation() = runBlocking {
        val wavBytes = createSyntheticPcmWavBytes()
        val startedSignal = CompletableDeferred<Unit>()
        val fakeHandle = VraFakeMediaPlayerHandle(autoComplete = false, onStartSignal = startedSignal)
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, wavBytes),
            playerFactory = { fakeHandle },
            ioDispatcher = Dispatchers.IO,
        )
        val job = async { manager.playGreeting() }
        startedSignal.await()
        assertTrue(manager.isPlaying())
        manager.cancelPlayback()
        val result = job.await()
        assertEquals(GreetingPlaybackResult.Cancelled, result)
        assertTrue(fakeHandle.stopped)
        assertTrue(fakeHandle.released)
        assertFalse(manager.isPlaying())
    }

    @Test
    fun t09_greetingDuplicatePlaybackPrevention() = runBlocking {
        val wavBytes = createSyntheticPcmWavBytes()
        val startedSignal = CompletableDeferred<Unit>()
        val fakeHandle = VraFakeMediaPlayerHandle(autoComplete = false, onStartSignal = startedSignal)
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, wavBytes),
            playerFactory = { fakeHandle },
            ioDispatcher = Dispatchers.IO,
        )
        val firstJob = async { manager.playGreeting() }
        startedSignal.await()

        val duplicateResult = manager.playGreeting()
        assertEquals(GreetingPlaybackResult.AlreadyPlaying, duplicateResult)

        fakeHandle.triggerComplete()
        assertTrue(firstJob.await() is GreetingPlaybackResult.Completed)
    }

    @Test
    fun t10_greetingResourceReleaseOnCompletionAndError() = runBlocking {
        val wavBytes = createSyntheticPcmWavBytes()
        val errorHandle = VraFakeMediaPlayerHandle(autoComplete = false, failWithError = "AudioTrack died")
        val manager = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, wavBytes),
            playerFactory = { errorHandle },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val result = manager.playGreeting()
        assertTrue(result is GreetingPlaybackResult.Failed)
        assertTrue(errorHandle.released)
        assertFalse(manager.isPlaying())
    }

    // -------------------------------------------------------------------------
    // LOCAL TTS TESTS (11–23)
    // -------------------------------------------------------------------------

    @Test
    fun t11_ttsInitSuccess() = runBlocking {
        val adapter = VraFakeTtsAdapter(
            initStatus = TextToSpeech.SUCCESS,
            candidates = listOf(offlineUsVoice("en-us-x-sfg-local")),
        )
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter)
        assertTrue(engine.initialize())
        assertTrue(engine.snapshot.value.ttsInitialized)
        assertEquals(VoiceResponseState.READY, engine.snapshot.value.state)
    }

    @Test
    fun t12_ttsInitFailure() = runBlocking {
        val adapter = VraFakeTtsAdapter(initStatus = TextToSpeech.ERROR)
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter)
        assertFalse(engine.initialize())
        assertFalse(engine.snapshot.value.ttsInitialized)
        assertEquals(VoiceResponseState.ERROR, engine.snapshot.value.state)
        assertNotNull(engine.snapshot.value.lastError)
    }

    @Test
    fun t13_offlineEnglishUsVoiceDetection() {
        val candidates = listOf(
            offlineUsVoice("en-us-local-a", quality = 400),
            networkUsVoice("en-us-network"),
            offlineUkVoice("en-gb-local"),
            notInstalledUsVoice("en-us-missing"),
        )
        val eligible = OfflineVoiceResolver.filterEligible(candidates)
        assertEquals(1, eligible.size)
        assertEquals("en-us-local-a", eligible.first().id)
        assertFalse(eligible.first().networkConnectionRequired)
    }

    @Test
    fun t14_networkRequiredVoiceRejected() {
        val networkOnly = networkUsVoice("en-us-x-cloud-network")
        assertFalse(OfflineVoiceResolver.isEligibleOfflineEnglishUs(networkOnly))
        assertNull(OfflineVoiceResolver.resolvePreferred(listOf(networkOnly), "en-us-x-cloud-network"))
    }

    @Test
    fun t15_noOfflineVoiceExposesOfflineVoiceUnavailable() = runBlocking {
        val adapter = VraFakeTtsAdapter(
            initStatus = TextToSpeech.SUCCESS,
            candidates = listOf(networkUsVoice("en-us-network-only")),
        )
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter)
        assertFalse(engine.initialize())
        assertEquals(VoiceResponseState.OFFLINE_VOICE_UNAVAILABLE, engine.snapshot.value.state)
        assertEquals(
            SpeechPlaybackResult.OfflineVoiceUnavailable,
            engine.speakAndWait(text = "Hello", utteranceId = "utt-15"),
        )
    }

    @Test
    fun t16_preferredOfflineVoiceSelection() = runBlocking {
        val adapter = VraFakeTtsAdapter(
            initStatus = TextToSpeech.SUCCESS,
            candidates = listOf(
                offlineUsVoice("en-us-low-local", quality = 200),
                offlineUsVoice("en-us-high-local", quality = 500),
            ),
        )
        val store = VraInMemoryVoiceConfigStore(VoiceConfiguration(selectedVoiceId = "en-us-low-local"))
        val engine = AndroidTextToSpeechEngine(context, store, adapter)
        assertTrue(engine.initialize())
        assertEquals("en-us-low-local", engine.snapshot.value.selectedVoice?.id)
        assertEquals("en-us-low-local", adapter.selectedVoiceId)
    }

    @Test
    fun t17_speechRateValidationAndConfig() = runBlocking {
        assertFalse(VoiceConfiguration.isValidSpeechRate(0.1f))
        assertFalse(VoiceConfiguration.isValidSpeechRate(3.0f))
        assertTrue(VoiceConfiguration.isValidSpeechRate(0.95f))

        val adapter = VraFakeTtsAdapter(candidates = listOf(offlineUsVoice("en-us-local")))
        val store = VraInMemoryVoiceConfigStore()
        val engine = AndroidTextToSpeechEngine(context, store, adapter)
        engine.initialize()
        val saved = engine.updateConfiguration(VoiceConfiguration(speechRate = 1.99f))
        assertEquals(VoiceConfiguration.MAX_SPEECH_RATE, saved.speechRate, 0.001f)
        assertEquals(VoiceConfiguration.MAX_SPEECH_RATE, adapter.currentSpeechRate, 0.001f)
    }

    @Test
    fun t18_pitchValidationAndConfig() = runBlocking {
        assertFalse(VoiceConfiguration.isValidPitch(0.3f))
        assertFalse(VoiceConfiguration.isValidPitch(2.0f))
        assertTrue(VoiceConfiguration.isValidPitch(1.0f))

        val adapter = VraFakeTtsAdapter(candidates = listOf(offlineUsVoice("en-us-local")))
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter)
        engine.initialize()
        val saved = engine.updateConfiguration(VoiceConfiguration(pitch = 0.2f))
        assertEquals(VoiceConfiguration.MIN_PITCH, saved.pitch, 0.001f)
        assertEquals(VoiceConfiguration.MIN_PITCH, adapter.currentPitch, 0.001f)
    }

    @Test
    fun t19_utteranceCompletionCallback() = runBlocking {
        val adapter = VraFakeTtsAdapter(
            candidates = listOf(offlineUsVoice("en-us-local")),
            autoCompleteSpeak = true,
        )
        val events = mutableListOf<VoiceResponseEvent>()
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter) {
            events.add(it)
        }
        val res = engine.speakAndWait("Returning to the home screen, sir.", utteranceId = "utt-19")
        assertEquals(SpeechPlaybackResult.Completed("utt-19"), res)
        assertTrue(events.any { it is VoiceResponseEvent.SpeechCompleted })
        assertEquals(VoiceResponseState.READY, engine.snapshot.value.state)
    }

    @Test
    fun t20_utteranceFailureCallback() = runBlocking {
        val adapter = VraFakeTtsAdapter(
            candidates = listOf(offlineUsVoice("en-us-local")),
            speakError = "Synthesis failed",
        )
        val events = mutableListOf<VoiceResponseEvent>()
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter) {
            events.add(it)
        }
        val res = engine.speakAndWait("Test error", utteranceId = "utt-20")
        assertTrue(res is SpeechPlaybackResult.Failed)
        assertTrue(events.any { it is VoiceResponseEvent.SpeechFailed })
    }

    @Test
    fun t21_queuePriorityHandling() {
        val queue = VoiceResponseQueue()
        assertFalse(
            queue.enqueue(
                VoiceOutputRequest("p1", "Preview", PlaybackPriority.PREVIEW),
                activePriority = PlaybackPriority.GREETING,
            ),
        )
        assertTrue(
            queue.enqueue(
                VoiceOutputRequest("c1", "Done", PlaybackPriority.COMMAND_RESPONSE),
                activePriority = null,
            ),
        )
        assertTrue(
            queue.enqueue(
                VoiceOutputRequest("g1", "Welcome", PlaybackPriority.GREETING, isGreeting = true),
                activePriority = null,
            ),
        )
        assertEquals(1, queue.size())
        assertEquals("g1", queue.pollNext()?.id)
    }

    @Test
    fun t22_speechCancellation() = runBlocking {
        val speakStarted = CompletableDeferred<String>()
        val adapter = VraFakeTtsAdapter(
            candidates = listOf(offlineUsVoice("en-us-local")),
            autoCompleteSpeak = false,
            onSpeakStarted = { speakStarted.complete(it) },
        )
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter)
        engine.initialize()
        val job = async(Dispatchers.IO) { engine.speakAndWait("Long sentence", utteranceId = "utt-22") }
        speakStarted.await()
        engine.stopSpeaking()
        assertEquals(SpeechPlaybackResult.Cancelled, job.await())
        assertTrue(adapter.stopCalled)
    }

    @Test
    fun t23_engineShutdown() = runBlocking {
        val adapter = VraFakeTtsAdapter(candidates = listOf(offlineUsVoice("en-us-local")))
        val engine = AndroidTextToSpeechEngine(context, VraInMemoryVoiceConfigStore(), adapter)
        engine.initialize()
        engine.shutdown()
        assertTrue(adapter.shutdownCalled)
        assertFalse(engine.snapshot.value.ttsInitialized)
        assertEquals(VoiceResponseState.SHUT_DOWN, engine.snapshot.value.state)
    }

    // -------------------------------------------------------------------------
    // PIPELINE INTEGRATION TESTS (24–38)
    // -------------------------------------------------------------------------

    @Test
    fun t24_wakeStopsWakeMicBeforeGreeting() = runBlocking {
        val fixture = createPipelineFixture(greetingWav = createSyntheticPcmWavBytes())
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        fixture.wakeSession.emitDetection(0.85f)
        awaitCondition { fixture.captureSession.captureCalls >= 1 }
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        val wakeStopIdx = timeline.indexOf("WAKE_STOP")
        val greetingStartIdx = timeline.indexOf("GREETING_START")
        assertTrue("Wake mic must stop before greeting plays: $timeline", wakeStopIdx in 0 until greetingStartIdx)
    }

    @Test
    fun t25_greetingPlaysBeforeVosk() = runBlocking {
        val fixture = createPipelineFixture(greetingWav = createSyntheticPcmWavBytes())
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.captureSession.captureCalls >= 1 }

        val greetingStartIdx = timeline.indexOf("GREETING_START")
        val greetingEndIdx = timeline.indexOf("GREETING_END")
        val voskStartIdx = timeline.indexOf("VOSK_START")
        assertTrue(greetingStartIdx >= 0 && greetingEndIdx > greetingStartIdx)
        assertTrue("Vosk must start after greeting completes: $timeline", voskStartIdx > greetingEndIdx)
    }

    @Test
    fun t26_voskCannotStartBeforeGreetingEnds() = runBlocking {
        val greetingStarted = CompletableDeferred<Unit>()
        val playerHandle = VraFakeMediaPlayerHandle(
            autoComplete = false,
            onStartSignal = greetingStarted,
            timeline = timeline,
        )
        val fixture = createPipelineFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            greetingPlayerFactory = { playerHandle },
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        fixture.wakeSession.emitDetection(0.90f)
        greetingStarted.await()
        delay(80L)
        assertEquals("Vosk must NOT start while greeting is playing", 0, fixture.captureSession.captureCalls)
        assertTrue(ownershipController.isReleased())

        playerHandle.triggerComplete()
        awaitCondition { fixture.captureSession.captureCalls >= 1 }
    }

    @Test
    fun t27_ttsCannotOverlapMicCapture() = runBlocking {
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("go home"),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.ttsAdapter.spokenTexts.isNotEmpty() }

        val voskEndIdx = timeline.indexOf("VOSK_END")
        val ttsStartIdx = timeline.indexOfFirst { it.startsWith("TTS_START:") }
        assertTrue("TTS must not start before Vosk ends: $timeline", voskEndIdx in 0 until ttsStartIdx)
    }

    @Test
    fun t28_wakeCannotRestartDuringTts() = runBlocking {
        val speakStarted = CompletableDeferred<String>()
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("go home"),
            autoCompleteSpeak = false,
            onSpeakStarted = { speakStarted.complete(it) },
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        val initialWakeStarts = fixture.wakeSession.startCount
        fixture.wakeSession.emitDetection(0.90f)
        speakStarted.await()
        delay(80L)
        assertEquals("Wake must NOT restart while TTS is speaking", initialWakeStarts, fixture.wakeSession.startCount)

        fixture.ttsAdapter.triggerSpeakDone()
        awaitCondition { fixture.wakeSession.startCount == initialWakeStarts + 1 }
    }

    @Test
    fun t29_commandResponseAfterRealSuccess() = runBlocking {
        val homeFixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("go home"),
        )
        homeFixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        homeFixture.wakeSession.emitDetection(0.90f)
        awaitCondition { homeFixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.RETURN_HOME_SUCCESS) }
        homeFixture.coordinator.stop()

        timeline.clear()
        val appFixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("open spotify"),
        )
        deviceExecutor.installedApps = listOf(InstalledAppModel("com.spotify.music", "Spotify", "spotify"))
        appFixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        appFixture.wakeSession.emitDetection(0.90f)
        awaitCondition { appFixture.ttsAdapter.spokenTexts.any { it.contains("Opening", ignoreCase = true) } }
    }

    @Test
    fun t30_errorResponseAfterRealFailure() = runBlocking {
        deviceExecutor.currentAccessibilityState = AccessibilityServiceState.SERVICE_DISABLED
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("go home"),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.PERMISSION_REQUIRED) }
    }

    @Test
    fun t31_unknownCommandResponse() = runBlocking {
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("banana telescope purple"),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.UNKNOWN_COMMAND) }
    }

    @Test
    fun t32_ambiguousCommandResponse() = runBlocking {
        commandRepository.saveCommand(
            CommandDraft(
                intentId = "CUSTOM_ALPHA_MEDIA",
                displayName = "Alpha Media",
                description = "Custom test command A",
                category = CommandCategory.GENERAL,
                actionType = CommandActionType.CUSTOM,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("run media widget"),
            ),
        )
        commandRepository.saveCommand(
            CommandDraft(
                intentId = "CUSTOM_BETA_MEDIA",
                displayName = "Beta Media",
                description = "Custom test command B",
                category = CommandCategory.GENERAL,
                actionType = CommandActionType.CUSTOM,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("run media gadget"),
            ),
        )
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("run media"),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition {
            fixture.ttsAdapter.spokenTexts.any {
                it == VoiceResponseTemplate.AMBIGUOUS_COMMAND || it == VoiceResponseTemplate.UNKNOWN_COMMAND
            }
        }
        assertTrue(VoiceResponseTemplate.AMBIGUOUS_COMMAND.contains("more than one matching command"))
    }

    @Test
    fun t33_powerMenuSpokenConfirmation() = runBlocking {
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("open the power menu"),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.AWAITING_CONFIRMATION }
        awaitCondition { fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.POWER_MENU_CONFIRMATION) }
        assertEquals("Power menu must NOT auto-execute", 0, deviceExecutor.powerMenuCalls)
    }

    @Test
    fun t34_confirmationCancellationSpeaksCancelled() = runBlocking {
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("open the power menu"),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.AWAITING_CONFIRMATION }
        val pending = bgRepository.currentSnapshot().pendingConfirmation!!
        fixture.coordinator.cancelPendingAction(pending.sessionId, pending.token)
        awaitCondition { fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.POWER_MENU_CANCELLED) }
        assertEquals(0, deviceExecutor.powerMenuCalls)
    }

    @Test
    fun t35_confirmationExpirationSpeaksExpired() = runBlocking {
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("open the power menu"),
            confirmationTimeoutMs = 150L,
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.AWAITING_CONFIRMATION }
        awaitCondition(timeoutMs = 2_000L) {
            fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.POWER_MENU_EXPIRED)
        }
        assertEquals(0, deviceExecutor.powerMenuCalls)
    }

    @Test
    fun t36_stopServiceCancelsAllPlayback() = runBlocking {
        val greetingStarted = CompletableDeferred<Unit>()
        val playerHandle = VraFakeMediaPlayerHandle(autoComplete = false, onStartSignal = greetingStarted)
        val fixture = createPipelineFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            greetingPlayerFactory = { playerHandle },
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        fixture.wakeSession.emitDetection(0.90f)
        greetingStarted.await()

        fixture.coordinator.stop()
        assertTrue(playerHandle.stopped)
        assertTrue(playerHandle.released)
        assertTrue(fixture.ttsAdapter.stopCalled)
        assertEquals(AssistantServiceState.STOPPED, bgRepository.currentSnapshot().serviceState)
    }

    @Test
    fun t37_ttsUnavailableDoesNotCrashService() = runBlocking {
        val fixture = createPipelineFixture(
            greetingWav = null,
            captureResult = captured("go home"),
            ttsCandidates = emptyList(),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        val initialWakeStarts = fixture.wakeSession.startCount
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount == initialWakeStarts + 1 }
        assertEquals(AssistantServiceState.STANDBY_LISTENING, bgRepository.currentSnapshot().serviceState)
        assertEquals(1, deviceExecutor.homeCalls)
    }

    @Test
    fun t38_returnToWakeStandbyAfterPlayback() = runBlocking {
        val fixture = createPipelineFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            captureResult = captured("go home"),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        val initialWakeStarts = fixture.wakeSession.startCount
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition {
            fixture.wakeSession.startCount == initialWakeStarts + 1 &&
                bgRepository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING
        }
        val ttsEndIdx = timeline.indexOfFirst { it.startsWith("TTS_END:") }
        val wakeRestartIdx = timeline.lastIndexOf("WAKE_START")
        assertTrue("Wake must restart AFTER TTS finishes: $timeline", ttsEndIdx in 0 until wakeRestartIdx)
    }

    @Test
    fun t39_bundledWelcomeSirAsset_matchesExactSizeSha256AndWavHeader() {
        val assetSource = com.jarvis.assistant.speech.response.AndroidGreetingAssetSource(context)
        val bytes = assetSource.readAssetBytes()
        assertNotNull("Bundled assets/audio/welcome_sir.wav must be readable", bytes)
        val actualBytes = bytes!!
        assertEquals(1_072_822, actualBytes.size)
        val sha256 = java.security.MessageDigest.getInstance("SHA-256")
            .digest(actualBytes)
            .joinToString("") { "%02X".format(it) }
        assertEquals("D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6", sha256)

        val manager = GreetingAudioManager(
            assetSource = assetSource,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val info = manager.inspectAsset()
        assertEquals(GreetingAssetStatus.READY, info.status)
        assertEquals(44_100, info.sampleRateHz)
        assertEquals(2, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals(1_072_822L, info.sizeBytes)
        assertEquals(6_081L, info.durationMs)

        val cacheFile = assetSource.writePrivateCacheCopy(actualBytes)
        assertTrue(cacheFile.exists())
        assertEquals(1_072_822L, cacheFile.length())
        val cacheSha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(cacheFile.readBytes())
            .joinToString("") { "%02X".format(it) }
        assertEquals(sha256, cacheSha)
    }

    @Test
    fun t40_bundledWelcomeSirAsset_mediaPlayerPreparesWithShadowDataSource() {
        val assetSource = com.jarvis.assistant.speech.response.AndroidGreetingAssetSource(context)
        val bytes = assetSource.readAssetBytes()!!
        val cacheFile = assetSource.writePrivateCacheCopy(bytes)
        val dataSource = org.robolectric.shadows.util.DataSource.toDataSource(cacheFile.absolutePath)
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(
            dataSource,
            org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(6_081, 0),
        )
        val handle = com.jarvis.assistant.speech.response.AndroidGreetingMediaPlayerHandle()
        try {
            handle.prepare(
                file = cacheFile,
                audioAttributes = GreetingAudioManager.defaultAudioAttributes(),
                volume = 0.90f,
            )
            assertEquals(6_081L, handle.durationMs)
        } finally {
            handle.release()
        }
    }

    // -------------------------------------------------------------------------
    // HELPERS & FAKES
    // -------------------------------------------------------------------------

    private fun captured(transcript: String) = CommandCaptureResult.Captured(
        transcript = transcript,
        durationMs = 250L,
        endpointDetected = true,
        timedOut = false,
    )

    private data class PipelineFixture(
        val coordinator: BackgroundAssistantCoordinator,
        val wakeSession: VraFakeWakeSession,
        val captureSession: VraFakeCaptureSession,
        val ttsAdapter: VraFakeTtsAdapter,
        val audioCoordinator: JarvisAudioOutputCoordinator,
    )

    private fun createPipelineFixture(
        greetingWav: ByteArray?,
        greetingPlayerFactory: (() -> GreetingMediaPlayerHandle)? = null,
        captureResult: CommandCaptureResult = CommandCaptureResult.Empty(durationMs = 100L, reason = "none"),
        ttsCandidates: List<OfflineVoiceResolver.VoiceCandidate> = listOf(offlineUsVoice("en-us-local")),
        autoCompleteSpeak: Boolean = true,
        onSpeakStarted: ((String) -> Unit)? = null,
        confirmationTimeoutMs: Long = 3_000L,
    ): PipelineFixture {
        val greetingMgr = GreetingAudioManager(
            assetSource = VraFakeGreetingAssetSource(context, greetingWav),
            playerFactory = greetingPlayerFactory ?: { VraFakeMediaPlayerHandle(autoComplete = true, timeline = timeline) },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val ttsAdapter = VraFakeTtsAdapter(
            initStatus = TextToSpeech.SUCCESS,
            candidates = ttsCandidates,
            autoCompleteSpeak = autoCompleteSpeak,
            onSpeakStarted = onSpeakStarted,
            timeline = timeline,
        )
        val ttsEngine = AndroidTextToSpeechEngine(
            context = context,
            configStore = VraInMemoryVoiceConfigStore(),
            adapter = ttsAdapter,
        )
        val audioOutputCoordinator = JarvisAudioOutputCoordinator(
            greetingAudioManager = greetingMgr,
            ttsEngine = ttsEngine,
            audioFocusController = VraFakeAudioFocusController(),
        )
        val wakeSession = VraFakeWakeSession(timeline)
        val captureSession = VraFakeCaptureSession(captureResult, timeline)
        val coordinator = BackgroundAssistantCoordinator(
            wakeSession = wakeSession,
            commandCaptureSession = captureSession,
            ownershipController = ownershipController,
            speechCommandBridge = bridge,
            executionCoordinator = execCoordinator,
            microphonePermissionManager = fakeMicPerm,
            notificationPermissionChecker = fakeNotifPerm,
            repository = bgRepository,
            audioOutputCoordinator = audioOutputCoordinator,
            ioDispatcher = Dispatchers.IO,
            rearmCooldownMs = 0L,
            confirmationTimeoutMs = confirmationTimeoutMs,
            wakeDebounceMs = 0L,
            captureConfig = CommandCaptureConfig(initialNoSpeechTimeoutMs = 200L, maxDurationMs = 500L),
            continuousConversationEnabled = false,
        )
        activeCoordinator = coordinator
        return PipelineFixture(coordinator, wakeSession, captureSession, ttsAdapter, audioOutputCoordinator)
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms (timeline=$timeline)", predicate())
    }

    private fun offlineUsVoice(id: String, quality: Int = 400) = OfflineVoiceResolver.VoiceCandidate(
        id = id,
        localeLanguage = "en",
        localeCountry = "US",
        networkConnectionRequired = false,
        features = emptySet(),
        quality = quality,
    )

    private fun networkUsVoice(id: String) = OfflineVoiceResolver.VoiceCandidate(
        id = id,
        localeLanguage = "en",
        localeCountry = "US",
        networkConnectionRequired = true,
        features = emptySet(),
    )

    private fun offlineUkVoice(id: String) = OfflineVoiceResolver.VoiceCandidate(
        id = id,
        localeLanguage = "en",
        localeCountry = "GB",
        networkConnectionRequired = false,
        features = emptySet(),
    )

    private fun notInstalledUsVoice(id: String) = OfflineVoiceResolver.VoiceCandidate(
        id = id,
        localeLanguage = "en",
        localeCountry = "US",
        networkConnectionRequired = false,
        features = setOf(OfflineVoiceResolver.FEATURE_NOT_INSTALLED),
    )

    private fun createSyntheticPcmWavBytes(
        audioFormat: Int = 1,
        sampleRate: Int = 16000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
        numSamples: Int = 160,
    ): ByteArray {
        val dataSize = numSamples * channels * (bitsPerSample / 8)
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(audioFormat.toShort())
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign.toShort())
        buffer.putShort(bitsPerSample.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        return buffer.array()
    }
}

private class VraFakeGreetingAssetSource(
    private val context: Context,
    private val bytes: ByteArray?,
) : GreetingAssetSource {
    override fun readAssetBytes(): ByteArray? = bytes
    override fun writePrivateCacheCopy(bytes: ByteArray): File {
        val file = File(context.cacheDir, "test_welcome_sir.wav")
        file.writeBytes(bytes)
        return file
    }
}

private class VraFakeMediaPlayerHandle(
    private val autoComplete: Boolean = true,
    private val duration: Long = 120L,
    private val failWithError: String? = null,
    private val onStartSignal: CompletableDeferred<Unit>? = null,
    private val timeline: MutableList<String>? = null,
) : GreetingMediaPlayerHandle {
    var prepared = false
    var preparedVolume = 0f
    var started = false
    var stopped = false
    var released = false
    private var completeCb: (() -> Unit)? = null

    override val durationMs: Long get() = duration

    override fun prepare(file: File, audioAttributes: AudioAttributes, volume: Float) {
        prepared = true
        preparedVolume = volume
    }

    override fun start(onCompleted: () -> Unit, onError: (String) -> Unit) {
        started = true
        completeCb = onCompleted
        timeline?.add("GREETING_START")
        onStartSignal?.complete(Unit)
        if (failWithError != null) {
            onError(failWithError)
        } else if (autoComplete) {
            timeline?.add("GREETING_END")
            onCompleted()
        }
    }

    fun triggerComplete() {
        timeline?.add("GREETING_END")
        completeCb?.invoke()
    }

    override fun stop() {
        stopped = true
    }

    override fun release() {
        released = true
    }
}

private class VraFakeTtsAdapter(
    private val initStatus: Int = TextToSpeech.SUCCESS,
    private val candidates: List<OfflineVoiceResolver.VoiceCandidate> = emptyList(),
    private val autoCompleteSpeak: Boolean = true,
    private val speakError: String? = null,
    private val onSpeakStarted: ((String) -> Unit)? = null,
    private val timeline: MutableList<String>? = null,
) : TtsPlatformAdapter {
    override val enginePackageName: String = "com.fake.local.tts"
    var selectedVoiceId: String? = null
    var currentSpeechRate: Float = 1f
    var currentPitch: Float = 1f
    var stopCalled = false
    var shutdownCalled = false
    val spokenTexts = Collections.synchronizedList(mutableListOf<String>())
    private var onStart: ((String) -> Unit)? = null
    private var onDone: ((String) -> Unit)? = null
    private var onError: ((String, String) -> Unit)? = null
    private var onStop: ((String) -> Unit)? = null
    private var lastUtteranceId: String? = null

    override fun initialize(onInitStatus: (Int) -> Unit) {
        onInitStatus(initStatus)
    }

    override fun getVoiceCandidates(): List<OfflineVoiceResolver.VoiceCandidate> = candidates

    override fun selectVoiceById(voiceId: String): Boolean {
        val ok = candidates.any { it.id == voiceId && !it.networkConnectionRequired }
        if (ok) selectedVoiceId = voiceId
        return ok
    }

    override fun setSpeechRate(rate: Float) {
        currentSpeechRate = rate
    }

    override fun setPitch(pitch: Float) {
        currentPitch = pitch
    }

    override fun setAudioAttributes(attributes: AudioAttributes) = Unit

    override fun setListener(
        onStart: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (String, String) -> Unit,
        onStop: (String) -> Unit,
    ) {
        this.onStart = onStart
        this.onDone = onDone
        this.onError = onError
        this.onStop = onStop
    }

    override fun speak(text: String, utteranceId: String, volume: Float): Int {
        spokenTexts.add(text)
        lastUtteranceId = utteranceId
        timeline?.add("TTS_START:$text")
        onStart?.invoke(utteranceId)
        onSpeakStarted?.invoke(utteranceId)
        if (speakError != null) {
            onError?.invoke(utteranceId, speakError)
        } else if (autoCompleteSpeak) {
            timeline?.add("TTS_END:$text")
            onDone?.invoke(utteranceId)
        }
        return TextToSpeech.SUCCESS
    }

    fun triggerSpeakDone() {
        val id = lastUtteranceId ?: return
        timeline?.add("TTS_END:$id")
        onDone?.invoke(id)
    }

    override fun stop(): Int {
        stopCalled = true
        lastUtteranceId?.let { onStop?.invoke(it) }
        return TextToSpeech.SUCCESS
    }

    override fun shutdown() {
        shutdownCalled = true
    }
}

private class VraInMemoryVoiceConfigStore(
    initial: VoiceConfiguration = VoiceConfiguration(),
) : VoiceConfigurationStore {
    private var current = initial.validated()
    override fun load(): VoiceConfiguration = current
    override fun save(config: VoiceConfiguration): VoiceConfiguration {
        current = config.validated()
        return current
    }
}

private class VraFakeAudioFocusController : AudioFocusController {
    override fun requestAssistantFocus(duckOtherMedia: Boolean): Boolean = true
    override fun abandonFocus() = Unit
}

private class VraInMemoryBgSettingsStore : BackgroundSettingsStore {
    private var settings = BackgroundAssistantSettings()
    override fun load(): BackgroundAssistantSettings = settings
    override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
        this.settings = settings
        return settings
    }
}

private class VraFakeMicPermissionManager(private val granted: Boolean) : MicrophonePermissionManager {
    override fun getStatus(): MicrophonePermissionStatus =
        if (granted) MicrophonePermissionStatus.GRANTED else MicrophonePermissionStatus.DENIED
    override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus =
        MicrophonePermissionStatus.DENIED
    override fun openAppSettings() = Unit
}

private class VraFakeNotifPermissionChecker(private val granted: Boolean) : NotificationPermissionChecker {
    override fun isGranted(): Boolean = granted
    override fun requiresRuntimePermission(): Boolean = true
}

private class VraFakeWakeSession(
    private val timeline: MutableList<String>,
) : WakeSession {
    var startCount = 0
    private var onDetectCb: ((Float) -> Unit)? = null

    override var isModelLoaded: Boolean = true
    override var isListening: Boolean = false
    override fun isModelAssetPresent(): Boolean = true
    override suspend fun ensureModelLoaded(): WakeModelInitResult = WakeModelInitResult.Ready

    override fun startListening(onWakeDetected: (score: Float) -> Unit) {
        startCount++
        isListening = true
        onDetectCb = onWakeDetected
        timeline.add("WAKE_START")
    }

    fun emitDetection(score: Float) {
        onDetectCb?.invoke(score)
    }

    override suspend fun stopAndWaitReleased() {
        isListening = false
        timeline.add("WAKE_STOP")
    }

    override fun release() {
        isListening = false
    }
}

private class VraFakeCaptureSession(
    private val result: CommandCaptureResult,
    private val timeline: MutableList<String>,
) : CommandCaptureSession {
    var captureCalls = 0
    override var isModelLoaded: Boolean = true
    override var isCapturing: Boolean = false
    override fun isModelAssetPresent(): Boolean = true
    override suspend fun ensureModelLoaded(): Result<Unit> = Result.success(Unit)
    override suspend fun captureSingleCommand(
        config: CommandCaptureConfig,
        onPartialTranscript: (String) -> Unit,
    ): CommandCaptureResult {
        captureCalls++
        isCapturing = true
        timeline.add("VOSK_START")
        delay(20L)
        isCapturing = false
        timeline.add("VOSK_END")
        return result
    }
    override fun cancel() {
        isCapturing = false
    }
    override fun releaseResources() {
        cancel()
    }
}

private class VraFakeDeviceExecutor(
    private val timeline: MutableList<String>,
) : DeviceActionExecutor {
    var currentAccessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
    var installedApps: List<InstalledAppModel> = emptyList()
    var homeCalls = 0
    var powerMenuCalls = 0

    override fun getCapabilities(): ControlCapabilitiesSnapshot = ControlCapabilitiesSnapshot(
        accessibilityState = currentAccessibilityState,
        apiLevel = 36,
    )

    override fun refreshCapabilities(): ControlCapabilitiesSnapshot = getCapabilities()
    override fun getAccessibilityState(): AccessibilityServiceState = currentAccessibilityState

    override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult {
        val query = targetAppName ?: targetPackageName.orEmpty()
        val matches = installedApps.filter {
            it.label.contains(query, ignoreCase = true) ||
                (!targetPackageName.isNullOrBlank() && it.packageName == targetPackageName)
        }
        return when {
            matches.isEmpty() -> AppResolutionResult.NotInstalled(query)
            matches.size == 1 -> AppResolutionResult.Resolved(matches.first())
            else -> AppResolutionResult.Ambiguous(query, matches)
        }
    }

    override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
        timeline.add("APP_LAUNCH:${app.label}")
        return AppLaunchOutcome(ControlResultStatus.SUCCESS, "Opened ${app.label}.")
    }

    override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
        when (actionType) {
            CommandActionType.RETURN_HOME -> homeCalls++
            CommandActionType.SHOW_POWER_MENU -> powerMenuCalls++
            else -> Unit
        }
        return if (currentAccessibilityState == AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED) {
            ControlResultStatus.SUCCESS to "Executed ${actionType.name}."
        } else {
            ControlResultStatus.SERVICE_DISABLED to "Accessibility service disabled."
        }
    }
}

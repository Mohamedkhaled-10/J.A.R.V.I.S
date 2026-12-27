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
import com.jarvis.assistant.background.session.BackgroundMicOwnershipState
import com.jarvis.assistant.background.session.CommandCaptureConfig
import com.jarvis.assistant.background.session.CommandCaptureErrorCategory
import com.jarvis.assistant.background.session.CommandCaptureResult
import com.jarvis.assistant.background.session.CommandCaptureSession
import com.jarvis.assistant.background.session.ConversationState
import com.jarvis.assistant.background.session.HandoffDiagnosticEventType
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
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.crypto.AesGcmInMemoryContentCrypto
import com.jarvis.assistant.notifications.data.NotificationDatabase
import com.jarvis.assistant.notifications.data.NotificationHistoryRepositoryImpl
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.NotificationAccessStatus
import com.jarvis.assistant.notifications.model.NotificationPayloadSnapshot
import com.jarvis.assistant.notifications.policy.DeviceLockStateProvider
import com.jarvis.assistant.notifications.prefs.InMemoryNotificationPreferencesStore
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.service.NotificationProcessingCoordinator
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.speech.response.AndroidTextToSpeechEngine
import com.jarvis.assistant.speech.response.AudioFocusController
import com.jarvis.assistant.speech.response.GreetingAssetSource
import com.jarvis.assistant.speech.response.GreetingAudioManager
import com.jarvis.assistant.speech.response.GreetingMediaPlayerHandle
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.OfflineVoiceResolver
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.SpeechPlaybackResult
import com.jarvis.assistant.speech.response.TtsPlatformAdapter
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceConfigurationStore
import com.jarvis.assistant.speech.response.VoiceResponseEvent
import com.jarvis.assistant.background.session.VoskBackgroundCommandCaptureSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive regression suite covering the Phase 09/10 Critical Wake-to-Vosk Handoff Failure:
 * - Verified wake AudioRecord release before greeting or Vosk capture
 * - First wake original greeting once-only semantics & real completion handoff
 * - Honest LISTENING_FOR_COMMAND transition only after Vosk AudioRecord enters RECORDSTATE_RECORDING
 * - Explicit typed ERROR state (never silent WAKE_WORD_STANDBY mask) on Vosk/wake release failures
 * - Notification queue/drain cancellation & generation guards preventing stale standby clobber
 * - Audio output coordinator priority/token synchronization
 * - Multi-turn continuous conversation, Stand By, timeout, Stop, and Phase 10/10.1 preservation
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WakeToVoskHandoffRegressionTest {

    private lateinit var context: Context
    private lateinit var mainDb: JarvisDatabase
    private lateinit var notifDb: NotificationDatabase
    private lateinit var commandRepo: CommandRepositoryImpl
    private lateinit var historyRepo: ExecutionHistoryRepositoryImpl
    private lateinit var notifPrefsRepo: NotificationPreferencesRepository
    private lateinit var notifHistoryRepo: NotificationHistoryRepositoryImpl
    private var fakeClockMs = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        mainDb = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        notifDb = Room.inMemoryDatabaseBuilder(context, NotificationDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        commandRepo = CommandRepositoryImpl(mainDb)
        historyRepo = ExecutionHistoryRepositoryImpl(mainDb)
        notifPrefsRepo = NotificationPreferencesRepository(InMemoryNotificationPreferencesStore())
        notifHistoryRepo = NotificationHistoryRepositoryImpl(
            database = notifDb,
            preferencesRepository = notifPrefsRepo,
            contentCrypto = AesGcmInMemoryContentCrypto(),
        )
        fakeClockMs = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        mainDb.close()
        notifDb.close()
    }

    private data class Harness(
        val coordinator: BackgroundAssistantCoordinator,
        val repo: BackgroundAssistantRepository,
        val wake: FakeWakeSession,
        val capture: FakeCaptureSession,
        val ownership: BackgroundAudioOwnershipController,
        val timeline: MutableList<String>,
        val ownerTrace: MutableList<BackgroundMicOwnershipState>,
        val ttsAdapter: FakeTtsAdapter,
        val audioCoord: JarvisAudioOutputCoordinator,
        val focusController: FakeAudioFocusController,
        val notifCoordinator: NotificationProcessingCoordinator?,
        val micPerm: FakeMicPerm,
    )

    private fun buildHarness(
        greetingBytes: ByteArray? = createWavBytes(),
        greetingError: String? = null,
        greetingDeferred: CompletableDeferred<Unit>? = null,
        ttsAutoComplete: Boolean = true,
        rearmCooldownMs: Long = 0L,
        timeoutOverrideMs: Long? = null,
        withNotifications: Boolean = false,
        clockProvider: () -> Long = { fakeClockMs },
        greetingEventSink: ((VoiceResponseEvent) -> Unit)? = null,
    ): Harness {
        val timeline = Collections.synchronizedList(mutableListOf<String>())
        val ownerTrace = Collections.synchronizedList(mutableListOf<BackgroundMicOwnershipState>())
        val wake = FakeWakeSession(timeline)
        val capture = FakeCaptureSession(timeline)
        val repo = BackgroundAssistantRepository(MemoryBgStore())
        val ownership = BackgroundAudioOwnershipController(AudioOwnershipCoordinator())
        val execCoord = CommandExecutionCoordinator(commandRepo, FakeDeviceExecutor(), historyRepo)
        val bridge = SpeechCommandBridge(CommandInterpreter(commandRepo))
        val micPerm = FakeMicPerm(true)
        val focusController = FakeAudioFocusController()
        val ttsAdapter = FakeTtsAdapter(autoComplete = ttsAutoComplete, timeline = timeline)
        val ttsEngine = AndroidTextToSpeechEngine(context, MemoryVoiceConfigStore(), ttsAdapter)
        val greetingManager = GreetingAudioManager(
            assetSource = FakeGreetingAssetSource(context, greetingBytes),
            playerFactory = {
                FakeMediaPlayer(
                    timeline = timeline,
                    errorToEmit = greetingError,
                    completionGate = greetingDeferred,
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
            onEvent = { greetingEventSink?.invoke(it) },
        )
        val audioCoord = JarvisAudioOutputCoordinator(greetingManager, ttsEngine, focusController)
        runBlocking { audioCoord.initializeTts() }

        lateinit var coordinator: BackgroundAssistantCoordinator
        val notifCoord = if (withNotifications) {
            notifPrefsRepo.updateGlobalSettings {
                it.copy(masterEnabled = true, autoAnnounceEnabled = true, groupRapidEnabled = false, historyEnabled = true)
            }
            notifPrefsRepo.setAppRule(
                AppNotificationRule(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    processNotifications = true,
                    automaticAnnouncement = true,
                    readContent = true,
                    saveFullContent = true,
                ),
            )
            NotificationProcessingCoordinator(
                accessChecker = FakeAccessChecker(),
                preferencesRepository = notifPrefsRepo,
                historyRepository = notifHistoryRepo,
                lockStateProvider = FakeLockProvider(false),
                isBackgroundAssistantActive = { coordinator.isRunning() },
                backgroundAssistantStartedAtMs = { coordinator.startedAtMs() },
                isSpokenResponsesEnabled = { audioCoord.configuration.value.spokenResponsesEnabled },
                onAnnouncementQueued = { coordinator.notifyNotificationQueued() },
                onStopNotificationSpeechOnly = { audioCoord.stopNotificationPlaybackOnly() },
                ioDispatcher = Dispatchers.IO,
                clockMs = clockProvider,
                rapidGroupingWindowMs = 0L,
            )
        } else {
            null
        }

        coordinator = BackgroundAssistantCoordinator(
            wakeSession = wake,
            commandCaptureSession = capture,
            ownershipController = ownership,
            speechCommandBridge = bridge,
            executionCoordinator = execCoord,
            microphonePermissionManager = micPerm,
            notificationPermissionChecker = FakeNotifPerm(true),
            repository = repo,
            audioOutputCoordinator = audioCoord,
            onNotificationUpdate = { snap ->
                if (ownerTrace.lastOrNull() != snap.micOwnership) {
                    ownerTrace.add(snap.micOwnership)
                }
            },
            ioDispatcher = Dispatchers.IO,
            clockMs = clockProvider,
            rearmCooldownMs = rearmCooldownMs,
            postTtsGuardMs = 0L,
            continuousConversationEnabled = true,
            timeoutOverrideMs = timeoutOverrideMs,
            notificationProcessingCoordinator = notifCoord,
        )
        return Harness(
            coordinator = coordinator,
            repo = repo,
            wake = wake,
            capture = capture,
            ownership = ownership,
            timeline = timeline,
            ownerTrace = ownerTrace,
            ttsAdapter = ttsAdapter,
            audioCoord = audioCoord,
            focusController = focusController,
            notifCoordinator = notifCoord,
            micPerm = micPerm,
        )
    }

    @Test
    fun t01_wakeDetectedAdvancesThroughFullHandoffPipeline() {
        val h = buildHarness()
        val gate = CompletableDeferred<Unit>()
        h.capture.enqueue(gate, CommandCaptureResult.Captured("what time is it", 400L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            val types = h.coordinator.recentDiagnosticEvents().map { it.eventType }
            assertTrue(types.contains(HandoffDiagnosticEventType.WAKE_DETECTED))
            assertTrue(types.contains(HandoffDiagnosticEventType.WAKE_RELEASE_OK))
            assertTrue(types.contains(HandoffDiagnosticEventType.GREETING_STARTED))
            assertTrue(types.contains(HandoffDiagnosticEventType.GREETING_COMPLETED))
            assertTrue(types.contains(HandoffDiagnosticEventType.VOSK_STARTING))
            assertTrue(types.contains(HandoffDiagnosticEventType.VOSK_LISTENING))
            gate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t02_wakeWordMicIsReleasedBeforeGreetingPlays() {
        val h = buildHarness()
        val gate = CompletableDeferred<Unit>()
        h.capture.enqueue(gate, CommandCaptureResult.Captured("what time is it", 300L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            val stopIdx = h.timeline.indexOf("WAKE_STOP")
            val greetIdx = h.timeline.indexOf("GREETING_START")
            assertTrue("Expected WAKE_STOP before GREETING_START, timeline=${h.timeline}", stopIdx in 0 until greetIdx)
            gate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t03_firstWakePlaysOriginalGreetingExactlyOnceAndEventGuardEnforced() {
        val greetingEvents = Collections.synchronizedList(mutableListOf<VoiceResponseEvent>())
        val h = buildHarness(greetingEventSink = { greetingEvents.add(it) })
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        h.capture.enqueue(gate1, CommandCaptureResult.Captured("stand by", 200L, true, false))
        h.capture.enqueue(gate2, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }
            gate1.complete(Unit)
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            fakeClockMs += 5_000L
            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }
            gate2.complete(Unit)

            assertEquals(1, h.timeline.count { it == "GREETING_START" })
            assertEquals(1, greetingEvents.count { it is VoiceResponseEvent.GreetingCompleted })
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t04_realGreetingCompletionTriggersVoskCaptureNotBefore() {
        val greetGate = CompletableDeferred<Unit>()
        val h = buildHarness(greetingDeferred = greetGate)
        val cmdGate = CompletableDeferred<Unit>()
        h.capture.enqueue(cmdGate, CommandCaptureResult.Captured("what time is it", 300L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.INITIAL_GREETING }
            assertFalse("Vosk must NOT start before greeting completes", h.timeline.contains("VOSK_START"))
            assertNotEquals(ConversationState.LISTENING_FOR_COMMAND, h.repo.currentSnapshot().conversationState)

            greetGate.complete(Unit)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            val greetEnd = h.timeline.indexOf("GREETING_END")
            val voskStart = h.timeline.indexOf("VOSK_START")
            assertTrue("Expected GREETING_END before VOSK_START", greetEnd in 0 until voskStart)
            cmdGate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t05_greetingPlaybackErrorDoesNotBlockVoskOrSubstituteTts() {
        val h = buildHarness(greetingError = "MediaPlayer error (-38)")
        val gate = CompletableDeferred<Unit>()
        h.capture.enqueue(gate, CommandCaptureResult.Captured("what time is it", 300L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            assertTrue("TTS must not substitute for failed greeting", h.ttsAdapter.spokenTexts.isEmpty())
            assertTrue(h.coordinator.recentDiagnosticEvents().any { it.eventType == HandoffDiagnosticEventType.GREETING_FAILED })
            gate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t06_voskStartupSucceedsAfterGreetingCompletion() {
        val h = buildHarness()
        val gate = CompletableDeferred<Unit>()
        h.capture.enqueue(gate, CommandCaptureResult.Captured("what time is it", 300L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            assertEquals(AssistantServiceState.COMMAND_LISTENING, h.repo.currentSnapshot().serviceState)
            assertEquals("LISTENING", h.repo.currentSnapshot().speechEngineStateLabel)
            assertEquals(BackgroundMicOwnershipState.VOSK_OWNS_MICROPHONE, h.ownership.currentState())
            gate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t07_listeningForCommandOnlySetAfterOnListeningStartedCallback() {
        val h = buildHarness()
        val beforeStartGate = CompletableDeferred<Unit>()
        val finishGate = CompletableDeferred<Unit>()
        h.capture.deferListeningStartedGate = beforeStartGate
        h.capture.enqueue(finishGate, CommandCaptureResult.Captured("what time is it", 300L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.capture.enteredCapture.get() > 0 }

            assertNotEquals(
                "Must NOT display LISTENING_FOR_COMMAND before onListeningStarted",
                ConversationState.LISTENING_FOR_COMMAND,
                h.repo.currentSnapshot().conversationState,
            )
            assertNotEquals(
                "Must NOT display COMMAND_LISTENING before onListeningStarted",
                AssistantServiceState.COMMAND_LISTENING,
                h.repo.currentSnapshot().serviceState,
            )
            assertEquals("INITIALIZING", h.repo.currentSnapshot().speechEngineStateLabel)

            beforeStartGate.complete(Unit)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }
            assertEquals(AssistantServiceState.COMMAND_LISTENING, h.repo.currentSnapshot().serviceState)
            finishGate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t08_microphoneOwnerTransitionsWakeToNoneToVosk() {
        val h = buildHarness()
        val gate = CompletableDeferred<Unit>()
        h.capture.enqueue(gate, CommandCaptureResult.Captured("what time is it", 300L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            val wakeIdx = h.ownerTrace.indexOf(BackgroundMicOwnershipState.WAKE_WORD_OWNS_MICROPHONE)
            val transferIdx = h.ownerTrace.indexOfFirst { it == BackgroundMicOwnershipState.TRANSFERRING_TO_VOSK }
            val voskIdx = h.ownerTrace.indexOfLast { it == BackgroundMicOwnershipState.VOSK_OWNS_MICROPHONE }
            assertTrue("Expected WAKE -> TRANSFERRING_TO_VOSK -> VOSK, trace=${h.ownerTrace}", wakeIdx >= 0 && transferIdx > wakeIdx && voskIdx > transferIdx)
            gate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t09_failedWakeReleasePreventsOverlappingCaptureAndTransitionsToError() {
        val h = buildHarness()
        h.wake.releaseSucceeds = false
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().serviceState == AssistantServiceState.ERROR }

            assertFalse("Vosk must NEVER start when wake AudioRecord fails to release", h.timeline.contains("VOSK_START"))
            assertEquals(CommandCaptureErrorCategory.WAKE_RELEASE_FAILED, h.repo.currentSnapshot().lastErrorCategory)
            assertEquals(ConversationState.SERVICE_STOPPED, h.repo.currentSnapshot().conversationState)
            assertTrue(h.coordinator.recentDiagnosticEvents().any { it.eventType == HandoffDiagnosticEventType.WAKE_RELEASE_FAILED })
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t10_failedVoskInitSurfacesExplicitTypedErrorInsteadOfSilentStandby() {
        val h = buildHarness()
        val gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        h.capture.enqueue(
            gate,
            CommandCaptureResult.Failed(
                message = "AudioRecord failed to enter RECORDSTATE_RECORDING",
                errorCategory = CommandCaptureErrorCategory.AUDIO_RECORD_START_FAILED,
            ),
        )
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().serviceState == AssistantServiceState.ERROR }

            val snap = h.repo.currentSnapshot()
            assertEquals(AssistantServiceState.ERROR, snap.serviceState)
            assertEquals(ConversationState.SERVICE_STOPPED, snap.conversationState)
            assertEquals(CommandCaptureErrorCategory.AUDIO_RECORD_START_FAILED, snap.lastErrorCategory)
            assertNotNull(snap.lastErrorMessage)
            assertTrue(h.ownership.isReleased())
            assertFalse("Must allow clean manual restart after ERROR", h.coordinator.isRunning())
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t11_notificationQueueAndSlowDrainCannotBlockOrClobberFirstCommandCapture() {
        val h = buildHarness(ttsAutoComplete = false, withNotifications = true)
        val cmdGate = CompletableDeferred<Unit>()
        h.capture.enqueue(cmdGate, CommandCaptureResult.Captured("what time is it", 250L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            // Start a notification announcement in standby (TTS blocks until wake cancels it).
            runBlocking {
                h.notifCoordinator!!.onNotificationReceived(
                    NotificationPayloadSnapshot(
                        notificationKey = "n1",
                        packageName = "com.whatsapp",
                        appLabel = "WhatsApp",
                        title = "Alice",
                        body = "Incoming message",
                        postTimeMs = fakeClockMs + 10L,
                        category = "msg",
                        isOngoing = false,
                        isGroupSummary = false,
                        contentAvailability = ContentAvailability.AVAILABLE,
                        dedupFingerprint = "fp_n1",
                    ),
                )
            }
            await { h.ttsAdapter.spokenTexts.any { it.contains("Incoming message") } }

            // User says "Jarvis" while notification TTS is mid-flight!
            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            // Now let any stale TTS completion arrive; it MUST NOT force WAKE_WORD_STANDBY!
            h.ttsAdapter.completeLast()
            Thread.sleep(50L)

            assertEquals(ConversationState.LISTENING_FOR_COMMAND, h.repo.currentSnapshot().conversationState)
            assertEquals(AssistantServiceState.COMMAND_LISTENING, h.repo.currentSnapshot().serviceState)
            cmdGate.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t12_stopNotificationPlaybackOnlyNeverClobbersGreetingOrCommandAudioFocus() {
        runBlocking {
        val greetDeferred = CompletableDeferred<Unit>()
        val focus = FakeAudioFocusController()
        val ttsAdapter = FakeTtsAdapter(autoComplete = false)
        val ttsEngine = AndroidTextToSpeechEngine(context, MemoryVoiceConfigStore(), ttsAdapter)
        val greetingManager = GreetingAudioManager(
            assetSource = FakeGreetingAssetSource(context, createWavBytes()),
            playerFactory = { FakeMediaPlayer(mutableListOf(), completionGate = greetDeferred) },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val coord = JarvisAudioOutputCoordinator(greetingManager, ttsEngine, focus)
        coord.initializeTts()

        val greetingJob = async(Dispatchers.IO) {
            coord.playOriginalGreeting(PlaybackPriority.GREETING)
        }
        await { coord.snapshot.value.activePriority == PlaybackPriority.GREETING }

        val abandonBefore = focus.abandonCount.get()
        coord.stopNotificationPlaybackOnly()

        assertEquals("Notification stop must NOT abandon active greeting audio focus", abandonBefore, focus.abandonCount.get())
        assertEquals(PlaybackPriority.GREETING, coord.snapshot.value.activePriority)

        greetDeferred.complete(Unit)
        greetingJob.await()
        assertEquals(null, coord.snapshot.value.activePriority)
        assertTrue(focus.abandonCount.get() > abandonBefore)
        }
    }

    @Test
    fun t13_subsequentWakeUsesRandomizedTtsAcknowledgementNotOriginalGreeting() {
        val h = buildHarness()
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        h.capture.enqueue(gate1, CommandCaptureResult.Captured("stand by", 200L, true, false))
        h.capture.enqueue(gate2, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }
            gate1.complete(Unit)
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            fakeClockMs += 5_000L
            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            assertEquals(1, h.timeline.count { it == "GREETING_START" })
            assertNotNull(h.repo.currentSnapshot().lastWakeAcknowledgement)
            assertTrue(h.coordinator.recentDiagnosticEvents().any { it.eventType == HandoffDiagnosticEventType.ACK_STARTED })
            gate2.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t14_voskStartsOnlyAfterSubsequentAcknowledgementCompletes() {
        val h = buildHarness(ttsAutoComplete = false)
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        h.capture.enqueue(gate1, CommandCaptureResult.Captured("stand by", 200L, true, false))
        h.capture.enqueue(gate2, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }
            gate1.complete(Unit)
            await { h.ttsAdapter.spokenTexts.isNotEmpty() }
            h.ttsAdapter.completeLast()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            val voskCountBeforeSecondWake = h.timeline.count { it == "VOSK_START" }
            fakeClockMs += 5_000L
            h.coordinator.handleWakeCallback(0.95f)
            await { h.ttsAdapter.spokenTexts.size >= 2 }
            assertEquals("Vosk must wait until ack TTS finishes", voskCountBeforeSecondWake, h.timeline.count { it == "VOSK_START" })

            h.ttsAdapter.completeLast()
            await { h.timeline.count { it == "VOSK_START" } > voskCountBeforeSecondWake }
            gate2.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t15_threeConsecutiveCommandsWorkWithoutRepeatingWakeWord() {
        val h = buildHarness()
        val g1 = CompletableDeferred<Unit>()
        val g2 = CompletableDeferred<Unit>()
        val g3 = CompletableDeferred<Unit>()
        val g4 = CompletableDeferred<Unit>()
        h.capture.enqueue(g1, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        h.capture.enqueue(g2, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        h.capture.enqueue(g3, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        h.capture.enqueue(g4, CommandCaptureResult.Captured("stand by", 200L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
            h.coordinator.handleWakeCallback(0.95f)

            await { h.capture.enteredCapture.get() == 1 }
            g1.complete(Unit)
            await { h.capture.enteredCapture.get() == 2 }
            g2.complete(Unit)
            await { h.capture.enteredCapture.get() == 3 }
            g3.complete(Unit)
            await { h.capture.enteredCapture.get() == 4 }
            g4.complete(Unit)

            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
            assertEquals(1, h.repo.currentSnapshot().wakeSessionCount)
            assertEquals(1, h.timeline.count { it == "GREETING_START" })
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t16_standByCommandReturnsToWakeWordWhileServiceRemainsRunning() {
        val h = buildHarness()
        val g1 = CompletableDeferred<Unit>()
        h.capture.enqueue(g1, CommandCaptureResult.Captured("stand by", 200L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }
            g1.complete(Unit)
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            assertTrue(h.coordinator.isRunning())
            assertTrue(h.wake.isListening)
            assertEquals(BackgroundMicOwnershipState.WAKE_WORD_OWNS_MICROPHONE, h.ownership.currentState())
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t17_conversationTimeoutReturnsCleanlyToWakeWordStandby() {
        val h = buildHarness(
            timeoutOverrideMs = 80L,
            clockProvider = { System.currentTimeMillis() },
        )
        val emptyGate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        h.capture.enqueue(emptyGate, CommandCaptureResult.Empty(durationMs = 100L, reason = "silence"))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
            h.coordinator.handleWakeCallback(0.95f)
            await {
                h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY &&
                    h.coordinator.recentDiagnosticEvents().any { it.eventType == HandoffDiagnosticEventType.CONVERSATION_TIMEOUT }
            }
            assertTrue(h.coordinator.isRunning())
            assertTrue(h.wake.isListening)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t18_stopAssistantReleasesAllResourcesAndEntersServiceStopped() {
        val h = buildHarness()
        val gate = CompletableDeferred<Unit>()
        h.capture.enqueue(gate, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            h.coordinator.stop("User stopped")
            assertFalse(h.coordinator.isRunning())
            assertEquals(AssistantServiceState.STOPPED, h.repo.currentSnapshot().serviceState)
            assertEquals(ConversationState.SERVICE_STOPPED, h.repo.currentSnapshot().conversationState)
            assertTrue(h.ownership.isReleased())
            assertFalse(h.wake.isListening)
            assertFalse(h.capture.isCapturing)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t19_staleCallbackAndStopCannotResetNewerSession() {
        val h = buildHarness()
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        h.capture.enqueue(gate1, CommandCaptureResult.Captured("what time is it", 200L, true, false))
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
            h.coordinator.handleWakeCallback(0.95f)
            await { h.repo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            h.coordinator.stop()
            h.capture.enqueue(gate2, CommandCaptureResult.Captured("what time is it", 200L, true, false))
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            // Release stale turn from session 1.
            gate1.complete(Unit)
            Thread.sleep(50L)

            assertTrue(h.coordinator.isRunning())
            assertEquals(ConversationState.WAKE_WORD_STANDBY, h.repo.currentSnapshot().conversationState)
            gate2.complete(Unit)
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t20_greetingAndCommandPriorityRulesRejectLowerPriorityInterruptions() {
        runBlocking {
            val greetDeferred = CompletableDeferred<Unit>()
            val focus = FakeAudioFocusController()
            val ttsAdapter = FakeTtsAdapter(autoComplete = true)
            val ttsEngine = AndroidTextToSpeechEngine(context, MemoryVoiceConfigStore(), ttsAdapter)
            val greetingManager = GreetingAudioManager(
                assetSource = FakeGreetingAssetSource(context, createWavBytes()),
                playerFactory = { FakeMediaPlayer(mutableListOf(), completionGate = greetDeferred) },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val coord = JarvisAudioOutputCoordinator(greetingManager, ttsEngine, focus)
            coord.initializeTts()

            val greetJob = async(Dispatchers.IO) {
                coord.playOriginalGreeting(PlaybackPriority.GREETING)
            }
            await { coord.snapshot.value.activePriority == PlaybackPriority.GREETING }

            val notifRes = coord.speakTextAndWait(
                text = "Background notification",
                priority = PlaybackPriority.NOTIFICATION_ANNOUNCEMENT,
            )
            assertEquals(SpeechPlaybackResult.Cancelled, notifRes)
            assertFalse(ttsAdapter.spokenTexts.contains("Background notification"))

            greetDeferred.complete(Unit)
            greetJob.await()
        }
    }

    @Test
    fun t21_phase10StandbyNotificationAnnouncementRemainsFunctional() {
        val h = buildHarness(withNotifications = true)
        try {
            h.coordinator.start()
            await { h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            runBlocking {
                h.notifCoordinator!!.onNotificationReceived(
                    NotificationPayloadSnapshot(
                        notificationKey = "standby_msg",
                        packageName = "com.whatsapp",
                        appLabel = "WhatsApp",
                        title = "Bob",
                        body = "Standby ping",
                        postTimeMs = fakeClockMs + 25L,
                        category = "msg",
                        isOngoing = false,
                        isGroupSummary = false,
                        contentAvailability = ContentAvailability.AVAILABLE,
                        dedupFingerprint = "fp_standby_msg",
                    ),
                )
            }
            await {
                h.ttsAdapter.spokenTexts.any { it.contains("Standby ping") } &&
                    h.repo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY &&
                    h.wake.isListening
            }
            assertTrue(h.coordinator.recentDiagnosticEvents().any { it.eventType == HandoffDiagnosticEventType.NOTIF_DRAIN_COMPLETED })
        } finally {
            h.coordinator.stop()
        }
    }

    @Test
    fun t22_phase101DatabaseIsolationAndSchemaRemainsIntact() {
        assertEquals(4, mainDb.openHelper.readableDatabase.version)
        assertEquals(1, notifDb.openHelper.readableDatabase.version)
        val notifTables = mutableListOf<String>()
        notifDb.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='table'").use { cursor ->
            while (cursor.moveToNext()) notifTables.add(cursor.getString(0))
        }
        assertTrue(notifTables.contains("notification_history"))
        assertFalse(notifTables.contains("commands"))
    }

    @Test
    fun t23_voskCaptureCancellationDuringModelLoadDoesNotLockOutFutureCaptures() {
        runBlocking {
            val enteredLoad = CompletableDeferred<Unit>()
            val releaseLoad = CompletableDeferred<Unit>()
            val modelManager = object : SpeechModelManager<org.vosk.Model> {
                override val modelId: String = "test-model"
                override val isLoaded: Boolean = false
                override val loadedModel: org.vosk.Model? = null
                override fun isAssetModelPresent(): Boolean = true
                override fun validateModelDirectory(directory: File): Boolean = true
                override suspend fun ensureExtracted(): ModelLoadResult<File> =
                    ModelLoadResult.Failed(SpeechRecognitionError(SpeechErrorCode.MODEL_INIT_FAILED, "unavailable"))
                override suspend fun loadModel(): ModelLoadResult<org.vosk.Model> {
                    enteredLoad.complete(Unit)
                    releaseLoad.await()
                    return ModelLoadResult.Failed(SpeechRecognitionError(SpeechErrorCode.MODEL_INIT_FAILED, "unavailable"))
                }
                override fun unloadModel() = Unit
            }
            val session = VoskBackgroundCommandCaptureSession(
                modelManager = modelManager,
                ioDispatcher = Dispatchers.IO,
            )

            var firstResult: CommandCaptureResult? = null
            val firstJob = launch {
                firstResult = try {
                    session.captureSingleCommand(CommandCaptureConfig(wakeToCommandDelayMs = 10L))
                } catch (_: kotlinx.coroutines.CancellationException) {
                    CommandCaptureResult.Cancelled
                }
            }
            enteredLoad.await()
            firstJob.cancelAndJoin()
            assertEquals(CommandCaptureResult.Cancelled, firstResult)
            assertFalse("capturing flag must clear in finally after setup cancellation", session.isCapturing)

            releaseLoad.complete(Unit)
            val secondResult = session.captureSingleCommand(CommandCaptureConfig(wakeToCommandDelayMs = 10L))
            assertTrue(secondResult is CommandCaptureResult.Failed)
            assertEquals(
                CommandCaptureErrorCategory.MODEL_UNAVAILABLE,
                (secondResult as CommandCaptureResult.Failed).errorCategory,
            )
        }
    }

    private fun await(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun createWavBytes(): ByteArray {
        val sampleRate = 16_000
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = 1_600
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort((channels * bitsPerSample / 8).toShort())
        buffer.putShort(bitsPerSample.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        return buffer.array()
    }

    private class MemoryBgStore : BackgroundSettingsStore {
        private var s = BackgroundAssistantSettings()
        override fun load(): BackgroundAssistantSettings = s
        override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
            s = settings
            return settings
        }
    }

    private class FakeMicPerm(var granted: Boolean) : MicrophonePermissionManager {
        override fun getStatus() = if (granted) MicrophonePermissionStatus.GRANTED else MicrophonePermissionStatus.DENIED
        override fun recordDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.DENIED
        override fun openAppSettings() = Unit
    }

    private class FakeNotifPerm(private val granted: Boolean) : NotificationPermissionChecker {
        override fun isGranted(): Boolean = granted
        override fun requiresRuntimePermission(): Boolean = true
    }

    private class FakeAccessChecker : NotificationAccessChecker {
        private val _snap = MutableStateFlow(NotificationAccessSnapshot(true, true, NotificationAccessStatus.GRANTED_CONNECTED))
        override val snapshot: StateFlow<NotificationAccessSnapshot> = _snap.asStateFlow()
        override fun isNotificationAccessGranted() = true
        override fun isListenerConnected() = true
        override fun refresh() = _snap.value
        override fun setListenerConnected(connected: Boolean) = Unit
        override fun openNotificationListenerSettings() = true
    }

    private class FakeLockProvider(var locked: Boolean) : DeviceLockStateProvider {
        override fun isDeviceLocked(): Boolean = locked
    }

    private class FakeAudioFocusController : AudioFocusController {
        val abandonCount = AtomicInteger(0)
        override fun requestAssistantFocus(duckOtherMedia: Boolean): Boolean = true
        override fun abandonFocus() {
            abandonCount.incrementAndGet()
        }
    }

    private class MemoryVoiceConfigStore : VoiceConfigurationStore {
        private var cfg = VoiceConfiguration()
        override fun load(): VoiceConfiguration = cfg
        override fun save(config: VoiceConfiguration): VoiceConfiguration {
            cfg = config.validated()
            return cfg
        }
    }

    private class FakeGreetingAssetSource(
        private val context: Context,
        private val bytes: ByteArray?,
    ) : GreetingAssetSource {
        override fun readAssetBytes(): ByteArray? = bytes
        override fun writePrivateCacheCopy(bytes: ByteArray): File {
            val file = File(context.cacheDir, "handoff_reg_greeting.wav")
            file.writeBytes(bytes)
            return file
        }
    }

    private class FakeMediaPlayer(
        private val timeline: MutableList<String>,
        private val errorToEmit: String? = null,
        private val completionGate: CompletableDeferred<Unit>? = null,
    ) : GreetingMediaPlayerHandle {
        override val durationMs: Long = 100L
        override fun prepare(file: File, audioAttributes: AudioAttributes, volume: Float) = Unit
        override fun start(onCompleted: () -> Unit, onError: (String) -> Unit) {
            timeline.add("GREETING_START")
            when {
                errorToEmit != null -> onError(errorToEmit)
                completionGate != null -> completionGate.invokeOnCompletion {
                    timeline.add("GREETING_END")
                    onCompleted()
                }
                else -> {
                    timeline.add("GREETING_END")
                    onCompleted()
                }
            }
        }
        override fun stop() = Unit
        override fun release() = Unit
    }

    private class FakeTtsAdapter(
        private val autoComplete: Boolean,
        private val timeline: MutableList<String>? = null,
    ) : TtsPlatformAdapter {
        override val enginePackageName: String = "com.fake.local.tts"
        val spokenTexts = Collections.synchronizedList(mutableListOf<String>())
        private var onStart: ((String) -> Unit)? = null
        private var onDone: ((String) -> Unit)? = null
        private var onStop: ((String) -> Unit)? = null
        @Volatile private var lastUtteranceId: String? = null

        override fun initialize(onInitStatus: (Int) -> Unit) = onInitStatus(TextToSpeech.SUCCESS)
        override fun getVoiceCandidates(): List<OfflineVoiceResolver.VoiceCandidate> =
            listOf(OfflineVoiceResolver.VoiceCandidate("en-us-local", "en", "US", false, emptySet()))
        override fun selectVoiceById(voiceId: String): Boolean = true
        override fun setSpeechRate(rate: Float) = Unit
        override fun setPitch(pitch: Float) = Unit
        override fun setAudioAttributes(attributes: AudioAttributes) = Unit
        override fun setListener(
            onStart: (String) -> Unit,
            onDone: (String) -> Unit,
            onError: (String, String) -> Unit,
            onStop: (String) -> Unit,
        ) {
            this.onStart = onStart
            this.onDone = onDone
            this.onStop = onStop
        }
        override fun speak(text: String, utteranceId: String, volume: Float): Int {
            spokenTexts.add(text)
            lastUtteranceId = utteranceId
            timeline?.add("TTS_START:$text")
            onStart?.invoke(utteranceId)
            if (autoComplete) {
                timeline?.add("TTS_END:$text")
                onDone?.invoke(utteranceId)
            }
            return TextToSpeech.SUCCESS
        }
        fun completeLast() {
            lastUtteranceId?.let { onDone?.invoke(it) }
        }
        override fun stop(): Int {
            lastUtteranceId?.let { onStop?.invoke(it) }
            return TextToSpeech.SUCCESS
        }
        override fun shutdown() = Unit
    }

    private class FakeWakeSession(
        private val timeline: MutableList<String>,
    ) : WakeSession {
        override var isModelLoaded: Boolean = true
        override var isListening: Boolean = false
        var releaseSucceeds: Boolean = true
        override fun isModelAssetPresent(): Boolean = true
        override suspend fun ensureModelLoaded(): WakeModelInitResult = WakeModelInitResult.Ready
        override fun startListening(onWakeDetected: (score: Float) -> Unit) {
            isListening = true
            timeline.add("WAKE_START")
        }
        override suspend fun stopAndWaitReleased() {
            stopAndVerifyReleased()
        }
        override suspend fun stopAndVerifyReleased(): Boolean {
            timeline.add("WAKE_STOP")
            if (!releaseSucceeds) return false
            isListening = false
            return true
        }
        override fun release() {
            isListening = false
        }
    }

    private class FakeCaptureSession(
        private val timeline: MutableList<String>,
    ) : CommandCaptureSession {
        private val queue = ArrayDeque<Pair<CompletableDeferred<Unit>, CommandCaptureResult>>()
        val enteredCapture = AtomicInteger(0)
        var deferListeningStartedGate: CompletableDeferred<Unit>? = null
        @Volatile private var activeGate: CompletableDeferred<Unit>? = null
        override var isModelLoaded: Boolean = true
        override var isCapturing: Boolean = false

        fun enqueue(gate: CompletableDeferred<Unit>, result: CommandCaptureResult) {
            synchronized(queue) {
                queue.addLast(gate to result)
            }
        }

        override fun isModelAssetPresent(): Boolean = true
        override suspend fun ensureModelLoaded(): Result<Unit> = Result.success(Unit)
        override suspend fun captureSingleCommand(
            config: CommandCaptureConfig,
            onPartialTranscript: (String) -> Unit,
        ): CommandCaptureResult = captureSingleCommand(config, onPartialTranscript) {}

        override suspend fun captureSingleCommand(
            config: CommandCaptureConfig,
            onPartialTranscript: (String) -> Unit,
            onListeningStarted: () -> Unit,
        ): CommandCaptureResult {
            enteredCapture.incrementAndGet()
            val next = synchronized(queue) { queue.removeFirstOrNull() }
            if (next == null) {
                val idleGate = CompletableDeferred<Unit>()
                activeGate = idleGate
                isCapturing = true
                onListeningStarted()
                return try {
                    idleGate.await()
                    CommandCaptureResult.Empty(100L, "queue empty")
                } finally {
                    isCapturing = false
                    if (activeGate === idleGate) activeGate = null
                }
            }
            deferListeningStartedGate?.await()
            activeGate = next.first
            isCapturing = true
            timeline.add("VOSK_START")
            if (next.second !is CommandCaptureResult.Failed) {
                onListeningStarted()
            }
            return try {
                next.first.await()
                timeline.add("VOSK_END")
                next.second
            } finally {
                isCapturing = false
                if (activeGate === next.first) activeGate = null
            }
        }

        override fun cancel() {
            isCapturing = false
            activeGate?.cancel()
        }
        override fun releaseResources() {
            cancel()
        }
    }

    private class FakeDeviceExecutor : DeviceActionExecutor {
        override fun getCapabilities() = ControlCapabilitiesSnapshot(
            accessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED,
            apiLevel = 36,
        )
        override fun refreshCapabilities() = getCapabilities()
        override fun getAccessibilityState() = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult =
            AppResolutionResult.NotInstalled(targetAppName ?: targetPackageName.orEmpty())
        override fun launchApp(app: InstalledAppModel) =
            AppLaunchOutcome(ControlResultStatus.SUCCESS, "Opened ${app.label}")
        override fun executeGlobalAction(actionType: CommandActionType) =
            ControlResultStatus.SUCCESS to "Executed"
    }
}

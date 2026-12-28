package com.jarvis.assistant

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.lifecycle.ServiceLifecycleManager
import com.jarvis.assistant.background.notification.JarvisNotificationFactory
import com.jarvis.assistant.background.power.BackgroundPowerManager
import com.jarvis.assistant.background.power.PartialWakeLockController
import com.jarvis.assistant.background.power.PartialWakeLockProvider
import com.jarvis.assistant.background.power.WakeLockHandle
import com.jarvis.assistant.background.service.JarvisBackgroundAssistantService
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.service.ServiceStartResult
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantCoordinator
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.BackgroundMicOwnershipState
import com.jarvis.assistant.background.session.CommandCaptureConfig
import com.jarvis.assistant.background.session.CommandCaptureResult
import com.jarvis.assistant.background.session.CommandCaptureSession
import com.jarvis.assistant.background.session.WakeModelInitResult
import com.jarvis.assistant.background.session.WakeSession
import com.jarvis.assistant.background.state.AndroidNotificationPermissionChecker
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
import com.jarvis.assistant.device.control.ExecutionSource
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.speech.audio.AudioOwner
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Comprehensive Phase 07 test suite covering 46 scenarios:
 * - Service lifecycle & manifest (1–12)
 * - Permissions (13–19)
 * - Exclusive audio ownership & wake→Vosk handoff (20–26)
 * - Command interpretation, execution policy & confirmation tokens (27–41)
 * - WakeLock & power management (42–46)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackgroundAssistantTest {

    private lateinit var context: Context
    private lateinit var database: JarvisDatabase
    private lateinit var commandRepository: CommandRepositoryImpl
    private lateinit var historyRepository: ExecutionHistoryRepositoryImpl
    private lateinit var interpreter: CommandInterpreter
    private lateinit var bridge: SpeechCommandBridge
    private lateinit var fakeExecutor: RecordingDeviceActionExecutor
    private lateinit var execCoordinator: CommandExecutionCoordinator
    private lateinit var settingsStore: InMemorySettingsStore
    private lateinit var repository: BackgroundAssistantRepository
    private lateinit var audioCoordinator: AudioOwnershipCoordinator
    private lateinit var ownershipController: BackgroundAudioOwnershipController
    private lateinit var wakeLockProvider: FakeWakeLockProvider
    private lateinit var wakeLockController: PartialWakeLockController
    private lateinit var powerManager: BackgroundPowerManager
    private lateinit var fakeMicPerm: FakeMicPermissionManager
    private lateinit var fakeNotifPerm: FakeNotifPermissionChecker
    private lateinit var lifecycleManager: ServiceLifecycleManager
    private lateinit var wakeSession: FakeWakeSession
    private lateinit var captureSession: FakeCommandCaptureSession
    private lateinit var coordinator: BackgroundAssistantCoordinator
    private var fakeClockMs = 10_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        commandRepository = CommandRepositoryImpl(database)
        historyRepository = ExecutionHistoryRepositoryImpl(database)
        interpreter = CommandInterpreter(commandRepository)
        bridge = SpeechCommandBridge(interpreter)
        fakeExecutor = RecordingDeviceActionExecutor()
        execCoordinator = CommandExecutionCoordinator(commandRepository, fakeExecutor, historyRepository)
        settingsStore = InMemorySettingsStore()
        repository = BackgroundAssistantRepository(settingsStore)
        audioCoordinator = AudioOwnershipCoordinator()
        ownershipController = BackgroundAudioOwnershipController(audioCoordinator)
        wakeLockProvider = FakeWakeLockProvider()
        wakeLockController = PartialWakeLockController(wakeLockProvider)
        powerManager = BackgroundPowerManager(context, wakeLockController, repository)
        fakeMicPerm = FakeMicPermissionManager(granted = true)
        fakeNotifPerm = FakeNotifPermissionChecker(granted = true)
        lifecycleManager = ServiceLifecycleManager()
        wakeSession = FakeWakeSession()
        captureSession = FakeCommandCaptureSession()
        fakeClockMs = 10_000L
        coordinator = createCoordinator()
        runBlocking { commandRepository.ensureSeeded() }
    }

    @After
    fun tearDown() {
        coordinator.stop()
        database.close()
    }

    private fun createCoordinator(
        rearmCooldownMs: Long = 0L,
        confirmationTimeoutMs: Long = 500L,
    ): BackgroundAssistantCoordinator = BackgroundAssistantCoordinator(
        wakeSession = wakeSession,
        commandCaptureSession = captureSession,
        ownershipController = ownershipController,
        speechCommandBridge = bridge,
        executionCoordinator = execCoordinator,
        microphonePermissionManager = fakeMicPerm,
        notificationPermissionChecker = fakeNotifPerm,
        repository = repository,
        wakeLockController = wakeLockController,
        ioDispatcher = Dispatchers.Unconfined,
        clockMs = { fakeClockMs },
        rearmCooldownMs = rearmCooldownMs,
        confirmationTimeoutMs = confirmationTimeoutMs,
        wakeDebounceMs = 2_000L,
        wakeThreshold = 0.50f,
        continuousConversationEnabled = false,
    )

    private fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms (state=${repository.currentSnapshot().serviceState})", predicate())
    }

    // -----------------------------------------------------------------------
    // 1–12: SERVICE LIFECYCLE & MANIFEST
    // -----------------------------------------------------------------------

    @Test
    fun t01_serviceStartsOnlyFromForegroundExplicitAction() {
        var startedIntent: Intent? = null
        val controller = JarvisServiceController(
            context = context,
            lifecycleManager = lifecycleManager,
            microphonePermissionManager = fakeMicPerm,
            notificationPermissionChecker = fakeNotifPerm,
            repository = repository,
            serviceStarter = { startedIntent = it },
        )
        // Before Activity starts -> rejected
        val rejected = controller.requestStartFromForeground()
        assertTrue(rejected is ServiceStartResult.Rejected)
        assertNull(startedIntent)

        // Activity visible + explicit click -> allowed
        lifecycleManager.onActivityStarted()
        val started = controller.requestStartFromForeground()
        assertEquals(ServiceStartResult.Started, started)
        assertEquals(JarvisBackgroundAssistantService.ACTION_START_ASSISTANT, startedIntent?.action)
    }

    @Test
    fun t02_serviceRejectsBackgroundStartExceptionGracefully() {
        lifecycleManager.onActivityStarted()
        val controller = JarvisServiceController(
            context = context,
            lifecycleManager = lifecycleManager,
            microphonePermissionManager = fakeMicPerm,
            notificationPermissionChecker = fakeNotifPerm,
            repository = repository,
            serviceStarter = {
                throw SecurityException("Not allowed to start FGS from background")
            },
        )
        val result = controller.requestStartFromForeground()
        assertTrue(result is ServiceStartResult.Rejected)
        assertEquals(AssistantServiceState.ERROR, repository.currentSnapshot().serviceState)
    }

    @Test
    fun t02b_serviceHandlesForegroundServiceStartNotAllowedExceptionGracefully() {
        lifecycleManager.onActivityStarted()
        val controller = JarvisServiceController(
            context = context,
            lifecycleManager = lifecycleManager,
            microphonePermissionManager = fakeMicPerm,
            notificationPermissionChecker = fakeNotifPerm,
            repository = repository,
            serviceStarter = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    throw ForegroundServiceStartNotAllowedException("blocked")
                } else {
                    throw SecurityException("blocked")
                }
            },
        )
        val result = controller.requestStartFromForeground()
        assertTrue(result is ServiceStartResult.Rejected)
        assertEquals(AssistantServiceState.ERROR, repository.currentSnapshot().serviceState)
    }

    @Test
    fun t03_serviceIsNotExported_andDeclaresMicrophoneType() {
        val component = ComponentName(context, JarvisBackgroundAssistantService::class.java)
        val serviceInfo = context.packageManager.getServiceInfo(component, 0)
        assertFalse("Background service must NOT be exported", serviceInfo.exported)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            serviceInfo.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    @Test
    fun t04_notificationFactoryCreatesOngoingLowPriorityNotificationWithRequiredActions() {
        val factory = JarvisNotificationFactory(context)
        val notification = factory.buildNotification(
            BackgroundAssistantSnapshot(
                serviceState = AssistantServiceState.STANDBY_LISTENING,
                notificationText = "Listening for Jarvis — processed locally",
            ),
        )
        assertEquals("J.A.R.V.I.S ACTIVE", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(
            "Listening for Jarvis — processed locally",
            notification.extras.getString(Notification.EXTRA_TEXT),
        )
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        val labels = notification.actions.orEmpty().map { it.title.toString() }
        assertTrue(labels.contains("OPEN JARVIS"))
        assertTrue(labels.contains("STOP ASSISTANT"))
    }

    @Test
    fun t05_stopActionStopsServiceAndCoordinatorCleanly() {
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.stop("Assistant stopped by user")
        assertFalse(coordinator.isRunning())
        assertEquals(AssistantServiceState.STOPPED, repository.currentSnapshot().serviceState)
        assertEquals(BackgroundMicOwnershipState.MICROPHONE_RELEASED, ownershipController.currentState())
    }

    @Test
    fun t06_t07_t08_t09_stopReleasesWakeVoskWakeLockAndMicOwnership() {
        wakeLockController.acquireIfNeeded()
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        assertTrue(wakeLockController.isHeld.value)

        coordinator.stop()

        assertTrue(wakeSession.released)
        assertTrue(captureSession.cancelled)
        assertFalse(wakeLockController.isHeld.value)
        assertTrue(ownershipController.isReleased())
        assertEquals(AudioOwner.NONE, audioCoordinator.activeOwner())
    }

    @Test
    fun t10_taskRemovalStopsServiceWithoutRestarting() {
        val service = Robolectric.buildService(JarvisBackgroundAssistantService::class.java).create().get()
        service.onTaskRemoved(Intent())
        assertEquals(AssistantServiceState.STOPPED, repository.currentSnapshot().serviceState)
    }

    @Test
    fun t11_noBootReceiverDeclaredInManifest() {
        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_RECEIVERS or PackageManager.GET_PERMISSIONS,
        )
        val receiverNames = packageInfo.receivers.orEmpty().map { it.name.lowercase() }
        assertFalse(receiverNames.any { it.contains("boot") })
        val perms = packageInfo.requestedPermissions.orEmpty().toSet()
        assertFalse(perms.contains("android.permission.RECEIVE_BOOT_COMPLETED"))
        assertFalse(perms.contains("android.permission.ACCESS_FINE_LOCATION"))
        assertFalse(perms.contains("android.permission.ACCESS_COARSE_LOCATION"))
        assertFalse(perms.contains("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertFalse(perms.contains("android.permission.SYSTEM_ALERT_WINDOW"))
        assertFalse(perms.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertFalse(perms.contains("android.permission.MEDIA_CONTENT_CONTROL"))
        assertFalse(perms.contains("android.permission.BIND_DEVICE_ADMIN"))
    }

    @Test
    fun t12_serviceReturnsStartNotStickyAndNullBinder() {
        val service = Robolectric.buildService(JarvisBackgroundAssistantService::class.java).create().get()
        assertNull(service.onBind(Intent()))
        val startResult = service.onStartCommand(Intent(), 0, 1)
        assertEquals(Service.START_NOT_STICKY, startResult)
    }

    // -----------------------------------------------------------------------
    // 13–19: PERMISSIONS
    // -----------------------------------------------------------------------

    @Test
    fun t13_micDeniedBlocksStart() {
        lifecycleManager.onActivityStarted()
        fakeMicPerm.granted = false
        var launched = false
        val controller = JarvisServiceController(
            context, lifecycleManager, fakeMicPerm, fakeNotifPerm, repository,
            serviceStarter = { launched = true },
        )
        val res = controller.requestStartFromForeground()
        assertTrue(res is ServiceStartResult.Rejected && res.requiresMicPermission)
        assertFalse(launched)
    }

    @Test
    fun t14_notificationDeniedBlocksStartOnAndroid13Plus() {
        lifecycleManager.onActivityStarted()
        fakeNotifPerm.granted = false
        var launched = false
        val controller = JarvisServiceController(
            context, lifecycleManager, fakeMicPerm, fakeNotifPerm, repository,
            serviceStarter = { launched = true },
        )
        val res = controller.requestStartFromForeground()
        assertTrue(res is ServiceStartResult.Rejected && res.requiresNotificationPermission)
        assertFalse(launched)
    }

    @Test
    fun t15_bothPermissionsGrantedAllowsStart() {
        lifecycleManager.onActivityStarted()
        fakeMicPerm.granted = true
        fakeNotifPerm.granted = true
        var launched = false
        val controller = JarvisServiceController(
            context, lifecycleManager, fakeMicPerm, fakeNotifPerm, repository,
            serviceStarter = { launched = true },
        )
        val res = controller.requestStartFromForeground()
        assertEquals(ServiceStartResult.Started, res)
        assertTrue(launched)
    }

    @Test
    fun t16_notificationRationaleMatchesRequiredWording() {
        assertEquals(
            "JARVIS requires notification access to show a persistent indication while background microphone listening is active.",
            context.getString(R.string.bg_notif_rationale_body),
        )
    }

    @Test
    fun t17_belowAndroid13SkipsRuntimeNotificationPermission() {
        val checker = AndroidNotificationPermissionChecker(context, sdkInt = Build.VERSION_CODES.S_V2)
        assertFalse(checker.requiresRuntimePermission())
        assertTrue(checker.isGranted())
    }

    @Test
    fun t18_t19_permissionRevokedStopsSafelyWithoutCrashing() {
        fakeMicPerm.granted = false
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.ERROR }
        assertFalse(coordinator.isRunning())
        assertTrue(ownershipController.isReleased())
    }

    // -----------------------------------------------------------------------
    // 20–26: EXCLUSIVE AUDIO OWNERSHIP & HANDOFF
    // -----------------------------------------------------------------------

    @Test
    fun t20_wakeOwnsMicrophoneDuringStandby() {
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        assertEquals(BackgroundMicOwnershipState.WAKE_WORD_OWNS_MICROPHONE, ownershipController.currentState())
        assertEquals(AudioOwner.BACKGROUND_WAKE_WORD, audioCoordinator.activeOwner())
    }

    @Test
    fun t21_t22_t23_t24_wakeStopsAndReleasesBeforeVosk_thenReleasesBeforeWakeRestarts() {
        val events = mutableListOf<String>()
        wakeSession.onStart = { events.add("WAKE_START:${audioCoordinator.activeOwner().name}") }
        wakeSession.onStopReleased = { events.add("WAKE_STOPPED_RELEASED") }
        captureSession.onCaptureStart = { events.add("VOSK_START:${audioCoordinator.activeOwner().name}") }
        captureSession.nextResult = CommandCaptureResult.Empty(durationMs = 100L, reason = "silence")

        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.85f)
        awaitCondition { wakeSession.startCount >= 2 }

        val stopIdx = events.indexOf("WAKE_STOPPED_RELEASED")
        val voskIdx = events.indexOf("VOSK_START:BACKGROUND_VOSK")
        assertTrue("Expected WAKE_STOPPED_RELEASED before VOSK_START, got $events", stopIdx in 0 until voskIdx)
        assertEquals("WAKE_START:BACKGROUND_WAKE_WORD", events.last())
        assertEquals(AudioOwner.BACKGROUND_WAKE_WORD, audioCoordinator.activeOwner())
    }

    @Test
    fun t25_foregroundAndBackgroundCannotBothOwnMicrophone() {
        assertTrue(audioCoordinator.tryAcquire(AudioOwner.VOSK_STT))
        assertFalse(ownershipController.tryAcquireForWakeWord())
        assertEquals(BackgroundMicOwnershipState.AUDIO_ERROR, ownershipController.currentState())
        audioCoordinator.release(AudioOwner.VOSK_STT)

        assertTrue(ownershipController.tryAcquireForWakeWord())
        assertFalse(audioCoordinator.tryAcquire(AudioOwner.VOSK_STT))
        ownershipController.releaseAllBackgroundOwnership()
        assertTrue(audioCoordinator.tryAcquire(AudioOwner.VOSK_STT))
        audioCoordinator.release(AudioOwner.VOSK_STT)
    }

    @Test
    fun t26_stopReleasesAllBackgroundOwnershipCleanly() {
        ownershipController.tryAcquireForVosk()
        assertEquals(AudioOwner.BACKGROUND_VOSK, audioCoordinator.activeOwner())
        ownershipController.releaseAllBackgroundOwnership()
        assertTrue(ownershipController.isReleased())
    }

    // -----------------------------------------------------------------------
    // 27–41: COMMAND PIPELINE & CONFIRMATION TOKENS
    // -----------------------------------------------------------------------

    @Test
    fun t27_wakeScoreBelowThresholdIgnored() {
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.499f)
        assertEquals(0, captureSession.captureCalls)
        assertEquals(0, repository.currentSnapshot().wakeSessionCount)
    }

    @Test
    fun t28_wakeScoreAtOrAboveThresholdTriggersCapture() {
        captureSession.nextResult = CommandCaptureResult.Empty(durationMs = 100L, reason = "timeout")
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.50f)
        awaitCondition { captureSession.captureCalls == 1 && wakeSession.startCount >= 2 }
        assertEquals(1, repository.currentSnapshot().wakeSessionCount)
    }

    @Test
    fun t29_debounceBlocksRapidRepeatTriggers() {
        captureSession.nextResult = CommandCaptureResult.Empty(durationMs = 100L, reason = "timeout")
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        coordinator.handleWakeCallback(0.90f)
        awaitCondition { wakeSession.startCount >= 2 }

        // Only 500ms later (< 2000ms debounce) -> ignored
        fakeClockMs += 500L
        coordinator.handleWakeCallback(0.95f)
        assertEquals(1, captureSession.captureCalls)

        // After 2100ms -> accepted
        fakeClockMs += 2_100L
        coordinator.handleWakeCallback(0.95f)
        awaitCondition { captureSession.captureCalls == 2 && wakeSession.startCount >= 3 }
    }

    @Test
    fun t30_emptySpeechReturnsToStandbyWithoutLoggingExecution() = runBlocking {
        captureSession.nextResult = CommandCaptureResult.Empty(durationMs = 100L, reason = "no speech")
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.85f)
        awaitCondition { wakeSession.startCount >= 2 }
        assertEquals(0, historyRepository.observeCount().first())
        assertEquals(0, fakeExecutor.executedActions.size)
    }

    @Test
    fun t31_confirmedMatchReturnHomeExecutesWithVoiceBackgroundSource() = runBlocking {
        fakeExecutor.currentAccessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "go home",
            durationMs = 800L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.90f)
        awaitCondition { fakeExecutor.executedActions.contains(CommandActionType.RETURN_HOME) && wakeSession.startCount >= 2 }
        val logs = historyRepository.observeHistory().first()
        assertEquals(1, logs.size)
        assertEquals(ExecutionSource.VOICE_BACKGROUND, logs.first().source)
    }

    @Test
    fun t32_dynamicIntentOpenAppExecutesWithVoiceBackgroundSource() = runBlocking {
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "open spotify",
            durationMs = 800L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.90f)
        awaitCondition { fakeExecutor.launchedApps.contains("Spotify") && wakeSession.startCount >= 2 }
        val logs = historyRepository.observeHistory().first()
        assertEquals(1, logs.size)
        assertEquals(ExecutionSource.VOICE_BACKGROUND, logs.first().source)
    }

    @Test
    fun t33_fuzzySuggestionNeverAutoExecutes() = runBlocking {
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "open spotfy",
            durationMs = 800L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.90f)
        awaitCondition { wakeSession.startCount >= 2 }
        assertTrue(fakeExecutor.launchedApps.isEmpty())
        assertTrue(fakeExecutor.executedActions.isEmpty())
    }

    @Test
    fun t34_ambiguousPhraseNeverAutoExecutes() = runBlocking {
        // Add a custom command conflicting with an existing alias concept
        commandRepository.saveCommand(
            CommandDraft(
                intentId = "CUSTOM_MEDIA_ALT",
                displayName = "Alt Media",
                description = "Alt",
                category = CommandCategory.MEDIA,
                actionType = CommandActionType.CUSTOM,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                requiresConfirmation = false,
                aliases = listOf("toggle playback"),
            ),
        )
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "toggle",
            durationMs = 600L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.90f)
        awaitCondition { wakeSession.startCount >= 2 }
        assertTrue(fakeExecutor.executedActions.isEmpty())
    }

    @Test
    fun t35_noMatchNeverAutoExecutes() = runBlocking {
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "tell me the weather on mars",
            durationMs = 900L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.90f)
        awaitCondition { wakeSession.startCount >= 2 }
        assertTrue(fakeExecutor.executedActions.isEmpty())
        assertTrue(fakeExecutor.launchedApps.isEmpty())
    }

    @Test
    fun t36_disabledCommandNeverAutoExecutes() = runBlocking {
        val homeCmd = commandRepository.getCommandByIntentId("RETURN_HOME")!!
        commandRepository.setCommandEnabled(homeCmd.id, false)
        fakeExecutor.currentAccessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "go home",
            durationMs = 700L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.90f)
        awaitCondition { wakeSession.startCount >= 2 }
        assertTrue(fakeExecutor.executedActions.isEmpty())
    }

    @Test
    fun t37_t38_t39_powerMenuRequiresConfirmation_executesOnce_andRejectsReplay() {
        fakeExecutor.currentAccessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "open the power menu",
            durationMs = 700L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }

        coordinator.handleWakeCallback(0.92f)
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.AWAITING_CONFIRMATION }
        assertTrue("Power menu must NEVER auto-execute", fakeExecutor.executedActions.isEmpty())
        val pending = repository.currentSnapshot().pendingConfirmation
        assertNotNull(pending)

        // Wrong token rejected
        coordinator.confirmPendingAction(pending!!.sessionId, "wrong-token")
        assertTrue(fakeExecutor.executedActions.isEmpty())

        // Valid token executes once
        coordinator.confirmPendingAction(pending.sessionId, pending.token)
        awaitCondition { fakeExecutor.executedActions.size == 1 && wakeSession.startCount >= 2 }
        assertEquals(CommandActionType.SHOW_POWER_MENU, fakeExecutor.executedActions.first())

        // Replay rejected
        coordinator.confirmPendingAction(pending.sessionId, pending.token)
        assertEquals(1, fakeExecutor.executedActions.size)
    }

    @Test
    fun t40_expiredConfirmationTokenRejected() {
        fakeExecutor.currentAccessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "open the power menu",
            durationMs = 700L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.92f)
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.AWAITING_CONFIRMATION }
        val pending = repository.currentSnapshot().pendingConfirmation!!

        // Advance clock beyond expiry
        fakeClockMs = pending.expiresAtMs + 1_000L
        coordinator.confirmPendingAction(pending.sessionId, pending.token)
        awaitCondition { wakeSession.startCount >= 2 }
        assertTrue("Expired token must NOT execute power menu", fakeExecutor.executedActions.isEmpty())
    }

    @Test
    fun t41_cancelConfirmationInvalidatesTokenAndReturnsToStandby() {
        fakeExecutor.currentAccessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        captureSession.nextResult = CommandCaptureResult.Captured(
            transcript = "open the power menu",
            durationMs = 700L,
            endpointDetected = true,
            timedOut = false,
        )
        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.handleWakeCallback(0.92f)
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.AWAITING_CONFIRMATION }
        val pending = repository.currentSnapshot().pendingConfirmation!!

        coordinator.cancelPendingAction(pending.sessionId, pending.token)
        awaitCondition { wakeSession.startCount >= 2 }
        assertNull(repository.currentSnapshot().pendingConfirmation)
        assertTrue(fakeExecutor.executedActions.isEmpty())
    }

    // -----------------------------------------------------------------------
    // 42–46: WAKELOCK & POWER MANAGEMENT
    // -----------------------------------------------------------------------

    @Test
    fun t42_screenOffListeningDefaultsToFalse() {
        assertFalse(BackgroundAssistantSettings().continueListeningWithScreenOff)
        assertFalse(repository.currentSettings().continueListeningWithScreenOff)
    }

    @Test
    fun t43_screenOffWithSettingFalseDoesNotAcquireWakeLock() {
        repository.setContinueListeningWithScreenOff(false)
        powerManager.applyScreenState(screenOff = true, serviceActive = true)
        assertFalse(wakeLockController.isHeld.value)
        assertEquals(0, wakeLockProvider.acquireCalls)
    }

    @Test
    fun t44_screenOffWithSettingTrueAcquiresSinglePartialWakeLock() {
        repository.setContinueListeningWithScreenOff(true)
        powerManager.applyScreenState(screenOff = true, serviceActive = true)
        powerManager.applyScreenState(screenOff = true, serviceActive = true)
        assertTrue(wakeLockController.isHeld.value)
        assertEquals(1, wakeLockProvider.createdLocks)
        assertEquals(1, wakeLockProvider.acquireCalls)
    }

    @Test
    fun t45_screenOnOrStopReleasesWakeLockImmediately() {
        repository.setContinueListeningWithScreenOff(true)
        powerManager.applyScreenState(screenOff = true, serviceActive = true)
        assertTrue(wakeLockController.isHeld.value)

        powerManager.applyScreenState(screenOff = false, serviceActive = true)
        assertFalse(wakeLockController.isHeld.value)

        powerManager.applyScreenState(screenOff = true, serviceActive = true)
        assertTrue(wakeLockController.isHeld.value)
        powerManager.releaseAll()
        assertFalse(wakeLockController.isHeld.value)
    }

    @Test
    fun t46_criticalBatteryPausesListeningWhenEnabled() {
        repository.setStopOnCriticalBattery(true)
        assertTrue(powerManager.onBatteryPercentChanged(15))
        assertFalse(powerManager.onBatteryPercentChanged(16))

        coordinator.start()
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.STANDBY_LISTENING }
        coordinator.pauseForLowBattery(12)
        awaitCondition { repository.currentSnapshot().serviceState == AssistantServiceState.PAUSED }
        assertTrue(repository.currentSnapshot().lowBatteryPaused)
        assertTrue(ownershipController.isReleased())
        assertFalse(wakeLockController.isHeld.value)
    }

    // -----------------------------------------------------------------------
    // FAKES
    // -----------------------------------------------------------------------

    private class InMemorySettingsStore : BackgroundSettingsStore {
        private var current = BackgroundAssistantSettings()
        override fun load(): BackgroundAssistantSettings = current
        override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
            current = settings
            return settings
        }
    }

    private class FakeMicPermissionManager(var granted: Boolean) : MicrophonePermissionManager {
        override fun getStatus(): MicrophonePermissionStatus =
            if (granted) MicrophonePermissionStatus.GRANTED else MicrophonePermissionStatus.DENIED
        override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus =
            MicrophonePermissionStatus.DENIED
        override fun openAppSettings() = Unit
    }

    private class FakeNotifPermissionChecker(var granted: Boolean) : NotificationPermissionChecker {
        override fun isGranted(): Boolean = granted
        override fun requiresRuntimePermission(): Boolean = true
    }

    private class FakeWakeLockProvider : PartialWakeLockProvider {
        var createdLocks = 0
        var acquireCalls = 0
        override fun createPartialWakeLock(tag: String): WakeLockHandle {
            createdLocks++
            return object : WakeLockHandle {
                override var isHeld: Boolean = false
                override fun acquire(timeoutMs: Long) {
                    acquireCalls++
                    isHeld = true
                }
                override fun release() {
                    isHeld = false
                }
            }
        }
    }

    private class FakeWakeSession : WakeSession {
        var startCount = 0
        var released = false
        var onStart: (() -> Unit)? = null
        var onStopReleased: (() -> Unit)? = null
        override var isModelLoaded: Boolean = true
        override var isListening: Boolean = false
        override fun isModelAssetPresent(): Boolean = true
        override suspend fun ensureModelLoaded(): WakeModelInitResult = WakeModelInitResult.Ready
        override fun startListening(onWakeDetected: (score: Float) -> Unit) {
            startCount++
            released = false
            isListening = true
            onStart?.invoke()
        }
        override suspend fun stopAndWaitReleased() {
            isListening = false
            onStopReleased?.invoke()
        }
        override fun release() {
            isListening = false
            released = true
        }
    }

    private class FakeCommandCaptureSession : CommandCaptureSession {
        var captureCalls = 0
        var cancelled = false
        var nextResult: CommandCaptureResult = CommandCaptureResult.Empty(durationMs = 100L, reason = "none")
        var onCaptureStart: (() -> Unit)? = null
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
            onCaptureStart?.invoke()
            isCapturing = false
            return nextResult
        }
        override fun cancel() {
            cancelled = true
            isCapturing = false
        }
        override fun releaseResources() {
            cancel()
        }
    }

    private class RecordingDeviceActionExecutor : DeviceActionExecutor {
        var currentAccessibilityState = AccessibilityServiceState.SERVICE_DISABLED
        val executedActions = mutableListOf<CommandActionType>()
        val launchedApps = mutableListOf<String>()

        override fun getCapabilities(): ControlCapabilitiesSnapshot =
            ControlCapabilitiesSnapshot(
                accessibilityState = currentAccessibilityState,
                apiLevel = 36,
            )

        override fun refreshCapabilities(): ControlCapabilitiesSnapshot = getCapabilities()
        override fun getAccessibilityState(): AccessibilityServiceState = currentAccessibilityState

        override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult {
            val label = targetAppName ?: "Spotify"
            val pkg = targetPackageName ?: "com.spotify.music"
            return AppResolutionResult.Resolved(InstalledAppModel(pkg, label, label.lowercase()))
        }

        override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
            launchedApps.add(app.label)
            return AppLaunchOutcome(ControlResultStatus.SUCCESS, "Opened ${app.label}.")
        }

        override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
            return if (currentAccessibilityState == AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED) {
                executedActions.add(actionType)
                ControlResultStatus.SUCCESS to "Executed ${actionType.name}."
            } else {
                ControlResultStatus.SERVICE_DISABLED to "Accessibility service disabled."
            }
        }
    }
}

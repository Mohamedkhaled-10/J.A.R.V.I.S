package com.jarvis.assistant

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.speech.tts.TextToSpeech
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.notification.JarvisNotificationFactory
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantCoordinator
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.CommandCaptureConfig
import com.jarvis.assistant.background.session.CommandCaptureResult
import com.jarvis.assistant.background.session.CommandCaptureSession
import com.jarvis.assistant.background.session.ConversationMatchers
import com.jarvis.assistant.background.session.ConversationState
import com.jarvis.assistant.background.session.ConversationTimeoutOption
import com.jarvis.assistant.background.session.WakeModelInitResult
import com.jarvis.assistant.background.session.WakeSession
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.BackgroundSettingsStore
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.background.state.SharedPrefsBackgroundSettingsStore
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.data.execution.ExecutionHistoryRepositoryImpl
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AndroidApplicationLauncher
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.device.control.PendingAppLaunch
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.AndroidTextToSpeechEngine
import com.jarvis.assistant.speech.response.AudioFocusController
import com.jarvis.assistant.speech.response.GreetingAssetSource
import com.jarvis.assistant.speech.response.GreetingAudioManager
import com.jarvis.assistant.speech.response.GreetingMediaPlayerHandle
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.OfflineVoiceResolver
import com.jarvis.assistant.speech.response.TtsPlatformAdapter
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceConfigurationStore
import com.jarvis.assistant.speech.response.VoiceResponseTemplate
import com.jarvis.assistant.speech.response.WakeAcknowledgementProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase09AppSwitchingAndConversationTest {

    private lateinit var context: Context
    private lateinit var database: JarvisDatabase
    private lateinit var commandRepository: CommandRepositoryImpl
    private lateinit var historyRepository: ExecutionHistoryRepository
    private lateinit var interpreter: CommandInterpreter
    private lateinit var bridge: SpeechCommandBridge
    private lateinit var fakeExecutor: P09FakeDeviceExecutor
    private lateinit var execCoordinator: CommandExecutionCoordinator
    private lateinit var bgRepository: BackgroundAssistantRepository
    private lateinit var ownershipController: BackgroundAudioOwnershipController
    private lateinit var timeline: MutableList<String>
    private var activeCoordinator: BackgroundAssistantCoordinator? = null

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        commandRepository = CommandRepositoryImpl(database)
        commandRepository.ensureSeeded()
        historyRepository = ExecutionHistoryRepositoryImpl(database)
        interpreter = CommandInterpreter(commandRepository)
        bridge = SpeechCommandBridge(interpreter, ioDispatcher = Dispatchers.Unconfined)
        fakeExecutor = P09FakeDeviceExecutor()
        execCoordinator = CommandExecutionCoordinator(
            commandRepository = commandRepository,
            deviceExecutor = fakeExecutor,
            historyRepository = historyRepository,
        )
        bgRepository = BackgroundAssistantRepository(P09InMemoryBgSettingsStore())
        ownershipController = BackgroundAudioOwnershipController(AudioOwnershipCoordinator())
        timeline = Collections.synchronizedList(mutableListOf())
    }

    @After
    fun tearDown() {
        activeCoordinator?.stop()
        database.close()
    }

    // =========================================================================
    // A. INTELLIGENT APPLICATION SWITCHING (10 TESTS)
    // =========================================================================

    @Test
    fun app01_foregroundLaunchReturnsDispatchedNeverClaimsOpened() {
        val pkg = "com.spotify.music"
        val pm = shadowOf(context.packageManager)
        val launchFilter = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(pkg)
        }
        pm.addResolveInfoForIntent(
            launchFilter,
            org.robolectric.shadows.ShadowResolveInfo.newResolveInfo("Spotify", pkg, "$pkg.MainActivity"),
        )
        pm.installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    enabled = true
                }
            },
        )
        val launcher = AndroidApplicationLauncher(
            context = context,
            isAppVisible = { true },
            sdkInt = Build.VERSION_CODES.R, // exercise startActivity path on Robolectric
        )
        val outcome = launcher.launchApp(InstalledAppModel(pkg, "Spotify", "spotify"))
        assertEquals(ControlResultStatus.LAUNCH_REQUEST_DISPATCHED, outcome.status)
        assertTrue(outcome.status.isSuccess)
        assertFalse("Must never falsely claim Opened", outcome.message.contains("Opened ", ignoreCase = true))
        assertTrue(outcome.message.contains("Launch request sent", ignoreCase = true))
        assertFalse(outcome.requiresUserTapFallback)
    }

    @Test
    fun app02_backgroundLaunchOnApi36ReturnsBlockedWithUserTapFallback() {
        val pkg = "com.whatsapp"
        val pm = shadowOf(context.packageManager)
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg),
            org.robolectric.shadows.ShadowResolveInfo.newResolveInfo("WhatsApp", pkg, "$pkg.MainActivity"),
        )
        pm.installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    enabled = true
                }
            },
        )
        val launcher = AndroidApplicationLauncher(
            context = context,
            isAppVisible = { false },
            sdkInt = 36,
        )
        val outcome = launcher.launchApp(InstalledAppModel(pkg, "WhatsApp", "whatsapp"))
        assertEquals(ControlResultStatus.LAUNCH_BLOCKED_OR_UNAVAILABLE, outcome.status)
        assertFalse(outcome.status.isSuccess)
        assertTrue(outcome.requiresUserTapFallback)
        assertEquals(pkg, outcome.targetPackageName)
        assertEquals("WhatsApp", outcome.targetLabel)
    }

    @Test
    fun app03_notificationFallbackActionUsesImmutableActivityPendingIntent() {
        val targetIntent = Intent(Intent.ACTION_MAIN).apply {
            setClassName("com.whatsapp", "com.whatsapp.MainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val factory = JarvisNotificationFactory(
            context = context,
            launchIntentProvider = { pkg -> if (pkg == "com.whatsapp") targetIntent else null },
        )
        val notification = factory.buildNotification(
            BackgroundAssistantSnapshot(
                serviceState = AssistantServiceState.COMMAND_EXECUTING,
                notificationText = "Tap notification to open WhatsApp",
                pendingAppLaunch = PendingAppLaunch(
                    packageName = "com.whatsapp",
                    label = "WhatsApp",
                    createdAtMs = 1_000L,
                ),
            ),
        )
        val openAction = notification.actions.firstOrNull { it.title == "OPEN WHATSAPP" }
        assertNotNull("Expected OPEN WHATSAPP notification action", openAction)
        val shadowPi = shadowOf(openAction!!.actionIntent)
        assertTrue("Fallback action must launch Activity", shadowPi.isActivityIntent)
        assertTrue(
            "PendingIntent must be immutable",
            (shadowPi.flags and PendingIntent.FLAG_IMMUTABLE) != 0,
        )
        assertEquals("com.whatsapp", shadowPi.savedIntent.component?.packageName)
    }

    @Test
    fun app04_notInstalledReturnsAppNotInstalled() = runBlocking {
        fakeExecutor.resolveResult = AppResolutionResult.NotInstalled("UnknownApp")
        val result = execCoordinator.execute(interpreter.interpretFromDatabase("Open UnknownApp"))
        assertEquals(ControlResultStatus.APP_NOT_INSTALLED, result.status)
        assertNull(result.pendingAppLaunch)
        assertTrue(fakeExecutor.launchedApps.isEmpty())
    }

    @Test
    fun app05_disabledAppReturnsAppDisabled() = runBlocking {
        val pkg = "com.example.disabled"
        val pm = shadowOf(context.packageManager)
        pm.installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    enabled = false
                }
            },
        )
        val launcher = AndroidApplicationLauncher(context = context, isAppVisible = { true }, sdkInt = 30)
        val outcome = launcher.launchApp(InstalledAppModel(pkg, "DisabledApp", "disabledapp"))
        assertEquals(ControlResultStatus.APP_DISABLED, outcome.status)

        fakeExecutor.resolveResult = AppResolutionResult.Disabled(InstalledAppModel(pkg, "DisabledApp", "disabledapp"))
        val coordResult = execCoordinator.execute(interpreter.interpretFromDatabase("Open DisabledApp"))
        assertEquals(ControlResultStatus.APP_DISABLED, coordResult.status)
        assertEquals(VoiceResponseTemplate.APP_DISABLED, VoiceResponseTemplate.forControlResult(coordResult))
    }

    @Test
    fun app06_noLaunchableActivityReturnsNoLaunchableActivity() = runBlocking {
        val pkg = "com.example.nolaunch"
        val pm = shadowOf(context.packageManager)
        pm.installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    enabled = true
                }
            },
        )
        val launcher = AndroidApplicationLauncher(context = context, isAppVisible = { true }, sdkInt = 30)
        val outcome = launcher.launchApp(InstalledAppModel(pkg, "NoLaunch", "nolaunch"))
        assertEquals(ControlResultStatus.NO_LAUNCHABLE_ACTIVITY, outcome.status)

        fakeExecutor.resolveResult = AppResolutionResult.NoLaunchableActivity(pkg, "NoLaunch")
        val coordResult = execCoordinator.execute(interpreter.interpretFromDatabase("Open NoLaunch"))
        assertEquals(ControlResultStatus.NO_LAUNCHABLE_ACTIVITY, coordResult.status)
        assertEquals(VoiceResponseTemplate.NO_LAUNCHABLE_ACTIVITY, VoiceResponseTemplate.forControlResult(coordResult))
    }

    @Test
    fun app07_ambiguousAppReturnsAmbiguousAndListsCandidates() = runBlocking {
        val candidates = listOf(
            InstalledAppModel("com.example.cam1", "Camera", "camera"),
            InstalledAppModel("com.example.cam2", "Camera Pro", "camera pro"),
        )
        fakeExecutor.resolveResult = AppResolutionResult.Ambiguous("Camera", candidates)
        val result = execCoordinator.execute(interpreter.interpretFromDatabase("Open Camera"))
        assertEquals(ControlResultStatus.AMBIGUOUS_APP, result.status)
        assertEquals(2, result.ambiguousApps.size)
        assertTrue(fakeExecutor.launchedApps.isEmpty())
    }

    @Test
    fun app08_invalidAppNameAndPackageReturnInvalidAppName() = runBlocking {
        val launcher = AndroidApplicationLauncher(context = context, isAppVisible = { true }, sdkInt = 30)
        assertEquals(
            ControlResultStatus.INVALID_APP_NAME,
            launcher.launchApp(InstalledAppModel("invalid", "Bad", "bad")).status,
        )

        fakeExecutor.resolveResult = AppResolutionResult.InvalidAppName("bad\u0000name", "Control characters.")
        val result = execCoordinator.execute(interpreter.interpretFromDatabase("Open Spotify"))
        assertEquals(ControlResultStatus.INVALID_APP_NAME, result.status)
        assertEquals(VoiceResponseTemplate.INVALID_APP_NAME, VoiceResponseTemplate.forControlResult(result))
    }

    @Test
    fun app09_unexpectedStartActivityExceptionReturnsLaunchFailed() {
        val pkg = "com.example.crash"
        val pm = shadowOf(context.packageManager)
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg),
            org.robolectric.shadows.ShadowResolveInfo.newResolveInfo("CrashApp", pkg, "$pkg.MainActivity"),
        )
        pm.installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    enabled = true
                }
            },
        )
        val throwingContext = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent?) {
                throw IllegalStateException("boom")
            }
        }
        val launcher = AndroidApplicationLauncher(context = throwingContext, isAppVisible = { true }, sdkInt = 30)
        val outcome = launcher.launchApp(InstalledAppModel(pkg, "CrashApp", "crashapp"))
        assertEquals(ControlResultStatus.LAUNCH_FAILED, outcome.status)
        assertTrue(outcome.message.contains("boom"))
    }

    @Test
    fun app10_activityNotFoundExceptionReturnsNoLaunchableActivity() {
        val pkg = "com.example.missingact"
        val pm = shadowOf(context.packageManager)
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg),
            org.robolectric.shadows.ShadowResolveInfo.newResolveInfo("MissingAct", pkg, "$pkg.MainActivity"),
        )
        pm.installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    enabled = true
                }
            },
        )
        val throwingContext = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent?) {
                throw ActivityNotFoundException("activity removed")
            }
        }
        val launcher = AndroidApplicationLauncher(context = throwingContext, isAppVisible = { true }, sdkInt = 30)
        val outcome = launcher.launchApp(InstalledAppModel(pkg, "MissingAct", "missingact"))
        assertEquals(ControlResultStatus.NO_LAUNCHABLE_ACTIVITY, outcome.status)
    }

    // =========================================================================
    // B. CONTINUOUS CONVERSATION STATE MACHINE (21 TESTS)
    // =========================================================================

    @Test
    fun conv01_initialStateTransitionsFromStoppedToWakeWordStandby() = runBlocking {
        val fixture = createFixture(greetingWav = null)
        assertEquals(ConversationState.SERVICE_STOPPED, bgRepository.currentSnapshot().conversationState)
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        assertEquals(AssistantServiceState.STANDBY_LISTENING, bgRepository.currentSnapshot().serviceState)
    }

    @Test
    fun conv02_firstWakePlaysOriginalWelcomeGreetingOnce() = runBlocking {
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            results = listOf(captured("stand by")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition {
            fixture.wakeSession.startCount >= 2 &&
                bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY
        }
        assertEquals(1, fixture.greetingPlayCount.get())
        assertTrue(bgRepository.currentSnapshot().hasPlayedInitialGreeting)
    }

    @Test
    fun conv03_secondWakeAfterStandByPlaysTtsAckNotWelcomeWav() = runBlocking {
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            results = listOf(captured("stand by"), captured("stand by")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 2 }
        assertEquals(1, fixture.greetingPlayCount.get())

        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 3 }
        assertEquals("welcome_sir.wav must play ONLY once per start() session", 1, fixture.greetingPlayCount.get())
        assertTrue(
            "Second wake must speak a short acknowledgement phrase",
            fixture.ttsAdapter.spokenTexts.any { it in VoiceResponseTemplate.SUBSEQUENT_WAKE_ACKNOWLEDGEMENTS },
        )
    }

    @Test
    fun conv04_secondWakeAfterTimeoutPlaysTtsAckNotWelcomeWav() = runBlocking {
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            timeoutOverrideMs = 120L,
            results = listOf(
                CommandCaptureResult.Empty(durationMs = 40L, reason = "silence"),
                captured("stand by"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 2 }
        assertEquals(1, fixture.greetingPlayCount.get())

        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 3 }
        assertEquals(1, fixture.greetingPlayCount.get())
        assertTrue(
            fixture.ttsAdapter.spokenTexts.any { it in VoiceResponseTemplate.SUBSEQUENT_WAKE_ACKNOWLEDGEMENTS },
        )
    }

    @Test
    fun conv05_newStartSessionResetsFirstGreetingEligibility() = runBlocking {
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            results = listOf(captured("stand by"), captured("stand by")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 2 }
        assertEquals(1, fixture.greetingPlayCount.get())

        fixture.coordinator.stop()
        assertFalse(bgRepository.currentSnapshot().hasPlayedInitialGreeting)

        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 4 }
        assertEquals(2, fixture.greetingPlayCount.get())
    }

    @Test
    fun conv06_wakeAcknowledgementProviderNeverRepeatsConsecutively() {
        // Always returns index 0; provider must filter out previous choice every time.
        val provider = WakeAcknowledgementProvider(nextIndex = { 0 })
        val seen = (1..12).map { provider.next() }
        for (i in 1 until seen.size) {
            assertNotEquals("Consecutive repeat at index $i: ${seen[i]}", seen[i - 1], seen[i])
        }
        provider.reset()
        assertEquals(VoiceResponseTemplate.SUBSEQUENT_WAKE_ACKNOWLEDGEMENTS.first(), provider.next())
    }

    @Test
    fun conv07_multiTurnLoopExecutesMultipleCommandsWithoutRepeatWake() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(
                captured("go home"),
                captured("open spotify"),
                captured("stand by"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)

        awaitCondition {
            fixture.wakeSession.startCount >= 2 &&
                fakeExecutor.executedActions.contains(CommandActionType.RETURN_HOME) &&
                fakeExecutor.launchedApps.contains("Spotify")
        }
        assertEquals("Only 1 wake session should have occurred", 1, bgRepository.currentSnapshot().wakeSessionCount)
    }

    @Test
    fun conv08_unrecognizedSpeechSpeaksDidntCatchThatAndResumesListening() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(
                captured("completely unknown gibberish phrase"),
                captured("go home"),
                captured("stand by"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)

        awaitCondition {
            fixture.wakeSession.startCount >= 2 &&
                fakeExecutor.executedActions.contains(CommandActionType.RETURN_HOME)
        }
        assertTrue(fixture.ttsAdapter.spokenTexts.contains("I didn't catch that, sir."))
    }

    @Test
    fun conv09_failedCommandResumesConversationLoop() = runBlocking {
        fakeExecutor.currentAccessibilityState = AccessibilityServiceState.SERVICE_DISABLED
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(
                captured("go home"), // fails because accessibility disabled
                captured("open spotify"), // succeeds in same conversation
                captured("stand by"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)

        awaitCondition {
            fixture.wakeSession.startCount >= 2 &&
                fakeExecutor.launchedApps.contains("Spotify")
        }
        assertTrue(fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.PERMISSION_REQUIRED))
    }

    @Test
    fun conv10_localTimeQueryRespondsAndResumesListening() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(
                captured("what time is it"),
                captured("stand by"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)

        awaitCondition { fixture.wakeSession.startCount >= 2 }
        assertTrue(
            "Expected local time spoken reply: ${fixture.ttsAdapter.spokenTexts}",
            fixture.ttsAdapter.spokenTexts.any { it.startsWith("It is ") && it.endsWith(", sir.") },
        )
    }

    @Test
    fun conv11_exactStandByPhrasesReturnToStandbyWhileServiceRemainsRunning() = runBlocking {
        val phrases = listOf("stand by", "standby", "go to standby", "wait for wake word")
        for (phrase in phrases) {
            assertTrue("Expected exact STAND_BY match for '$phrase'", ConversationMatchers.isStandByCommand(phrase))
        }
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(captured("wait for wake word")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 2 }
        assertTrue("Service must stay running after STAND_BY", fixture.coordinator.isRunning())
        assertEquals(ConversationState.WAKE_WORD_STANDBY, bgRepository.currentSnapshot().conversationState)
        assertTrue(fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.STAND_BY_RESPONSE))
        fixture.coordinator.stop()
    }

    @Test
    fun conv12_fuzzyPhrasesNeverTriggerStandBy() {
        assertFalse(ConversationMatchers.isStandByCommand("stand up"))
        assertFalse(ConversationMatchers.isStandByCommand("go to settings"))
        assertFalse(ConversationMatchers.isStandByCommand("stand by me"))
        assertFalse(ConversationMatchers.isStandByCommand("please standby now"))
        assertFalse(ConversationMatchers.isStandByCommand(""))
    }

    @Test
    fun conv13_requestStandByFromUiExitsActiveConversationToStandby() = runBlocking {
        val captureStarted = CompletableDeferred<Unit>()
        val fixture = createFixture(
            greetingWav = null,
            blockingCapture = true,
            onCaptureStarted = { captureStarted.complete(Unit) },
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        withTimeout(3_000L) { captureStarted.await() }
        assertTrue(fixture.coordinator.isConversationActive())

        fixture.coordinator.requestStandBy()
        awaitCondition {
            !fixture.coordinator.isConversationActive() &&
                bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY &&
                fixture.wakeSession.startCount >= 2
        }
        assertTrue(fixture.coordinator.isRunning())
    }

    @Test
    fun conv14_defaultConversationTimeoutIs60Seconds() {
        val settings = BackgroundAssistantSettings()
        assertEquals(ConversationTimeoutOption.SECONDS_60, settings.conversationTimeoutOption)
        assertEquals(60_000L, settings.conversationTimeoutOption.timeoutMs)
    }

    @Test
    fun conv15_allTimeoutOptionsPersistViaSharedPrefsStore() {
        val prefsStore = SharedPrefsBackgroundSettingsStore(context)
        for (option in ConversationTimeoutOption.entries) {
            val saved = prefsStore.save(BackgroundAssistantSettings(conversationTimeoutOption = option))
            assertEquals(option, saved.conversationTimeoutOption)
            val reloaded = SharedPrefsBackgroundSettingsStore(context).load()
            assertEquals(option, reloaded.conversationTimeoutOption)
        }
        // Reset default cleanly
        prefsStore.save(BackgroundAssistantSettings())
    }

    @Test
    fun conv16_inactivityTimeoutFiresAndReturnsToStandby() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            timeoutOverrideMs = 150L,
            results = listOf(CommandCaptureResult.Empty(durationMs = 50L, reason = "silence")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)

        awaitCondition(timeoutMs = 2_000L) {
            fixture.wakeSession.startCount >= 2 &&
                bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY
        }
        assertTrue(fixture.ttsAdapter.spokenTexts.contains(VoiceResponseTemplate.CONVERSATION_TIMEOUT_RESPONSE))
    }

    @Test
    fun conv17_neverTimeoutDisablesAutomaticStandby() = runBlocking {
        bgRepository.setConversationTimeout(ConversationTimeoutOption.NEVER)
        val fixture = createFixture(
            greetingWav = null,
            timeoutOverrideMs = null, // read live from repository setting (NEVER)
            results = listOf(
                CommandCaptureResult.Empty(durationMs = 60L, reason = "silence"),
                CommandCaptureResult.Empty(durationMs = 60L, reason = "silence"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        delay(200L)
        assertTrue("Conversation must remain active with NEVER timeout", fixture.coordinator.isConversationActive())
        assertEquals(1, fixture.wakeSession.startCount)
        fixture.coordinator.requestStandBy()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
    }

    @Test
    fun conv18_emptyAmbientNoiseDoesNotResetInactivityTimer() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            timeoutOverrideMs = 180L,
            results = listOf(
                CommandCaptureResult.Empty(durationMs = 60L, reason = "ambient noise"),
                CommandCaptureResult.Empty(durationMs = 60L, reason = "ambient noise"),
                CommandCaptureResult.Empty(durationMs = 60L, reason = "ambient noise"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition(timeoutMs = 1_500L) {
            fixture.wakeSession.startCount >= 2 &&
                bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY
        }
        assertFalse(fixture.coordinator.isConversationActive())
    }

    @Test
    fun conv19_meaningfulCommandResetsInactivityTimer() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            timeoutOverrideMs = 280L,
            results = listOf(
                captured("what time is it"),
                CommandCaptureResult.Empty(durationMs = 40L, reason = "silence"),
            ),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)

        // Wait until first command completes and conversation continues
        awaitCondition { fixture.captureSession.captureCalls >= 2 }
        assertTrue("Conversation should stay active after meaningful command", fixture.coordinator.isConversationActive())
        // After inactivity window elapses, it should time out cleanly
        awaitCondition(timeoutMs = 2_000L) {
            fixture.wakeSession.startCount >= 2 &&
                bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY
        }
    }

    @Test
    fun conv20_changingTimeoutCancelsObsoleteTimerSafely() = runBlocking {
        bgRepository.setConversationTimeout(ConversationTimeoutOption.SECONDS_30)
        val fixture = createFixture(
            greetingWav = null,
            timeoutOverrideMs = null,
            results = listOf(CommandCaptureResult.Empty(durationMs = 40L, reason = "silence")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.coordinator.isConversationActive() }

        bgRepository.setConversationTimeout(ConversationTimeoutOption.SECONDS_120)
        fixture.coordinator.onConversationTimeoutChanged(ConversationTimeoutOption.SECONDS_120)
        assertEquals(ConversationTimeoutOption.SECONDS_120, bgRepository.currentSnapshot().conversationTimeoutOption)
        assertTrue(fixture.coordinator.isConversationActive())
        fixture.coordinator.requestStandBy()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
    }

    @Test
    fun conv21_showPowerMenuStillRequiresExplicitConfirmationInConversationMode() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(captured("open the power menu")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { bgRepository.currentSnapshot().serviceState == AssistantServiceState.AWAITING_CONFIRMATION }
        assertNotNull(bgRepository.currentSnapshot().pendingConfirmation)
        assertTrue("SHOW_POWER_MENU must NEVER auto-execute", fakeExecutor.executedActions.isEmpty())
    }

    // =========================================================================
    // C. AUDIO OWNERSHIP & LIFECYCLE (9 TESTS)
    // =========================================================================

    @Test
    fun audio01_wakeOwnsMicInStandby() = runBlocking {
        val fixture = createFixture(greetingWav = null)
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        assertTrue(ownershipController.currentState().name.contains("WAKE_WORD"))
    }

    @Test
    fun audio02_greetingPlaysWithMicReleased() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val handle = P09FakeMediaPlayerHandle(autoComplete = false, onStartSignal = started, timeline = timeline)
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            greetingPlayerFactory = { handle },
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        withTimeout(3_000L) { started.await() }
        assertTrue("Microphone must be released during greeting playback", ownershipController.isReleased())
        handle.triggerComplete()
    }

    @Test
    fun audio03_voskCannotStartDuringGreeting() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val handle = P09FakeMediaPlayerHandle(autoComplete = false, onStartSignal = started, timeline = timeline)
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            greetingPlayerFactory = { handle },
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        withTimeout(3_000L) { started.await() }
        delay(80L)
        assertEquals(0, fixture.captureSession.captureCalls)
        handle.triggerComplete()
        awaitCondition { fixture.captureSession.captureCalls >= 1 }
    }

    @Test
    fun audio04_ttsAcknowledgementPlaysWithMicReleased() = runBlocking {
        val ackStarted = CompletableDeferred<String>()
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            results = listOf(captured("stand by"), captured("stand by")),
            onSpeakStarted = { text ->
                if (text in VoiceResponseTemplate.SUBSEQUENT_WAKE_ACKNOWLEDGEMENTS) {
                    ackStarted.complete(text)
                }
            },
            holdOnAck = true,
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 2 }

        fixture.wakeSession.emitDetection(0.90f)
        withTimeout(3_000L) { ackStarted.await() }
        assertTrue("Mic must be released during TTS acknowledgement", ownershipController.isReleased())
        assertEquals(1, fixture.captureSession.captureCalls)
        fixture.ttsAdapter.triggerSpeakDone()
        awaitCondition { fixture.captureSession.captureCalls >= 2 }
    }

    @Test
    fun audio05_ttsResponsePlaysWithMicReleased() = runBlocking {
        val responseStarted = CompletableDeferred<String>()
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(captured("what time is it"), captured("stand by")),
            onSpeakStarted = { text ->
                if (text.startsWith("It is ")) responseStarted.complete(text)
            },
            holdOnTimeReply = true,
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        withTimeout(3_000L) { responseStarted.await() }
        assertTrue("Mic must be released while speaking TTS response", ownershipController.isReleased())
        fixture.ttsAdapter.triggerSpeakDone()
        awaitCondition { fixture.wakeSession.startCount >= 2 }
    }

    @Test
    fun audio06_postTtsGuardRunsBeforeVoskRestarts() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            postTtsGuardMs = 120L,
            results = listOf(captured("what time is it"), captured("stand by")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 2 }

        val firstTtsEnd = timeline.indexOfFirst { it.startsWith("TTS_END:") }
        val secondVoskStart = timeline.withIndex().drop(firstTtsEnd + 1).firstOrNull { it.value == "VOSK_START" }?.index ?: -1
        assertTrue("Vosk must restart after TTS end: $timeline", firstTtsEnd >= 0 && secondVoskStart > firstTtsEnd)
    }

    @Test
    fun audio07_standByReleasesVoskBeforeWakeWordRestarts() = runBlocking {
        val fixture = createFixture(
            greetingWav = null,
            results = listOf(captured("stand by")),
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        awaitCondition { fixture.wakeSession.startCount >= 2 }

        val voskEndIdx = timeline.lastIndexOf("VOSK_END")
        val wakeRestartIdx = timeline.lastIndexOf("WAKE_START")
        assertTrue("Vosk must end before Wake Word restarts: $timeline", voskEndIdx in 0 until wakeRestartIdx)
    }

    @Test
    fun audio08_stopCancelsCaptureTimersPlaybackAndReleasesAllMicOwnership() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val handle = P09FakeMediaPlayerHandle(autoComplete = false, onStartSignal = started, timeline = timeline)
        val fixture = createFixture(
            greetingWav = createSyntheticPcmWavBytes(),
            greetingPlayerFactory = { handle },
            timeoutOverrideMs = 60_000L,
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        withTimeout(3_000L) { started.await() }

        fixture.coordinator.stop()
        assertFalse(fixture.coordinator.isRunning())
        assertFalse(fixture.coordinator.isConversationActive())
        assertTrue(ownershipController.isReleased())
        assertTrue(handle.stopped)
        assertTrue(handle.released)
        assertTrue(fixture.ttsAdapter.stopCalled)
        assertEquals(ConversationState.SERVICE_STOPPED, bgRepository.currentSnapshot().conversationState)
    }

    @Test
    fun audio09_pauseForLowBatteryCancelsConversationAndReleasesMic() = runBlocking {
        val captureStarted = CompletableDeferred<Unit>()
        val fixture = createFixture(
            greetingWav = null,
            blockingCapture = true,
            onCaptureStarted = { captureStarted.complete(Unit) },
        )
        fixture.coordinator.start()
        awaitCondition { bgRepository.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
        fixture.wakeSession.emitDetection(0.90f)
        withTimeout(3_000L) { captureStarted.await() }

        fixture.coordinator.pauseForLowBattery(12)
        awaitCondition {
            bgRepository.currentSnapshot().serviceState == AssistantServiceState.PAUSED &&
                ownershipController.isReleased()
        }
        assertFalse(fixture.coordinator.isConversationActive())
        assertEquals(ConversationState.SERVICE_STOPPED, bgRepository.currentSnapshot().conversationState)
    }

    // =========================================================================
    // HELPERS & FAKES
    // =========================================================================

    private fun captured(transcript: String) = CommandCaptureResult.Captured(
        transcript = transcript,
        durationMs = 200L,
        endpointDetected = true,
        timedOut = false,
    )

    private data class P09Fixture(
        val coordinator: BackgroundAssistantCoordinator,
        val wakeSession: P09FakeWakeSession,
        val captureSession: P09FakeCaptureSession,
        val ttsAdapter: P09FakeTtsAdapter,
        val greetingPlayCount: AtomicInteger,
    )

    private fun createFixture(
        greetingWav: ByteArray?,
        greetingPlayerFactory: (() -> GreetingMediaPlayerHandle)? = null,
        results: List<CommandCaptureResult> = listOf(CommandCaptureResult.Empty(durationMs = 50L, reason = "silence")),
        blockingCapture: Boolean = false,
        onCaptureStarted: (() -> Unit)? = null,
        onSpeakStarted: ((String) -> Unit)? = null,
        holdOnAck: Boolean = false,
        holdOnTimeReply: Boolean = false,
        timeoutOverrideMs: Long? = 10_000L,
        postTtsGuardMs: Long = 0L,
    ): P09Fixture {
        val greetingCount = AtomicInteger(0)
        val greetingMgr = GreetingAudioManager(
            assetSource = P09FakeGreetingAssetSource(context, greetingWav),
            playerFactory = greetingPlayerFactory ?: {
                greetingCount.incrementAndGet()
                P09FakeMediaPlayerHandle(autoComplete = true, timeline = timeline)
            },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val ttsAdapter = P09FakeTtsAdapter(
            candidates = listOf(
                OfflineVoiceResolver.VoiceCandidate(
                    id = "en-us-local",
                    localeLanguage = "en",
                    localeCountry = "US",
                    networkConnectionRequired = false,
                    features = emptySet(),
                    quality = 400,
                ),
            ),
            onSpeakStarted = onSpeakStarted,
            holdPredicate = { text ->
                (holdOnAck && text in VoiceResponseTemplate.SUBSEQUENT_WAKE_ACKNOWLEDGEMENTS) ||
                    (holdOnTimeReply && text.startsWith("It is "))
            },
            timeline = timeline,
        )
        val ttsEngine = AndroidTextToSpeechEngine(
            context = context,
            configStore = P09InMemoryVoiceConfigStore(),
            adapter = ttsAdapter,
        )
        val audioOut = JarvisAudioOutputCoordinator(
            greetingAudioManager = greetingMgr,
            ttsEngine = ttsEngine,
            audioFocusController = P09FakeAudioFocusController(),
        )
        val wakeSession = P09FakeWakeSession(timeline)
        val captureSession = P09FakeCaptureSession(
            results = results,
            blockingCapture = blockingCapture,
            onCaptureStarted = onCaptureStarted,
            timeline = timeline,
        )
        val coordinator = BackgroundAssistantCoordinator(
            wakeSession = wakeSession,
            commandCaptureSession = captureSession,
            ownershipController = ownershipController,
            speechCommandBridge = bridge,
            executionCoordinator = execCoordinator,
            microphonePermissionManager = P09GrantedMicPerm(),
            notificationPermissionChecker = P09GrantedNotifPerm(),
            repository = bgRepository,
            audioOutputCoordinator = audioOut,
            ioDispatcher = Dispatchers.IO,
            rearmCooldownMs = 0L,
            confirmationTimeoutMs = 2_000L,
            wakeDebounceMs = 0L,
            captureConfig = CommandCaptureConfig(initialNoSpeechTimeoutMs = 200L, maxDurationMs = 500L),
            continuousConversationEnabled = true,
            postTtsGuardMs = postTtsGuardMs,
            timeoutOverrideMs = timeoutOverrideMs,
        )
        activeCoordinator = coordinator
        return P09Fixture(coordinator, wakeSession, captureSession, ttsAdapter, greetingCount)
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15L)
        }
        assertTrue(
            "Condition timed out after ${timeoutMs}ms (state=${bgRepository.currentSnapshot().serviceState}, conv=${bgRepository.currentSnapshot().conversationState}, timeline=$timeline)",
            predicate(),
        )
    }

    private fun createSyntheticPcmWavBytes(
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
        buffer.putShort(1)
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

private class P09FakeGreetingAssetSource(
    private val context: Context,
    private val bytes: ByteArray?,
) : GreetingAssetSource {
    override fun readAssetBytes(): ByteArray? = bytes
    override fun writePrivateCacheCopy(bytes: ByteArray): File {
        val file = File(context.cacheDir, "p09_welcome_sir.wav")
        file.writeBytes(bytes)
        return file
    }
}

private class P09FakeMediaPlayerHandle(
    private val autoComplete: Boolean = true,
    private val onStartSignal: CompletableDeferred<Unit>? = null,
    private val timeline: MutableList<String>? = null,
) : GreetingMediaPlayerHandle {
    var stopped = false
    var released = false
    private var completeCb: (() -> Unit)? = null
    override val durationMs: Long = 100L

    override fun prepare(file: File, audioAttributes: AudioAttributes, volume: Float) = Unit

    override fun start(onCompleted: () -> Unit, onError: (String) -> Unit) {
        completeCb = onCompleted
        timeline?.add("GREETING_START")
        onStartSignal?.complete(Unit)
        if (autoComplete) {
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

private class P09FakeTtsAdapter(
    private val candidates: List<OfflineVoiceResolver.VoiceCandidate>,
    private val onSpeakStarted: ((String) -> Unit)? = null,
    private val holdPredicate: (String) -> Boolean = { false },
    private val timeline: MutableList<String>? = null,
) : TtsPlatformAdapter {
    override val enginePackageName: String = "com.fake.local.tts"
    var stopCalled = false
    val spokenTexts = Collections.synchronizedList(mutableListOf<String>())
    private var onStart: ((String) -> Unit)? = null
    private var onDone: ((String) -> Unit)? = null
    private var onStop: ((String) -> Unit)? = null
    private var lastUtteranceId: String? = null

    override fun initialize(onInitStatus: (Int) -> Unit) = onInitStatus(TextToSpeech.SUCCESS)
    override fun getVoiceCandidates(): List<OfflineVoiceResolver.VoiceCandidate> = candidates
    override fun selectVoiceById(voiceId: String): Boolean = candidates.any { it.id == voiceId }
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
        onSpeakStarted?.invoke(text)
        if (!holdPredicate(text)) {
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

    override fun shutdown() = Unit
}

private class P09InMemoryVoiceConfigStore : VoiceConfigurationStore {
    private var current = VoiceConfiguration()
    override fun load(): VoiceConfiguration = current
    override fun save(config: VoiceConfiguration): VoiceConfiguration {
        current = config.validated()
        return current
    }
}

private class P09FakeAudioFocusController : AudioFocusController {
    override fun requestAssistantFocus(duckOtherMedia: Boolean): Boolean = true
    override fun abandonFocus() = Unit
}

private class P09InMemoryBgSettingsStore : BackgroundSettingsStore {
    private var settings = BackgroundAssistantSettings()
    override fun load(): BackgroundAssistantSettings = settings
    override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
        this.settings = settings
        return settings
    }
}

private class P09GrantedMicPerm : MicrophonePermissionManager {
    override fun getStatus() = com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.GRANTED
    override fun recordDenial(shouldShowRationale: Boolean) =
        com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.DENIED
    override fun openAppSettings() = Unit
}

private class P09GrantedNotifPerm : NotificationPermissionChecker {
    override fun isGranted(): Boolean = true
    override fun requiresRuntimePermission(): Boolean = true
}

private class P09FakeWakeSession(
    private val timeline: MutableList<String>,
) : WakeSession {
    @Volatile
    override var isModelLoaded: Boolean = false
    @Volatile
    override var isListening: Boolean = false
    @Volatile
    var startCount: Int = 0
    @Volatile
    private var callback: ((Float) -> Unit)? = null

    override fun isModelAssetPresent(): Boolean = true
    override suspend fun ensureModelLoaded(): WakeModelInitResult {
        isModelLoaded = true
        return WakeModelInitResult.Ready
    }

    override fun startListening(onWakeDetected: (score: Float) -> Unit) {
        startCount++
        isListening = true
        callback = onWakeDetected
        timeline.add("WAKE_START")
    }

    fun emitDetection(score: Float) {
        callback?.invoke(score)
    }

    override suspend fun stopAndWaitReleased() {
        isListening = false
        timeline.add("WAKE_STOP")
    }

    override fun release() {
        isListening = false
        isModelLoaded = false
        callback = null
    }
}

private class P09FakeCaptureSession(
    results: List<CommandCaptureResult>,
    private val blockingCapture: Boolean,
    private val onCaptureStarted: (() -> Unit)?,
    private val timeline: MutableList<String>,
) : CommandCaptureSession {
    private val queue = ConcurrentLinkedQueue(results)
    @Volatile
    override var isModelLoaded: Boolean = false
    @Volatile
    override var isCapturing: Boolean = false
    @Volatile
    var captureCalls: Int = 0
    private var pendingDeferred: CompletableDeferred<CommandCaptureResult>? = null

    override fun isModelAssetPresent(): Boolean = true
    override suspend fun ensureModelLoaded(): Result<Unit> {
        isModelLoaded = true
        return Result.success(Unit)
    }

    override suspend fun captureSingleCommand(
        config: CommandCaptureConfig,
        onPartialTranscript: (String) -> Unit,
    ): CommandCaptureResult {
        captureCalls++
        isCapturing = true
        timeline.add("VOSK_START")
        val result = if (blockingCapture) {
            val d = CompletableDeferred<CommandCaptureResult>()
            pendingDeferred = d
            onCaptureStarted?.invoke()
            d.await()
        } else {
            onCaptureStarted?.invoke()
            delay(25L)
            queue.poll() ?: CommandCaptureResult.Empty(durationMs = 40L, reason = "exhausted")
        }
        isCapturing = false
        timeline.add("VOSK_END")
        return result
    }

    override fun cancel() {
        isCapturing = false
        pendingDeferred?.complete(CommandCaptureResult.Cancelled)
        pendingDeferred = null
    }

    override fun releaseResources() {
        cancel()
    }
}

private class P09FakeDeviceExecutor : DeviceActionExecutor {
    var currentAccessibilityState: AccessibilityServiceState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
    var resolveResult: AppResolutionResult? = null
    val executedActions = Collections.synchronizedList(mutableListOf<CommandActionType>())
    val launchedApps = Collections.synchronizedList(mutableListOf<String>())

    override fun getCapabilities(): ControlCapabilitiesSnapshot = ControlCapabilitiesSnapshot(
        accessibilityState = currentAccessibilityState,
        apiLevel = 36,
    )

    override fun refreshCapabilities(): ControlCapabilitiesSnapshot = getCapabilities()

    override fun getAccessibilityState(): AccessibilityServiceState = currentAccessibilityState

    override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult {
        resolveResult?.let { return it }
        val name = targetAppName ?: targetPackageName ?: "Spotify"
        return AppResolutionResult.Resolved(InstalledAppModel("com.spotify.music", name, name.lowercase()))
    }

    override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
        launchedApps.add(app.label)
        return AppLaunchOutcome(
            status = ControlResultStatus.LAUNCH_REQUEST_DISPATCHED,
            message = "Launch request sent for ${app.label}.",
            targetPackageName = app.packageName,
            targetLabel = app.label,
        )
    }

    override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
        return if (currentAccessibilityState != AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED) {
            ControlResultStatus.SERVICE_DISABLED to "Accessibility service disabled"
        } else {
            executedActions.add(actionType)
            ControlResultStatus.SUCCESS to "Executed ${actionType.name}"
        }
    }
}

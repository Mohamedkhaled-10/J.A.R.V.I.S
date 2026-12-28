package com.jarvis.assistant

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.jarvis.assistant.data.FoundationRepository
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
import com.jarvis.assistant.domain.model.AssistantState
import com.jarvis.assistant.domain.model.CommandActionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class JarvisFoundationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: JarvisDatabase
    private lateinit var commandRepository: CommandRepositoryImpl
    private lateinit var historyRepository: ExecutionHistoryRepositoryImpl
    private lateinit var interpreter: CommandInterpreter
    private lateinit var fakeExecutor: TestDeviceActionExecutor
    private lateinit var coordinator: CommandExecutionCoordinator

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        commandRepository = CommandRepositoryImpl(database)
        historyRepository = ExecutionHistoryRepositoryImpl(database)
        interpreter = CommandInterpreter(commandRepository)
        fakeExecutor = TestDeviceActionExecutor()
        coordinator = CommandExecutionCoordinator(
            commandRepository = commandRepository,
            deviceExecutor = fakeExecutor,
            historyRepository = historyRepository,
        )
        runBlocking { commandRepository.ensureSeeded() }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun appMetadata_matchesIdentity_andDeclaresOnlyRecordAudioPermission() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("J.A.R.V.I.S", context.getString(R.string.app_name))
        assertEquals("com.jarvis.assistant", context.packageName)

        val packageInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val systemPermissions = packageInfo.requestedPermissions
            .orEmpty()
            .filterNot { it == "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" }
            .toSet()
        val expectedPermissions = setOf(
            "android.permission.RECORD_AUDIO",
            "android.permission.INTERNET",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.WAKE_LOCK",
        )
        assertEquals(
            "Must declare ONLY the 6 required permissions including Phase 11 isolated INTERNET (found: ${systemPermissions.joinToString()})",
            expectedPermissions,
            systemPermissions,
        )
    }

    @Test
    fun foundationRepository_exposesHonestOfflineCoreAndEmptyActivity() {
        val foundationRepo = FoundationRepository()
        assertEquals(AssistantState.OFFLINE, foundationRepo.getAssistantState())
        assertTrue(foundationRepo.getActivityHistory().isEmpty())
        val declared = foundationRepo.getPermissionOverview().filter { it.declaredInManifest }
        assertEquals(
            setOf(
                "RECORD_AUDIO",
                "FOREGROUND_SERVICE",
                "FOREGROUND_SERVICE_MICROPHONE",
                "POST_NOTIFICATIONS",
                "WAKE_LOCK",
            ),
            declared.map { it.permissionName }.toSet(),
        )
    }

    @Test
    fun phase05Navigation_voiceTestUI_testerExecuteGating_andSettingsConsentFlow_workHonestly() {
        val fakeSpeechEngine = TestSpeechRecognitionEngine()
        val fakeWakeWordEngine = TestWakeWordDetectionEngine()
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            JarvisApp(
                commandRepository = commandRepository,
                foundationRepository = FoundationRepository(),
                commandInterpreter = interpreter,
                executionHistoryRepository = historyRepository,
                deviceActionExecutor = fakeExecutor,
                executionCoordinator = coordinator,
                speechRecognitionEngine = fakeSpeechEngine,
                wakeWordDetectionEngine = fakeWakeWordEngine,
            )
        }
        composeTestRule.mainClock.advanceTimeBy(400)

        // Home screen shows honest stopped background service & disabled Accessibility state
        composeTestRule.onNodeWithTag("foundation_mode_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("voice_engine_unconfigured_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_control_status_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("BACKGROUND SERVICE: STOPPED").assertIsDisplayed()
        composeTestRule.onNodeWithText("ACCESSIBILITY DISABLED").assertIsDisplayed()

        // Navigate to Commands — displays Wake Word missing-model card + Voice Test card + Text Command Tester
        composeTestRule.onNodeWithTag("nav_commands_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(400)
        composeTestRule.onNodeWithTag("wake_word_test_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wake_word_model_missing_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("JARVIS WAKE WORD MODEL NOT INSTALLED").assertIsDisplayed()

        // Collapse Wake Word card so Voice Test card is in full view
        composeTestRule.onNodeWithTag("wake_word_test_toggle_header").performClick()
        composeTestRule.mainClock.advanceTimeBy(600)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("voice_test_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("voice_test_foreground_banner").assertIsDisplayed()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.mainClock.advanceTimeBy(50)
            composeTestRule
                .onAllNodes(hasText("6 TOTAL"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Collapse Voice Test card so Text Command Tester is in full view
        composeTestRule.onNodeWithTag("voice_test_toggle_header").performClick()
        composeTestRule.mainClock.advanceTimeBy(600)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("command_tester_card").assertIsDisplayed()
        composeTestRule.onNodeWithText("TEXT SIMULATION — MICROPHONE NOT ACTIVE").assertIsDisplayed()

        // Fuzzy suggestion ("Open Spotfy") must disable Execute button
        composeTestRule.onNodeWithTag("tester_input_field").performTextReplacement("Open Spotfy")
        composeTestRule.onNodeWithTag("tester_analyze_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(200)
        composeTestRule.onNodeWithTag("tester_execute_button").assertIsNotEnabled()

        // Confirmed match ("Please launch Spotify") enables Execute button (never auto-executes)
        composeTestRule.onNodeWithTag("tester_example_0").performClick()
        composeTestRule.mainClock.advanceTimeBy(250)
        composeTestRule.onNodeWithTag("tester_result_panel").assertIsDisplayed()
        composeTestRule.onNodeWithText("CONFIRMED MATCH").assertIsDisplayed()
        composeTestRule.onNodeWithText("OPEN_SPOTIFY").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tester_execute_button").assertIsEnabled()

        // Collapse tester card so seeded Room command cards are brought into view smoothly
        composeTestRule.onNodeWithTag("tester_toggle_header").performClick()
        composeTestRule.mainClock.advanceTimeBy(600)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("command_card_open_spotify").assertExists()

        // Navigate to Activity — empty because Analyze never executes actions
        composeTestRule.onNodeWithTag("nav_activity_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(300)
        composeTestRule.onNodeWithTag("activity_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("No activity recorded yet.").assertIsDisplayed()

        // Navigate to Settings — Device Control section, Background Assistant panel, Wake Word panel & Consent dialog
        composeTestRule.onNodeWithTag("nav_settings_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(300)
        composeTestRule.onNodeWithTag("settings_device_control_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_screen_list").performScrollToIndex(2)
        composeTestRule.mainClock.advanceTimeBy(200)
        composeTestRule.onNodeWithTag("settings_background_assistant_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_screen_list").performScrollToIndex(3)
        composeTestRule.mainClock.advanceTimeBy(200)
        composeTestRule.onNodeWithTag("settings_wake_word_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_screen_list").performScrollToIndex(1)
        composeTestRule.mainClock.advanceTimeBy(200)
        composeTestRule.onNodeWithTag("settings_open_consent_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(250)
        composeTestRule.onNodeWithTag("accessibility_consent_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("consent_proceed_button").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("consent_decline_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(250)

        // Return to Home
        composeTestRule.onNodeWithTag("nav_home_button").performClick()
        composeTestRule.mainClock.advanceTimeBy(300)
        composeTestRule.onNodeWithTag("assistant_core_orb").assertIsDisplayed()
    }

    private class TestSpeechRecognitionEngine : com.jarvis.assistant.speech.engine.SpeechRecognitionEngine {
        override val snapshot = kotlinx.coroutines.flow.MutableStateFlow(
            com.jarvis.assistant.speech.engine.SpeechEngineSnapshot(
                modelAssetsPresent = true,
                isModelLoaded = false,
            ),
        )
        override fun refreshPermissionStatus() = snapshot.value.permissionStatus
        override fun recordPermissionDenial(shouldShowRationale: Boolean) =
            com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.DENIED
        override fun openAppPermissionSettings() = Unit
        override suspend fun loadModel(): Boolean = true
        override fun unloadModel() = Unit
        override fun startListening(): Boolean = false
        override fun stopListening() = Unit
        override fun cancelListening() = Unit
        override fun clearTranscript() = Unit
        override fun onAppBackgrounded() = Unit
    }

    private class TestWakeWordDetectionEngine : com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine {
        override val snapshot = kotlinx.coroutines.flow.MutableStateFlow(
            com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot(
                state = com.jarvis.assistant.wakeword.model.WakeWordState.MODEL_FILE_MISSING,
                modelFilePresent = false,
                isModelLoaded = false,
            ),
        )
        override val detectionEvents = kotlinx.coroutines.flow.MutableSharedFlow<
            com.jarvis.assistant.wakeword.model.WakeWordDetectionEvent
        >()
        override fun refreshStatus() = Unit
        override fun recordPermissionDenial(shouldShowRationale: Boolean) =
            com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.DENIED
        override fun openAppPermissionSettings() = Unit
        override suspend fun loadModel(): Boolean = false
        override fun unloadModel() = Unit
        override fun startListening(): Boolean = false
        override fun stopListening() = Unit
        override fun resetTest() = Unit
        override fun updateThreshold(threshold: Float) = Unit
        override fun updateDebounceMs(debounceMs: Long) = Unit
        override fun resetConfigurationDefaults() = Unit
        override fun onAppBackgrounded() = Unit
    }

    private class TestDeviceActionExecutor : DeviceActionExecutor {
        override fun getCapabilities(): ControlCapabilitiesSnapshot =
            ControlCapabilitiesSnapshot(
                accessibilityState = AccessibilityServiceState.SERVICE_DISABLED,
                apiLevel = 36,
            )

        override fun refreshCapabilities(): ControlCapabilitiesSnapshot = getCapabilities()

        override fun getAccessibilityState(): AccessibilityServiceState =
            AccessibilityServiceState.SERVICE_DISABLED

        override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult =
            AppResolutionResult.Resolved(InstalledAppModel("com.spotify.music", "Spotify", "spotify"))

        override fun launchApp(app: InstalledAppModel): AppLaunchOutcome =
            AppLaunchOutcome(ControlResultStatus.SUCCESS, "Opened ${app.label}.")

        override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> =
            ControlResultStatus.SERVICE_DISABLED to "Disabled"
    }
}

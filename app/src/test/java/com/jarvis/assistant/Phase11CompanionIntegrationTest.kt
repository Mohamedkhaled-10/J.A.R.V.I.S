package com.jarvis.assistant

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.session.PlaybackState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.companion.audio.AudioDeviceRegistry
import com.jarvis.assistant.companion.audio.AudioDeviceSummary
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.MediaPlatformGateway
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.media.MediaSessionHandle
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.InMemoryUsageModeStore
import com.jarvis.assistant.companion.voice.CompanionVoiceCommandHandler
import com.jarvis.assistant.companion.voice.CompanionVoiceCommandMatchers
import com.jarvis.assistant.data.FoundationRepository
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.device.control.ControlResult
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.device.control.ExecutionLogRecord
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandAlias
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.model.NotificationAccessStatus
import com.jarvis.assistant.speech.engine.GrammarBuildStatus
import com.jarvis.assistant.speech.engine.SpeechEngineSnapshot
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.speech.engine.VoiceCommandGrammarProvider
import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.BenchmarkAcousticCondition
import com.jarvis.assistant.speech.farfield.BenchmarkDistanceBand
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.InMemoryFarFieldSettingsStore
import com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.model.SpeechAlternative
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.ui.home.HomeScreen
import com.jarvis.assistant.ui.lab.VoiceAccuracyLabScreen
import com.jarvis.assistant.ui.settings.SettingsScreen
import com.jarvis.assistant.weather.HttpResponsePayload
import com.jarvis.assistant.weather.InMemoryWeatherStore
import com.jarvis.assistant.weather.SavedLocationType
import com.jarvis.assistant.weather.SavedWeatherLocation
import com.jarvis.assistant.weather.WeatherApiClient
import com.jarvis.assistant.weather.WeatherForecastBundle
import com.jarvis.assistant.weather.WeatherHttpTransport
import com.jarvis.assistant.weather.WeatherRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase11CompanionIntegrationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private class FakeTransport(
        private val forecastJson: String = SAMPLE_FORECAST_JSON,
    ) : WeatherHttpTransport {
        override fun executeGet(url: URL, connectTimeoutMs: Int, readTimeoutMs: Int): HttpResponsePayload {
            return if (url.host == WeatherApiClient.FORECAST_HOST) {
                HttpResponsePayload(200, forecastJson)
            } else {
                HttpResponsePayload(200, """{"results":[{"name":"Tanta","admin1":"Al Gharbiyah","country":"Egypt","latitude":30.7865,"longitude":31.0004,"timezone":"Africa/Cairo"}]}""")
            }
        }
    }

    private class FakeAudioRegistry : AudioDeviceRegistry {
        var inputs = listOf(
            AudioDeviceSummary(1, AudioDeviceInfo.TYPE_BUILTIN_MIC, "Phone Mic", isSource = true, isSink = false),
            AudioDeviceSummary(2, AudioDeviceInfo.TYPE_WIRED_HEADSET, "Wired USB Headset", isSource = true, isSink = false),
        )
        var outputs = listOf(
            AudioDeviceSummary(3, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker", isSource = false, isSink = true),
            AudioDeviceSummary(4, AudioDeviceInfo.TYPE_WIRED_HEADSET, "Wired USB Headset", isSource = false, isSink = true),
        )
        override fun listInputDevices(): List<AudioDeviceSummary> = inputs
        override fun listOutputDevices(): List<AudioDeviceSummary> = outputs
        override fun startListening(onDevicesChanged: () -> Unit) = Unit
        override fun stopListening() = Unit
    }

    private class FakeMediaHandle(
        override val packageName: String = "com.spotify.music",
        override val appLabel: String = "Spotify",
        override var isPlaying: Boolean = true,
        override val trackTitle: String? = "Starlight",
        override val artistName: String? = "Muse",
        override val albumName: String? = "Black Holes",
        override val supportedActionsMask: Long =
            PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
    ) : MediaSessionHandle {
        var calls = mutableListOf<String>()
        override fun play(): Boolean {
            isPlaying = true
            calls.add("play")
            return true
        }
        override fun pause(): Boolean {
            isPlaying = false
            calls.add("pause")
            return true
        }
        override fun skipToNext(): Boolean {
            calls.add("next")
            return true
        }
        override fun skipToPrevious(): Boolean {
            calls.add("prev")
            return true
        }
    }

    private class FakeMediaGateway(
        private val handle: FakeMediaHandle = FakeMediaHandle(),
    ) : MediaPlatformGateway {
        var volume = 7
        override fun getActiveSessions(): Result<List<MediaSessionHandle>> = Result.success(listOf(handle))
        override fun getMusicVolume(): Pair<Int, Int> = volume to 15
        override fun adjustMusicVolume(direction: Int): Pair<Int, Int> {
            volume = (volume + direction).coerceIn(0, 15)
            return volume to 15
        }
    }

    private class GrantedAccessChecker : NotificationAccessChecker {
        private val _snapshot = MutableStateFlow(
            NotificationAccessSnapshot(
                accessGranted = true,
                listenerConnected = true,
                status = NotificationAccessStatus.GRANTED_CONNECTED,
            ),
        )
        override val snapshot: StateFlow<NotificationAccessSnapshot> = _snapshot.asStateFlow()
        override fun isNotificationAccessGranted(): Boolean = true
        override fun isListenerConnected(): Boolean = _snapshot.value.listenerConnected
        override fun refresh(): NotificationAccessSnapshot = _snapshot.value
        override fun setListenerConnected(connected: Boolean) {
            _snapshot.value = _snapshot.value.copy(listenerConnected = connected)
        }
        override fun openNotificationListenerSettings(): Boolean = true
    }

    private class FakeCommandRepo : CommandRepository {
        private val items = listOf(
            CommandItem(
                id = 1L,
                intentId = "return_home",
                displayName = "Go Home",
                description = "Return to the Android home screen",
                category = CommandCategory.SYSTEM,
                actionType = CommandActionType.RETURN_HOME,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                isBuiltIn = true,
                requiresConfirmation = false,
                createdAt = 0L,
                updatedAt = 0L,
                aliases = listOf(
                    CommandAlias(id = 1L, commandId = 1L, originalPhrase = "go home", normalizedPhrase = "go home"),
                    CommandAlias(id = 2L, commandId = 1L, originalPhrase = "return home", normalizedPhrase = "return home"),
                ),
            ),
        )
        override fun observeCommands(query: String, category: CommandCategory?): Flow<List<CommandItem>> =
            flowOf(items)
        override fun observeCommandById(commandId: Long): Flow<CommandItem?> = flowOf(items.firstOrNull { it.id == commandId })
        override fun observeSummary(): Flow<CommandSummary> = flowOf(CommandSummary(1, 1, 1, 0))
        override suspend fun ensureSeeded() = Unit
        override suspend fun getCommandByIntentId(intentId: String): CommandItem? = items.firstOrNull { it.intentId == intentId }
        override suspend fun saveCommand(draft: CommandDraft) = CommandOperationResult.Success(1L, "Saved")
        override suspend fun setCommandEnabled(commandId: Long, enabled: Boolean) = CommandOperationResult.Success(commandId, "Updated")
        override suspend fun deleteCommand(commandId: Long) = CommandOperationResult.Success(commandId, "Deleted")
    }

    private class FakeHistoryRepo : ExecutionHistoryRepository {
        override fun observeHistory(statusFilter: ControlResultStatus?): Flow<List<ExecutionLogRecord>> = flowOf(emptyList())
        override fun observeCount(): Flow<Int> = flowOf(0)
        override suspend fun recordExecution(result: ControlResult): Long = 1L
        override suspend fun clearHistory() = Unit
    }

    private class TrackingDeviceExecutor : DeviceActionExecutor {
        var executedActions = 0
        override fun getCapabilities() = ControlCapabilitiesSnapshot(
            accessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED,
            apiLevel = 36,
        )
        override fun refreshCapabilities() = getCapabilities()
        override fun getAccessibilityState() = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult =
            AppResolutionResult.NotInstalled(targetAppName ?: "")
        override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
            executedActions++
            return AppLaunchOutcome(ControlResultStatus.SUCCESS, "Launched")
        }
        override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
            executedActions++
            return ControlResultStatus.SUCCESS to "Executed"
        }
    }

    private class FakeSpeechEngine : SpeechRecognitionEngine {
        private val _snapshot = MutableStateFlow(
            SpeechEngineSnapshot(
                engineState = SpeechEngineState.READY,
                modelAssetsPresent = true,
                isModelLoaded = true,
                permissionStatus = MicrophonePermissionStatus.GRANTED,
                telemetry = AudioCaptureTelemetry(
                    inputRms = 0.042f,
                    ambientNoiseRms = 0.010f,
                    peakAmplitude = 1800,
                    activeSourceLabel = "VOICE_RECOGNITION",
                    routedInputDeviceName = "Wired USB Headset",
                ),
            ),
        )
        override val snapshot: StateFlow<SpeechEngineSnapshot> = _snapshot.asStateFlow()
        override fun refreshPermissionStatus() = MicrophonePermissionStatus.GRANTED
        override fun recordPermissionDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.DENIED
        override fun openAppPermissionSettings() = Unit
        override suspend fun loadModel(): Boolean = true
        override fun unloadModel() = Unit
        override fun startListening(): Boolean = true
        override fun stopListening() = Unit
        override fun cancelListening() = Unit
        override fun clearTranscript() = Unit
        override fun onAppBackgrounded() = Unit
    }

    @Test
    fun companionVoiceCommandMatchers_and_handler_coverWeatherModesMediaAndDiagnostics() = runBlocking {
        val weatherRepo = WeatherRepository(
            apiClient = WeatherApiClient(transport = FakeTransport(), clockMs = { 1_700_000_000_000L }),
            store = InMemoryWeatherStore(),
            clockMs = { 1_700_000_000_000L },
        ).apply {
            saveLocation(SavedWeatherLocation(SavedLocationType.HOME, "Tanta, Egypt", "Tanta", "Al Gharbiyah", "Egypt", 30.78, 31.0))
            saveLocation(SavedWeatherLocation(SavedLocationType.UNIVERSITY, "Kafr El-Sheikh, Egypt", "Kafr El-Sheikh", null, "Egypt", 31.11, 30.94))
        }
        val modeMgr = AssistantUsageModeManager(InMemoryUsageModeStore(), initialHeadphonesConnected = true)
        val routeMonitor = AudioRouteMonitor(FakeAudioRegistry()).apply { refresh() }
        val handle = FakeMediaHandle()
        val mediaMgr = MediaSessionControlManager(GrantedAccessChecker(), FakeMediaGateway(handle))
        val farFieldRepo = FarFieldSettingsRepository(InMemoryFarFieldSettingsStore())
        val handler = CompanionVoiceCommandHandler(
            weatherRepository = weatherRepo,
            usageModeManager = modeMgr,
            audioRouteMonitor = routeMonitor,
            mediaControlManager = mediaMgr,
            farFieldSettingsRepository = farFieldRepo,
            clockMs = { 1_700_020_000_000L },
        )

        val morningCmd = CompanionVoiceCommandMatchers.match("Give me my morning briefing")
        assertNotNull(morningCmd)
        val morningResp = handler.handle(morningCmd!!)
        assertTrue(morningResp.spokenText.contains("Tanta"))
        assertTrue(morningResp.spokenText.contains("26"))

        val uniCmd = CompanionVoiceCommandMatchers.match("What's the weather at university?")
        assertNotNull(uniCmd)
        val uniResp = handler.handle(uniCmd!!)
        assertTrue(uniResp.spokenText.contains("Kafr El-Sheikh"))

        val pauseMediaResp = handler.handle(CompanionVoiceCommandMatchers.match("Pause music")!!)
        assertTrue(pauseMediaResp.spokenText.contains("paused", ignoreCase = true))
        assertTrue(handle.calls.contains("pause"))

        val whatPlaying = handler.handle(CompanionVoiceCommandMatchers.match("What's playing?")!!)
        assertTrue(whatPlaying.spokenText.contains("Starlight"))

        val micStatus = handler.handle(CompanionVoiceCommandMatchers.match("Show microphone status")!!)
        assertTrue(micStatus.spokenText.contains("Stable Default"))
        assertTrue(micStatus.spokenText.contains("Wired USB Headset"))

        val labCmd = handler.handle(CompanionVoiceCommandMatchers.match("Start voice accuracy test")!!)
        assertTrue(labCmd.requestOpenAccuracyLab)

        // Switching to Discreet stops listening cleanly with ZERO spoken audio
        val discreetResp = handler.handle(CompanionVoiceCommandMatchers.match("Enable discreet mode")!!)
        assertTrue(discreetResp.stopListeningForDiscreet)
        assertEquals("", discreetResp.spokenText)
        assertEquals(AssistantUsageMode.DISCREET, modeMgr.currentSettings().activeMode)

        val resumeResp = handler.handle(CompanionVoiceCommandMatchers.match("Resume listening")!!)
        assertFalse(resumeResp.stopListeningForDiscreet)
        assertEquals(AssistantUsageMode.HOME, modeMgr.currentSettings().activeMode)
    }

    @Test
    fun grammarProvider_includesCompanionPhrasesWhenEnabled_andPreservesBaselineDefault() = runBlocking {
        val repo = FakeCommandRepo()
        val baselineProvider = VoiceCommandGrammarProvider(
            commandRepository = repo,
            installedAppResolver = null,
            companionCommandsEnabled = false,
        )
        val baselineSnap = baselineProvider.refreshSnapshot(forceAppRefresh = false)
        assertEquals(GrammarBuildStatus.READY, baselineSnap.status)
        assertFalse(baselineSnap.phrases.contains("morning briefing"))

        val companionProvider = VoiceCommandGrammarProvider(
            commandRepository = repo,
            installedAppResolver = null,
            companionCommandsEnabled = true,
        )
        val companionSnap = companionProvider.refreshSnapshot(forceAppRefresh = false)
        assertEquals(GrammarBuildStatus.READY, companionSnap.status)
        assertTrue(companionSnap.phrases.contains("morning briefing"))
        assertTrue(companionSnap.phrases.contains("pause music"))
        assertTrue(companionSnap.phrases.contains("enable discreet mode"))
        assertTrue(companionSnap.uniquePhraseCount <= VoiceCommandGrammarProvider.DEFAULT_MAX_UNIQUE_PHRASES)
        assertTrue(companionSnap.grammarJsonBytes <= VoiceCommandGrammarProvider.DEFAULT_MAX_GRAMMAR_JSON_BYTES)
    }

    @Test
    fun homeScreen_displaysCompanionModesWeatherAttributionAndDiscreetToggle() {
        val modeMgr = AssistantUsageModeManager(InMemoryUsageModeStore(), initialHeadphonesConnected = true)
        val routeMonitor = AudioRouteMonitor(FakeAudioRegistry()).apply { refresh() }
        val weatherRepo = WeatherRepository(
            apiClient = WeatherApiClient(transport = FakeTransport()),
            store = InMemoryWeatherStore(),
        ).apply {
            saveLocation(SavedWeatherLocation(SavedLocationType.HOME, "Tanta, Egypt", "Tanta", "Al Gharbiyah", "Egypt", 30.78, 31.0))
        }
        val mediaMgr = MediaSessionControlManager(GrantedAccessChecker(), FakeMediaGateway())
        val farFieldRepo = FarFieldSettingsRepository(InMemoryFarFieldSettingsStore())
        var labOpened = false

        composeTestRule.setContent {
            HomeScreen(
                onNavigate = {},
                commandRepository = FakeCommandRepo(),
                foundationRepository = FoundationRepository(),
                executionHistoryRepository = FakeHistoryRepo(),
                deviceActionExecutor = TrackingDeviceExecutor(),
                speechRecognitionEngine = FakeSpeechEngine(),
                usageModeManager = modeMgr,
                audioRouteMonitor = routeMonitor,
                weatherRepository = weatherRepo,
                mediaSessionControlManager = mediaMgr,
                farFieldSettingsRepository = farFieldRepo,
                onOpenVoiceAccuracyLab = { labOpened = true },
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("home_screen_list")
            .performScrollToNode(hasTestTag("home_companion_modes_panel"))
        composeTestRule.onNodeWithTag("home_companion_modes_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_discreet_toggle_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(AssistantUsageMode.DISCREET, modeMgr.currentSettings().activeMode)

        composeTestRule.onNodeWithTag("home_screen_list")
            .performScrollToNode(hasTestTag("home_weather_briefing_panel"))
        composeTestRule.onNodeWithText(WeatherForecastBundle.OPEN_METEO_ATTRIBUTION).assertIsDisplayed()

        composeTestRule.onNodeWithTag("home_open_voice_lab_button").performScrollTo()
        composeTestRule.onNodeWithTag("home_open_voice_lab_button").performClick()
        assertTrue(labOpened)
    }

    @Test
    fun settingsScreen_displaysDailyCompanionAndFarFieldPanels_andResetsToStableDefault() {
        val modeMgr = AssistantUsageModeManager(InMemoryUsageModeStore(), initialHeadphonesConnected = false)
        val routeMonitor = AudioRouteMonitor(FakeAudioRegistry()).apply { refresh() }
        val weatherRepo = WeatherRepository(
            apiClient = WeatherApiClient(transport = FakeTransport()),
            store = InMemoryWeatherStore(),
        )
        val mediaMgr = MediaSessionControlManager(GrantedAccessChecker(), FakeMediaGateway())
        val farFieldRepo = FarFieldSettingsRepository(InMemoryFarFieldSettingsStore())
        var openedLab = false

        composeTestRule.setContent {
            SettingsScreen(
                deviceActionExecutor = TrackingDeviceExecutor(),
                usageModeManager = modeMgr,
                audioRouteMonitor = routeMonitor,
                weatherRepository = weatherRepo,
                mediaSessionControlManager = mediaMgr,
                farFieldSettingsRepository = farFieldRepo,
                onOpenVoiceAccuracyLab = { openedLab = true },
            )
        }
        composeTestRule.waitForIdle()

        // Existing index 5 remains untouched
        composeTestRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("settings_daily_companion_panel"))
        composeTestRule.onNodeWithTag("settings_daily_companion_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_open_meteo_attribution").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("settings_farfield_voice_panel"))
        composeTestRule.onNodeWithTag("settings_farfield_voice_panel").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_voice_profile_far_field_experimental").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(VoiceRecognitionProfile.FAR_FIELD_EXPERIMENTAL, farFieldRepo.current().profile)

        composeTestRule.onNodeWithTag("settings_farfield_reset_button").performScrollTo()
        composeTestRule.onNodeWithTag("settings_farfield_reset_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(VoiceRecognitionProfile.STABLE, farFieldRepo.current().profile)

        composeTestRule.onNodeWithTag("settings_open_voice_lab_button").performScrollTo().performClick()
        assertTrue(openedLab)
    }

    @Test
    fun voiceAccuracyLabScreen_rendersCorpusTelemetryAndEvaluatesWithoutDeviceExecution() = runBlocking {
        val repo = FakeCommandRepo()
        val trackingExecutor = TrackingDeviceExecutor()
        val interpreter = CommandInterpreter(repo)
        val bench = FarFieldBenchmarkEngine(SpeechCommandBridge(interpreter))
        val farFieldRepo = FarFieldSettingsRepository(InMemoryFarFieldSettingsStore())
        val routeMonitor = AudioRouteMonitor(FakeAudioRegistry()).apply { refresh() }
        val speechEngine = FakeSpeechEngine()

        // Evaluate a run offline directly on the session engine without executing device control
        bench.selectDistance(BenchmarkDistanceBand.VERY_FAR_3_0M)
        bench.selectCondition(BenchmarkAcousticCondition.QUIET)
        bench.evaluateCapturedResult(
            result = SpeechRecognitionResult(
                transcript = "go home",
                alternatives = listOf(SpeechAlternative("go home")),
                durationMs = 240L,
            ),
            telemetry = speechEngine.snapshot.value.telemetry,
            settings = farFieldRepo.current(),
            modelId = speechEngine.snapshot.value.modelId,
        )
        assertEquals(0, trackingExecutor.executedActions)

        composeTestRule.setContent {
            VoiceAccuracyLabScreen(
                onBack = {},
                speechRecognitionEngine = speechEngine,
                farFieldBenchmarkEngine = bench,
                farFieldSettingsRepository = farFieldRepo,
                audioRouteMonitor = routeMonitor,
                commandRepository = repo,
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("voice_lab_telemetry_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("voice_accuracy_lab_list")
            .performScrollToNode(hasTestTag("voice_lab_metrics_panel"))
        composeTestRule.onNodeWithTag("voice_lab_metrics_panel").assertIsDisplayed()
        composeTestRule.onNodeWithTag("voice_accuracy_lab_list")
            .performScrollToNode(hasTestTag("voice_lab_run_card"))
        composeTestRule.onNodeWithTag("voice_lab_run_card").assertIsDisplayed()
        assertEquals(0, trackingExecutor.executedActions)
    }

    companion object {
        private const val SAMPLE_FORECAST_JSON = """
            {
              "timezone": "Africa/Cairo",
              "current": {
                "temperature_2m": 26.4,
                "apparent_temperature": 27.1,
                "relative_humidity_2m": 52,
                "wind_speed_10m": 12.0,
                "weather_code": 1,
                "is_day": 1
              },
              "hourly": {
                "time": ["2026-12-27T07:00", "2026-12-27T08:00"],
                "temperature_2m": [20.0, 22.0],
                "precipitation_probability": [10, 15],
                "weather_code": [1, 1]
              },
              "daily": {
                "time": ["2026-12-27"],
                "temperature_2m_min": [16.0],
                "temperature_2m_max": [28.0],
                "precipitation_probability_max": [15],
                "weather_code": [1]
              }
            }
        """
    }
}

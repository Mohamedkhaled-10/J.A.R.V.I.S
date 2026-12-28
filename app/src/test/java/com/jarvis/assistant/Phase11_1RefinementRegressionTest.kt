package com.jarvis.assistant

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.InMemoryUsageModeStore
import com.jarvis.assistant.companion.mode.SpeechOutputCategory
import com.jarvis.assistant.companion.voice.CompanionVoiceCommand
import com.jarvis.assistant.companion.voice.CompanionVoiceCommandHandler
import com.jarvis.assistant.core.common.AppConstants
import com.jarvis.assistant.speech.audio.AudioCaptureConfiguration
import com.jarvis.assistant.speech.audio.AudioCaptureController
import com.jarvis.assistant.speech.audio.AudioCaptureResult
import com.jarvis.assistant.speech.audio.AudioCaptureSnapshot
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.SpeechEngineSnapshot
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.speech.engine.SpeechRecognizerSession
import com.jarvis.assistant.speech.engine.VoskSpeechRecognitionEngine
import com.jarvis.assistant.speech.farfield.AudioCaptureTelemetry
import com.jarvis.assistant.speech.farfield.CaptureStartupError
import com.jarvis.assistant.speech.farfield.CaptureStartupErrorKind
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.InMemoryFarFieldSettingsStore
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.speech.response.AudioFocusController
import com.jarvis.assistant.speech.response.GreetingAssetSource
import com.jarvis.assistant.speech.response.GreetingAudioManager
import com.jarvis.assistant.speech.response.GreetingMediaPlayerHandle
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.JarvisVoiceResponseEngine
import com.jarvis.assistant.speech.response.OfflineVoiceInfo
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.SpeechPlaybackResult
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceResponseSnapshot
import com.jarvis.assistant.ui.lab.VoiceAccuracyLabScreen
import com.jarvis.assistant.ui.lab.VoiceAccuracyLabViewModel
import com.jarvis.assistant.wakeword.audio.WakeWordAudioController
import com.jarvis.assistant.wakeword.engine.OpenWakeWordDetectionEngine
import com.jarvis.assistant.wakeword.engine.WakeWordDetectorHandle
import com.jarvis.assistant.wakeword.engine.WakeWordModelManager
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordValidationResult
import com.jarvis.assistant.wakeword.repository.WakeWordSettingsRepository
import com.jarvis.assistant.weather.MorningBriefingScheduler
import com.jarvis.assistant.weather.MorningNotificationPostResult
import com.jarvis.assistant.weather.MorningReminderSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase11_1RefinementRegressionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    // --- Fakes ---

    private class GrantedMicPermissionManager : MicrophonePermissionManager {
        override fun getStatus(): MicrophonePermissionStatus = MicrophonePermissionStatus.GRANTED
        override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus = MicrophonePermissionStatus.GRANTED
        override fun openAppSettings() = Unit
    }

    private class FakeCaptureController : AudioCaptureController {
        private val _snapshot = MutableStateFlow(AudioCaptureSnapshot())
        override val snapshot: StateFlow<AudioCaptureSnapshot> = _snapshot.asStateFlow()
        override val isRecording: Boolean get() = startCalls > stopCalls
        var startCalls = 0
        var stopCalls = 0
        var cancelCalls = 0
        override fun startCapture(
            onAudioChunk: (ByteArray, Int) -> Unit,
            onCompleted: (AudioCaptureResult) -> Unit,
        ): Boolean {
            startCalls++
            return true
        }
        override fun stopCapture() {
            stopCalls++
        }
        override fun cancelCapture() {
            cancelCalls++
        }
    }

    private class FakeModelManager : SpeechModelManager<String> {
        override val modelId: String = AppConstants.VOICE_MODEL_ID
        override val isLoaded: Boolean = true
        override val loadedModel: String = "fake-model"
        override fun isAssetModelPresent(): Boolean = true
        override fun validateModelDirectory(directory: File): Boolean = true
        override suspend fun ensureExtracted(): ModelLoadResult<File> = ModelLoadResult.Loaded(File("."), ".")
        override suspend fun loadModel(): ModelLoadResult<String> = ModelLoadResult.Loaded("fake-model", ".")
        override fun unloadModel() = Unit
    }

    private class FakeRecognizerSession : SpeechRecognizerSession {
        override fun acceptAudioChunk(data: ByteArray, length: Int): String = ""
        override fun finalizeResult(durationMs: Long, reachedMaxDuration: Boolean): SpeechRecognitionResult =
            SpeechRecognitionResult(transcript = "test", durationMs = durationMs)
        override fun close() = Unit
    }

    private class FakeWakeModelManager : WakeWordModelManager {
        override fun isModelFilePresent(assetPath: String): Boolean = true
        override fun validateModel(assetPath: String): WakeWordValidationResult =
            WakeWordValidationResult.Valid(
                assetPath = assetPath,
                byteSize = 100L,
                inputShape = listOf(1L, 16L, 96L),
                outputShape = listOf(1L, 1L),
                inputName = "input",
                outputName = "output",
            )
    }

    private class FakeWakeSettingsRepo : WakeWordSettingsRepository {
        private var config = WakeWordConfiguration()
        override fun loadConfiguration(): WakeWordConfiguration = config
        override fun saveThreshold(threshold: Float): WakeWordConfiguration {
            config = config.copy(threshold = threshold)
            return config
        }
        override fun saveDebounceMs(debounceMs: Long): WakeWordConfiguration {
            config = config.copy(debounceMs = debounceMs)
            return config
        }
        override fun resetDefaults(): WakeWordConfiguration {
            config = WakeWordConfiguration()
            return config
        }
    }

    private class FakeWakeDetector : WakeWordDetectorHandle {
        var started = false
        override fun start(onDetected: (score: Float) -> Unit) { started = true }
        override fun stop() { started = false }
        override fun release() { started = false }
    }

    private class TrackingAudioFocusController : AudioFocusController {
        var requestCount = 0
        var abandonCount = 0
        override fun requestAssistantFocus(duckOtherMedia: Boolean): Boolean {
            requestCount++
            return true
        }
        override fun abandonFocus() {
            abandonCount++
        }
    }

    private class FakeTtsEngine : JarvisVoiceResponseEngine {
        private val _snapshot = MutableStateFlow(VoiceResponseSnapshot())
        override val snapshot: StateFlow<VoiceResponseSnapshot> = _snapshot.asStateFlow()
        private val _config = MutableStateFlow(VoiceConfiguration(spokenResponsesEnabled = true))
        override val configuration: StateFlow<VoiceConfiguration> = _config.asStateFlow()
        var speakCalls = 0
        override suspend fun initialize(): Boolean = true
        override suspend fun refreshVoices(): List<OfflineVoiceInfo> = emptyList()
        override suspend fun speakAndWait(text: String, utteranceId: String, volume: Float): SpeechPlaybackResult {
            speakCalls++
            return SpeechPlaybackResult.Completed(utteranceId)
        }
        override fun stopSpeaking() = Unit
        override fun updateConfiguration(config: VoiceConfiguration): VoiceConfiguration {
            _config.value = config
            return config
        }
        override fun shutdown() = Unit
    }

    private class FakeGreetingAssetSource(private val bytes: ByteArray = createMinimalPcmWav()) : GreetingAssetSource {
        override fun readAssetBytes(): ByteArray = bytes
        override fun writePrivateCacheCopy(bytes: ByteArray): File = File.createTempFile("jarvis_test_", ".wav").apply {
            writeBytes(bytes)
            deleteOnExit()
        }
    }

    private class FakeGreetingPlayer : GreetingMediaPlayerHandle {
        var startCalls = 0
        override val durationMs: Long = 100L
        override fun prepare(file: File, audioAttributes: AudioAttributes, volume: Float) = Unit
        override fun start(onCompleted: () -> Unit, onError: (String) -> Unit) {
            startCalls++
            onCompleted()
        }
        override fun stop() = Unit
        override fun release() = Unit
    }

    private class TrackingSpeechEngine(
        initialState: SpeechEngineState = SpeechEngineState.READY,
        initialStartupError: CaptureStartupError? = null,
        initialTelemetry: AudioCaptureTelemetry = AudioCaptureTelemetry(),
    ) : SpeechRecognitionEngine {
        val mutableSnapshot = MutableStateFlow(
            SpeechEngineSnapshot(
                engineState = initialState,
                modelAssetsPresent = true,
                isModelLoaded = true,
                permissionStatus = MicrophonePermissionStatus.GRANTED,
                telemetry = initialTelemetry,
                lastCaptureStartupError = initialStartupError,
            ),
        )
        override val snapshot: StateFlow<SpeechEngineSnapshot> = mutableSnapshot.asStateFlow()
        var startCalls = 0
        var cancelCalls = 0
        override fun refreshPermissionStatus() = MicrophonePermissionStatus.GRANTED
        override fun recordPermissionDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.DENIED
        override fun openAppPermissionSettings() = Unit
        override suspend fun loadModel(): Boolean = true
        override fun unloadModel() = Unit
        override fun startListening(): Boolean {
            startCalls++
            mutableSnapshot.value = mutableSnapshot.value.copy(engineState = SpeechEngineState.LISTENING)
            return true
        }
        override fun stopListening() {
            mutableSnapshot.value = mutableSnapshot.value.copy(engineState = SpeechEngineState.READY)
        }
        override fun cancelListening() {
            cancelCalls++
            mutableSnapshot.value = mutableSnapshot.value.copy(engineState = SpeechEngineState.READY)
        }
        override fun clearTranscript() = Unit
        override fun onAppBackgrounded() = Unit
    }

    // --- 1. COMMUTE private audio output ---

    @Test
    fun commuteMode_suppressesAllPrivateCategoriesWithoutHeadphones_andUsesLiveRouteCheck() {
        var liveHeadphones = true
        var silenceCalls = 0
        val modeManager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = true,
            liveHeadphonesConnectedProvider = { liveHeadphones },
        )
        modeManager.onSilenceAllSpokenOutputRequired = { silenceCalls++ }

        modeManager.selectMode(AssistantUsageMode.COMMUTE)
        assertFalse(modeManager.policy.value.allowUnexpectedSpeakerOutput)

        // Headphones connected -> all private categories allowed
        SpeechOutputCategory.entries.forEach { category ->
            assertTrue("Expected $category allowed when headphones connected", modeManager.canSpeak(category))
        }

        // Live route disconnects BEFORE onHeadsetConnectionChanged callback arrives
        liveHeadphones = false
        SpeechOutputCategory.entries.forEach { category ->
            assertFalse("Expected $category blocked when live route has no headphones", modeManager.canSpeak(category))
        }
        assertTrue(silenceCalls >= 1)

        // Reconnect restores permission policy without triggering any mic side-effect
        liveHeadphones = true
        assertTrue(modeManager.canSpeak(SpeechOutputCategory.COMMAND_RESPONSE))
    }

    @Test
    fun homeAndCampusModes_preserveExpectedOutputPolicies() {
        val modeManager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = false,
            liveHeadphonesConnectedProvider = { false },
        )

        // HOME allows speaker output
        modeManager.selectMode(AssistantUsageMode.HOME)
        assertTrue(modeManager.canSpeak(SpeechOutputCategory.COMMAND_RESPONSE))
        assertTrue(modeManager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT))

        // CAMPUS suppresses spoken output without headphones
        modeManager.selectMode(AssistantUsageMode.CAMPUS)
        assertFalse(modeManager.policy.value.allowUnexpectedSpeakerOutput)
        SpeechOutputCategory.entries.forEach { category ->
            assertFalse("Expected $category suppressed in CAMPUS without headphones", modeManager.canSpeak(category))
        }
    }

    @Test
    fun audioOutputCoordinator_blocksFocusAndPlaybackWhenOutputCheckerDenies() = runBlocking {
        val focus = TrackingAudioFocusController()
        val tts = FakeTtsEngine()
        val greetingPlayer = FakeGreetingPlayer()
        val greetingManager = GreetingAudioManager(
            assetSource = FakeGreetingAssetSource(),
            playerFactory = { greetingPlayer },
        )
        var allowed = false
        val coordinator = JarvisAudioOutputCoordinator(
            greetingAudioManager = greetingManager,
            ttsEngine = tts,
            audioFocusController = focus,
            outputAllowedChecker = { allowed },
        )

        val greetingResult = coordinator.playOriginalGreeting()
        val ttsResult = coordinator.speakTextAndWait("Hello sir", PlaybackPriority.COMMAND_RESPONSE)

        assertTrue(greetingResult is com.jarvis.assistant.speech.response.GreetingPlaybackResult.Cancelled)
        assertEquals(SpeechPlaybackResult.Cancelled, ttsResult)
        assertEquals(0, focus.requestCount)
        assertEquals(0, greetingPlayer.startCalls)
        assertEquals(0, tts.speakCalls)

        allowed = true
        assertTrue(coordinator.speakTextAndWait("Hello sir", PlaybackPriority.COMMAND_RESPONSE) is SpeechPlaybackResult.Completed)
        assertEquals(1, focus.requestCount)
        assertEquals(1, tts.speakCalls)
    }

    // --- 2. DISCREET mode enforcement ---

    @Test
    fun discreetMode_invokesCallback_blocksVoskAndWakeWord_andDoesNotAutoStartOnExit() = runBlocking {
        val modeManager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = true,
        )
        var discreetActivatedCount = 0
        modeManager.onDiscreetModeActivated = { discreetActivatedCount++ }

        val captureController = FakeCaptureController()
        val voskEngine = VoskSpeechRecognitionEngine(
            modelManager = FakeModelManager(),
            audioCaptureController = captureController,
            permissionManager = GrantedMicPermissionManager(),
            sessionFactory = { _, _ -> FakeRecognizerSession() },
            config = AudioCaptureConfiguration(),
            listeningAllowedChecker = {
                if (modeManager.currentSettings().activeMode == AssistantUsageMode.DISCREET) {
                    false to "Discreet Mode active"
                } else {
                    true to null
                }
            },
        )

        val wakeEngine = OpenWakeWordDetectionEngine(
            modelManager = FakeWakeModelManager(),
            audioController = WakeWordAudioController(GrantedMicPermissionManager(), AudioOwnershipCoordinator()),
            settingsRepository = FakeWakeSettingsRepo(),
            detectorFactory = { FakeWakeDetector() },
            listeningAllowedChecker = { modeManager.canStartBackgroundListening() },
        )
        assertTrue(wakeEngine.loadModel())

        modeManager.selectMode(AssistantUsageMode.COMMUTE)
        modeManager.selectMode(AssistantUsageMode.DISCREET)
        assertEquals(1, discreetActivatedCount)
        assertFalse(voskEngine.startListening())
        assertEquals(0, captureController.startCalls)
        assertFalse(wakeEngine.startListening())

        // Exit DISCREET restores prior mode without starting mic
        modeManager.exitDiscreetMode()
        assertEquals(AssistantUsageMode.COMMUTE, modeManager.currentSettings().activeMode)
        assertEquals(0, captureController.startCalls)
        assertFalse(wakeEngine.snapshot.value.isMicOwnedByWakeWord)
    }

    @Test
    fun voiceAccuracyLabViewModel_cancelsActiveCaptureWhenDiscreetModeActivates() = runBlocking {
        val modeManager = AssistantUsageModeManager(InMemoryUsageModeStore(), initialHeadphonesConnected = true)
        val speechEngine = TrackingSpeechEngine(initialState = SpeechEngineState.LISTENING)
        val bench = createTestBenchmarkEngine()
        bench.setCapturingRun(true)

        val vm = VoiceAccuracyLabViewModel(
            speechRecognitionEngine = speechEngine,
            farFieldBenchmarkEngine = bench,
            usageModeManager = modeManager,
        )
        assertNotNull(vm)

        modeManager.selectMode(AssistantUsageMode.DISCREET)
        // Wait briefly for coroutine collection on Dispatchers.Main / Test environment
        composeTestRule.waitForIdle()

        assertEquals(1, speechEngine.cancelCalls)
        assertFalse(bench.state.value.isCapturingRun)
    }

    // --- 3. MorningBriefingScheduler hardening ---

    @Test
    fun morningBriefingScheduler_handlesDisabledPermissionDeniedAndSecurityExceptionSafely() {
        var dispatchCount = 0

        assertEquals(
            MorningNotificationPostResult.NOTIFICATIONS_DISABLED,
            MorningBriefingScheduler.postNotificationSafely(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                areNotificationsEnabled = { false },
                hasPostPermission = { true },
                dispatchNotify = { dispatchCount++ },
            ),
        )
        assertEquals(0, dispatchCount)

        assertEquals(
            MorningNotificationPostResult.PERMISSION_DENIED,
            MorningBriefingScheduler.postNotificationSafely(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                areNotificationsEnabled = { true },
                hasPostPermission = { false },
                dispatchNotify = { dispatchCount++ },
            ),
        )
        assertEquals(0, dispatchCount)

        assertEquals(
            MorningNotificationPostResult.SECURITY_EXCEPTION,
            MorningBriefingScheduler.postNotificationSafely(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                areNotificationsEnabled = { true },
                hasPostPermission = { true },
                dispatchNotify = { throw SecurityException("Blocked by OS") },
            ),
        )

        assertEquals(
            MorningNotificationPostResult.POSTED,
            MorningBriefingScheduler.postNotificationSafely(
                sdkInt = Build.VERSION_CODES.S,
                areNotificationsEnabled = { true },
                hasPostPermission = { false },
                dispatchNotify = { dispatchCount++ },
            ),
        )
        assertEquals(1, dispatchCount)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduler = MorningBriefingScheduler(context)
        assertFalse(scheduler.refreshIfEnabled(MorningReminderSettings(enabled = false)))
    }

    // --- 4. Voice command navigation to Voice Accuracy Lab ---

    @Test
    fun companionVoiceHandler_startVoiceAccuracyTest_setsPendingFlagHonestMessageAndClearsOnAck() = runBlocking {
        var uiVisible = false
        val handler = CompanionVoiceCommandHandler(
            isUiVisibleProvider = { uiVisible },
        )

        val respHidden = handler.handle(CompanionVoiceCommand.StartVoiceAccuracyTest)
        assertTrue(respHidden.requestOpenAccuracyLab)
        assertTrue(handler.pendingOpenVoiceAccuracyLab.value)
        assertEquals(1, handler.openVoiceAccuracyLabRequestCount.value)
        assertTrue(respHidden.spokenText.contains("request saved", ignoreCase = true))
        assertTrue(respHidden.spokenText.contains("will not start automatically", ignoreCase = true))

        // Duplicate request stays pending & increments safely
        uiVisible = true
        val respVisible = handler.handle(CompanionVoiceCommand.StartVoiceAccuracyTest)
        assertTrue(handler.pendingOpenVoiceAccuracyLab.value)
        assertEquals(2, handler.openVoiceAccuracyLabRequestCount.value)
        assertTrue(respVisible.spokenText.contains("Opening the Voice Accuracy Lab", ignoreCase = true))

        handler.acknowledgeOpenVoiceAccuracyLabRequest()
        assertFalse(handler.pendingOpenVoiceAccuracyLab.value)
    }

    // --- 5. Far-Field diagnostics (Buffer Size + Capture Startup Error) ---

    @Test
    fun farFieldTelemetry_formatsBufferSizeAccurately_andLabScreenShowsSeparateStartupError() {
        assertEquals(128, AudioCaptureTelemetry.bufferBytesToMs(bufferBytes = 4096, sampleRateHz = 16_000))
        val telemetry = AudioCaptureTelemetry(
            minBufferSizeBytes = 1280,
            configuredBufferSizeBytes = 4096,
            configuredBufferDurationMs = 128,
        )
        assertEquals("Min 1280 B • Configured 4096 B (128 ms)", telemetry.formatBufferSizeLabel())
        assertEquals("Not measured", AudioCaptureTelemetry().formatBufferSizeLabel())

        val startupError = CaptureStartupError(
            kind = CaptureStartupErrorKind.FAILED_TO_ENTER_RECORDING,
            message = "AudioRecord stayed STOPPED.",
        )
        val speechEngine = TrackingSpeechEngine(
            initialState = SpeechEngineState.READY,
            initialStartupError = startupError,
            initialTelemetry = telemetry,
        )

        composeTestRule.setContent {
            VoiceAccuracyLabScreen(
                onBack = {},
                speechRecognitionEngine = speechEngine,
                farFieldBenchmarkEngine = createTestBenchmarkEngine(),
                farFieldSettingsRepository = FarFieldSettingsRepository(InMemoryFarFieldSettingsStore()),
            )
        }
        composeTestRule.waitForIdle()

        // Opening the lab must NEVER auto-start recording
        assertEquals(0, speechEngine.startCalls)

        composeTestRule.onNodeWithTag("voice_lab_buffer_size").performScrollTo().assertIsDisplayed()
        composeTestRule.onNode(
            hasText("Min 1280 B • Configured 4096 B (128 ms)", substring = true),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("voice_lab_capture_startup_error").performScrollTo().assertIsDisplayed()
        composeTestRule.onNode(
            hasText("Failed to Enter Recording State: AudioRecord stayed STOPPED.", substring = true),
            useUnmergedTree = true,
        ).assertIsDisplayed()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val neutralNote = context.getString(R.string.voice_lab_buffer_size_note)
        assertTrue(neutralNote.contains("does not automatically improve", ignoreCase = true))
        assertNotEquals(CaptureStartupErrorKind.NONE, startupError.kind)
    }

    // --- 6. Version metadata & accurate privacy wording ---

    @Test
    fun versionMetadataAndPrivacyString_reflectPhase11_1() {
        assertEquals("2.0.1", AppConstants.WAKE_WORD_TARGET_VERSION)
        assertEquals(16, AppConstants.WAKE_WORD_TARGET_VERSION_CODE)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val privacyNote = context.getString(R.string.voice_audio_privacy_note)
        assertFalse(privacyNote.contains("zero INTERNET permission", ignoreCase = true))
        assertTrue(privacyNote.contains("Open-Meteo", ignoreCase = true))
        assertTrue(privacyNote.contains("INTERNET", ignoreCase = false))
    }

    companion object {
        private fun createTestBenchmarkEngine(): FarFieldBenchmarkEngine {
            val emptyRepo = object : com.jarvis.assistant.domain.repository.CommandRepository {
                override fun observeCommands(
                    query: String,
                    category: com.jarvis.assistant.domain.model.CommandCategory?,
                ) = kotlinx.coroutines.flow.flowOf(emptyList<com.jarvis.assistant.domain.model.CommandItem>())
                override fun observeCommandById(commandId: Long) =
                    kotlinx.coroutines.flow.flowOf<com.jarvis.assistant.domain.model.CommandItem?>(null)
                override fun observeSummary() =
                    kotlinx.coroutines.flow.flowOf(com.jarvis.assistant.domain.model.CommandSummary(0, 0, 0, 0))
                override suspend fun ensureSeeded() = Unit
                override suspend fun getCommandByIntentId(intentId: String) = null
                override suspend fun saveCommand(draft: com.jarvis.assistant.domain.model.CommandDraft) =
                    com.jarvis.assistant.domain.model.CommandOperationResult.Success(1L, "Saved")
                override suspend fun setCommandEnabled(commandId: Long, enabled: Boolean) =
                    com.jarvis.assistant.domain.model.CommandOperationResult.Success(commandId, "Updated")
                override suspend fun deleteCommand(commandId: Long) =
                    com.jarvis.assistant.domain.model.CommandOperationResult.Success(commandId, "Deleted")
            }
            return FarFieldBenchmarkEngine(
                com.jarvis.assistant.speech.integration.SpeechCommandBridge(
                    com.jarvis.assistant.domain.interpreter.CommandInterpreter(emptyRepo),
                ),
            )
        }

        private fun createMinimalPcmWav(): ByteArray {
            val sampleRate = 16000
            val numSamples = 1600
            val dataSize = numSamples * 2
            val buffer = java.nio.ByteBuffer.allocate(44 + dataSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
            buffer.putInt(36 + dataSize)
            buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
            buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
            buffer.putInt(16)
            buffer.putShort(1) // PCM
            buffer.putShort(1) // mono
            buffer.putInt(sampleRate)
            buffer.putInt(sampleRate * 2)
            buffer.putShort(2)
            buffer.putShort(16)
            buffer.put("data".toByteArray(Charsets.US_ASCII))
            buffer.putInt(dataSize)
            return buffer.array()
        }
    }
}

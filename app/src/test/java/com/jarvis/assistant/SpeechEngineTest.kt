package com.jarvis.assistant

import android.content.Context
import android.media.AudioFormat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.speech.audio.AndroidAudioCaptureController
import com.jarvis.assistant.speech.audio.AudioCaptureConfiguration
import com.jarvis.assistant.speech.audio.AudioCaptureController
import com.jarvis.assistant.speech.audio.AudioCaptureResult
import com.jarvis.assistant.speech.audio.AudioCaptureSnapshot
import com.jarvis.assistant.speech.audio.AudioRecordingState
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.engine.SpeechRecognizerSession
import com.jarvis.assistant.speech.engine.VoskRecognizerSession
import com.jarvis.assistant.speech.engine.VoskSpeechModelManager
import com.jarvis.assistant.speech.engine.VoskSpeechRecognitionEngine
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.model.RecognitionConfidence
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionError
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SpeechEngineTest {

    @Test
    fun modelManager_bundledAssetsExist_andExtractWithIntegrityValidation() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val manager = VoskSpeechModelManager(
                context = context,
                targetFolderName = "test_vosk_model_extract",
                modelFactory = { throw AssertionError("Native Model should not be instantiated during asset test") },
            )
            assertTrue("Bundled model-en-us assets must exist", manager.isAssetModelPresent())

            val result = manager.ensureExtracted()
            assertTrue("Extraction must succeed, got $result", result is ModelLoadResult.Loaded)
            val extractedDir = (result as ModelLoadResult.Loaded).model
            assertTrue(manager.validateModelDirectory(extractedDir))
            assertTrue(File(extractedDir, "uuid").readText().trim().isNotEmpty())
            assertTrue(File(extractedDir, "am/final.mdl").length() > 1_000_000L)

            // Corrupt directory should fail validation cleanly
            val corruptDir = File(context.filesDir, "corrupt_model_dir").apply { mkdirs() }
            assertFalse(manager.validateModelDirectory(corruptDir))
            corruptDir.deleteRecursively()
            extractedDir.deleteRecursively()
        }
    }

    @Test
    fun modelManager_missingAssets_reportsHonestError() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val manager = VoskSpeechModelManager(
                context = context,
                assetFolderName = "non_existent_model_assets",
                targetFolderName = "test_missing_model",
                modelFactory = { error("Should not run") },
            )
            assertFalse(manager.isAssetModelPresent())
            val res = manager.loadModel()
            assertTrue(res is ModelLoadResult.Failed)
            assertEquals(SpeechErrorCode.MODEL_ASSETS_MISSING, (res as ModelLoadResult.Failed).error.code)
        }
    }

    @Test
    fun audioConfig_andRmsCalculation_behaveHonestlyWithoutSimulation() {
        val config = AudioCaptureConfiguration()
        assertEquals(16_000, config.sampleRateHz)
        assertEquals(AudioFormat.CHANNEL_IN_MONO, config.channelConfig)
        assertEquals(AudioFormat.ENCODING_PCM_16BIT, config.audioFormat)
        assertEquals(15_000L, config.maxDurationMs)
        assertTrue(config.computeBufferSizeBytes(2048) > 2048)

        // Exact zero bytes = exact 0f RMS (no fake waveform)
        val silence = ByteArray(1024)
        assertEquals(0f, AndroidAudioCaptureController.computeNormalizedRms(silence, silence.size), 0.0f)

        // Non-silent PCM 16-bit LE signal yields > 0f
        val tone = ByteArray(1024)
        for (i in 0 until tone.size step 2) {
            val sample: Short = if ((i / 2) % 2 == 0) 8000 else -8000
            tone[i] = (sample.toInt() and 0xFF).toByte()
            tone[i + 1] = ((sample.toInt() shr 8) and 0xFF).toByte()
        }
        assertTrue(AndroidAudioCaptureController.computeNormalizedRms(tone, tone.size) > 0.1f)
    }

    @Test
    fun voskRecognizerJsonParser_preservesExactTranscriptAndWordConfidences() {
        assertEquals("open spot", VoskRecognizerSession.parsePartialJson("""{"partial":"open spot"}"""))
        val parsed = VoskRecognizerSession.parseResultJson(
            """
            {
              "result": [
                {"conf": 1.0, "end": 0.9, "start": 0.4, "word": "open"},
                {"conf": 0.8, "end": 1.5, "start": 0.9, "word": "spotify"}
              ],
              "text": "open spotify"
            }
            """.trimIndent(),
        )
        assertEquals("open spotify", parsed.text)
        assertEquals(2, parsed.words.size)
        val combined = VoskRecognizerSession.buildRecognitionResult(
            segments = listOf("open", "spotify"),
            words = parsed.words,
            durationMs = 2_400L,
            reachedMaxDuration = false,
        )
        assertEquals("open spotify", combined.transcript)
        assertEquals(0.9, combined.confidence.averageWordConfidence ?: 0.0, 0.001)
    }

    @Test
    fun engineLifecycle_handlesPermission_loadOnce_unload_listen_partial_final_cancel_andBackground() {
        runBlocking {
            val modelManager = FakeModelManager()
            val permission = FakePermissionManager(MicrophonePermissionStatus.DENIED)
            val audio = FakeAudioCaptureController()
            val sessionRef = mutableListOf<FakeRecognizerSession>()

            val engine = VoskSpeechRecognitionEngine(
                modelManager = modelManager,
                audioCaptureController = audio,
                permissionManager = permission,
                sessionFactory = { _, _ ->
                    FakeRecognizerSession(partial = "open spot", finalText = "open spotify")
                        .also { sessionRef.add(it) }
                },
                engineScope = kotlinx.coroutines.CoroutineScope(
                    kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined,
                ),
            )

            // Initially unloaded
            assertEquals(SpeechEngineState.NOT_INITIALIZED, engine.snapshot.value.engineState)
            assertFalse(engine.snapshot.value.isModelLoaded)

            // Starting without permission never enters LISTENING
            assertFalse(engine.startListening())
            assertEquals(SpeechEngineState.REQUESTING_PERMISSION, engine.snapshot.value.engineState)

            // Load model concurrently — underlying load invoked exactly once
            val first = async { engine.loadModel() }
            val second = async { engine.loadModel() }
            assertTrue(first.await() || second.await())
            assertEquals(1, modelManager.loadCalls.get())
            assertEquals(SpeechEngineState.READY, engine.snapshot.value.engineState)

            // Grant permission and run a full listening -> partial -> stop -> final session
            permission.currentStatus = MicrophonePermissionStatus.GRANTED
            assertTrue(engine.startListening())
            audio.emitRecording()
            assertEquals(SpeechEngineState.LISTENING, engine.snapshot.value.engineState)

            audio.sendChunk(ByteArray(128))
            assertEquals("open spot", engine.snapshot.value.partialTranscript)

            engine.stopListening()
            audio.finishCompleted(durationMs = 1_800L, reachedMaxDuration = false)
            assertEquals(SpeechEngineState.RESULT_AVAILABLE, engine.snapshot.value.engineState)
            assertEquals("open spotify", engine.snapshot.value.finalResult?.transcript)
            assertTrue(sessionRef.last().closed)

            // Cancellation discards partial transcript and closes session
            assertTrue(engine.startListening())
            audio.emitRecording()
            audio.sendChunk(ByteArray(64))
            engine.cancelListening()
            audio.finishCancelled()
            assertEquals(SpeechEngineState.READY, engine.snapshot.value.engineState)
            assertEquals("", engine.snapshot.value.partialTranscript)
            assertNull(engine.snapshot.value.finalResult)
            assertTrue(sessionRef.last().closed)

            // App backgrounding stops active recording immediately
            assertTrue(engine.startListening())
            audio.emitRecording()
            engine.onAppBackgrounded()
            assertTrue(audio.cancelCalled)
            audio.finishCancelled()
            assertEquals(SpeechEngineState.READY, engine.snapshot.value.engineState)

            // Unload closes native model handle
            engine.unloadModel()
            assertFalse(engine.snapshot.value.isModelLoaded)
            assertEquals(SpeechEngineState.UNLOADED, engine.snapshot.value.engineState)
            assertTrue(modelManager.unloadCalled)
        }
    }

    @Test
    fun engine_handlesEmptyRecognition_audioFailure_andDuplicateSessions() {
        runBlocking {
            val modelManager = FakeModelManager()
            val permission = FakePermissionManager(MicrophonePermissionStatus.GRANTED)
            val audio = FakeAudioCaptureController()
            val engine = VoskSpeechRecognitionEngine(
                modelManager = modelManager,
                audioCaptureController = audio,
                permissionManager = permission,
                sessionFactory = { _, _ -> FakeRecognizerSession(partial = "", finalText = "") },
            )
            assertTrue(engine.loadModel())
            assertTrue(engine.startListening())
            assertFalse("Duplicate simultaneous session must be rejected", engine.startListening())
            audio.finishCompleted(durationMs = 900L, reachedMaxDuration = true)
            assertTrue(engine.snapshot.value.finalResult?.isEmpty == true)
            assertEquals(SpeechEngineState.READY, engine.snapshot.value.engineState)

            assertTrue(engine.startListening())
            audio.finishFailed(
                SpeechRecognitionError(SpeechErrorCode.AUDIO_IN_USE, "Mic busy"),
            )
            assertEquals(SpeechEngineState.ERROR, engine.snapshot.value.engineState)
            assertEquals(SpeechErrorCode.AUDIO_IN_USE, engine.snapshot.value.lastError?.code)
        }
    }

    @Test
    fun speechCommandBridge_matchesTypedInterpreter_neverAutoExecutes_andPreservesConfirmationAndSource() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            val commandRepo = CommandRepositoryImpl(db)
            val historyRepo = ExecutionHistoryRepositoryImpl(db)
            commandRepo.ensureSeeded()
            val commands = commandRepo.observeCommands("", null).first()

            val interpreter = CommandInterpreter(commandRepo)
            val bridge = SpeechCommandBridge(interpreter)
            val executor = RecordingFakeDeviceExecutor()
            val coordinator = CommandExecutionCoordinator(
                commandRepository = commandRepo,
                deviceExecutor = executor,
                historyRepository = historyRepo,
            )

            // Same interpretation for spoken transcript and typed input
            listOf(
                "Open Spotify" to "OPEN_SPOTIFY",
                "Open YouTube" to "OPEN_YOUTUBE",
                "Lock my phone" to "LOCK_SCREEN",
                "Show the power menu" to "SHOW_POWER_MENU",
            ).forEach { (phrase, expectedIntent) ->
                val typed = interpreter.interpret(phrase, commands)
                val spoken = bridge.interpretTranscript(phrase, commands)
                assertEquals(typed::class, spoken::class)
                assertTrue(spoken is InterpretationResult.ConfirmedMatch)
                assertEquals(expectedIntent, (spoken as InterpretationResult.ConfirmedMatch).match.intentId)
            }

            // Fuzzy remains Suggestion; ambiguous remains Ambiguous
            assertTrue(bridge.interpretTranscript("Open Spotfy", commands) is InterpretationResult.Suggestion)
            assertTrue(bridge.interpretTranscript("Turn off the phone", commands) is InterpretationResult.Ambiguous)

            // Interpreting alone performs ZERO executions and writes ZERO history records
            assertEquals(0, executor.launchCalls)
            assertEquals(0, executor.globalCalls)
            assertEquals(0, historyRepo.observeCount().first())

            // Dangerous action still requires confirmation even via VOICE_FOREGROUND_TEST
            val powerResult = bridge.interpretTranscript("Show the power menu", commands)
            val unconfirmed = coordinator.execute(
                interpretation = powerResult,
                source = ExecutionSource.VOICE_FOREGROUND_TEST,
                confirmedByUser = false,
            )
            assertEquals(ControlResultStatus.CONFIRMATION_REQUIRED, unconfirmed.status)
            assertEquals(0, executor.globalCalls)

            // Confirmed manual execution logs exact VOICE_FOREGROUND_TEST source
            val spotifyResult = bridge.interpretTranscript("Open Spotify", commands)
            val executed = coordinator.execute(
                interpretation = spotifyResult,
                source = ExecutionSource.VOICE_FOREGROUND_TEST,
                confirmedByUser = false,
            )
            assertEquals(ControlResultStatus.SUCCESS, executed.status)
            val logs = historyRepo.observeHistory().first()
            assertEquals(1, logs.size)
            assertEquals(ExecutionSource.VOICE_FOREGROUND_TEST, logs.first().source)

            db.close()
        }
    }

    private class FakeModelManager : SpeechModelManager<String> {
        override val modelId = "vosk-model-small-en-us-0.15"
        private var loaded: String? = null
        val loadCalls = AtomicInteger(0)
        var unloadCalled = false

        override val isLoaded: Boolean get() = loaded != null
        override val loadedModel: String? get() = loaded
        override fun isAssetModelPresent(): Boolean = true
        override fun validateModelDirectory(directory: File): Boolean = true
        override suspend fun ensureExtracted(): ModelLoadResult<File> =
            ModelLoadResult.Loaded(File("."), ".")
        override suspend fun loadModel(): ModelLoadResult<String> {
            loadCalls.incrementAndGet()
            delay(50)
            loaded = "fake-model"
            return ModelLoadResult.Loaded("fake-model", "/fake")
        }
        override fun unloadModel() {
            unloadCalled = true
            loaded = null
        }
    }

    private class FakePermissionManager(
        var currentStatus: MicrophonePermissionStatus,
    ) : MicrophonePermissionManager {
        override fun getStatus(): MicrophonePermissionStatus = currentStatus
        override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus {
            currentStatus = if (!shouldShowRationale) {
                MicrophonePermissionStatus.PERMANENTLY_DENIED
            } else {
                MicrophonePermissionStatus.DENIED
            }
            return currentStatus
        }
        override fun openAppSettings() = Unit
    }

    private class FakeAudioCaptureController : AudioCaptureController {
        private val _snapshot = MutableStateFlow(AudioCaptureSnapshot())
        override val snapshot: StateFlow<AudioCaptureSnapshot> = _snapshot
        override var isRecording: Boolean = false
            private set
        var cancelCalled = false
        private var chunkCb: ((ByteArray, Int) -> Unit)? = null
        private var doneCb: ((AudioCaptureResult) -> Unit)? = null

        override fun startCapture(
            onAudioChunk: (ByteArray, Int) -> Unit,
            onCompleted: (AudioCaptureResult) -> Unit,
        ): Boolean {
            if (isRecording) return false
            isRecording = true
            cancelCalled = false
            chunkCb = onAudioChunk
            doneCb = onCompleted
            return true
        }

        fun emitRecording() {
            _snapshot.value = AudioCaptureSnapshot(state = AudioRecordingState.RECORDING, audioLevel = 0.4f)
        }

        fun sendChunk(data: ByteArray) {
            chunkCb?.invoke(data, data.size)
        }

        fun finishCompleted(durationMs: Long, reachedMaxDuration: Boolean) {
            isRecording = false
            _snapshot.value = AudioCaptureSnapshot(state = AudioRecordingState.IDLE, elapsedMs = durationMs)
            doneCb?.invoke(AudioCaptureResult.Completed(durationMs, reachedMaxDuration, 6, 128L))
        }

        fun finishCancelled() {
            isRecording = false
            _snapshot.value = AudioCaptureSnapshot(state = AudioRecordingState.IDLE)
            doneCb?.invoke(AudioCaptureResult.Cancelled(0L))
        }

        fun finishFailed(error: SpeechRecognitionError) {
            isRecording = false
            _snapshot.value = AudioCaptureSnapshot(state = AudioRecordingState.ERROR)
            doneCb?.invoke(AudioCaptureResult.Failed(error))
        }

        override fun stopCapture() = Unit
        override fun cancelCapture() {
            cancelCalled = true
        }
    }

    private class FakeRecognizerSession(
        private val partial: String,
        private val finalText: String,
    ) : SpeechRecognizerSession {
        var closed = false
        override fun acceptAudioChunk(data: ByteArray, length: Int): String = partial
        override fun finalizeResult(durationMs: Long, reachedMaxDuration: Boolean): SpeechRecognitionResult =
            SpeechRecognitionResult(
                transcript = finalText,
                confidence = RecognitionConfidence(averageWordConfidence = if (finalText.isBlank()) null else 0.92, wordCount = if (finalText.isBlank()) 0 else finalText.split(" ").size),
                durationMs = durationMs,
                reachedMaxDuration = reachedMaxDuration,
            )
        override fun close() {
            closed = true
        }
    }

    private class RecordingFakeDeviceExecutor : DeviceActionExecutor {
        var launchCalls = 0
        var globalCalls = 0
        override fun getCapabilities() = ControlCapabilitiesSnapshot(AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED, apiLevel = 36)
        override fun refreshCapabilities() = getCapabilities()
        override fun getAccessibilityState() = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        override fun resolveApp(targetPackageName: String?, targetAppName: String?) =
            AppResolutionResult.Resolved(InstalledAppModel("com.spotify.music", "Spotify", "spotify"))
        override fun launchApp(app: InstalledAppModel): AppLaunchOutcome {
            launchCalls += 1
            return AppLaunchOutcome(ControlResultStatus.SUCCESS, "Opened ${app.label}.")
        }
        override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
            globalCalls += 1
            return ControlResultStatus.SUCCESS to "Done"
        }
    }
}

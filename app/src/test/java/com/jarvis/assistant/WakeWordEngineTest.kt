package com.jarvis.assistant

import com.jarvis.assistant.speech.audio.AudioCaptureConfiguration
import com.jarvis.assistant.speech.audio.AudioCaptureController
import com.jarvis.assistant.speech.audio.AudioCaptureResult
import com.jarvis.assistant.speech.audio.AudioCaptureSnapshot
import com.jarvis.assistant.speech.audio.AudioOwner
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.engine.SpeechRecognizerSession
import com.jarvis.assistant.speech.engine.VoskSpeechRecognitionEngine
import com.jarvis.assistant.speech.model.SpeechErrorCode
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.wakeword.audio.WakeWordAudioController
import com.jarvis.assistant.wakeword.engine.AndroidWakeWordModelManager
import com.jarvis.assistant.wakeword.engine.OpenWakeWordDetectionEngine
import com.jarvis.assistant.wakeword.engine.WakeWordDetectorFactory
import com.jarvis.assistant.wakeword.engine.WakeWordDetectorHandle
import com.jarvis.assistant.wakeword.engine.WakeWordModelManager
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordDetectionEvent
import com.jarvis.assistant.wakeword.model.WakeWordErrorCode
import com.jarvis.assistant.wakeword.model.WakeWordState
import com.jarvis.assistant.wakeword.model.WakeWordValidationResult
import com.jarvis.assistant.wakeword.repository.WakeWordSettingsRepository
import com.jarvis.assistant.wakeword.session.WakeWordSessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the Phase 06 wake word engine architecture and bundled model integrity.
 *
 * NOTE: Runtime engine behavior tests use fake detector/model-manager adapters because live
 * `onnxruntime-android` native inference and acoustic microphone capture require an Android
 * runtime. They do NOT claim real acoustic wake word accuracy or live ONNX audio detection.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeWordEngineTest {

    @Test
    fun missingModel_reportsModelFileMissing_andBlocksStartSafely() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val modelManager = FakeWakeWordModelManager(
            present = false,
            validation = WakeWordValidationResult.Missing(
                assetPath = WakeWordConfiguration.MODEL_ASSET_PATH,
                message = "JARVIS WAKE WORD MODEL NOT INSTALLED",
            ),
        )
        val detector = FakeWakeWordDetector()
        val ownership = AudioOwnershipCoordinator()
        val engine = buildEngine(
            modelManager = modelManager,
            permissionManager = FakePermissionManager(MicrophonePermissionStatus.GRANTED),
            ownership = ownership,
            detector = detector,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
        )

        assertEquals(WakeWordState.MODEL_FILE_MISSING, engine.snapshot.value.state)
        assertFalse(engine.snapshot.value.modelFilePresent)
        assertFalse(engine.loadModel())
        assertEquals(WakeWordState.MODEL_FILE_MISSING, engine.snapshot.value.state)
        assertEquals(WakeWordErrorCode.MODEL_FILE_MISSING, engine.snapshot.value.lastError?.code)
        assertFalse(engine.startListening())
        assertEquals(0, detector.startCalls)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())
    }

    @Test
    fun invalidModelMetadata_entersErrorState_withoutCrashing() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val modelManager = FakeWakeWordModelManager(
            present = true,
            validation = WakeWordValidationResult.Invalid(
                assetPath = WakeWordConfiguration.MODEL_ASSET_PATH,
                reason = "Unexpected input tensor shape [1, 8, 96]",
            ),
        )
        val engine = buildEngine(
            modelManager = modelManager,
            permissionManager = FakePermissionManager(MicrophonePermissionStatus.GRANTED),
            ownership = AudioOwnershipCoordinator(),
            detector = FakeWakeWordDetector(),
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
        )

        assertFalse(engine.loadModel())
        assertEquals(WakeWordState.ERROR, engine.snapshot.value.state)
        assertEquals(WakeWordErrorCode.MODEL_INVALID, engine.snapshot.value.lastError?.code)
        assertFalse(engine.snapshot.value.isModelLoaded)
    }

    @Test
    fun shapeCompatibility_acceptsExpectedAndDynamicBatch_rejectsWrongRankOrDim() {
        assertTrue(
            AndroidWakeWordModelManager.isShapeCompatible(
                listOf(1L, 16L, 96L),
                WakeWordConfiguration.EXPECTED_INPUT_SHAPE,
            ),
        )
        assertTrue(
            AndroidWakeWordModelManager.isShapeCompatible(
                listOf(-1L, 16L, 96L),
                WakeWordConfiguration.EXPECTED_INPUT_SHAPE,
            ),
        )
        assertFalse(
            AndroidWakeWordModelManager.isShapeCompatible(
                listOf(1L, 12L, 96L),
                WakeWordConfiguration.EXPECTED_INPUT_SHAPE,
            ),
        )
        assertFalse(
            AndroidWakeWordModelManager.isShapeCompatible(
                listOf(1L, 2L),
                WakeWordConfiguration.EXPECTED_OUTPUT_SHAPE,
            ),
        )
    }

    @Test
    fun bundledJarvisModel_existsWithExpectedSizeAndSha256() {
        val candidates = listOf(
            java.io.File("src/main/assets/${WakeWordConfiguration.MODEL_ASSET_PATH}"),
            java.io.File("app/src/main/assets/${WakeWordConfiguration.MODEL_ASSET_PATH}"),
        )
        val modelFile = candidates.firstOrNull { it.isFile }
        assertNotNull("Expected bundled jarvis.onnx at ${WakeWordConfiguration.MODEL_PROJECT_PATH}", modelFile)
        val bytes = modelFile!!.readBytes()
        assertEquals(415_224, bytes.size)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = digest.joinToString("") { "%02X".format(it) }
        assertEquals(
            "C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4",
            hex,
        )
    }

    @Test
    fun validModel_loadStartDuplicatePrevent_andStopTransitions() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val ownership = AudioOwnershipCoordinator()
        val detector = FakeWakeWordDetector()
        val engine = buildEngine(
            modelManager = validModelManager(),
            permissionManager = FakePermissionManager(MicrophonePermissionStatus.GRANTED),
            ownership = ownership,
            detector = detector,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
        )

        assertEquals(WakeWordState.NOT_INITIALIZED, engine.snapshot.value.state)
        assertTrue(engine.loadModel())
        assertEquals(WakeWordState.READY, engine.snapshot.value.state)
        assertTrue(engine.snapshot.value.isModelLoaded)

        // Repeated loadModel() is safe no-op returning true
        assertTrue(engine.loadModel())

        // Start listening acquires mic exclusively
        assertTrue(engine.startListening())
        assertEquals(WakeWordState.LISTENING_FOREGROUND, engine.snapshot.value.state)
        assertEquals(AudioOwner.WAKE_WORD, ownership.activeOwner())
        assertEquals(1, detector.startCalls)

        // Duplicate start while listening is rejected
        assertFalse(engine.startListening())
        assertEquals(1, detector.startCalls)

        // Stop releases mic cleanly
        engine.stopListening()
        advanceUntilIdle()
        assertEquals(WakeWordState.STOPPED, engine.snapshot.value.state)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())
        assertEquals(1, detector.stopCalls)
    }

    @Test
    fun wakeDetection_releasesMicBeforeEmittingEvent_andEnforcesDebounceAndThreshold() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var now = 10_000L
        val ownership = AudioOwnershipCoordinator()
        val detector = FakeWakeWordDetector()
        val events = mutableListOf<WakeWordDetectionEvent>()
        val engine = buildEngine(
            modelManager = validModelManager(),
            permissionManager = FakePermissionManager(MicrophonePermissionStatus.GRANTED),
            ownership = ownership,
            detector = detector,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
            clockMs = { now },
        )

        val collectJob = launch(dispatcher) {
            engine.detectionEvents.collect { events.add(it) }
        }

        assertTrue(engine.loadModel())
        assertTrue(engine.startListening())

        // Score below configured threshold (0.50) must be ignored
        detector.emitDetection(0.32f)
        runCurrent()
        assertEquals(0, events.size)
        assertEquals(WakeWordState.LISTENING_FOREGROUND, engine.snapshot.value.state)

        // Real trigger above threshold releases mic, stops detector, emits event & greeting
        detector.emitDetection(0.84f)
        runCurrent()
        assertEquals(AudioOwner.NONE, ownership.activeOwner())
        assertEquals(WakeWordState.WAKE_DETECTED, engine.snapshot.value.state)
        assertTrue(engine.snapshot.value.greetingVisible)
        assertEquals(1, engine.snapshot.value.detectionCount)
        assertEquals(1, events.size)
        assertEquals("Jarvis", events.first().phrase)
        assertEquals("openWakeWord", events.first().engine)
        assertEquals(0.84f, events.first().score, 0.001f)
        assertEquals(10_000L, events.first().timestampMs)
        assertEquals(WakeWordDetectionEvent.DEFAULT_VISUAL_GREETING, events.first().visualGreeting)

        // Immediate duplicate detection within debounce window (2000 ms) must be suppressed
        assertTrue(engine.startListening())
        now = 11_000L
        detector.emitDetection(0.91f)
        runCurrent()
        assertEquals(1, events.size)
        assertEquals(WakeWordState.LISTENING_FOREGROUND, engine.snapshot.value.state)

        // Detection after debounce window elapses succeeds
        now = 12_500L
        detector.emitDetection(0.76f)
        runCurrent()
        assertEquals(2, events.size)
        assertEquals(2, engine.snapshot.value.detectionCount)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())

        collectJob.cancel()
    }

    @Test
    fun configurationValidation_clampsThresholdAndDebounce_andPersistsLocally() {
        val repo = FakeWakeWordSettingsRepository()
        val savedLow = repo.saveThreshold(0.01f)
        assertEquals(WakeWordConfiguration.MIN_THRESHOLD, savedLow.threshold, 0.001f)
        val savedHigh = repo.saveThreshold(1.50f)
        assertEquals(WakeWordConfiguration.MAX_THRESHOLD, savedHigh.threshold, 0.001f)
        val savedDebounceLow = repo.saveDebounceMs(50L)
        assertEquals(WakeWordConfiguration.MIN_DEBOUNCE_MS, savedDebounceLow.debounceMs)
        val savedDebounceHigh = repo.saveDebounceMs(60_000L)
        assertEquals(WakeWordConfiguration.MAX_DEBOUNCE_MS, savedDebounceHigh.debounceMs)

        val reset = repo.resetDefaults()
        assertEquals(WakeWordConfiguration.DEFAULT_THRESHOLD, reset.threshold, 0.001f)
        assertEquals(WakeWordConfiguration.DEFAULT_DEBOUNCE_MS, reset.debounceMs)
    }

    @Test
    fun permissionDenied_andPermanentlyDenied_blockStartWithoutTouchingMic() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val perm = FakePermissionManager(MicrophonePermissionStatus.DENIED)
        val detector = FakeWakeWordDetector()
        val ownership = AudioOwnershipCoordinator()
        val engine = buildEngine(
            modelManager = validModelManager(),
            permissionManager = perm,
            ownership = ownership,
            detector = detector,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
        )

        assertTrue(engine.loadModel())
        assertFalse(engine.startListening())
        assertEquals(WakeWordState.ERROR, engine.snapshot.value.state)
        assertEquals(WakeWordErrorCode.PERMISSION_DENIED, engine.snapshot.value.lastError?.code)
        assertEquals(0, detector.startCalls)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())

        perm.recordDenial(shouldShowRationale = false)
        engine.recordPermissionDenial(shouldShowRationale = false)
        assertEquals(WakeWordErrorCode.PERMISSION_PERMANENTLY_DENIED, engine.snapshot.value.lastError?.code)
    }

    @Test
    fun mutualExclusion_wakeWordBlocksVosk_andVoskBlocksWakeWord() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val ownership = AudioOwnershipCoordinator()
        val perm = FakePermissionManager(MicrophonePermissionStatus.GRANTED)
        val wakeDetector = FakeWakeWordDetector()

        val wakeEngine = buildEngine(
            modelManager = validModelManager(),
            permissionManager = perm,
            ownership = ownership,
            detector = wakeDetector,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
        )
        val voskCapture = FakeAudioCaptureController()
        val voskEngine = VoskSpeechRecognitionEngine(
            modelManager = FakeSpeechModelManager(),
            audioCaptureController = voskCapture,
            permissionManager = perm,
            sessionFactory = { _, _ -> FakeSpeechSession() },
            engineScope = CoroutineScope(SupervisorJob() + dispatcher),
            audioOwnershipCoordinator = ownership,
        )

        assertTrue(wakeEngine.loadModel())
        assertTrue(voskEngine.loadModel())

        // Wake word holds mic -> Vosk must fail cleanly with AUDIO_IN_USE
        assertTrue(wakeEngine.startListening())
        assertFalse(voskEngine.startListening())
        assertEquals(SpeechErrorCode.AUDIO_IN_USE, voskEngine.snapshot.value.lastError?.code)

        // Stop wake word -> Vosk acquires mic -> Wake word must fail cleanly with AUDIO_IN_USE
        wakeEngine.stopListening()
        advanceUntilIdle()
        assertEquals(AudioOwner.NONE, ownership.activeOwner())

        assertTrue(voskEngine.startListening())
        assertEquals(AudioOwner.VOSK_STT, ownership.activeOwner())
        assertFalse(wakeEngine.startListening())
        assertEquals(WakeWordErrorCode.AUDIO_IN_USE, wakeEngine.snapshot.value.lastError?.code)

        // Cancel Vosk -> ownership released cleanly
        voskEngine.cancelListening()
        assertEquals(AudioOwner.NONE, ownership.activeOwner())
    }

    @Test
    fun backgroundStop_unload_reset_andDetectorError_releaseResourcesCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ownership = AudioOwnershipCoordinator()
        val detector = FakeWakeWordDetector()
        val engine = buildEngine(
            modelManager = validModelManager(),
            permissionManager = FakePermissionManager(MicrophonePermissionStatus.GRANTED),
            ownership = ownership,
            detector = detector,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            ioDispatcher = dispatcher,
        )

        val loaded = engine.loadModel()
        assertTrue(loaded)
        assertTrue(engine.startListening())
        assertEquals(AudioOwner.WAKE_WORD, ownership.activeOwner())

        // App backgrounding stops listener and releases mic
        engine.onAppBackgrounded()
        advanceUntilIdle()
        assertEquals(WakeWordState.STOPPED, engine.snapshot.value.state)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())

        // Detector start failure releases mic and enters ERROR
        detector.throwOnStart = IllegalStateException("AudioRecord busy")
        assertFalse(engine.startListening())
        assertEquals(WakeWordState.ERROR, engine.snapshot.value.state)
        assertEquals(WakeWordErrorCode.RUNTIME_ERROR, engine.snapshot.value.lastError?.code)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())

        // Reset clears error & detection stats
        detector.throwOnStart = null
        engine.resetTest()
        assertEquals(WakeWordState.READY, engine.snapshot.value.state)
        assertNull(engine.snapshot.value.lastError)
        assertEquals(0, engine.snapshot.value.detectionCount)
        assertFalse(engine.snapshot.value.greetingVisible)

        // Unload releases detector handle cleanly
        val coordinator = WakeWordSessionCoordinator(engine)
        coordinator.release()
        assertEquals(1, detector.releaseCalls)
        assertFalse(engine.snapshot.value.isModelLoaded)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())
        assertNotNull(engine.snapshot.value.config)
    }

    private fun validModelManager() = FakeWakeWordModelManager(
        present = true,
        validation = WakeWordValidationResult.Valid(
            assetPath = WakeWordConfiguration.MODEL_ASSET_PATH,
            byteSize = 405_000L,
            inputShape = listOf(1L, 16L, 96L),
            outputShape = listOf(1L, 1L),
        ),
    )

    private fun buildEngine(
        modelManager: WakeWordModelManager,
        permissionManager: MicrophonePermissionManager,
        ownership: AudioOwnershipCoordinator,
        detector: FakeWakeWordDetector,
        scope: CoroutineScope,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
        clockMs: () -> Long = { System.currentTimeMillis() },
    ) = OpenWakeWordDetectionEngine(
        modelManager = modelManager,
        audioController = WakeWordAudioController(permissionManager, ownership),
        settingsRepository = FakeWakeWordSettingsRepository(),
        detectorFactory = WakeWordDetectorFactory { detector },
        ioDispatcher = ioDispatcher,
        engineScope = scope,
        clockMs = clockMs,
    )

    private class FakeWakeWordModelManager(
        private val present: Boolean,
        private val validation: WakeWordValidationResult,
    ) : WakeWordModelManager {
        override fun isModelFilePresent(assetPath: String): Boolean = present
        override fun validateModel(assetPath: String): WakeWordValidationResult = validation
    }

    private class FakeWakeWordDetector : WakeWordDetectorHandle {
        var startCalls = 0
        var stopCalls = 0
        var releaseCalls = 0
        var throwOnStart: Throwable? = null
        private var callback: ((Float) -> Unit)? = null

        override fun start(onDetected: (score: Float) -> Unit) {
            throwOnStart?.let { throw it }
            startCalls++
            callback = onDetected
        }

        fun emitDetection(score: Float) {
            callback?.invoke(score)
        }

        override fun stop() {
            stopCalls++
        }

        override fun release() {
            releaseCalls++
            callback = null
        }
    }

    private class FakeWakeWordSettingsRepository : WakeWordSettingsRepository {
        private var config = WakeWordConfiguration()
        override fun loadConfiguration(): WakeWordConfiguration = config
        override fun saveThreshold(threshold: Float): WakeWordConfiguration {
            config = config.copy(threshold = WakeWordConfiguration.clampThreshold(threshold))
            return config
        }
        override fun saveDebounceMs(debounceMs: Long): WakeWordConfiguration {
            config = config.copy(debounceMs = WakeWordConfiguration.clampDebounceMs(debounceMs))
            return config
        }
        override fun resetDefaults(): WakeWordConfiguration {
            config = WakeWordConfiguration()
            return config
        }
    }

    private class FakePermissionManager(
        var currentStatus: MicrophonePermissionStatus,
    ) : MicrophonePermissionManager {
        override fun getStatus(): MicrophonePermissionStatus = currentStatus
        override fun isGranted(): Boolean = currentStatus == MicrophonePermissionStatus.GRANTED
        override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus {
            currentStatus = if (shouldShowRationale) {
                MicrophonePermissionStatus.DENIED
            } else {
                MicrophonePermissionStatus.PERMANENTLY_DENIED
            }
            return currentStatus
        }
        override fun openAppSettings() = Unit
    }

    private class FakeSpeechModelManager : SpeechModelManager<String> {
        override val modelId: String = "fake-vosk"
        override val isLoaded: Boolean get() = loadedModel != null
        override var loadedModel: String? = null
        override fun isAssetModelPresent(): Boolean = true
        override fun validateModelDirectory(directory: java.io.File): Boolean = true
        override suspend fun ensureExtracted(): ModelLoadResult<java.io.File> =
            ModelLoadResult.Loaded(java.io.File("fake-vosk"), "fake-vosk")
        override suspend fun loadModel(): ModelLoadResult<String> {
            loadedModel = "ready"
            return ModelLoadResult.Loaded("ready", "fake-vosk")
        }
        override fun unloadModel() {
            loadedModel = null
        }
    }

    private class FakeSpeechSession : SpeechRecognizerSession {
        override fun acceptAudioChunk(data: ByteArray, length: Int): String = ""
        override fun finalizeResult(durationMs: Long, reachedMaxDuration: Boolean): SpeechRecognitionResult =
            SpeechRecognitionResult(transcript = "", durationMs = durationMs, reachedMaxDuration = reachedMaxDuration)
        override fun close() = Unit
    }

    private class FakeAudioCaptureController : AudioCaptureController {
        override val snapshot: StateFlow<AudioCaptureSnapshot> = MutableStateFlow(AudioCaptureSnapshot())
        override var isRecording: Boolean = false
        private var completion: ((AudioCaptureResult) -> Unit)? = null

        override fun startCapture(
            onAudioChunk: (data: ByteArray, length: Int) -> Unit,
            onCompleted: (AudioCaptureResult) -> Unit,
        ): Boolean {
            isRecording = true
            completion = onCompleted
            return true
        }

        override fun stopCapture() {
            isRecording = false
            completion?.invoke(
                AudioCaptureResult.Completed(
                    durationMs = 1_000L,
                    reachedMaxDuration = false,
                    audioSourceUsed = AudioCaptureConfiguration().preferredAudioSource,
                    totalBytesRead = 16_000L,
                ),
            )
        }

        override fun cancelCapture() {
            isRecording = false
            completion?.invoke(AudioCaptureResult.Cancelled(500L))
        }
    }
}

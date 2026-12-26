package com.jarvis.assistant

import android.media.MediaRecorder
import com.jarvis.assistant.speech.audio.AudioOwner
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.wakeword.audio.WakeWordAudioController
import com.jarvis.assistant.wakeword.diagnostic.AudioInputMetrics
import com.jarvis.assistant.wakeword.diagnostic.InstrumentedOpenWakeWordDetector
import com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode
import com.jarvis.assistant.wakeword.diagnostic.PcmFrameAccumulator
import com.jarvis.assistant.wakeword.diagnostic.WakeWordAudioSourceOption
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticReportFormatter
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticStage
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticTracker
import com.jarvis.assistant.wakeword.diagnostic.WakeWordPipelineProcessor
import com.jarvis.assistant.wakeword.diagnostic.WakeWordWarmUpStage
import com.jarvis.assistant.wakeword.engine.OpenWakeWordDetectionEngine
import com.jarvis.assistant.wakeword.engine.WakeWordDetectorFactory
import com.jarvis.assistant.wakeword.engine.WakeWordDetectorHandle
import com.jarvis.assistant.wakeword.engine.WakeWordModelManager
import com.jarvis.assistant.wakeword.model.WakeWordConfiguration
import com.jarvis.assistant.wakeword.model.WakeWordState
import com.jarvis.assistant.wakeword.model.WakeWordValidationResult
import com.jarvis.assistant.wakeword.repository.WakeWordSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WakeWordDiagnosticTest {

    @Test
    fun partialAudioReads_accumulateIntoExact1280SampleFrames_withoutDroppingDuringCapture() {
        val accumulator = PcmFrameAccumulator(1280)

        val first = ShortArray(300) { it.toShort() }
        val second = ShortArray(500) { (300 + it).toShort() }
        val third = ShortArray(480) { (800 + it).toShort() }

        assertTrue(accumulator.append(first, first.size).isEmpty())
        assertEquals(300, accumulator.bufferedSampleCount())
        assertTrue(accumulator.append(second, second.size).isEmpty())
        assertEquals(800, accumulator.bufferedSampleCount())

        val frames = accumulator.append(third, third.size)
        assertEquals(1, frames.size)
        assertEquals(1280, frames[0].size)
        assertEquals(0.toShort(), frames[0][0])
        assertEquals(1279.toShort(), frames[0][1279])
        assertEquals(0, accumulator.bufferedSampleCount())
        assertEquals(3L, accumulator.partialReadCount)
        assertEquals(1280L, accumulator.totalSamplesReceived)
        assertEquals(1L, accumulator.completeFramesEmitted)
        assertEquals(0L, accumulator.discardedTrailingSamples)

        assertTrue(accumulator.append(ShortArray(200) { 10 }, 200).isEmpty())
        assertEquals(200, accumulator.flushTrailingOnStop())
        assertEquals(200L, accumulator.discardedTrailingSamples)
    }

    @Test
    fun rmsAndPeak_returnExactZeroForSilence_andPositiveForSignal() {
        val silent = PcmFrameAccumulator.computeRmsAndPeak(ShortArray(1280))
        assertEquals(0f, silent.first, 0.00001f)
        assertEquals(0f, silent.second, 0.00001f)

        val signal = ShortArray(1280) { if (it % 2 == 0) 16384 else -16384 }
        val stats = PcmFrameAccumulator.computeRmsAndPeak(signal)
        assertEquals(0.5f, stats.first, 0.001f)
        assertEquals(0.5f, stats.second, 0.001f)
    }

    @Test
    fun melFrameExtraction_allEightFramesPreserved_inChronologicalOrder_withScaleOffset() {
        val melShape = longArrayOf(1L, 1L, 8L, 32L)
        val raw = FloatArray(1 * 1 * 8 * 32) { idx ->
            val frame = idx / 32
            val bin = idx % 32
            frame * 10f + bin // (mel / 10f) + 2f == frame + 2f + bin/10f
        }

        val allFrames = WakeWordPipelineProcessor.extractMelFrames(
            flatData = raw,
            shape = melShape,
            mode = MelExtractionMode.ALL_TIME_FRAMES,
        )

        assertEquals(8, allFrames.size)
        for (t in 0 until 8) {
            assertEquals(32, allFrames[t].size)
            assertEquals(t + 2f, allFrames[t][0], 0.0001f)
            assertEquals(t + 2f + 3.1f, allFrames[t][31], 0.0001f)
        }
    }

    @Test
    fun melFrameExtraction_legacySingleFrameComparison_dropsSevenFrames() {
        val melShape = longArrayOf(1L, 1L, 8L, 32L)
        val raw = FloatArray(1 * 1 * 8 * 32) { idx ->
            (idx / 32) * 10f
        }

        val aarFrames = WakeWordPipelineProcessor.extractMelFrames(
            flatData = raw,
            shape = melShape,
            mode = MelExtractionMode.OPENWAKEWORD_AAR_SINGLE_FRAME,
        )

        assertEquals(1, aarFrames.size)
        assertEquals(9f, aarFrames[0][0], 0.0001f)
    }

    @Test
    fun melWindow_uses480ContextPlus1280Fresh_totalling1760WithoutDuplication() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val capturedWindows = mutableListOf<FloatArray>()
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melRunner = { window ->
                capturedWindows.add(window.copyOf())
                List(8) { FloatArray(32) { 2f } } to listOf(1L, 1L, 8L, 32L)
            },
            embeddingRunner = { _ -> FloatArray(96) to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.01f to listOf(1L, 1L) },
        )

        val chunk1 = ShortArray(1280) { it.toShort() }
        val chunk2 = ShortArray(1280) { (1280 + it).toShort() }
        val chunk3 = ShortArray(1280) { (2560 + it).toShort() }

        // Chunk 1 alone has only 1280 samples (< 1760), so no mel call yet.
        assertEquals(0, processor.processFrame(chunk1).melFramesAdded)
        assertTrue(capturedWindows.isEmpty())

        // Chunk 2 produces window [800..2559] = 480 context + 1280 fresh.
        processor.processFrame(chunk2)
        assertEquals(1, capturedWindows.size)
        assertEquals(1760, capturedWindows[0].size)
        assertEquals(800f, capturedWindows[0][0], 0.001f)
        assertEquals(1279f, capturedWindows[0][479], 0.001f)
        assertEquals(1280f, capturedWindows[0][480], 0.001f)
        assertEquals(2559f, capturedWindows[0][1759], 0.001f)

        // Chunk 3 produces window [2080..3839], advancing by strictly 1280 fresh samples.
        processor.processFrame(chunk3)
        assertEquals(2, capturedWindows.size)
        assertEquals(2080f, capturedWindows[1][0], 0.001f)
        assertEquals(2559f, capturedWindows[1][479], 0.001f)
        assertEquals(2560f, capturedWindows[1][480], 0.001f)
        assertEquals(3839f, capturedWindows[1][1759], 0.001f)
    }

    @Test
    fun circularBufferWrapAround_preservesExactChronologicalOrder() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melRunner = { _ -> List(8) { FloatArray(32) } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.01f to listOf(1L, 1L) },
        )

        // RAW_BUFFER_CAPACITY is 160_000 (125 chunks of 1280). Push 127 chunks to force wrap-around.
        for (chunkIdx in 0 until 127) {
            val frame = ShortArray(1280) { i -> ((chunkIdx * 100 + (i % 100)) % 30000).toShort() }
            processor.processFrame(frame)
        }

        val last1760 = processor.getLastNSamples(1760)
        assertEquals(1760, last1760.size)
        // Last 1280 samples come from chunkIdx = 126
        val expectedStartOfFresh = ((126 * 100) % 30000).toFloat()
        assertEquals(expectedStartOfFresh, last1760[480], 0.001f)
        // First 480 context samples come from tail of chunkIdx = 125 (starting at i = 800)
        val expectedStartOfContext = ((125 * 100 + (800 % 100)) % 30000).toFloat()
        assertEquals(expectedStartOfContext, last1760[0], 0.001f)
    }

    @Test
    fun pcmSampleScale_preservesInt16Range_withoutDividingBy32768() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val capturedWindows = mutableListOf<FloatArray>()
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melRunner = { window ->
                capturedWindows.add(window.copyOf())
                List(8) { FloatArray(32) } to listOf(1L, 1L, 8L, 32L)
            },
            embeddingRunner = { _ -> FloatArray(96) to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.01f to listOf(1L, 1L) },
        )

        processor.processFrame(ShortArray(1280) { 0 })
        val extremeChunk = ShortArray(1280) { idx ->
            when (idx) {
                0 -> Short.MAX_VALUE
                1 -> Short.MIN_VALUE
                2 -> 1024
                else -> -512
            }
        }
        processor.processFrame(extremeChunk)

        assertEquals(1, capturedWindows.size)
        assertEquals(32767f, capturedWindows[0][480], 0.0001f)
        assertEquals(-32768f, capturedWindows[0][481], 0.0001f)
        assertEquals(1024f, capturedWindows[0][482], 0.0001f)
        assertEquals(-512f, capturedWindows[0][483], 0.0001f)
    }

    @Test
    fun embeddingCadence_usesExact76MelFrames_andRunsStrictlyOncePer1280Chunk() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val capturedMelSizes = mutableListOf<Int>()
        var melSeq = 0
        val capturedFirstMelValues = mutableListOf<Float>()

        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melExtractionMode = MelExtractionMode.ALL_TIME_FRAMES,
            melRunner = { _ ->
                val frames = List(8) {
                    val v = (melSeq++).toFloat()
                    FloatArray(32) { v }
                }
                frames to listOf(1L, 1L, 8L, 32L)
            },
            embeddingRunner = { mel76x32 ->
                capturedMelSizes.add(mel76x32.size)
                capturedFirstMelValues.add(mel76x32[0])
                FloatArray(96) { 0.1f } to listOf(1L, 1L, 1L, 96L)
            },
            classifierRunner = { _ -> 0.01f to listOf(1L, 1L) },
        )

        // Chunks 1..10: max 72 mel frames -> 0 embeddings
        repeat(10) {
            val outcome = processor.processFrame(ShortArray(1280))
            assertFalse(outcome.embeddingComputed)
        }
        assertEquals(0, capturedMelSizes.size)

        // Chunk 11: 80 mel frames -> strictly 1 embedding (NOT 8!) using frames [4..79]
        val outcome11 = processor.processFrame(ShortArray(1280))
        assertTrue(outcome11.embeddingComputed)
        assertEquals(1, capturedMelSizes.size)
        assertEquals(76 * 32, capturedMelSizes[0])
        assertEquals(4f, capturedFirstMelValues[0], 0.0001f)

        // Chunk 12: 88 mel frames -> strictly 1 more embedding using frames [12..87]
        val outcome12 = processor.processFrame(ShortArray(1280))
        assertTrue(outcome12.embeddingComputed)
        assertEquals(2, capturedMelSizes.size)
        assertEquals(12f, capturedFirstMelValues[1], 0.0001f)
    }

    @Test
    fun buffersStartEmpty_noSyntheticOneMel_orZeroEmbeddingHistory() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melRunner = { _ -> List(8) { FloatArray(32) { 2f } } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) { 0.5f } to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.01f to listOf(1L, 1L) },
        )

        assertEquals(0, processor.bufferedMelFrameCount())
        assertEquals(0, processor.bufferedEmbeddingCount())
        assertEquals(WakeWordWarmUpStage.WARMING_UP_MEL, processor.warmUpStage)
        assertEquals(0, tracker.current().warmUp.melFramesBuffered)
        assertEquals(0, tracker.current().warmUp.embeddingFramesBuffered)
    }

    @Test
    fun warmUp_blocksClassifierUntil76RealMelAnd16RealEmbeddings_thenTransitionsToReady() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        var classifierCalls = 0
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melRunner = { _ -> List(8) { FloatArray(32) { 2f } } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) { 0.1f } to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ ->
                classifierCalls++
                0.02f to listOf(1L, 1L)
            },
        )

        // Chunks 1..10: WARMING_UP_MEL (0..72 frames)
        repeat(10) {
            val out = processor.processFrame(ShortArray(1280))
            assertEquals(WakeWordWarmUpStage.WARMING_UP_MEL, out.warmUpStage)
            assertNull(out.rawScore)
        }
        assertEquals(0, classifierCalls)

        // Chunks 11..25: WARMING_UP_EMBEDDING (1..15 real embeddings)
        for (expectedEmb in 1..15) {
            val out = processor.processFrame(ShortArray(1280))
            assertEquals(WakeWordWarmUpStage.WARMING_UP_EMBEDDING, out.warmUpStage)
            assertEquals(expectedEmb, out.embeddingFramesBuffered)
            assertNull(out.rawScore)
        }
        assertEquals(0, classifierCalls)

        // Chunk 26: 16th real embedding -> CLASSIFIER_READY & first classifier inference
        val readyOutcome = processor.processFrame(ShortArray(1280))
        assertEquals(WakeWordWarmUpStage.CLASSIFIER_READY, readyOutcome.warmUpStage)
        assertEquals(16, readyOutcome.embeddingFramesBuffered)
        assertEquals(1, classifierCalls)
        assertEquals(0.02f, readyOutcome.rawScore!!, 0.0001f)
    }

    @Test
    fun silenceWarmUp_cannotTriggerCallback_evenIfClassifierWouldScoreHigh() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            threshold = 0.50f,
            melRunner = { _ -> List(8) { FloatArray(32) { 2f } } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) { 0f } to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.99f to listOf(1L, 1L) },
        )

        // All 25 warm-up chunks MUST return null rawScore and triggeredThreshold = false.
        repeat(25) {
            val out = processor.processFrame(ShortArray(1280))
            assertNull(out.rawScore)
            assertFalse(out.triggeredThreshold)
        }
        assertEquals(0L, tracker.current().scoreStats.inferenceCount)
        assertEquals(0, tracker.current().detectionCount)
    }

    @Test
    fun rawClassifierScores_exposeBelowThreshold_andTrackFullDistribution() {
        var now = 1_000L
        val tracker = WakeWordDiagnosticTracker(clockMs = { now }, minEmitIntervalMs = 0L)
        val emittedRaw = mutableListOf<Float>()
        val scores = ArrayDeque(listOf(0.01f, 0.08f, 0.19f, 0.26f, 0.38f, 0.499f, 0.50f))

        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melExtractionMode = MelExtractionMode.ALL_TIME_FRAMES,
            threshold = 0.50f,
            melRunner = { _ -> List(8) { FloatArray(32) { 1f } } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) { 0.1f } to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> scores.removeFirst() to listOf(1L, 1L) },
            onRawScore = { emittedRaw.add(it) },
        )

        warmUpPipeline(processor)

        val outcomes = (1..7).map {
            now += 1_000L
            processor.processFrame(ShortArray(1280))
        }

        assertEquals(listOf(0.01f, 0.08f, 0.19f, 0.26f, 0.38f, 0.499f, 0.50f), emittedRaw)
        assertFalse(outcomes[5].triggeredThreshold)
        assertTrue(outcomes[6].triggeredThreshold)

        val stats = tracker.current().scoreStats
        assertEquals(7L, stats.inferenceCount)
        assertEquals(1L, stats.countLt005)
        assertEquals(1L, stats.count005To015)
        assertEquals(1L, stats.count015To025)
        assertEquals(4L, stats.countGe025)
        assertEquals(3L, stats.countGe035)
        assertEquals(1L, stats.countGe050)
        assertTrue(stats.classifierActiveDurationMs >= 6_000L)
        assertEquals(0, tracker.current().detectionCount)
    }

    @Test
    fun productionThresholdRemains050_andDebounceRemains2000ms() {
        val defaults = WakeWordConfiguration()
        assertEquals(0.50f, defaults.threshold, 0.0001f)
        assertEquals(2_000L, defaults.debounceMs)

        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        assertEquals(0.50f, tracker.current().productionThreshold, 0.0001f)
        assertEquals(2_000L, tracker.current().debounceMs)
        assertEquals(MelExtractionMode.ALL_TIME_FRAMES, tracker.current().melExtractionMode)
    }

    @Test
    fun observationOnlyMode_suppressesThresholdTrigger_andEngineDetectionEvents() = runTest {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        tracker.setObservationOnlyMode(true)
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            threshold = 0.50f,
            observationOnlyMode = true,
            melRunner = { _ -> List(8) { FloatArray(32) { 1f } } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) { 0.1f } to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.92f to listOf(1L, 1L) },
        )

        warmUpPipeline(processor)
        val outcome = processor.processFrame(ShortArray(1280))
        assertEquals(0.92f, outcome.rawScore!!, 0.0001f)
        assertFalse(outcome.triggeredThreshold)
        assertEquals(1L, tracker.current().scoreStats.countGe050)
        assertEquals(0, tracker.current().detectionCount)

        // Engine-level guard also prevents greeting / stop / WAKE_DETECTED transition.
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engineJob = SupervisorJob()
        val ownership = AudioOwnershipCoordinator()
        val engine = OpenWakeWordDetectionEngine(
            modelManager = ValidModelManager(),
            audioController = WakeWordAudioController(GrantedMicPermission(), ownership),
            settingsRepository = InMemorySettingsRepo(),
            detectorFactory = SimpleDetectorFactory(),
            ioDispatcher = dispatcher,
            engineScope = CoroutineScope(engineJob + dispatcher),
            diagnosticTracker = tracker,
        )
        assertTrue(engine.loadModel())
        assertTrue(engine.startListening())
        engine.handleRawDetection(0.95f)
        assertEquals(WakeWordState.LISTENING_FOREGROUND, engine.snapshot.value.state)
        assertFalse(engine.snapshot.value.greetingVisible)
        assertEquals(0, engine.snapshot.value.detectionCount)
        assertEquals(AudioOwner.WAKE_WORD, ownership.activeOwner())
        engine.stopListening()
        engineJob.cancel()
    }

    @Test
    fun normalMode_preservesActualDetectorCallback_whenScoreMeetsThreshold() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engineJob = SupervisorJob()
        val ownership = AudioOwnershipCoordinator()
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        var now = 5_000L
        val engine = OpenWakeWordDetectionEngine(
            modelManager = ValidModelManager(),
            audioController = WakeWordAudioController(GrantedMicPermission(), ownership),
            settingsRepository = InMemorySettingsRepo(),
            detectorFactory = SimpleDetectorFactory(),
            ioDispatcher = dispatcher,
            engineScope = CoroutineScope(engineJob + dispatcher),
            clockMs = { now },
            diagnosticTracker = tracker,
        )

        assertTrue(engine.loadModel())
        assertTrue(engine.startListening())
        engine.handleRawDetection(0.49f)
        assertEquals(WakeWordState.LISTENING_FOREGROUND, engine.snapshot.value.state)

        now += 100L
        engine.handleRawDetection(0.55f)
        advanceUntilIdle()
        assertEquals(WakeWordState.WAKE_DETECTED, engine.snapshot.value.state)
        assertTrue(engine.snapshot.value.greetingVisible)
        assertEquals(1, engine.snapshot.value.detectionCount)
        assertEquals(1, tracker.current().detectionCount)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())
        engineJob.cancel()
    }

    @Test
    fun resetBuffers_clearsHistoryAndReturnsToWarmingUpMel() {
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val processor = WakeWordPipelineProcessor(
            tracker = tracker,
            melRunner = { _ -> List(8) { FloatArray(32) { 1f } } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) { 0.1f } to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.05f to listOf(1L, 1L) },
        )
        warmUpPipeline(processor)
        assertEquals(WakeWordWarmUpStage.CLASSIFIER_READY, processor.processFrame(ShortArray(1280)).warmUpStage)

        processor.resetBuffers()
        assertEquals(0, processor.bufferedMelFrameCount())
        assertEquals(0, processor.bufferedEmbeddingCount())
        assertEquals(WakeWordWarmUpStage.WARMING_UP_MEL, processor.warmUpStage)
        assertEquals(WakeWordWarmUpStage.WARMING_UP_MEL, tracker.current().warmUp.stage)
    }

    @Test
    fun audioSourceSelection_clearsStaleActiveSource_andReleasesPreviousDetector() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val ownership = AudioOwnershipCoordinator()
        val tracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val createdSources = mutableListOf<WakeWordAudioSourceOption>()
        val createdDetectors = mutableListOf<TrackingDetector>()

        val factory = object : WakeWordDetectorFactory {
            override fun create(config: WakeWordConfiguration): WakeWordDetectorHandle =
                create(config, WakeWordAudioSourceOption.VOICE_RECOGNITION, MelExtractionMode.ALL_TIME_FRAMES)

            override fun create(
                config: WakeWordConfiguration,
                audioSourceOption: WakeWordAudioSourceOption,
                melExtractionMode: MelExtractionMode,
            ): WakeWordDetectorHandle {
                createdSources.add(audioSourceOption)
                return TrackingDetector().also { createdDetectors.add(it) }
            }
        }

        val engine = OpenWakeWordDetectionEngine(
            modelManager = ValidModelManager(),
            audioController = WakeWordAudioController(GrantedMicPermission(), ownership),
            settingsRepository = InMemorySettingsRepo(),
            detectorFactory = factory,
            ioDispatcher = dispatcher,
            engineScope = CoroutineScope(SupervisorJob() + dispatcher),
            diagnosticTracker = tracker,
        )

        assertTrue(engine.loadModel())
        assertTrue(engine.startListening())
        tracker.recordAudioInit(
            initialized = true,
            recordingStateLabel = "RECORDSTATE_RECORDING",
            audioSourceLabel = "VOICE_RECOGNITION (6)",
            requestedSourceLabel = "VOICE_RECOGNITION",
            bufferSizeBytes = 5_120,
        )

        engine.setDiagnosticAudioSource(WakeWordAudioSourceOption.MIC)
        advanceUntilIdle()
        assertEquals(listOf(WakeWordAudioSourceOption.VOICE_RECOGNITION, WakeWordAudioSourceOption.MIC), createdSources)
        assertEquals(1, createdDetectors[0].stopCalls)
        assertEquals(1, createdDetectors[0].releaseCalls)
        assertEquals(AudioOwner.NONE, ownership.activeOwner())
        assertEquals(WakeWordState.READY, engine.snapshot.value.state)
        assertEquals(WakeWordAudioSourceOption.MIC, engine.diagnosticSnapshot.value.selectedAudioSource)
        assertNull(engine.diagnosticSnapshot.value.audioMetrics.audioSourceLabel)
        assertNull(engine.diagnosticSnapshot.value.audioMetrics.requestedSourceLabel)
    }

    @Test
    fun stageErrors_forMelEmbeddingClassifier_areRecordedExplicitlyAfterRealWarmUp() {
        // MEL failure on chunk 2
        val melTracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val melProcessor = WakeWordPipelineProcessor(
            tracker = melTracker,
            melRunner = { _ -> throw IllegalStateException("Mel boom") },
            embeddingRunner = { _ -> FloatArray(96) to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> 0.1f to listOf(1L, 1L) },
        )
        melProcessor.processFrame(ShortArray(1280))
        melProcessor.processFrame(ShortArray(1280))
        assertEquals(1L, melTracker.current().melStage.failures)
        assertEquals(WakeWordDiagnosticStage.MEL, melTracker.current().lastErrorStage)
        assertTrue(melTracker.current().melStage.lastError!!.contains("Mel boom"))

        // EMBEDDING failure on chunk 11 (once 76 real mel frames exist)
        val embTracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val embProcessor = WakeWordPipelineProcessor(
            tracker = embTracker,
            melRunner = { _ -> List(8) { FloatArray(32) } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> throw IllegalArgumentException("Embedding shape bad") },
            classifierRunner = { _ -> 0.1f to listOf(1L, 1L) },
        )
        repeat(11) { embProcessor.processFrame(ShortArray(1280)) }
        assertEquals(1L, embTracker.current().embeddingStage.failures)
        assertEquals(WakeWordDiagnosticStage.EMBEDDING, embTracker.current().lastErrorStage)
        assertTrue(embTracker.current().embeddingStage.lastError!!.contains("Embedding shape bad"))

        // CLASSIFIER non-finite score failure on chunk 26 (once 16 real embeddings exist)
        val clsTracker = WakeWordDiagnosticTracker(minEmitIntervalMs = 0L)
        val clsProcessor = WakeWordPipelineProcessor(
            tracker = clsTracker,
            melRunner = { _ -> List(8) { FloatArray(32) } to listOf(1L, 1L, 8L, 32L) },
            embeddingRunner = { _ -> FloatArray(96) to listOf(1L, 1L, 1L, 96L) },
            classifierRunner = { _ -> Float.NaN to listOf(1L, 1L) },
        )
        repeat(26) { clsProcessor.processFrame(ShortArray(1280)) }
        assertEquals(1L, clsTracker.current().classifierStage.failures)
        assertEquals(WakeWordDiagnosticStage.CLASSIFIER, clsTracker.current().lastErrorStage)
        assertTrue(clsTracker.current().classifierStage.lastError!!.contains("non-finite"))
    }

    @Test
    fun describeAndroidSource_mapsOsReportedSourceCodesAccurately() {
        assertEquals("VOICE_RECOGNITION (${MediaRecorder.AudioSource.VOICE_RECOGNITION})", WakeWordAudioSourceOption.describeAndroidSource(MediaRecorder.AudioSource.VOICE_RECOGNITION))
        assertEquals("MIC (${MediaRecorder.AudioSource.MIC})", WakeWordAudioSourceOption.describeAndroidSource(MediaRecorder.AudioSource.MIC))
        assertEquals("DEFAULT (${MediaRecorder.AudioSource.DEFAULT})", WakeWordAudioSourceOption.describeAndroidSource(MediaRecorder.AudioSource.DEFAULT))
        assertEquals("UNPROCESSED (${MediaRecorder.AudioSource.UNPROCESSED})", WakeWordAudioSourceOption.describeAndroidSource(MediaRecorder.AudioSource.UNPROCESSED))
        assertEquals("SOURCE_99", WakeWordAudioSourceOption.describeAndroidSource(99))
    }

    @Test
    fun diagnosticReport_formatsAllNewFields_andUsesNAForUnavailableMetrics() {
        val tracker = WakeWordDiagnosticTracker(
            deviceName = "Vivo V2507",
            androidVersion = "Android 16 (API 36)",
            minEmitIntervalMs = 0L,
        )
        tracker.setObservationOnlyMode(true)
        tracker.recordModelValidated(
            byteSize = 415_224L,
            sha256 = "C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4",
            inputName = "onnx::Flatten_0",
            inputShape = listOf(1L, 16L, 96L),
            outputName = "39",
            outputShape = listOf(1L, 1L),
            onnxInitialized = true,
        )
        val report = WakeWordDiagnosticReportFormatter.format(
            snapshot = tracker.current(),
            permissionStatus = MicrophonePermissionStatus.GRANTED,
        )
        assertTrue(report.contains("Vivo V2507"))
        assertTrue(report.contains("415224 bytes"))
        assertTrue(report.contains("C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4"))
        assertTrue(report.contains("onnx::Flatten_0 [1, 16, 96]"))
        assertTrue(report.contains("Observation-Only Mode: true"))
        assertTrue(report.contains("Warm-Up Stage: IDLE"))
        assertTrue(report.contains("int16->float32 [-32768..32767] (no /32768)"))
        assertTrue(report.contains("Chunk / Overlap / Mel Window: 1280 / 480 / 1760 samples"))
        assertTrue(report.contains("Distribution <0.05 / 0.05-0.15 / 0.15-0.25:"))
        assertTrue(report.contains("Latest Raw Score: N/A"))
        assertTrue(report.contains("Production Threshold: 0.50"))
        assertNotNull(InstrumentedOpenWakeWordDetector.computeSha256Hex("abc".toByteArray()))
        assertEquals(AudioInputMetrics.REQUIRED_FRAME_SIZE_SAMPLES, 1280)
    }

    private fun warmUpPipeline(processor: WakeWordPipelineProcessor) {
        repeat(25) { processor.processFrame(ShortArray(1280)) }
    }

    private class SimpleDetectorFactory : WakeWordDetectorFactory {
        override fun create(config: WakeWordConfiguration): WakeWordDetectorHandle = TrackingDetector()
        override fun create(
            config: WakeWordConfiguration,
            audioSourceOption: WakeWordAudioSourceOption,
            melExtractionMode: MelExtractionMode,
        ): WakeWordDetectorHandle = TrackingDetector()
    }

    private class TrackingDetector : WakeWordDetectorHandle {
        var stopCalls = 0
        var releaseCalls = 0
        override fun start(onDetected: (score: Float) -> Unit) = Unit
        override fun stop() {
            stopCalls++
        }
        override fun release() {
            releaseCalls++
        }
    }

    private class ValidModelManager : WakeWordModelManager {
        override fun isModelFilePresent(assetPath: String): Boolean = true
        override fun validateModel(assetPath: String): WakeWordValidationResult =
            WakeWordValidationResult.Valid(
                assetPath = assetPath,
                byteSize = 415_224L,
                inputShape = listOf(1L, 16L, 96L),
                outputShape = listOf(1L, 1L),
                sha256 = "C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4",
                inputName = "onnx::Flatten_0",
                outputName = "39",
            )
    }

    private class GrantedMicPermission : MicrophonePermissionManager {
        override fun getStatus(): MicrophonePermissionStatus = MicrophonePermissionStatus.GRANTED
        override fun isGranted(): Boolean = true
        override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus =
            MicrophonePermissionStatus.GRANTED
        override fun openAppSettings() = Unit
    }

    private class InMemorySettingsRepo : WakeWordSettingsRepository {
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
}

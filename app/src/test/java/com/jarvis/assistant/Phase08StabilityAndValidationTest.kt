package com.jarvis.assistant

import com.jarvis.assistant.data.database.SeedCommands
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AndroidInstalledAppResolver
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandAlias
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.speech.audio.AudioCaptureController
import com.jarvis.assistant.speech.audio.AudioCaptureResult
import com.jarvis.assistant.speech.audio.AudioCaptureSnapshot
import com.jarvis.assistant.speech.audio.AudioRecordingState
import com.jarvis.assistant.speech.engine.CreatedVoskRecognizer
import com.jarvis.assistant.speech.engine.GrammarBuildStatus
import com.jarvis.assistant.speech.engine.ModelLoadResult
import com.jarvis.assistant.speech.engine.RecognitionMode
import com.jarvis.assistant.speech.engine.SpeechEngineSnapshot
import com.jarvis.assistant.speech.engine.SpeechModelManager
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.speech.engine.SpeechRecognizerSession
import com.jarvis.assistant.speech.engine.VoiceCommandGrammarProvider
import com.jarvis.assistant.speech.engine.VoskRecognizerHandle
import com.jarvis.assistant.speech.engine.VoskRecognizerSession
import com.jarvis.assistant.speech.engine.VoskSpeechRecognitionEngine
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus
import com.jarvis.assistant.speech.model.CandidateSelectionReason
import com.jarvis.assistant.speech.model.SpeechAlternative
import com.jarvis.assistant.speech.model.SpeechEngineState
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.ui.commands.CommandsViewModel
import com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode
import com.jarvis.assistant.wakeword.diagnostic.WakeWordAudioSourceOption
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticSnapshot
import com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine
import com.jarvis.assistant.wakeword.model.WakeWordDetectionEvent
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase08StabilityAndValidationTest {

    // ------------------------------------------------------------------
    // A. Host Lifecycle & Scoped State Isolation
    // ------------------------------------------------------------------

    @Test
    fun commandsViewModel_hostLifecycleAndScopedTelemetry_isolateRootUiState() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val repo = FakeCommandRepository(buildSeededCommands())
            val speechEngine = RecordingSpeechEngine()
            val wakeEngine = RecordingWakeWordEngine()
            val viewModel = CommandsViewModel(
                repository = repo,
                interpreter = CommandInterpreter(repo),
                speechRecognitionEngine = speechEngine,
                wakeWordDetectionEngine = wakeEngine,
            )
            testScheduler.advanceUntilIdle()

            val baselineUiState = viewModel.uiState.value
            val uiEmissions = AtomicInteger(0)
            val voiceEmissions = AtomicInteger(0)
            val uiJob = launch { viewModel.uiState.collect { uiEmissions.incrementAndGet() } }
            val voiceJob = launch { viewModel.voiceTestState.collect { voiceEmissions.incrementAndGet() } }
            testScheduler.advanceUntilIdle()

            val uiBefore = uiEmissions.get()
            val voiceBefore = voiceEmissions.get()

            // Emitting audio telemetry updates ONLY voiceTestState, NOT CommandsScreen root uiState.
            speechEngine.emitSnapshot(
                SpeechEngineSnapshot(
                    engineState = SpeechEngineState.LISTENING,
                    audioLevel = 0.55f,
                    elapsedMs = 400L,
                ),
            )
            testScheduler.advanceUntilIdle()
            assertEquals(uiBefore, uiEmissions.get())
            assertEquals(baselineUiState, viewModel.uiState.value)
            assertTrue(voiceEmissions.get() > voiceBefore)

            // Genuine Activity resume refreshes permission/status & calls smart refreshGrammarIfNeeded().
            viewModel.onCommandsHostResumed()
            testScheduler.advanceUntilIdle()
            assertEquals(1, speechEngine.refreshPermissionCalls.get())
            assertEquals(1, speechEngine.refreshIfNeededCalls.get())
            assertEquals(0, speechEngine.forceGrammarRefreshCalls.get())
            assertEquals(1, wakeEngine.refreshStatusCalls.get())

            // Genuine Activity background stops only foreground engines.
            viewModel.onCommandsHostBackgrounded()
            assertEquals(1, speechEngine.backgroundCalls.get())
            assertEquals(1, wakeEngine.backgroundCalls.get())

            uiJob.cancel()
            voiceJob.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // ------------------------------------------------------------------
    // B. Off-Main Grammar Refresh, Serialization, Caching & Compact Mode
    // ------------------------------------------------------------------

    @Test
    fun grammarProvider_runsOffCallingThread_serializesConcurrentRefreshes_andReusesAppCache() = runBlocking {
        val callerThread = Thread.currentThread().name
        val resolverThread = AtomicReference<String?>(null)
        val activeCalls = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val appQueries = AtomicInteger(0)

        val repo = FakeCommandRepository(buildSeededCommands())
        val resolver = object : InstalledAppResolver {
            override fun resolve(targetPackageName: String?, targetAppName: String?): AppResolutionResult =
                AppResolutionResult.NotInstalled(targetAppName.orEmpty())

            override fun listLaunchableApps(): List<InstalledAppModel> {
                val nowActive = activeCalls.incrementAndGet()
                maxConcurrent.accumulateAndGet(nowActive, ::maxOf)
                resolverThread.set(Thread.currentThread().name)
                appQueries.incrementAndGet()
                Thread.sleep(25)
                activeCalls.decrementAndGet()
                return listOf(InstalledAppModel("com.whatsapp", "WhatsApp", "whatsapp"))
            }
        }

        val provider = VoiceCommandGrammarProvider(
            commandRepository = repo,
            installedAppResolver = resolver,
            ioDispatcher = Dispatchers.IO,
            appCatalogCacheTtlMs = 60_000L,
        )

        // Launch 4 concurrent refreshes from caller thread.
        val results = (1..4).map {
            async { provider.refreshSnapshot(forceAppRefresh = true) }
        }.awaitAll()

        assertTrue(results.all { it.status == GrammarBuildStatus.READY })
        assertNotNull(resolverThread.get())
        assertTrue(
            "PackageManager enumeration must run off calling thread ($callerThread vs ${resolverThread.get()})",
            resolverThread.get() != callerThread,
        )
        assertEquals("Concurrent grammar refreshes must be serialized", 1, maxConcurrent.get())
        assertEquals(4, appQueries.get())

        // refreshIfNeeded() when READY, clean, and within TTL performs ZERO app queries.
        val cachedSnap = provider.refreshIfNeeded(forceAppRefresh = false)
        assertEquals(GrammarBuildStatus.READY, cachedSnap.status)
        assertEquals(4, appQueries.get())

        // Command mutation invalidates commands only -> rebuilds grammar without re-querying apps.
        repo.addCommand(
            CommandItem(
                id = 900L,
                intentId = "CUSTOM_FLASHLIGHT",
                displayName = "Toggle Torch",
                description = "Custom",
                category = CommandCategory.SYSTEM,
                actionType = CommandActionType.CUSTOM,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                isBuiltIn = false,
                requiresConfirmation = false,
                aliases = listOf(alias(900L, 9001L, "toggle torch")),
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        provider.invalidateCommands()
        val updated = provider.refreshSnapshot(forceAppRefresh = false)
        assertTrue(updated.phrases.contains("toggle torch"))
        assertTrue(updated.phrases.contains("open whatsapp"))
        assertEquals("App catalog must be reused when only commands changed", 4, appQueries.get())
    }

    @Test
    fun grammarProvider_usesCompactModeWhenOptionalTheExceedsLimit_andFailsSafelyOnTrueOverflow() {
        val commands = listOf(
            CommandItem(
                id = 1L,
                intentId = "LOCK_SCREEN",
                displayName = "Lock Screen",
                description = "Lock",
                category = CommandCategory.SYSTEM,
                actionType = CommandActionType.LOCK_SCREEN,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                isBuiltIn = true,
                requiresConfirmation = false,
                aliases = listOf(alias(1L, 1L, "lock my phone")),
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        val apps = (1..6).map { idx ->
            InstalledAppModel("com.example.app$idx", "Alpha$idx", "alpha$idx")
        }
        // Full grammar = 1 command + 5 conversation control phrases + 6 apps * 6 phrases = 42 phrases.
        // Compact grammar = 1 command + 5 conversation control phrases + 6 apps * 3 phrases = 24 phrases.
        val compactProvider = VoiceCommandGrammarProvider(maxUniquePhrases = 25)
        val compactSnap = compactProvider.buildFromData(commands, apps)

        assertEquals(GrammarBuildStatus.READY, compactSnap.status)
        assertTrue(compactSnap.isCompactGrammar)
        assertEquals(24, compactSnap.uniquePhraseCount)
        assertTrue(compactSnap.phrases.contains("lock my phone"))
        assertTrue(compactSnap.phrases.contains("open alpha1"))
        assertTrue(compactSnap.phrases.contains("launch alpha6"))
        assertTrue(compactSnap.phrases.contains("start alpha3"))
        assertFalse(compactSnap.phrases.any { it.startsWith("open the alpha") })
        assertNotNull(compactSnap.reason)
        assertTrue(compactSnap.reason!!.contains("Compact grammar", ignoreCase = true))

        // True overflow (even compact 19 > 10) falls back cleanly without truncation.
        val overflowProvider = VoiceCommandGrammarProvider(maxUniquePhrases = 10)
        val overflowSnap = overflowProvider.buildFromData(commands, apps)
        assertEquals(GrammarBuildStatus.LIMIT_EXCEEDED, overflowSnap.status)
        assertFalse(overflowSnap.isCompactGrammar)
        assertNull(overflowSnap.grammarJson)
        assertTrue(overflowSnap.reason!!.contains("without silent truncation"))
    }

    // ------------------------------------------------------------------
    // C. Native Vosk Recognizer Thread Safety
    // ------------------------------------------------------------------

    @Test
    fun voskRecognizerSession_serializesConcurrentCalls_idempotentClose_andNoCallsAfterClose() {
        val handle = ThreadCheckingVoskHandle()
        val session = VoskRecognizerSession(
            createdRecognizer = CreatedVoskRecognizer(
                handle = handle,
                recognitionMode = RecognitionMode.COMMAND_GRAMMAR,
                grammarStatus = GrammarBuildStatus.READY,
                grammarPhraseCount = 10,
                nBestEnabled = true,
                maxAlternatives = 3,
            ),
        )

        val executor = Executors.newFixedThreadPool(4)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(4)
        val chunk = ByteArray(128)

        executor.execute {
            startGate.await()
            repeat(80) {
                session.acceptAudioChunk(chunk, chunk.size)
            }
            doneLatch.countDown()
        }
        executor.execute {
            startGate.await()
            repeat(40) {
                session.acceptAudioChunk(chunk, chunk.size)
            }
            session.finalizeResult(durationMs = 500L, reachedMaxDuration = false)
            doneLatch.countDown()
        }
        executor.execute {
            startGate.await()
            Thread.sleep(5)
            session.close()
            session.close() // repeated close
            doneLatch.countDown()
        }
        executor.execute {
            startGate.await()
            Thread.sleep(7)
            session.close()
            session.acceptAudioChunk(chunk, chunk.size) // after close
            doneLatch.countDown()
        }

        startGate.countDown()
        assertTrue("Concurrent session test timed out (possible deadlock)", doneLatch.await(5, TimeUnit.SECONDS))
        executor.shutdownNow()

        assertFalse("Concurrent native handle access detected!", handle.sawOverlap.get())
        assertFalse("Native handle called after close!", handle.sawCallAfterClose.get())
        assertEquals("Native handle must be closed exactly once", 1, handle.closeCount.get())

        // Calling acceptAudioChunk and finalizeResult after close makes zero further native calls.
        val beforeCalls = handle.totalNativeCalls.get()
        assertEquals("", session.acceptAudioChunk(chunk, chunk.size))
        val postCloseFinal = session.finalizeResult(durationMs = 100L, reachedMaxDuration = false)
        assertNotNull(postCloseFinal)
        assertEquals(beforeCalls, handle.totalNativeCalls.get())
    }

    // ------------------------------------------------------------------
    // D. UI Telemetry Throttling (Never Drops Final Transcripts)
    // ------------------------------------------------------------------

    @Test
    fun voskEngine_throttlesUiAudioTelemetry_andPublishesTransitionsAndFinalImmediately() = runBlocking {
        var nowMs = 1_000L
        val modelManager = FakeModelManager()
        val permission = FakePermissionManager(MicrophonePermissionStatus.GRANTED)
        val audio = FakeAudioCaptureController()

        val engine = VoskSpeechRecognitionEngine(
            modelManager = modelManager,
            audioCaptureController = audio,
            permissionManager = permission,
            sessionFactory = { _, _ -> FakeSession(partial = "open whatsapp", finalText = "open whatsapp") },
            engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            telemetryThrottleMs = 125L,
            clockMs = { nowMs },
        )

        val recordedLevels = mutableListOf<Float>()
        val collectJob = launch(Dispatchers.Unconfined) {
            engine.snapshot.collect { snap ->
                recordedLevels.add(snap.audioLevel)
            }
        }

        assertTrue(engine.loadModel())
        assertTrue(engine.startListening())

        // Initial RECORDING transition publishes immediately.
        audio.emit(AudioCaptureSnapshot(state = AudioRecordingState.RECORDING, audioLevel = 0.11f, elapsedMs = 20L))
        assertEquals(SpeechEngineState.LISTENING, engine.snapshot.value.engineState)
        assertEquals(0.11f, engine.snapshot.value.audioLevel, 0.0001f)

        // Rapid chunks inside 125 ms window are throttled.
        nowMs += 20L
        audio.emit(AudioCaptureSnapshot(state = AudioRecordingState.RECORDING, audioLevel = 0.22f, elapsedMs = 40L))
        nowMs += 20L
        audio.emit(AudioCaptureSnapshot(state = AudioRecordingState.RECORDING, audioLevel = 0.33f, elapsedMs = 60L))
        nowMs += 20L
        audio.emit(AudioCaptureSnapshot(state = AudioRecordingState.RECORDING, audioLevel = 0.44f, elapsedMs = 80L))
        assertEquals(0.11f, engine.snapshot.value.audioLevel, 0.0001f)

        // Once 125 ms elapses, next visual tick publishes.
        nowMs += 100L
        audio.emit(AudioCaptureSnapshot(state = AudioRecordingState.RECORDING, audioLevel = 0.55f, elapsedMs = 160L))
        assertEquals(0.55f, engine.snapshot.value.audioLevel, 0.0001f)

        // Silence warning change publishes IMMEDIATELY inside throttle window.
        nowMs += 10L
        audio.emit(
            AudioCaptureSnapshot(
                state = AudioRecordingState.RECORDING,
                audioLevel = 0.01f,
                elapsedMs = 170L,
                silenceWarning = true,
            ),
        )
        assertTrue(engine.snapshot.value.silenceWarning)

        // Final transcript always publishes immediately inside throttle window.
        nowMs += 5L
        audio.finishCompleted(durationMs = 1_100L)
        assertEquals(SpeechEngineState.RESULT_AVAILABLE, engine.snapshot.value.engineState)
        assertEquals("open whatsapp", engine.snapshot.value.finalResult?.transcript)
        assertEquals(0f, engine.snapshot.value.audioLevel, 0.0001f)

        collectJob.cancel()
    }

    // ------------------------------------------------------------------
    // E. Dynamic OPEN_APP Validation & N-Best Recovery (Generic, No Hacks)
    // ------------------------------------------------------------------

    @Test
    fun speechCommandBridge_validatesInstalledApps_recoversUniqueAlternative_andRejectsAmbiguousOrFake() {
        val commands = buildSeededCommands()
        val apps = listOf(
            InstalledAppModel("com.whatsapp", "WhatsApp", "whatsapp"),
            InstalledAppModel("org.telegram.messenger", "Telegram", "telegram"),
            InstalledAppModel("com.example.weight", "Weight Tracker App", "weight tracker app"),
            InstalledAppModel("com.example.cam1", "Camera", "camera"),
            InstalledAppModel("com.example.cam2", "Camera", "camera"),
        )
        val appResolver = FakeMatchingAppResolver(apps)
        val bridge = SpeechCommandBridge(CommandInterpreter(), appResolver)

        // 1. "Open WhatsApp" uniquely resolves when WhatsApp is installed.
        val direct = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(transcript = "Open WhatsApp"),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.PRIMARY_EXACT_MATCH, direct.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.ACCEPTED, direct.acceptanceStatus)
        assertTrue(direct.interpretation is InterpretationResult.DynamicIntent)
        assertEquals("WhatsApp", (direct.interpretation as InterpretationResult.DynamicIntent).requestedAppName)

        // 2. "Open weight app" is rejected when no app exactly matches (must NOT match "Weight Tracker App").
        val fakePrimary = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(transcript = "Open weight app"),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.PRIMARY_REJECTED, fakePrimary.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.REJECTED, fakePrimary.acceptanceStatus)
        assertTrue(fakePrimary.interpretation is InterpretationResult.NoMatch)

        // 3. Unresolved primary "Open weight app" does NOT short-circuit N-best; recovers "Open WhatsApp".
        val recovered = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "Open weight app",
                alternatives = listOf(
                    SpeechAlternative("Open weight app", 0.45),
                    SpeechAlternative("Open WhatsApp", 0.41),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.ALTERNATIVE_RECOVERED, recovered.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.ACCEPTED, recovered.acceptanceStatus)
        assertEquals("Open WhatsApp", recovered.selectedTranscript)
        assertTrue(recovered.interpretation is InterpretationResult.DynamicIntent)
        assertEquals("WhatsApp", (recovered.interpretation as InterpretationResult.DynamicIntent).requestedAppName)

        // 4. Duplicate alternatives resolving to the SAME package deduplicate cleanly.
        val deduped = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "Open weight app",
                alternatives = listOf(
                    SpeechAlternative("open whatsapp", 0.45),
                    SpeechAlternative("launch whatsapp", 0.40),
                    SpeechAlternative("start the whatsapp", 0.35),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.ALTERNATIVE_RECOVERED, deduped.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.ACCEPTED, deduped.acceptanceStatus)

        // 5. Two DIFFERENT valid installed apps return AMBIGUOUS.
        val twoApps = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "Open weight app",
                alternatives = listOf(
                    SpeechAlternative("open whatsapp", 0.45),
                    SpeechAlternative("open telegram", 0.42),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.AMBIGUOUS_ALTERNATIVES, twoApps.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.AMBIGUOUS, twoApps.acceptanceStatus)
        assertNull(twoApps.selectedTranscript)

        // 6. Ambiguous duplicate app labels ("Camera") are NEVER silently selected.
        val ambiguousLabel = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(transcript = "Open Camera"),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.PRIMARY_AMBIGUOUS, ambiguousLabel.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.AMBIGUOUS, ambiguousLabel.acceptanceStatus)

        // 7. Ambiguous app label in alternatives combined with unique app still refuses auto-selection.
        val altAmbiguous = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "Open weight app",
                alternatives = listOf(
                    SpeechAlternative("open whatsapp", 0.44),
                    SpeechAlternative("open camera", 0.40),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.AMBIGUOUS_ALTERNATIVES, altAmbiguous.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.AMBIGUOUS, altAmbiguous.acceptanceStatus)

        // 8. Missing app stays rejected.
        val missing = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "Open nonexistent app",
                alternatives = listOf(SpeechAlternative("launch ghostware", 0.3)),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.PRIMARY_REJECTED, missing.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.REJECTED, missing.acceptanceStatus)
        assertTrue(missing.interpretation is InterpretationResult.NoMatch)
    }

    // ------------------------------------------------------------------
    // Helpers & Fakes
    // ------------------------------------------------------------------

    private fun buildSeededCommands(): List<CommandItem> {
        var nextAliasId = 1L
        return SeedCommands.entries.mapIndexed { idx, spec ->
            val cmdId = (idx + 1).toLong()
            CommandItem(
                id = cmdId,
                intentId = spec.intentId,
                displayName = spec.displayName,
                description = spec.description,
                category = spec.category,
                actionType = spec.actionType,
                targetAppName = spec.targetAppName,
                targetPackageName = spec.targetPackageName,
                isEnabled = true,
                isBuiltIn = true,
                requiresConfirmation = spec.requiresConfirmation,
                aliases = spec.aliases.map { phrase -> alias(cmdId, nextAliasId++, phrase) },
                createdAt = 1L,
                updatedAt = 1L,
            )
        }
    }

    private fun alias(commandId: Long, id: Long, phrase: String): CommandAlias =
        CommandAlias(
            id = id,
            commandId = commandId,
            originalPhrase = phrase,
            normalizedPhrase = phrase.lowercase(),
            createdAt = 1L,
        )

    private class FakeMatchingAppResolver(
        private val apps: List<InstalledAppModel>,
    ) : InstalledAppResolver {
        override fun listLaunchableApps(): List<InstalledAppModel> = apps
        override fun resolve(targetPackageName: String?, targetAppName: String?): AppResolutionResult {
            val query = AndroidInstalledAppResolver.normalizeLabel(targetAppName.orEmpty())
            val exact = apps.filter { it.normalizedLabel == query }
            if (exact.size == 1) return AppResolutionResult.Resolved(exact.first())
            if (exact.size > 1) return AppResolutionResult.Ambiguous(targetAppName.orEmpty(), exact)
            val similar = apps.filter {
                it.normalizedLabel.split(' ').contains(query) ||
                    (query.length >= 4 && it.normalizedLabel.startsWith(query))
            }
            if (similar.size == 1) return AppResolutionResult.Resolved(similar.first())
            if (similar.size > 1) return AppResolutionResult.Ambiguous(targetAppName.orEmpty(), similar)
            return AppResolutionResult.NotInstalled(targetAppName.orEmpty())
        }
    }

    private class ThreadCheckingVoskHandle : VoskRecognizerHandle {
        private val activeCalls = AtomicInteger(0)
        val sawOverlap = java.util.concurrent.atomic.AtomicBoolean(false)
        val sawCallAfterClose = java.util.concurrent.atomic.AtomicBoolean(false)
        val closeCount = AtomicInteger(0)
        val totalNativeCalls = AtomicInteger(0)
        @Volatile
        private var closed = false

        private inline fun <T> guarded(isClose: Boolean = false, block: () -> T): T {
            totalNativeCalls.incrementAndGet()
            if (closed && !isClose) {
                sawCallAfterClose.set(true)
            }
            if (activeCalls.incrementAndGet() > 1) {
                sawOverlap.set(true)
            }
            return try {
                Thread.yield()
                block()
            } finally {
                activeCalls.decrementAndGet()
            }
        }

        override fun setWords(words: Boolean) = Unit
        override fun setMaxAlternatives(maxAlternatives: Int) = Unit
        override fun acceptWaveForm(data: ByteArray, length: Int): Boolean = guarded { false }
        override val result: String get() = guarded { """{"text":""}""" }
        override val partialResult: String get() = guarded { """{"partial":"open"}""" }
        override val finalResult: String get() = guarded { """{"text":"open whatsapp"}""" }
        override fun close() {
            guarded(isClose = true) {
                closed = true
                closeCount.incrementAndGet()
            }
        }
    }

    private class FakeCommandRepository(initial: List<CommandItem>) : CommandRepository {
        private val state = MutableStateFlow(initial)
        override fun observeCommands(query: String, category: CommandCategory?): Flow<List<CommandItem>> =
            state.map { list -> list.filter { category == null || it.category == category } }
        override fun observeCommandById(commandId: Long): Flow<CommandItem?> =
            state.map { list -> list.firstOrNull { it.id == commandId } }
        override fun observeSummary(): Flow<CommandSummary> = state.map { CommandSummary(totalCommands = it.size) }
        override suspend fun ensureSeeded() = Unit
        override suspend fun getCommandByIntentId(intentId: String): CommandItem? =
            state.value.firstOrNull { it.intentId == intentId }
        override suspend fun saveCommand(draft: CommandDraft): CommandOperationResult =
            CommandOperationResult.Failure("Not implemented")
        override suspend fun setCommandEnabled(commandId: Long, enabled: Boolean): CommandOperationResult =
            CommandOperationResult.Failure("Not implemented")
        override suspend fun deleteCommand(commandId: Long): CommandOperationResult =
            CommandOperationResult.Failure("Not implemented")
        fun addCommand(item: CommandItem) {
            state.value = state.value + item
        }
    }

    private class RecordingSpeechEngine : SpeechRecognitionEngine {
        private val _snapshot = MutableStateFlow(SpeechEngineSnapshot())
        override val snapshot: StateFlow<SpeechEngineSnapshot> = _snapshot
        val refreshPermissionCalls = AtomicInteger(0)
        val refreshIfNeededCalls = AtomicInteger(0)
        val forceGrammarRefreshCalls = AtomicInteger(0)
        val backgroundCalls = AtomicInteger(0)

        fun emitSnapshot(snap: SpeechEngineSnapshot) {
            _snapshot.value = snap
        }
        override fun refreshPermissionStatus(): MicrophonePermissionStatus {
            refreshPermissionCalls.incrementAndGet()
            return MicrophonePermissionStatus.GRANTED
        }
        override fun recordPermissionDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.DENIED
        override fun openAppPermissionSettings() = Unit
        override suspend fun loadModel(): Boolean = true
        override fun unloadModel() = Unit
        override fun startListening(): Boolean = true
        override fun stopListening() = Unit
        override fun cancelListening() = Unit
        override fun clearTranscript() = Unit
        override fun onAppBackgrounded() {
            backgroundCalls.incrementAndGet()
        }
        override suspend fun refreshGrammar(forceAppRefresh: Boolean) {
            if (forceAppRefresh) forceGrammarRefreshCalls.incrementAndGet()
        }
        override suspend fun refreshGrammarIfNeeded() {
            refreshIfNeededCalls.incrementAndGet()
        }
    }

    private class RecordingWakeWordEngine : WakeWordDetectionEngine {
        private val _snapshot = MutableStateFlow(WakeWordEngineSnapshot())
        override val snapshot: StateFlow<WakeWordEngineSnapshot> = _snapshot
        override val diagnosticSnapshot: StateFlow<WakeWordDiagnosticSnapshot> =
            MutableStateFlow(WakeWordDiagnosticSnapshot())
        override val detectionEvents: SharedFlow<WakeWordDetectionEvent> = MutableSharedFlow()
        val refreshStatusCalls = AtomicInteger(0)
        val backgroundCalls = AtomicInteger(0)

        override fun refreshStatus() {
            refreshStatusCalls.incrementAndGet()
        }
        override fun recordPermissionDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.DENIED
        override fun openAppPermissionSettings() = Unit
        override suspend fun loadModel(): Boolean = true
        override fun unloadModel() = Unit
        override fun startListening(): Boolean = true
        override fun stopListening() = Unit
        override fun resetTest() = Unit
        override fun updateThreshold(threshold: Float) = Unit
        override fun updateDebounceMs(debounceMs: Long) = Unit
        override fun resetConfigurationDefaults() = Unit
        override fun setDiagnosticAudioSource(option: WakeWordAudioSourceOption) = Unit
        override fun setDiagnosticMelExtractionMode(mode: MelExtractionMode) = Unit
        override fun setObservationOnlyMode(enabled: Boolean) = Unit
        override fun exportDiagnosticReport(): String = ""
        override fun onAppBackgrounded() {
            backgroundCalls.incrementAndGet()
        }
    }

    private class FakeModelManager : SpeechModelManager<String> {
        override val modelId = "vosk-model-small-en-us-0.15"
        private var loaded: String? = null
        override val isLoaded: Boolean get() = loaded != null
        override val loadedModel: String? get() = loaded
        override fun isAssetModelPresent(): Boolean = true
        override fun validateModelDirectory(directory: File): Boolean = true
        override suspend fun ensureExtracted(): ModelLoadResult<File> = ModelLoadResult.Loaded(File("."), ".")
        override suspend fun loadModel(): ModelLoadResult<String> {
            loaded = "fake"
            return ModelLoadResult.Loaded("fake", ".")
        }
        override fun unloadModel() {
            loaded = null
        }
    }

    private class FakePermissionManager(private val status: MicrophonePermissionStatus) : MicrophonePermissionManager {
        override fun getStatus() = status
        override fun recordDenial(shouldShowRationale: Boolean) = status
        override fun openAppSettings() = Unit
    }

    private class FakeAudioCaptureController : AudioCaptureController {
        private val _snapshot = MutableStateFlow(AudioCaptureSnapshot())
        override val snapshot: StateFlow<AudioCaptureSnapshot> = _snapshot
        override var isRecording: Boolean = false
            private set
        private var onChunk: ((ByteArray, Int) -> Unit)? = null
        private var onDone: ((AudioCaptureResult) -> Unit)? = null

        override fun startCapture(
            onAudioChunk: (ByteArray, Int) -> Unit,
            onCompleted: (AudioCaptureResult) -> Unit,
        ): Boolean {
            isRecording = true
            onChunk = onAudioChunk
            onDone = onCompleted
            return true
        }
        fun emit(snap: AudioCaptureSnapshot) {
            _snapshot.value = snap
        }
        fun finishCompleted(durationMs: Long) {
            isRecording = false
            _snapshot.value = AudioCaptureSnapshot(state = AudioRecordingState.IDLE, audioLevel = 0f, elapsedMs = durationMs)
            onDone?.invoke(AudioCaptureResult.Completed(durationMs, false, 10, 1024L))
        }
        override fun stopCapture() = Unit
        override fun cancelCapture() = Unit
    }

    private class FakeSession(private val partial: String, private val finalText: String) : SpeechRecognizerSession {
        override fun acceptAudioChunk(data: ByteArray, length: Int): String = partial
        override fun finalizeResult(durationMs: Long, reachedMaxDuration: Boolean) =
            SpeechRecognitionResult(transcript = finalText, durationMs = durationMs, reachedMaxDuration = reachedMaxDuration)
        override fun close() = Unit
    }
}

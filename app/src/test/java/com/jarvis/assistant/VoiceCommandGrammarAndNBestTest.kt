package com.jarvis.assistant

import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantCoordinator
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.CommandCaptureConfig
import com.jarvis.assistant.background.session.CommandCaptureResult
import com.jarvis.assistant.background.session.CommandCaptureSession
import com.jarvis.assistant.background.session.WakeModelInitResult
import com.jarvis.assistant.background.session.WakeSession
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.BackgroundSettingsStore
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.data.database.SeedCommands
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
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
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.engine.GrammarBuildStatus
import com.jarvis.assistant.speech.engine.RecognitionMode
import com.jarvis.assistant.speech.engine.VoiceCommandGrammarProvider
import com.jarvis.assistant.speech.engine.VoskRecognizerConfig
import com.jarvis.assistant.speech.engine.VoskRecognizerFactory
import com.jarvis.assistant.speech.engine.VoskRecognizerHandle
import com.jarvis.assistant.speech.engine.VoskRecognizerSession
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus
import com.jarvis.assistant.speech.model.CandidateSelectionReason
import com.jarvis.assistant.speech.model.SpeechAlternative
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceCommandGrammarAndNBestTest {

    // ------------------------------------------------------------------
    // A. Dynamic Command Grammar Builder
    // ------------------------------------------------------------------

    @Test
    fun grammarBuilder_includesEnabledBuiltInsAndApps_excludesDisabledAndRun_addsUnkOnce() {
        val commands = buildSeededCommands().toMutableList()
        commands.add(
            CommandItem(
                id = 100L,
                intentId = "DISABLED_SECRET",
                displayName = "Disabled Secret",
                description = "Should not appear",
                category = CommandCategory.APPLICATION,
                actionType = CommandActionType.OPEN_APP,
                targetAppName = "Secret",
                targetPackageName = null,
                isEnabled = false,
                isBuiltIn = false,
                requiresConfirmation = false,
                aliases = listOf(alias(100L, 1000L, "Open secret vault")),
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )
        commands.add(
            CommandItem(
                id = 101L,
                intentId = "CUSTOM_NOTES",
                displayName = "Open Notes",
                description = "Custom enabled command",
                category = CommandCategory.APPLICATION,
                actionType = CommandActionType.OPEN_APP,
                targetAppName = "Notes",
                targetPackageName = null,
                isEnabled = true,
                isBuiltIn = false,
                requiresConfirmation = false,
                aliases = listOf(
                    alias(101L, 1001L, "Open Notes!"),
                    alias(101L, 1002L, "open notes"), // duplicate after normalization
                ),
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )

        val apps = listOf(
            InstalledAppModel("com.spotify.music", "Spotify", "spotify"),
            InstalledAppModel("com.whatsapp", "WhatsApp", "whatsapp"),
            InstalledAppModel("com.example.cam1", "Camera", "camera"),
            InstalledAppModel("com.example.cam2", "Camera", "camera"), // ambiguous label
        )

        val provider = VoiceCommandGrammarProvider()
        val snapshot = provider.buildFromData(commands = commands, launchableApps = apps)

        assertEquals(GrammarBuildStatus.READY, snapshot.status)
        assertTrue(snapshot.isUsableForGrammar)
        assertTrue(snapshot.includesUnknownToken)
        assertNotNull(snapshot.grammarJson)

        val parsedArray = JSONArray(snapshot.grammarJson!!)
        val jsonEntries = (0 until parsedArray.length()).map { parsedArray.getString(it) }

        // Exactly one [unk] token
        assertEquals(1, jsonEntries.count { it == VoiceCommandGrammarProvider.UNKNOWN_TOKEN })

        // Built-ins present (normalized lowercase)
        assertTrue(jsonEntries.contains("open spotify"))
        assertTrue(jsonEntries.contains("launch spotify"))
        assertTrue(jsonEntries.contains("start spotify"))
        assertTrue(jsonEntries.contains("open youtube"))
        assertTrue(jsonEntries.contains("launch youtube"))
        assertTrue(jsonEntries.contains("open google"))
        assertTrue(jsonEntries.contains("lock my phone"))
        assertTrue(jsonEntries.contains("show the power menu"))
        assertTrue(jsonEntries.contains("go home"))

        // Custom enabled command included and deduplicated
        assertEquals(1, jsonEntries.count { it == "open notes" })

        // Disabled command strictly excluded
        assertFalse(jsonEntries.contains("open secret vault"))

        // Launchable apps include open/launch/start (+ optional the), NEVER unsupported "run"
        assertTrue(jsonEntries.contains("open whatsapp"))
        assertTrue(jsonEntries.contains("launch whatsapp"))
        assertTrue(jsonEntries.contains("start whatsapp"))
        assertTrue(jsonEntries.contains("open the whatsapp"))
        assertFalse(jsonEntries.contains("run whatsapp"))
        assertFalse(jsonEntries.contains("run spotify"))

        // Ambiguous duplicate normalized labels tracked cleanly
        assertEquals(listOf("camera"), snapshot.ambiguousAppLabels)

        // All phrases unique (no duplicates anywhere)
        assertEquals(jsonEntries.size, jsonEntries.toSet().size)
        assertEquals(jsonEntries.size - 1, snapshot.uniquePhraseCount)
    }

    @Test
    fun grammarBuilder_enforcesLimitsWithoutSilentTruncation_andHandlesEmpty() {
        val provider = VoiceCommandGrammarProvider(maxUniquePhrases = 3)
        val commands = buildSeededCommands()

        val emptySnap = provider.buildFromData(emptyList(), emptyList())
        assertEquals(GrammarBuildStatus.EMPTY, emptySnap.status)
        assertFalse(emptySnap.isUsableForGrammar)
        assertNull(emptySnap.grammarJson)

        val overLimitSnap = provider.buildFromData(commands, emptyList())
        assertEquals(GrammarBuildStatus.LIMIT_EXCEEDED, overLimitSnap.status)
        assertFalse(overLimitSnap.isUsableForGrammar)
        assertNull(overLimitSnap.grammarJson)
        assertNotNull(overLimitSnap.reason)
        assertTrue(overLimitSnap.reason!!.contains("without silent truncation"))

        val byteLimitedProvider = VoiceCommandGrammarProvider(
            maxUniquePhrases = 100,
            maxGrammarJsonBytes = 32,
        )
        val byteOverSnap = byteLimitedProvider.buildFromData(commands, emptyList())
        assertEquals(GrammarBuildStatus.LIMIT_EXCEEDED, byteOverSnap.status)
        assertNull(byteOverSnap.grammarJson)
    }

    // ------------------------------------------------------------------
    // B. Dynamic Grammar Refresh
    // ------------------------------------------------------------------

    @Test
    fun grammarProvider_refreshSnapshotReflectsRoomAndAppUpdates() = runBlocking {
        val fakeRepo = FakeCommandRepository(buildSeededCommands())
        val fakeApps = FakeInstalledAppResolver(
            mutableListOf(InstalledAppModel("com.spotify.music", "Spotify", "spotify")),
        )
        val provider = VoiceCommandGrammarProvider(
            commandRepository = fakeRepo,
            installedAppResolver = fakeApps,
        )

        val initial = provider.refreshSnapshot()
        assertTrue(initial.phrases.contains("launch spotify"))
        assertFalse(initial.phrases.contains("open telegram"))
        assertFalse(initial.phrases.contains("beam me up"))

        // Add a new enabled command + install a new app + disable Return Home
        fakeRepo.addCommand(
            CommandItem(
                id = 200L,
                intentId = "CUSTOM_BEAM",
                displayName = "Beam Me Up",
                description = "Custom",
                category = CommandCategory.GENERAL,
                actionType = CommandActionType.RETURN_HOME,
                targetAppName = null,
                targetPackageName = null,
                isEnabled = true,
                isBuiltIn = false,
                requiresConfirmation = false,
                aliases = listOf(alias(200L, 2001L, "Beam me up")),
                createdAt = 2L,
                updatedAt = 2L,
            ),
        )
        fakeRepo.setCommandEnabled(6L, false) // RETURN_HOME
        fakeApps.apps.add(InstalledAppModel("org.telegram.messenger", "Telegram", "telegram"))

        val refreshed = provider.refreshSnapshot()
        assertTrue(refreshed.phrases.contains("beam me up"))
        assertTrue(refreshed.phrases.contains("open telegram"))
        assertTrue(refreshed.phrases.contains("launch telegram"))
        assertFalse(refreshed.phrases.contains("go home"))
    }

    // ------------------------------------------------------------------
    // C. Shared Recognizer Factory, Fallback, and N-best JSON Parser
    // ------------------------------------------------------------------

    @Test
    fun recognizerFactory_usesGrammarWhenReady_andFallsBackSafelyOnFailureOrOverLimit() {
        val grammarHandle = FakeVoskRecognizerHandle()
        val unrestrictedHandle = FakeVoskRecognizerHandle()
        var grammarCalls = 0
        var unrestrictedCalls = 0
        var capturedGrammarJson: String? = null

        val factory = VoskRecognizerFactory<String>(
            config = VoskRecognizerConfig(enableWords = true, maxAlternatives = 3),
            unrestrictedCreator = { _, _ ->
                unrestrictedCalls += 1
                unrestrictedHandle
            },
            grammarCreator = { _, _, json ->
                grammarCalls += 1
                capturedGrammarJson = json
                grammarHandle
            },
        )

        val readySnapshot = VoiceCommandGrammarProvider().buildFromData(
            commands = buildSeededCommands(),
            launchableApps = emptyList(),
        )
        val createdGrammar = factory.create("fake-model", 16_000f, readySnapshot)
        assertEquals(RecognitionMode.COMMAND_GRAMMAR, createdGrammar.recognitionMode)
        assertEquals(GrammarBuildStatus.READY, createdGrammar.grammarStatus)
        assertEquals(readySnapshot.uniquePhraseCount, createdGrammar.grammarPhraseCount)
        assertTrue(createdGrammar.nBestEnabled)
        assertEquals(3, createdGrammar.maxAlternatives)
        assertEquals(1, grammarCalls)
        assertEquals(0, unrestrictedCalls)
        assertNotNull(capturedGrammarJson)
        assertTrue(grammarHandle.wordsSet)
        assertEquals(3, grammarHandle.maxAlternativesSet)

        // Force grammar constructor failure -> must close partial handle & fall back cleanly
        val failingFactory = VoskRecognizerFactory<String>(
            config = VoskRecognizerConfig(enableWords = true, maxAlternatives = 3),
            unrestrictedCreator = { _, _ ->
                unrestrictedCalls += 1
                unrestrictedHandle
            },
            grammarCreator = { _, _, _ ->
                throw IllegalStateException("Grammar not supported")
            },
        )
        val fallback = failingFactory.create("fake-model", 16_000f, readySnapshot)
        assertEquals(RecognitionMode.UNRESTRICTED_FALLBACK, fallback.recognitionMode)
        assertEquals(GrammarBuildStatus.INIT_FAILED, fallback.grammarStatus)
        assertNotNull(fallback.fallbackReason)
        assertTrue(fallback.fallbackReason!!.contains("Grammar not supported"))
        assertEquals(1, unrestrictedCalls)

        // Over-limit grammar -> skips grammar creator and falls back immediately
        val overLimitSnapshot = readySnapshot.copy(
            status = GrammarBuildStatus.LIMIT_EXCEEDED,
            grammarJson = null,
            reason = "Limit exceeded",
        )
        val overLimitCreated = factory.create("fake-model", 16_000f, overLimitSnapshot)
        assertEquals(RecognitionMode.UNRESTRICTED_FALLBACK, overLimitCreated.recognitionMode)
        assertEquals(GrammarBuildStatus.LIMIT_EXCEEDED, overLimitCreated.grammarStatus)
        assertEquals(1, grammarCalls) // NOT called again
    }

    @Test
    fun recognizerFactory_survivesSetMaxAlternativesFailure() {
        val handle = FakeVoskRecognizerHandle(failMaxAlternatives = true)
        val factory = VoskRecognizerFactory<String>(
            unrestrictedCreator = { _, _ -> handle },
            grammarCreator = { _, _, _ -> handle },
        )
        val snap = VoiceCommandGrammarProvider().buildFromData(buildSeededCommands(), emptyList())
        val created = factory.create("fake-model", 16_000f, snap)
        assertEquals(RecognitionMode.COMMAND_GRAMMAR, created.recognitionMode)
        assertFalse(created.nBestEnabled)
        assertEquals(0, created.maxAlternatives)
        assertNotNull(created.errorMessage)
    }

    @Test
    fun nBestJsonParser_parsesAlternatives_stripsUnk_andHandlesMalformedJson() {
        val nBestJson = """
            {
              "alternatives": [
                {"text": "[unk] lunches for the high", "confidence": 0.42},
                {"text": "launch spotify", "confidence": 0.39},
                {"text": "launch spotify", "confidence": 0.15}
              ]
            }
        """.trimIndent()
        val parsed = VoskRecognizerSession.parseResultJson(nBestJson)
        assertNull(parsed.parseError)
        assertEquals("lunches for the high", parsed.text)
        assertEquals(2, parsed.alternatives.size) // duplicate filtered
        assertEquals("[unk] lunches for the high", parsed.alternatives[0].text)
        assertEquals("launch spotify", parsed.alternatives[1].text)
        assertEquals(0.39, parsed.alternatives[1].confidence ?: 0.0, 0.001)

        val unkOnly = VoskRecognizerSession.parseResultJson("""{"alternatives":[{"text":"[unk]","confidence":0.8}]}""")
        assertEquals("", unkOnly.text)
        assertEquals(1, unkOnly.alternatives.size)

        val malformed = VoskRecognizerSession.parseResultJson("{not-valid-json")
        assertEquals("", malformed.text)
        assertNotNull(malformed.parseError)
    }

    // ------------------------------------------------------------------
    // D. Bounded N-Best Candidate Recovery & Safety Policy
    // ------------------------------------------------------------------

    @Test
    fun nBestPolicy_recoversUniqueAlternative_deduplicatesAliases_rejectsAmbiguityAndUnsafe() {
        val commands = buildSeededCommands().toMutableList().apply {
            add(
                CommandItem(
                    id = 300L,
                    intentId = "CUSTOM_ONLY",
                    displayName = "Custom Unexecutable",
                    description = "CUSTOM action",
                    category = CommandCategory.GENERAL,
                    actionType = CommandActionType.CUSTOM,
                    targetAppName = null,
                    targetPackageName = null,
                    isEnabled = true,
                    isBuiltIn = false,
                    requiresConfirmation = false,
                    aliases = listOf(alias(300L, 3001L, "run diagnostic")),
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            )
        }
        val bridge = SpeechCommandBridge(CommandInterpreter())

        // 1. Primary exact match wins immediately
        val primaryExact = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "launch spotify",
                alternatives = listOf(
                    SpeechAlternative("launch spotify", 0.9),
                    SpeechAlternative("open youtube", 0.1),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.PRIMARY_EXACT_MATCH, primaryExact.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.ACCEPTED, primaryExact.acceptanceStatus)
        assertTrue(primaryExact.interpretation is InterpretationResult.ConfirmedMatch)
        assertEquals(
            "OPEN_SPOTIFY",
            (primaryExact.interpretation as InterpretationResult.ConfirmedMatch).match.intentId,
        )

        // 2. Primary misrecognition + single valid alternative -> recover safely
        val recovered = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "lunches for the high",
                alternatives = listOf(
                    SpeechAlternative("lunches for the high", 0.41),
                    SpeechAlternative("launch spotify", 0.38),
                    SpeechAlternative("[unk]", 0.21),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.ALTERNATIVE_RECOVERED, recovered.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.ACCEPTED, recovered.acceptanceStatus)
        assertEquals("launch spotify", recovered.selectedTranscript)
        assertEquals(
            "OPEN_SPOTIFY",
            (recovered.interpretation as InterpretationResult.ConfirmedMatch).match.intentId,
        )

        // 3. Multiple aliases resolving to the SAME canonical command -> deduplicated to ONE action
        val deduped = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "something garbled",
                alternatives = listOf(
                    SpeechAlternative("open spotify", 0.45),
                    SpeechAlternative("launch spotify", 0.40),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.ALTERNATIVE_RECOVERED, deduped.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.ACCEPTED, deduped.acceptanceStatus)
        assertEquals(
            "OPEN_SPOTIFY",
            (deduped.interpretation as InterpretationResult.ConfirmedMatch).match.intentId,
        )

        // 4. Multiple DISTINCT valid commands -> Ambiguous, NEVER execute
        val ambiguous = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "something garbled",
                alternatives = listOf(
                    SpeechAlternative("open spotify", 0.45),
                    SpeechAlternative("open youtube", 0.42),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.AMBIGUOUS_ALTERNATIVES, ambiguous.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.AMBIGUOUS, ambiguous.acceptanceStatus)
        assertNull(ambiguous.selectedTranscript)
        assertTrue(ambiguous.interpretation is InterpretationResult.Ambiguous)

        // 5. Primary ambiguous ("turn off the phone") must NOT be bypassed by alternative
        val safetyPreserved = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "turn off the phone",
                alternatives = listOf(
                    SpeechAlternative("lock my phone", 0.35),
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.PRIMARY_AMBIGUOUS, safetyPreserved.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.AMBIGUOUS, safetyPreserved.acceptanceStatus)
        assertTrue(safetyPreserved.interpretation is InterpretationResult.Ambiguous)

        // 6. Fuzzy-only suggestion & CUSTOM command in alternatives are ignored
        val rejected = bridge.resolveWithAlternatives(
            result = SpeechRecognitionResult(
                transcript = "totally unknown phrase",
                alternatives = listOf(
                    SpeechAlternative("open spotifi", 0.4), // fuzzy only
                    SpeechAlternative("run diagnostic", 0.35), // CUSTOM unexecutable
                ),
            ),
            commands = commands,
        )
        assertEquals(CandidateSelectionReason.PRIMARY_REJECTED, rejected.selectionReason)
        assertEquals(TranscriptAcceptanceStatus.REJECTED, rejected.acceptanceStatus)
    }

    @Test
    fun backgroundCoordinator_recoveredPowerMenuStillRequiresExplicitConfirmation() = runBlocking {
        val repo = FakeCommandRepository(buildSeededCommands())
        val interpreter = CommandInterpreter(repo)
        val bridge = SpeechCommandBridge(interpreter, ioDispatcher = Dispatchers.Unconfined)
        val executor = RecordingExecutor()
        val executionCoordinator = CommandExecutionCoordinator(
            commandRepository = repo,
            deviceExecutor = executor,
            historyRepository = FakeHistoryRepository(),
        )
        val bgRepo = BackgroundAssistantRepository(InMemoryBgSettingsStore())
        val captureSession = SingleShotFakeCaptureSession(
            result = CommandCaptureResult.Captured(
                transcript = "show power maybe",
                durationMs = 1_200L,
                endpointDetected = true,
                timedOut = false,
                result = SpeechRecognitionResult(
                    transcript = "show power maybe",
                    alternatives = listOf(
                        SpeechAlternative("show power maybe", 0.45),
                        SpeechAlternative("show the power menu", 0.40),
                    ),
                    recognitionMode = RecognitionMode.COMMAND_GRAMMAR,
                    grammarStatus = GrammarBuildStatus.READY,
                    grammarPhraseCount = 25,
                ),
            ),
        )
        val wakeSession = FakeWakeSession()
        val coordinator = BackgroundAssistantCoordinator(
            wakeSession = wakeSession,
            commandCaptureSession = captureSession,
            ownershipController = BackgroundAudioOwnershipController(AudioOwnershipCoordinator()),
            speechCommandBridge = bridge,
            executionCoordinator = executionCoordinator,
            microphonePermissionManager = GrantedMicPermissionManager(),
            notificationPermissionChecker = GrantedNotificationPermissionChecker(),
            repository = bgRepo,
            ioDispatcher = Dispatchers.Unconfined,
            rearmCooldownMs = 0L,
            wakeDebounceMs = 0L,
            captureConfig = CommandCaptureConfig(wakeToCommandDelayMs = 0L),
        )

        coordinator.start()
        coordinator.handleWakeCallback(0.95f)

        // MUST pause at AWAITING_CONFIRMATION and MUST NOT execute SHOW_POWER_MENU automatically!
        val snapshot = bgRepo.currentSnapshot()
        assertEquals(AssistantServiceState.AWAITING_CONFIRMATION, snapshot.serviceState)
        assertNotNull(snapshot.pendingConfirmation)
        assertEquals(0, executor.globalActionCalls)
        assertEquals("show power maybe", snapshot.lastRecognizedCommand)

        coordinator.stop()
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

    private class FakeVoskRecognizerHandle(
        private val failMaxAlternatives: Boolean = false,
    ) : VoskRecognizerHandle {
        var wordsSet = false
        var maxAlternativesSet = 0
        var closed = false
        override fun setWords(words: Boolean) {
            wordsSet = words
        }
        override fun setMaxAlternatives(maxAlternatives: Int) {
            if (failMaxAlternatives) throw UnsupportedOperationException("N-best unsupported")
            maxAlternativesSet = maxAlternatives
        }
        override fun acceptWaveForm(data: ByteArray, length: Int): Boolean = false
        override val result: String = "{}"
        override val partialResult: String = "{}"
        override val finalResult: String = "{}"
        override fun close() {
            closed = true
        }
    }

    private class FakeInstalledAppResolver(
        val apps: MutableList<InstalledAppModel>,
    ) : InstalledAppResolver {
        override fun resolve(targetPackageName: String?, targetAppName: String?): AppResolutionResult =
            AppResolutionResult.NotInstalled(targetAppName.orEmpty())
        override fun listLaunchableApps(): List<InstalledAppModel> = apps.toList()
    }

    private class FakeCommandRepository(
        initial: List<CommandItem>,
    ) : CommandRepository {
        private val state = MutableStateFlow(initial)
        override fun observeCommands(query: String, category: CommandCategory?): Flow<List<CommandItem>> =
            state.map { list ->
                list.filter { category == null || it.category == category }
            }
        override fun observeCommandById(commandId: Long): Flow<CommandItem?> =
            state.map { list -> list.firstOrNull { it.id == commandId } }
        override fun observeSummary(): Flow<CommandSummary> = state.map { CommandSummary() }
        override suspend fun ensureSeeded() = Unit
        override suspend fun getCommandByIntentId(intentId: String): CommandItem? =
            state.value.firstOrNull { it.intentId == intentId }
        override suspend fun saveCommand(draft: CommandDraft): CommandOperationResult =
            CommandOperationResult.Failure("Not implemented")
        override suspend fun setCommandEnabled(commandId: Long, enabled: Boolean): CommandOperationResult {
            state.value = state.value.map { if (it.id == commandId) it.copy(isEnabled = enabled) else it }
            return CommandOperationResult.Success(commandId, "Updated")
        }
        override suspend fun deleteCommand(commandId: Long): CommandOperationResult =
            CommandOperationResult.Failure("Not implemented")
        fun addCommand(item: CommandItem) {
            state.value = state.value + item
        }
    }

    private class FakeHistoryRepository : ExecutionHistoryRepository {
        private val logs = MutableStateFlow<List<ExecutionLogRecord>>(emptyList())
        override fun observeHistory(statusFilter: ControlResultStatus?): Flow<List<ExecutionLogRecord>> = logs
        override fun observeCount(): Flow<Int> = logs.map { it.size }
        override suspend fun recordExecution(result: ControlResult): Long = 1L
        override suspend fun clearHistory() {
            logs.value = emptyList()
        }
    }

    private class RecordingExecutor : DeviceActionExecutor {
        var globalActionCalls = 0
        override fun getCapabilities() = ControlCapabilitiesSnapshot(
            accessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED,
            apiLevel = 36,
        )
        override fun refreshCapabilities() = getCapabilities()
        override fun getAccessibilityState() = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        override fun resolveApp(targetPackageName: String?, targetAppName: String?) =
            AppResolutionResult.NotInstalled(targetAppName.orEmpty())
        override fun launchApp(app: InstalledAppModel) = AppLaunchOutcome(ControlResultStatus.SUCCESS, "OK")
        override fun executeGlobalAction(actionType: CommandActionType): Pair<ControlResultStatus, String> {
            globalActionCalls += 1
            return ControlResultStatus.SUCCESS to "Executed $actionType"
        }
    }

    private class FakeWakeSession : WakeSession {
        override val isModelLoaded: Boolean = true
        override val isListening: Boolean = false
        override fun isModelAssetPresent(): Boolean = true
        override suspend fun ensureModelLoaded(): WakeModelInitResult = WakeModelInitResult.Ready
        override fun startListening(onWakeDetected: (Float) -> Unit) = Unit
        override suspend fun stopAndWaitReleased() = Unit
        override fun release() = Unit
    }

    private class SingleShotFakeCaptureSession(
        private val result: CommandCaptureResult,
    ) : CommandCaptureSession {
        override val isModelLoaded: Boolean = true
        override val isCapturing: Boolean = false
        override fun isModelAssetPresent(): Boolean = true
        override suspend fun ensureModelLoaded(): Result<Unit> = Result.success(Unit)
        override suspend fun captureSingleCommand(
            config: CommandCaptureConfig,
            onPartialTranscript: (String) -> Unit,
        ): CommandCaptureResult = result
        override fun cancel() = Unit
        override fun releaseResources() = Unit
    }

    private class GrantedMicPermissionManager : MicrophonePermissionManager {
        override fun getStatus() = MicrophonePermissionStatus.GRANTED
        override fun isGranted() = true
        override fun recordDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.GRANTED
        override fun openAppSettings() = Unit
    }

    private class GrantedNotificationPermissionChecker : NotificationPermissionChecker {
        override fun isGranted(): Boolean = true
        override fun requiresRuntimePermission(): Boolean = true
    }

    private class InMemoryBgSettingsStore : BackgroundSettingsStore {
        private var current = BackgroundAssistantSettings()
        override fun load(): BackgroundAssistantSettings = current
        override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
            current = settings
            return settings
        }
    }
}

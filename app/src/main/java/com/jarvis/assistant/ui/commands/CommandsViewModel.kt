package com.jarvis.assistant.ui.commands

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.core.common.AliasNormalizer
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.domain.usecase.SaveCommandUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class CommandsViewModel(
    private val repository: CommandRepository,
    private val interpreter: com.jarvis.assistant.domain.interpreter.CommandInterpreter =
        com.jarvis.assistant.domain.interpreter.CommandInterpreter(repository),
    private val executionCoordinator: com.jarvis.assistant.device.control.CommandExecutionCoordinator? = null,
    private val deviceActionExecutor: com.jarvis.assistant.device.control.DeviceActionExecutor? = null,
    private val speechRecognitionEngine: com.jarvis.assistant.speech.engine.SpeechRecognitionEngine? = null,
    private val wakeWordDetectionEngine: com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine? = null,
    private val saveCommandUseCase: SaveCommandUseCase = SaveCommandUseCase(repository),
) : ViewModel() {

    private val speechCommandBridge = com.jarvis.assistant.speech.integration.SpeechCommandBridge(interpreter)
    private val confirmationHandler = com.jarvis.assistant.device.control.ActionConfirmationHandler()
    private val searchQuery = MutableStateFlow("")
    private val selectedCategory = MutableStateFlow<CommandCategory?>(null)
    private val cachedAllCommands = MutableStateFlow<List<CommandItem>>(emptyList())
    private val _uiState = MutableStateFlow(CommandsUiState())
    val uiState: StateFlow<CommandsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                repository.ensureSeeded()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Unable to initialize local command database.",
                    )
                }
            }
        }

        // Maintain reactive full snapshot so Command Tester avoids scanning Room per keystroke.
        viewModelScope.launch {
            repository.observeCommands(query = "", category = null)
                .catch { /* Handled by filtered flow below */ }
                .collect { all ->
                    cachedAllCommands.value = all
                }
        }

        // Observe foreground speech recognition engine state (never loads model automatically).
        speechRecognitionEngine?.let { engine ->
            viewModelScope.launch {
                engine.snapshot.collect { snap ->
                    _uiState.update { current ->
                        current.copy(
                            voiceTestState = current.voiceTestState.copy(snapshot = snap),
                        )
                    }
                }
            }
        }

        // Observe foreground wake word engine state & diagnostics (never loads model automatically).
        wakeWordDetectionEngine?.let { engine ->
            viewModelScope.launch {
                engine.snapshot.collect { snap ->
                    _uiState.update { current ->
                        current.copy(
                            wakeWordTestState = current.wakeWordTestState.copy(snapshot = snap),
                        )
                    }
                }
            }
            viewModelScope.launch {
                engine.diagnosticSnapshot.collect { diag ->
                    _uiState.update { current ->
                        current.copy(
                            wakeWordTestState = current.wakeWordTestState.copy(diagnostics = diag),
                        )
                    }
                }
            }
        }

        val commandsFlow = combine(searchQuery, selectedCategory) { query, category ->
            query to category
        }.flatMapLatest { (query, category) ->
            repository.observeCommands(query = query, category = category)
        }

        viewModelScope.launch {
            combine(
                commandsFlow,
                repository.observeSummary(),
                searchQuery,
                selectedCategory,
            ) { commands, summary, query, category ->
                Triple(commands, summary, query to category)
            }
                .catch { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = error.message ?: "Failed to read local commands.",
                        )
                    }
                }
                .collect { (commands, summary, filters) ->
                    val (query, category) = filters
                    _uiState.update { current ->
                        val refreshedDetail = current.detailCommand?.let { open ->
                            commands.find { it.id == open.id }
                        }
                        current.copy(
                            isLoading = false,
                            searchQuery = query,
                            selectedCategory = category,
                            commands = commands,
                            summary = summary,
                            detailCommand = refreshedDetail ?: current.detailCommand?.takeIf {
                                summary.totalCommands > 0 && commands.isEmpty() && query.isNotBlank()
                            },
                        )
                    }
                }
        }
    }

    fun onSearchQueryChanged(query: String) {
        searchQuery.value = query
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectCategory(category: CommandCategory?) {
        selectedCategory.value = category
        _uiState.update { it.copy(selectedCategory = category) }
    }

    fun openCommandDetail(command: CommandItem) {
        _uiState.update { it.copy(detailCommand = command) }
    }

    fun dismissCommandDetail() {
        _uiState.update { it.copy(detailCommand = null) }
    }

    fun openCreateEditor() {
        _uiState.update {
            it.copy(
                editorState = CommandEditorState(
                    category = it.selectedCategory ?: CommandCategory.GENERAL,
                    actionType = when (it.selectedCategory) {
                        CommandCategory.APPLICATION -> CommandActionType.OPEN_APP
                        CommandCategory.MEDIA -> CommandActionType.MEDIA_PLAY_PAUSE
                        CommandCategory.SYSTEM -> CommandActionType.CUSTOM
                        else -> CommandActionType.CUSTOM
                    },
                ),
                errorMessage = null,
            )
        }
    }

    fun openEditEditor(command: CommandItem) {
        _uiState.update {
            it.copy(
                detailCommand = null,
                editorState = CommandEditorState(
                    editingCommandId = command.id,
                    isBuiltIn = command.isBuiltIn,
                    displayName = command.displayName,
                    intentId = command.intentId,
                    description = command.description,
                    category = command.category,
                    actionType = command.actionType,
                    targetAppName = command.targetAppName.orEmpty(),
                    targetPackageName = command.targetPackageName.orEmpty(),
                    isEnabled = command.isEnabled,
                    requiresConfirmation = command.requiresConfirmation,
                    aliases = command.aliases.map { alias -> alias.originalPhrase },
                ),
                errorMessage = null,
            )
        }
    }

    fun dismissEditor() {
        _uiState.update { it.copy(editorState = null) }
    }

    fun updateEditor(transform: (CommandEditorState) -> CommandEditorState) {
        _uiState.update { current ->
            val editor = current.editorState ?: return@update current
            current.copy(editorState = transform(editor).copy(validationError = null))
        }
    }

    fun addAliasToEditor() {
        _uiState.update { current ->
            val editor = current.editorState ?: return@update current
            val raw = editor.aliasInput.trim().replace(Regex("\\s+"), " ")
            val normalized = AliasNormalizer.normalize(raw)
            if (normalized.isEmpty()) {
                return@update current.copy(
                    editorState = editor.copy(aliasError = "Alias phrase cannot be empty."),
                )
            }
            val alreadyInDraft = editor.aliases.any { AliasNormalizer.normalize(it) == normalized }
            if (alreadyInDraft) {
                return@update current.copy(
                    editorState = editor.copy(
                        aliasError = "Duplicate alias \"$raw\" already added.",
                    ),
                )
            }
            current.copy(
                editorState = editor.copy(
                    aliases = editor.aliases + raw,
                    aliasInput = "",
                    aliasError = null,
                    validationError = null,
                ),
            )
        }
    }

    fun removeAliasFromEditor(alias: String) {
        _uiState.update { current ->
            val editor = current.editorState ?: return@update current
            current.copy(
                editorState = editor.copy(
                    aliases = editor.aliases.filterNot { it == alias },
                    aliasError = null,
                    validationError = null,
                ),
            )
        }
    }

    fun saveEditor() {
        val editor = _uiState.value.editorState ?: return
        if (editor.isSaving) return

        // If the user typed a pending alias without pressing Add, include it cleanly.
        val pendingAlias = editor.aliasInput.trim()
        val combinedAliases = if (pendingAlias.isNotEmpty()) {
            val normalizedPending = AliasNormalizer.normalize(pendingAlias)
            if (editor.aliases.any { AliasNormalizer.normalize(it) == normalizedPending }) {
                _uiState.update {
                    it.copy(
                        editorState = editor.copy(
                            aliasError = "Duplicate alias \"$pendingAlias\" already added.",
                        ),
                    )
                }
                return
            }
            editor.aliases + pendingAlias
        } else {
            editor.aliases
        }

        _uiState.update {
            it.copy(
                editorState = editor.copy(
                    aliases = combinedAliases,
                    aliasInput = "",
                    aliasError = null,
                    validationError = null,
                    isSaving = true,
                ),
            )
        }

        viewModelScope.launch {
            val draft = CommandDraft(
                id = editor.editingCommandId,
                intentId = editor.intentId,
                displayName = editor.displayName,
                description = editor.description,
                category = editor.category,
                actionType = editor.actionType,
                targetAppName = editor.targetAppName.takeIf { it.isNotBlank() },
                targetPackageName = editor.targetPackageName.takeIf { it.isNotBlank() },
                isEnabled = editor.isEnabled,
                requiresConfirmation = editor.requiresConfirmation,
                aliases = combinedAliases,
            )

            when (val result = saveCommandUseCase(draft)) {
                is CommandOperationResult.Success -> {
                    _uiState.update {
                        it.copy(
                            editorState = null,
                            feedbackMessage = result.message,
                            errorMessage = null,
                        )
                    }
                }
                is CommandOperationResult.ValidationError -> {
                    _uiState.update {
                        it.copy(
                            editorState = it.editorState?.copy(
                                isSaving = false,
                                validationError = result.message,
                            ),
                        )
                    }
                }
                is CommandOperationResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            editorState = it.editorState?.copy(
                                isSaving = false,
                                validationError = result.message,
                            ),
                            errorMessage = result.message,
                        )
                    }
                }
            }
        }
    }

    fun toggleCommandEnabled(command: CommandItem, enabled: Boolean) {
        viewModelScope.launch {
            when (val result = repository.setCommandEnabled(command.id, enabled)) {
                is CommandOperationResult.Success -> {
                    _uiState.update {
                        it.copy(
                            feedbackMessage = result.message,
                            errorMessage = null,
                        )
                    }
                }
                is CommandOperationResult.ValidationError -> {
                    _uiState.update { it.copy(errorMessage = result.message) }
                }
                is CommandOperationResult.Failure -> {
                    _uiState.update { it.copy(errorMessage = result.message) }
                }
            }
        }
    }

    fun requestDeleteCommand(command: CommandItem) {
        if (command.isBuiltIn) {
            _uiState.update {
                it.copy(
                    errorMessage = "Built-in commands cannot be permanently deleted. You can disable them instead.",
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                detailCommand = null,
                deleteCandidate = command,
            )
        }
    }

    fun dismissDeleteDialog() {
        _uiState.update { it.copy(deleteCandidate = null) }
    }

    fun confirmDeleteCommand() {
        val candidate = _uiState.value.deleteCandidate ?: return
        _uiState.update { it.copy(deleteCandidate = null) }
        viewModelScope.launch {
            when (val result = repository.deleteCommand(candidate.id)) {
                is CommandOperationResult.Success -> {
                    _uiState.update {
                        it.copy(
                            feedbackMessage = result.message,
                            errorMessage = null,
                        )
                    }
                }
                is CommandOperationResult.ValidationError -> {
                    _uiState.update { it.copy(errorMessage = result.message) }
                }
                is CommandOperationResult.Failure -> {
                    _uiState.update { it.copy(errorMessage = result.message) }
                }
            }
        }
    }

    fun toggleTesterExpanded() {
        _uiState.update {
            it.copy(testerState = it.testerState.copy(isExpanded = !it.testerState.isExpanded))
        }
    }

    fun onTesterInputChanged(text: String) {
        _uiState.update {
            it.copy(testerState = it.testerState.copy(inputText = text))
        }
    }

    fun analyzeTesterInput(
        explicitInput: String? = null,
        source: com.jarvis.assistant.device.control.ExecutionSource =
            com.jarvis.assistant.device.control.ExecutionSource.TEXT_TEST,
    ) {
        val rawInput = explicitInput ?: _uiState.value.testerState.inputText
        val snapshot = cachedAllCommands.value
        if (snapshot.isNotEmpty() || !_uiState.value.isLoading) {
            val interpretation = if (source == com.jarvis.assistant.device.control.ExecutionSource.VOICE_FOREGROUND_TEST) {
                speechCommandBridge.interpretTranscript(transcript = rawInput, commands = snapshot)
            } else {
                interpreter.interpret(rawInput = rawInput, commands = snapshot)
            }
            _uiState.update {
                it.copy(
                    testerState = it.testerState.copy(
                        isExpanded = true,
                        inputText = rawInput,
                        result = interpretation,
                        executionResult = null,
                        pendingConfirmation = null,
                        activeExecutionSource = source,
                    ),
                )
            }
        } else {
            viewModelScope.launch {
                val interpretation = if (source == com.jarvis.assistant.device.control.ExecutionSource.VOICE_FOREGROUND_TEST) {
                    speechCommandBridge.interpretTranscriptFromDatabase(rawInput)
                } else {
                    interpreter.interpretFromDatabase(rawInput)
                }
                _uiState.update {
                    it.copy(
                        testerState = it.testerState.copy(
                            isExpanded = true,
                            inputText = rawInput,
                            result = interpretation,
                            executionResult = null,
                            pendingConfirmation = null,
                            activeExecutionSource = source,
                        ),
                    )
                }
            }
        }
    }

    fun toggleVoiceTestExpanded() {
        _uiState.update {
            it.copy(voiceTestState = it.voiceTestState.copy(isExpanded = !it.voiceTestState.isExpanded))
        }
    }

    fun loadVoiceModel() {
        val engine = speechRecognitionEngine ?: return
        viewModelScope.launch { engine.loadModel() }
    }

    fun unloadVoiceModel() {
        speechRecognitionEngine?.unloadModel()
    }

    fun startVoiceListening() {
        speechRecognitionEngine?.startListening()
    }

    fun stopVoiceListening() {
        speechRecognitionEngine?.stopListening()
    }

    fun cancelVoiceListening() {
        speechRecognitionEngine?.cancelListening()
    }

    fun clearVoiceTranscript() {
        speechRecognitionEngine?.clearTranscript()
    }

    fun refreshVoicePermission() {
        speechRecognitionEngine?.refreshPermissionStatus()
    }

    fun recordVoicePermissionDenial(shouldShowRationale: Boolean) {
        speechRecognitionEngine?.recordPermissionDenial(shouldShowRationale)
    }

    fun openVoicePermissionSettings() {
        speechRecognitionEngine?.openAppPermissionSettings()
    }

    fun onVoiceHostBackgrounded() {
        speechRecognitionEngine?.onAppBackgrounded()
    }

    fun toggleWakeWordTestExpanded() {
        _uiState.update {
            it.copy(wakeWordTestState = it.wakeWordTestState.copy(isExpanded = !it.wakeWordTestState.isExpanded))
        }
    }

    fun loadWakeWordModel() {
        val engine = wakeWordDetectionEngine ?: return
        viewModelScope.launch { engine.loadModel() }
    }

    fun unloadWakeWordModel() {
        wakeWordDetectionEngine?.unloadModel()
    }

    fun startWakeWordListening() {
        // Ensure Vosk is stopped before requesting Wake Word mic ownership.
        speechRecognitionEngine?.cancelListening()
        wakeWordDetectionEngine?.startListening()
    }

    fun stopWakeWordListening() {
        wakeWordDetectionEngine?.stopListening()
    }

    fun resetWakeWordTest() {
        wakeWordDetectionEngine?.resetTest()
    }

    fun refreshWakeWordStatus() {
        wakeWordDetectionEngine?.refreshStatus()
    }

    fun recordWakeWordPermissionDenial(shouldShowRationale: Boolean) {
        wakeWordDetectionEngine?.recordPermissionDenial(shouldShowRationale)
    }

    fun openWakeWordPermissionSettings() {
        wakeWordDetectionEngine?.openAppPermissionSettings()
    }

    fun onWakeWordHostBackgrounded() {
        wakeWordDetectionEngine?.onAppBackgrounded()
    }

    fun toggleWakeWordDiagnosticsExpanded() {
        _uiState.update {
            it.copy(
                wakeWordTestState = it.wakeWordTestState.copy(
                    isDiagnosticsExpanded = !it.wakeWordTestState.isDiagnosticsExpanded,
                ),
            )
        }
    }

    fun selectWakeWordAudioSource(option: com.jarvis.assistant.wakeword.diagnostic.WakeWordAudioSourceOption) {
        wakeWordDetectionEngine?.setDiagnosticAudioSource(option)
    }

    fun selectWakeWordMelExtractionMode(mode: com.jarvis.assistant.wakeword.diagnostic.MelExtractionMode) {
        wakeWordDetectionEngine?.setDiagnosticMelExtractionMode(mode)
    }

    fun setWakeWordObservationOnlyMode(enabled: Boolean) {
        wakeWordDetectionEngine?.setObservationOnlyMode(enabled)
    }

    fun buildWakeWordDiagnosticReport(): String {
        return wakeWordDetectionEngine?.exportDiagnosticReport() ?: "Wake word engine unavailable."
    }

    /**
     * Expands the existing Phase 05 Voice Test card without auto-starting Vosk or executing commands.
     */
    fun continueFromWakeWordToVoiceTest() {
        wakeWordDetectionEngine?.stopListening()
        _uiState.update {
            it.copy(
                voiceTestState = it.voiceTestState.copy(isExpanded = true),
            )
        }
    }

    /**
     * Routes the exact Vosk final transcript through [SpeechCommandBridge] -> Phase 03 [CommandInterpreter].
     * Never executes any command automatically.
     */
    fun analyzeVoiceTranscript() {
        val transcript = _uiState.value.voiceTestState.snapshot.finalResult?.transcript.orEmpty()
        if (transcript.isBlank()) return
        analyzeTesterInput(
            explicitInput = transcript,
            source = com.jarvis.assistant.device.control.ExecutionSource.VOICE_FOREGROUND_TEST,
        )
    }

    /**
     * Triggered ONLY by explicit user tap on Execute. Never runs automatically on Analyze.
     */
    fun requestExecuteTester(selectedPackageOverride: String? = null) {
        val tester = _uiState.value.testerState
        val interpretation = tester.result ?: return
        val coordinator = executionCoordinator ?: return
        if (!tester.canExecute || tester.isExecuting) return

        // Show explicit confirmation dialog before sensitive actions (always for SHOW_POWER_MENU).
        if (selectedPackageOverride == null &&
            interpretation is com.jarvis.assistant.domain.model.InterpretationResult.ConfirmedMatch
        ) {
            val match = interpretation.match
            if (confirmationHandler.requiresConfirmation(match.actionType, match.requiresConfirmation)) {
                val prompt = confirmationHandler.buildPrompt(match.actionType, match.displayName)
                _uiState.update {
                    it.copy(
                        testerState = it.testerState.copy(pendingConfirmation = prompt),
                    )
                }
                return
            }
        }

        executeTesterInternal(
            coordinator = coordinator,
            interpretation = interpretation,
            confirmedByUser = false,
            selectedPackageOverride = selectedPackageOverride,
        )
    }

    fun confirmTesterExecution() {
        val tester = _uiState.value.testerState
        val interpretation = tester.result ?: return
        val coordinator = executionCoordinator ?: return
        _uiState.update {
            it.copy(testerState = it.testerState.copy(pendingConfirmation = null))
        }
        executeTesterInternal(
            coordinator = coordinator,
            interpretation = interpretation,
            confirmedByUser = true,
            selectedPackageOverride = null,
        )
    }

    fun dismissTesterConfirmation() {
        _uiState.update {
            it.copy(testerState = it.testerState.copy(pendingConfirmation = null))
        }
    }

    fun openTesterConsent() {
        _uiState.update {
            it.copy(testerState = it.testerState.copy(showAccessibilityConsent = true))
        }
    }

    fun dismissTesterConsent() {
        deviceActionExecutor?.refreshCapabilities()
        _uiState.update {
            it.copy(testerState = it.testerState.copy(showAccessibilityConsent = false))
        }
    }

    private fun executeTesterInternal(
        coordinator: com.jarvis.assistant.device.control.CommandExecutionCoordinator,
        interpretation: com.jarvis.assistant.domain.model.InterpretationResult,
        confirmedByUser: Boolean,
        selectedPackageOverride: String?,
    ) {
        _uiState.update {
            it.copy(testerState = it.testerState.copy(isExecuting = true))
        }
        viewModelScope.launch {
            val activeSource = _uiState.value.testerState.activeExecutionSource
            val controlResult = coordinator.execute(
                interpretation = interpretation,
                source = activeSource,
                confirmedByUser = confirmedByUser,
                selectedPackageOverride = selectedPackageOverride,
            )
            _uiState.update {
                it.copy(
                    testerState = it.testerState.copy(
                        isExecuting = false,
                        executionResult = controlResult,
                        pendingConfirmation = if (controlResult.status == com.jarvis.assistant.device.control.ControlResultStatus.CONFIRMATION_REQUIRED) {
                            com.jarvis.assistant.device.control.ConfirmationPrompt(
                                title = "CONFIRM ACTION",
                                message = controlResult.explanation,
                            )
                        } else {
                            null
                        },
                    ),
                )
            }
        }
    }

    fun clearTester() {
        _uiState.update {
            it.copy(
                testerState = it.testerState.copy(
                    inputText = "",
                    result = null,
                    isExecuting = false,
                    executionResult = null,
                    pendingConfirmation = null,
                ),
            )
        }
    }

    fun dismissFeedback() {
        _uiState.update { it.copy(feedbackMessage = null, errorMessage = null) }
    }

    companion object {
        fun factory(
            repository: CommandRepository,
            interpreter: com.jarvis.assistant.domain.interpreter.CommandInterpreter =
                com.jarvis.assistant.domain.interpreter.CommandInterpreter(repository),
            executionCoordinator: com.jarvis.assistant.device.control.CommandExecutionCoordinator? = null,
            deviceActionExecutor: com.jarvis.assistant.device.control.DeviceActionExecutor? = null,
            speechRecognitionEngine: com.jarvis.assistant.speech.engine.SpeechRecognitionEngine? = null,
            wakeWordDetectionEngine: com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine? = null,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return CommandsViewModel(
                        repository = repository,
                        interpreter = interpreter,
                        executionCoordinator = executionCoordinator,
                        deviceActionExecutor = deviceActionExecutor,
                        speechRecognitionEngine = speechRecognitionEngine,
                        wakeWordDetectionEngine = wakeWordDetectionEngine,
                    ) as T
                }
            }
    }
}

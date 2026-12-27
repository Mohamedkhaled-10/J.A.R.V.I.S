package com.jarvis.assistant.ui.commands

import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.model.InterpretationResult

data class CommandEditorState(
    val editingCommandId: Long? = null,
    val isBuiltIn: Boolean = false,
    val displayName: String = "",
    val intentId: String = "",
    val description: String = "",
    val category: CommandCategory = CommandCategory.GENERAL,
    val actionType: CommandActionType = CommandActionType.CUSTOM,
    val targetAppName: String = "",
    val targetPackageName: String = "",
    val isEnabled: Boolean = true,
    val requiresConfirmation: Boolean = false,
    val aliases: List<String> = emptyList(),
    val aliasInput: String = "",
    val aliasError: String? = null,
    val validationError: String? = null,
    val isSaving: Boolean = false,
) {
    val isEditing: Boolean get() = editingCommandId != null
}

data class CommandTesterState(
    val isExpanded: Boolean = true,
    val inputText: String = "",
    val result: InterpretationResult? = null,
    val isExecuting: Boolean = false,
    val executionResult: com.jarvis.assistant.device.control.ControlResult? = null,
    val pendingConfirmation: com.jarvis.assistant.device.control.ConfirmationPrompt? = null,
    val showAccessibilityConsent: Boolean = false,
    val activeExecutionSource: com.jarvis.assistant.device.control.ExecutionSource =
        com.jarvis.assistant.device.control.ExecutionSource.TEXT_TEST,
) {
    val canExecute: Boolean
        get() = when (val r = result) {
            is InterpretationResult.ConfirmedMatch ->
                r.match.actionType != CommandActionType.CUSTOM
            is InterpretationResult.DynamicIntent ->
                r.actionType == CommandActionType.OPEN_APP
            else -> false
        }

    val executionDisabledReason: String?
        get() = when (val r = result) {
            null -> null
            is InterpretationResult.ConfirmedMatch ->
                if (r.match.actionType == CommandActionType.CUSTOM) {
                    "CUSTOM actions are not executable in Phase 04."
                } else {
                    null
                }
            is InterpretationResult.DynamicIntent ->
                if (r.actionType != CommandActionType.OPEN_APP) {
                    "Only dynamic OPEN_APP requests can be executed."
                } else {
                    null
                }
            is InterpretationResult.Suggestion ->
                "Fuzzy suggestions cannot be executed directly. Refine or enter the exact command phrase."
            is InterpretationResult.Ambiguous ->
                "Ambiguous results cannot be executed automatically. Clarify your phrase first."
            is InterpretationResult.NoMatch ->
                "No matching command found to execute."
            is InterpretationResult.InvalidInput ->
                "Invalid input cannot be executed."
        }
}

data class VoiceDiagnosticsUiState(
    val primaryTranscript: String = "",
    val alternatives: List<com.jarvis.assistant.speech.model.SpeechAlternative> = emptyList(),
    val selectedTranscript: String? = null,
    val selectionReason: com.jarvis.assistant.speech.model.CandidateSelectionReason? = null,
    val interpretationSummary: String = "",
    val acceptanceStatus: com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus? = null,
)

data class VoiceTestUiState(
    val isExpanded: Boolean = true,
    val snapshot: com.jarvis.assistant.speech.engine.SpeechEngineSnapshot =
        com.jarvis.assistant.speech.engine.SpeechEngineSnapshot(),
    val lastAnalysisDiagnostics: VoiceDiagnosticsUiState? = null,
)

data class WakeWordTestUiState(
    val isExpanded: Boolean = true,
    val isDiagnosticsExpanded: Boolean = false,
    val snapshot: com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot =
        com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot(),
    val diagnostics: com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticSnapshot =
        com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticSnapshot(),
)

data class CommandsUiState(
    val isLoading: Boolean = true,
    val searchQuery: String = "",
    val selectedCategory: CommandCategory? = null,
    val categories: List<CommandCategory> = CommandCategory.entries,
    val commands: List<CommandItem> = emptyList(),
    val summary: CommandSummary = CommandSummary(),
    val wakeWordTestState: WakeWordTestUiState = WakeWordTestUiState(),
    val voiceTestState: VoiceTestUiState = VoiceTestUiState(),
    val testerState: CommandTesterState = CommandTesterState(),
    val detailCommand: CommandItem? = null,
    val editorState: CommandEditorState? = null,
    val deleteCandidate: CommandItem? = null,
    val feedbackMessage: String? = null,
    val errorMessage: String? = null,
) {
    val activeCategoryTitle: String
        get() = selectedCategory?.pluralTitle ?: "All"
}

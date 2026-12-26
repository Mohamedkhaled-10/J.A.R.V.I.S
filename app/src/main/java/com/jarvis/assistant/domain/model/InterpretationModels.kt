package com.jarvis.assistant.domain.model

enum class MatchStrategy(val label: String) {
    EXACT_ALIAS("Exact Alias Match"),
    POLITE_NORMALIZED("Polite-Phrase Normalized Match"),
    FUZZY_SUGGESTION("Conservative Fuzzy Suggestion"),
    SYSTEM_SAFETY_DISAMBIGUATION("System Safety Disambiguation"),
    DYNAMIC_APP_PATTERN("Dynamic Open-App Pattern"),
}

enum class MatchConfidence(val label: String) {
    EXACT("EXACT"),
    HIGH("HIGH"),
    MEDIUM("MEDIUM"),
    LOW("LOW"),
    DYNAMIC("DYNAMIC"),
    NONE("NONE"),
}

enum class DynamicResolutionStatus(val label: String) {
    NOT_RESOLVED("NOT_RESOLVED"),
}

data class CommandMatch(
    val commandId: Long,
    val intentId: String,
    val displayName: String,
    val description: String,
    val category: CommandCategory,
    val actionType: CommandActionType,
    val matchedAlias: String,
    val normalizedAlias: String,
    val strategy: MatchStrategy,
    val confidence: MatchConfidence,
    val similarityScore: Double,
    val requiresConfirmation: Boolean,
    val targetAppName: String? = null,
    val targetPackageName: String? = null,
)

/**
 * Strongly typed output of the local-first J.A.R.V.I.S Command Intelligence Engine.
 *
 * All results are pure data interpretations — Phase 03 NEVER executes commands.
 */
sealed class InterpretationResult {
    abstract val originalInput: String
    abstract val normalizedInput: String

    data class ConfirmedMatch(
        override val originalInput: String,
        override val normalizedInput: String,
        val match: CommandMatch,
    ) : InterpretationResult()

    data class Suggestion(
        override val originalInput: String,
        override val normalizedInput: String,
        val candidate: CommandMatch,
        val explanation: String,
        val requiresUserConfirmation: Boolean = true,
    ) : InterpretationResult()

    data class Ambiguous(
        override val originalInput: String,
        override val normalizedInput: String,
        val candidates: List<CommandMatch>,
        val explanation: String,
        val requiresClarification: Boolean = true,
    ) : InterpretationResult()

    data class DynamicIntent(
        override val originalInput: String,
        override val normalizedInput: String,
        val actionType: CommandActionType,
        val requestedAppName: String,
        val resolutionStatus: DynamicResolutionStatus = DynamicResolutionStatus.NOT_RESOLVED,
        val explanation: String,
    ) : InterpretationResult()

    data class NoMatch(
        override val originalInput: String,
        override val normalizedInput: String,
        val explanation: String,
        val matchedDisabledCommandName: String? = null,
    ) : InterpretationResult()

    data class InvalidInput(
        override val originalInput: String,
        override val normalizedInput: String,
        val reason: String,
    ) : InterpretationResult()
}

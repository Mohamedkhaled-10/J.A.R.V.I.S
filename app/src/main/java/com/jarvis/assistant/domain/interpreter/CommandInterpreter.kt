package com.jarvis.assistant.domain.interpreter

import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.domain.model.MatchConfidence
import com.jarvis.assistant.domain.model.MatchStrategy
import com.jarvis.assistant.domain.repository.CommandRepository
import kotlinx.coroutines.flow.first

/**
 * Pure Kotlin, local-first Command Intelligence Engine.
 *
 * Transforms an English text phrase into a strongly typed [InterpretationResult]
 * using live command definitions from the local Room repository.
 *
 * NEVER executes commands, queries installed apps, accesses the network,
 * or modifies database state.
 */
class CommandInterpreter(
    private val commandRepository: CommandRepository? = null,
    private val normalizer: TextNormalizer = TextNormalizer(),
    private val aliasMatcher: AliasMatcher = AliasMatcher(normalizer),
    private val matchRanker: MatchRanker = MatchRanker(),
    private val intentResolver: IntentResolver = IntentResolver(),
) {

    suspend fun loadCommandsSnapshot(): List<CommandItem> {
        val repository = commandRepository ?: return emptyList()
        return repository.observeCommands().first()
    }

    /**
     * Interprets [rawInput] against the live Room database.
     * Wraps unexpected repository errors into a safe [InterpretationResult.NoMatch].
     */
    suspend fun interpretFromDatabase(rawInput: String): InterpretationResult {
        if (commandRepository == null) {
            return InterpretationResult.NoMatch(
                originalInput = rawInput,
                normalizedInput = normalizer.normalize(rawInput).refined,
                explanation = "Command repository is not connected.",
            )
        }

        return try {
            val commands = loadCommandsSnapshot()
            interpret(rawInput = rawInput, commands = commands)
        } catch (e: Exception) {
            InterpretationResult.NoMatch(
                originalInput = rawInput,
                normalizedInput = normalizer.normalize(rawInput).refined,
                explanation = "Unable to read local command database: ${e.message ?: "unexpected error"}.",
            )
        }
    }

    /**
     * Interprets [rawInput] deterministically against a cached snapshot of [commands]
     * so repeated keystrokes / tests avoid redundant database table scans.
     */
    fun interpret(
        rawInput: String,
        commands: List<CommandItem>,
    ): InterpretationResult {
        val normalized = normalizer.normalize(rawInput)
        if (normalized.basic.isBlank() || normalized.refined.isBlank()) {
            return InterpretationResult.InvalidInput(
                originalInput = rawInput,
                normalizedInput = normalized.refined,
                reason = "Input is empty or contains no recognizable command words.",
            )
        }

        val enabledCommands = commands.filter { it.isEnabled }
        val disabledCommands = commands.filterNot { it.isEnabled }

        // STAGE 1 — Exact normalized alias match on basic normalized phrase
        val exactBasic = aliasMatcher.findExactMatches(
            phrase = normalized.basic,
            commands = enabledCommands,
            strategy = MatchStrategy.EXACT_ALIAS,
            confidence = MatchConfidence.EXACT,
            score = 1.0,
        )
        if (exactBasic.size == 1) {
            return InterpretationResult.ConfirmedMatch(
                originalInput = rawInput,
                normalizedInput = normalized.basic,
                match = exactBasic.first(),
            )
        }
        if (exactBasic.size > 1) {
            return InterpretationResult.Ambiguous(
                originalInput = rawInput,
                normalizedInput = normalized.basic,
                candidates = matchRanker.rank(exactBasic).candidates,
                explanation = "Multiple enabled commands matched this exact phrase. Please clarify.",
            )
        }

        // Check whether a disabled command matched Stage 1
        val disabledExactBasic = aliasMatcher.findExactMatches(
            phrase = normalized.basic,
            commands = disabledCommands,
            strategy = MatchStrategy.EXACT_ALIAS,
            confidence = MatchConfidence.NONE,
            score = 1.0,
        )
        if (disabledExactBasic.isNotEmpty()) {
            val disabled = disabledExactBasic.first()
            return InterpretationResult.NoMatch(
                originalInput = rawInput,
                normalizedInput = normalized.basic,
                matchedDisabledCommandName = disabled.displayName,
                explanation = "Matched command \"${disabled.displayName}\" (${disabled.intentId}), but it is currently disabled in the registry.",
            )
        }

        // STAGE 2 — Polite-phrase / wake-word normalized exact match
        if (normalized.refined != normalized.basic) {
            val exactRefined = aliasMatcher.findExactMatches(
                phrase = normalized.refined,
                commands = enabledCommands,
                strategy = MatchStrategy.POLITE_NORMALIZED,
                confidence = MatchConfidence.HIGH,
                score = 0.95,
            )
            if (exactRefined.size == 1) {
                return InterpretationResult.ConfirmedMatch(
                    originalInput = rawInput,
                    normalizedInput = normalized.refined,
                    match = exactRefined.first(),
                )
            }
            if (exactRefined.size > 1) {
                return InterpretationResult.Ambiguous(
                    originalInput = rawInput,
                    normalizedInput = normalized.refined,
                    candidates = matchRanker.rank(exactRefined).candidates,
                    explanation = "Multiple enabled commands matched after polite-phrase normalization. Please clarify.",
                )
            }

            val disabledExactRefined = aliasMatcher.findExactMatches(
                phrase = normalized.refined,
                commands = disabledCommands,
                strategy = MatchStrategy.POLITE_NORMALIZED,
                confidence = MatchConfidence.NONE,
                score = 0.95,
            )
            if (disabledExactRefined.isNotEmpty()) {
                val disabled = disabledExactRefined.first()
                return InterpretationResult.NoMatch(
                    originalInput = rawInput,
                    normalizedInput = normalized.refined,
                    matchedDisabledCommandName = disabled.displayName,
                    explanation = "Matched command \"${disabled.displayName}\" (${disabled.intentId}), but it is currently disabled in the registry.",
                )
            }
        }

        // Safety Gate — ambiguous "turn off the phone" phrases never silently lock or shut down
        intentResolver.checkAmbiguousPowerPhrase(normalized, enabledCommands)?.let {
            return it
        }

        // Unsupported close/stop app requests must NOT turn into fuzzy app-open suggestions
        if (intentResolver.isUnsupportedCloseOrStopPhrase(normalized.refined)) {
            return InterpretationResult.NoMatch(
                originalInput = rawInput,
                normalizedInput = normalized.refined,
                explanation = "Unsupported command: closing or turning off applications is not implemented yet.",
            )
        }

        // STAGE 3 & 4 — Conservative fuzzy suggestions + ambiguity detection
        val fuzzyRaw = aliasMatcher.findFuzzyCandidates(
            phrase = normalized.refined,
            commands = enabledCommands,
        )
        val ranked = matchRanker.rank(fuzzyRaw)

        if (ranked.isAmbiguous && ranked.candidates.size >= 2) {
            return InterpretationResult.Ambiguous(
                originalInput = rawInput,
                normalizedInput = normalized.refined,
                candidates = ranked.candidates,
                explanation = "Multiple commands have similar match scores. Clarification is required before proceeding.",
                requiresClarification = true,
            )
        }

        if (ranked.candidates.isNotEmpty()) {
            val best = ranked.candidates.first()
            return InterpretationResult.Suggestion(
                originalInput = rawInput,
                normalizedInput = normalized.refined,
                candidate = best,
                explanation = "Closest match is \"${best.displayName}\" via fuzzy similarity (${formatPercent(best.similarityScore)}). Confirmation is required — fuzzy matches are never auto-confirmed.",
                requiresUserConfirmation = true,
            )
        }

        // Dynamic OPEN_APP fallback (only when no specific command or close typo matched)
        intentResolver.resolveDynamicOpenApp(normalized)?.let {
            return it
        }

        return InterpretationResult.NoMatch(
            originalInput = rawInput,
            normalizedInput = normalized.refined,
            explanation = "No matching command or alias found in the local registry.",
        )
    }

    private fun formatPercent(score: Double): String = "${(score * 100).toInt()}%"
}

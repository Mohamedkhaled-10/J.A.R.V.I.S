package com.jarvis.assistant.domain.interpreter

import com.jarvis.assistant.domain.model.CommandMatch
import kotlin.math.abs

data class RankedCandidates(
    val candidates: List<CommandMatch>,
    val isAmbiguous: Boolean,
)

/**
 * Deduplicates candidates by command ID, ranks deterministically by score
 * then intent ID, and detects close ties requiring user clarification.
 */
class MatchRanker {

    fun rank(rawCandidates: List<CommandMatch>): RankedCandidates {
        if (rawCandidates.isEmpty()) {
            return RankedCandidates(emptyList(), isAmbiguous = false)
        }

        // Deduplicate by commandId keeping the highest-scoring alias match for each command.
        val deduplicated = rawCandidates
            .groupBy { it.commandId }
            .values
            .map { group ->
                group.maxWith(
                    compareBy<CommandMatch> { it.similarityScore }
                        .thenByDescending { it.requiresConfirmation },
                )
            }
            .sortedWith(
                compareByDescending<CommandMatch> { it.similarityScore }
                    .thenBy { it.intentId },
            )

        if (deduplicated.size < 2) {
            return RankedCandidates(deduplicated, isAmbiguous = false)
        }

        val topScore = deduplicated[0].similarityScore
        val runnerUpScore = deduplicated[1].similarityScore
        val isAmbiguous = abs(topScore - runnerUpScore) <= AMBIGUITY_SCORE_WINDOW

        return RankedCandidates(
            candidates = if (isAmbiguous) {
                deduplicated.filter { abs(topScore - it.similarityScore) <= AMBIGUITY_SCORE_WINDOW }
            } else {
                deduplicated
            },
            isAmbiguous = isAmbiguous,
        )
    }

    companion object {
        const val AMBIGUITY_SCORE_WINDOW = 0.06
    }
}

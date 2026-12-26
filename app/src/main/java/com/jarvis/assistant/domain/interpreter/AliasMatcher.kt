package com.jarvis.assistant.domain.interpreter

import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandMatch
import com.jarvis.assistant.domain.model.MatchConfidence
import com.jarvis.assistant.domain.model.MatchStrategy
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic local matcher supporting exact normalized alias lookup
 * and conservative Levenshtein typo similarity without external NLP libraries.
 */
class AliasMatcher(
    private val normalizer: TextNormalizer = TextNormalizer(),
) {

    fun findExactMatches(
        phrase: String,
        commands: List<CommandItem>,
        strategy: MatchStrategy,
        confidence: MatchConfidence,
        score: Double,
    ): List<CommandMatch> {
        if (phrase.isBlank()) return emptyList()
        val results = mutableListOf<CommandMatch>()
        for (command in commands) {
            val matchingAlias = command.aliases.firstOrNull { alias ->
                normalizer.normalizeForComparison(alias.originalPhrase) == phrase ||
                    alias.normalizedPhrase == phrase
            }
            if (matchingAlias != null) {
                results.add(
                    CommandMatch(
                        commandId = command.id,
                        intentId = command.intentId,
                        displayName = command.displayName,
                        description = command.description,
                        category = command.category,
                        actionType = command.actionType,
                        matchedAlias = matchingAlias.originalPhrase,
                        normalizedAlias = matchingAlias.normalizedPhrase,
                        strategy = strategy,
                        confidence = confidence,
                        similarityScore = score,
                        requiresConfirmation = command.requiresConfirmation,
                        targetAppName = command.targetAppName,
                        targetPackageName = command.targetPackageName,
                    ),
                )
            }
        }
        return results
    }

    fun findFuzzyCandidates(
        phrase: String,
        commands: List<CommandItem>,
        minSimilarity: Double = MIN_FUZZY_SIMILARITY,
    ): List<CommandMatch> {
        if (phrase.length < MIN_FUZZY_INPUT_LENGTH) return emptyList()
        val inputTokens = phrase.split(' ').filter { it.isNotEmpty() }.toSet()

        val candidates = mutableListOf<CommandMatch>()
        for (command in commands) {
            var bestScore = 0.0
            var bestAliasOriginal = ""
            var bestAliasNormalized = ""

            for (alias in command.aliases) {
                val target = normalizer.normalizeForComparison(alias.originalPhrase)
                if (target.length < MIN_FUZZY_INPUT_LENGTH) continue
                if (hasConflictingSystemAnchor(inputTokens, target)) continue

                val similarity = levenshteinSimilarity(phrase, target)
                if (similarity > bestScore) {
                    bestScore = similarity
                    bestAliasOriginal = alias.originalPhrase
                    bestAliasNormalized = alias.normalizedPhrase
                }
            }

            if (bestScore >= minSimilarity) {
                candidates.add(
                    CommandMatch(
                        commandId = command.id,
                        intentId = command.intentId,
                        displayName = command.displayName,
                        description = command.description,
                        category = command.category,
                        actionType = command.actionType,
                        matchedAlias = bestAliasOriginal,
                        normalizedAlias = bestAliasNormalized,
                        strategy = MatchStrategy.FUZZY_SUGGESTION,
                        confidence = if (bestScore >= 0.86) MatchConfidence.MEDIUM else MatchConfidence.LOW,
                        similarityScore = bestScore,
                        requiresConfirmation = command.requiresConfirmation,
                        targetAppName = command.targetAppName,
                        targetPackageName = command.targetPackageName,
                    ),
                )
            }
        }
        return candidates
    }

    /**
     * Prevents cross-contamination between distinct system concepts
     * (for example, "screen" vs "power"/"shut"/"completely").
     */
    private fun hasConflictingSystemAnchor(inputTokens: Set<String>, targetPhrase: String): Boolean {
        val targetTokens = targetPhrase.split(' ').toSet()
        val inputHasPowerAnchor = inputTokens.any { it in POWER_ANCHORS }
        val targetHasPowerAnchor = targetTokens.any { it in POWER_ANCHORS }
        val inputHasScreenAnchor = inputTokens.any { it in SCREEN_ANCHORS }
        val targetHasScreenAnchor = targetTokens.any { it in SCREEN_ANCHORS }

        if (inputHasPowerAnchor && targetHasScreenAnchor && !targetHasPowerAnchor) return true
        if (inputHasScreenAnchor && targetHasPowerAnchor && !targetHasScreenAnchor) return true
        return false
    }

    fun levenshteinSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0
        val distance = levenshteinDistance(a, b)
        return (1.0 - distance.toDouble() / maxLen.toDouble()).coerceIn(0.0, 1.0)
    }

    fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            val charA = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (charA == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost,
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    companion object {
        const val MIN_FUZZY_INPUT_LENGTH = 4
        const val MIN_FUZZY_SIMILARITY = 0.76

        private val POWER_ANCHORS = setOf("power", "shut", "shutdown", "completely")
        private val SCREEN_ANCHORS = setOf("screen", "display", "lock")
    }
}

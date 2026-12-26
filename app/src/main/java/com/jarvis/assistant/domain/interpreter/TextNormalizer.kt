package com.jarvis.assistant.domain.interpreter

import java.util.Locale

data class NormalizedInput(
    val original: String,
    val basic: String,
    val refined: String,
    val removedWakeWord: Boolean,
    val removedPolitePhrase: Boolean,
)

/**
 * Deterministic local English text normalizer.
 *
 * Preserves all meaningful action/target words (screen, phone, power, lock,
 * off, shutdown, home, etc.). Never performs broad stop-word stripping.
 */
class TextNormalizer {

    fun normalize(rawInput: String): NormalizedInput {
        val unifiedApostrophes = rawInput
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace('\u02BC', '\'')
            .replace('`', '\'')

        val lower = unifiedApostrophes.lowercase(Locale.ROOT)

        // Convert dash separators to spaces so hyphenated phrases remain tokenized cleanly.
        val dashesToSpace = lower
            .replace('\u2014', ' ')
            .replace('\u2013', ' ')
            .replace('-', ' ')

        // Remove harmless punctuation without altering meaningful words or apostrophes inside contractions.
        val strippedPunctuation = HARMLESS_PUNCTUATION.replace(dashesToSpace, "")
            .let { STANDALONE_APOSTROPHE.replace(it, "") }
        val basic = collapseSpaces(strippedPunctuation)

        var working = basic
        var removedWakeWord = false
        var removedPolitePhrase = false

        // Optional leading wake-word token "jarvis"
        if (working == WAKE_WORD) {
            working = ""
            removedWakeWord = true
        } else if (working.startsWith("$WAKE_WORD ")) {
            working = collapseSpaces(working.removePrefix("$WAKE_WORD "))
            removedWakeWord = true
        }

        // Controlled leading polite prefixes (checked longest-first, repeated up to twice for combos)
        repeat(2) {
            val matchedPrefix = POLITE_PREFIXES.firstOrNull { prefix ->
                working.startsWith("$prefix ")
            }
            if (matchedPrefix != null) {
                working = collapseSpaces(working.removePrefix("$matchedPrefix "))
                removedPolitePhrase = true
            }
        }

        // Optional trailing polite token "please"
        if (working.endsWith(" please")) {
            working = collapseSpaces(working.removeSuffix(" please"))
            removedPolitePhrase = true
        }

        return NormalizedInput(
            original = rawInput,
            basic = basic,
            refined = working,
            removedWakeWord = removedWakeWord,
            removedPolitePhrase = removedPolitePhrase,
        )
    }

    /**
     * Normalizes stored alias text using the exact same basic normalization rules
     * so punctuation/casing variations always align reliably.
     */
    fun normalizeForComparison(text: String): String =
        normalize(text).basic

    private fun collapseSpaces(input: String): String =
        input.trim().replace(REPEATED_WHITESPACE, " ")

    companion object {
        private const val WAKE_WORD = "jarvis"
        private val REPEATED_WHITESPACE = Regex("\\s+")
        private val HARMLESS_PUNCTUATION = Regex("[.,!?;:\"()\\[\\]{}/\\\\]+")
        private val STANDALONE_APOSTROPHE = Regex("(?<!\\p{L})'|'(?!\\p{L})")

        private val POLITE_PREFIXES = listOf(
            "could you please",
            "would you please",
            "can you please",
            "please could you",
            "please would you",
            "please can you",
            "could you",
            "would you",
            "can you",
            "please",
        )
    }
}

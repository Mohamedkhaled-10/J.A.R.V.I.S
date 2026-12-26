package com.jarvis.assistant.core.common

object AliasNormalizer {
    private val repeatedWhitespace = Regex("\\s+")
    private val intentIdPattern = Regex("^[A-Z][A-Z0-9_]{1,49}$")

    /**
     * Normalizes an alias phrase deterministically for unique matching:
     * trims outer whitespace, collapses internal whitespace runs, and lowercases.
     */
    fun normalize(raw: String): String =
        raw.trim().replace(repeatedWhitespace, " ").lowercase()

    fun normalizeIntentId(raw: String): String =
        raw.trim().replace(repeatedWhitespace, "_").uppercase()

    fun isValidIntentId(intentId: String): Boolean =
        intentIdPattern.matches(intentId)

    fun isValidAlias(raw: String): Boolean =
        normalize(raw).isNotEmpty()
}

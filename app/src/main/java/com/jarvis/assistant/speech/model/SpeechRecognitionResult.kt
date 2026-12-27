package com.jarvis.assistant.speech.model

import com.jarvis.assistant.speech.engine.GrammarBuildStatus
import com.jarvis.assistant.speech.engine.RecognitionMode

/**
 * Single N-best alternative transcript emitted by Vosk when `setMaxAlternatives(N)` is enabled.
 */
data class SpeechAlternative(
    val text: String,
    val confidence: Double? = null,
)

/**
 * Explains how the candidate transcript passed to [com.jarvis.assistant.domain.interpreter.CommandInterpreter]
 * was chosen from Vosk's primary transcript and N-best alternatives.
 */
enum class CandidateSelectionReason(val displayLabel: String) {
    PRIMARY_EXACT_MATCH("Primary exact match"),
    ALTERNATIVE_RECOVERED("Recovered from unique valid N-best alternative"),
    AMBIGUOUS_ALTERNATIVES("Multiple distinct valid alternatives — rejected"),
    PRIMARY_AMBIGUOUS("Primary transcript ambiguous — alternatives not substituted"),
    PRIMARY_REJECTED("No valid exact command in primary or alternatives"),
    NO_CANDIDATES("No non-empty transcript candidates"),
}

/**
 * Word-level acoustic timing and confidence emitted by Vosk when word results are enabled.
 * Acoustic confidence is informational only and does NOT guarantee semantic correctness.
 */
data class WordRecognitionResult(
    val word: String,
    val startSeconds: Double,
    val endSeconds: Double,
    val confidence: Double,
)

/**
 * Summary of acoustic word-level confidence returned by Vosk.
 */
data class RecognitionConfidence(
    val averageWordConfidence: Double? = null,
    val minWordConfidence: Double? = null,
    val wordCount: Int = 0,
) {
    val label: String
        get() = when {
            averageWordConfidence == null -> "Unavailable"
            averageWordConfidence >= 0.85 -> "High Acoustic"
            averageWordConfidence >= 0.60 -> "Moderate Acoustic"
            else -> "Low Acoustic"
        }
}

/**
 * Immutable result emitted by a completed Vosk recognition session.
 * [transcript] preserves the exact words recognized by Vosk without rewriting.
 */
data class SpeechRecognitionResult(
    val transcript: String,
    val words: List<WordRecognitionResult> = emptyList(),
    val confidence: RecognitionConfidence = RecognitionConfidence(),
    val durationMs: Long = 0L,
    val completedAtMillis: Long = System.currentTimeMillis(),
    val reachedMaxDuration: Boolean = false,
    val alternatives: List<SpeechAlternative> = emptyList(),
    val recognitionMode: RecognitionMode = RecognitionMode.UNRESTRICTED_FALLBACK,
    val grammarStatus: GrammarBuildStatus = GrammarBuildStatus.EMPTY,
    val grammarPhraseCount: Int = 0,
    val grammarError: String? = null,
    val parseError: String? = null,
) {
    val isEmpty: Boolean get() = transcript.isBlank()
}

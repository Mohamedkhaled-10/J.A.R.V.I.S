package com.jarvis.assistant.speech.model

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
 * Immutable result emitted by a completed foreground Vosk recognition session.
 * [transcript] preserves the exact words recognized by Vosk without rewriting.
 */
data class SpeechRecognitionResult(
    val transcript: String,
    val words: List<WordRecognitionResult> = emptyList(),
    val confidence: RecognitionConfidence = RecognitionConfidence(),
    val durationMs: Long = 0L,
    val completedAtMillis: Long = System.currentTimeMillis(),
    val reachedMaxDuration: Boolean = false,
) {
    val isEmpty: Boolean get() = transcript.isBlank()
}

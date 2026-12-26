package com.jarvis.assistant.speech.engine

import com.jarvis.assistant.speech.model.RecognitionConfidence
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.model.WordRecognitionResult
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

data class ParsedVoskUtterance(
    val text: String,
    val words: List<WordRecognitionResult>,
)

/**
 * Per-session recognizer wrapper isolating Vosk API calls and JSON parsing.
 * Preserves exact recognized text without rewriting or autocorrection.
 */
interface SpeechRecognizerSession : AutoCloseable {
    /**
     * Feeds a PCM 16-bit mono chunk. Returns updated partial transcript text when available.
     */
    fun acceptAudioChunk(data: ByteArray, length: Int): String

    /**
     * Finalizes the stream after recording stops and returns the exact recognized result.
     */
    fun finalizeResult(durationMs: Long, reachedMaxDuration: Boolean): SpeechRecognitionResult

    override fun close()
}

class VoskRecognizerSession(
    model: Model,
    sampleRateHz: Float,
) : SpeechRecognizerSession {

    private val recognizer = Recognizer(model, sampleRateHz).apply {
        setWords(true)
    }

    private val accumulatedSegments = mutableListOf<String>()
    private val accumulatedWords = mutableListOf<WordRecognitionResult>()

    @Volatile
    private var closed = false

    override fun acceptAudioChunk(data: ByteArray, length: Int): String {
        if (closed || length <= 0) return ""
        return try {
            if (recognizer.acceptWaveForm(data, length)) {
                val parsed = parseResultJson(recognizer.result)
                if (parsed.text.isNotBlank()) {
                    accumulatedSegments.add(parsed.text)
                    accumulatedWords.addAll(parsed.words)
                }
                accumulatedSegments.joinToString(" ")
            } else {
                val partial = parsePartialJson(recognizer.partialResult)
                combinePartial(accumulatedSegments, partial)
            }
        } catch (_: Throwable) {
            combinePartial(accumulatedSegments, "")
        }
    }

    override fun finalizeResult(durationMs: Long, reachedMaxDuration: Boolean): SpeechRecognitionResult {
        if (closed) {
            return buildRecognitionResult(accumulatedSegments, accumulatedWords, durationMs, reachedMaxDuration)
        }
        val finalParsed = try {
            parseResultJson(recognizer.finalResult)
        } catch (_: Throwable) {
            ParsedVoskUtterance("", emptyList())
        }
        if (finalParsed.text.isNotBlank()) {
            accumulatedSegments.add(finalParsed.text)
            accumulatedWords.addAll(finalParsed.words)
        }
        return buildRecognitionResult(accumulatedSegments, accumulatedWords, durationMs, reachedMaxDuration)
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            recognizer.close()
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }

    companion object {
        fun parsePartialJson(json: String?): String {
            if (json.isNullOrBlank()) return ""
            return try {
                JSONObject(json).optString("partial", "").trim()
            } catch (_: Throwable) {
                ""
            }
        }

        fun parseResultJson(json: String?): ParsedVoskUtterance {
            if (json.isNullOrBlank()) return ParsedVoskUtterance("", emptyList())
            return try {
                val obj = JSONObject(json)
                val text = obj.optString("text", "").trim()
                val wordArray = obj.optJSONArray("result")
                val words = buildList {
                    if (wordArray != null) {
                        for (i in 0 until wordArray.length()) {
                            val item = wordArray.optJSONObject(i) ?: continue
                            val word = item.optString("word", "").trim()
                            if (word.isEmpty()) continue
                            add(
                                WordRecognitionResult(
                                    word = word,
                                    startSeconds = item.optDouble("start", 0.0),
                                    endSeconds = item.optDouble("end", 0.0),
                                    confidence = item.optDouble("conf", 0.0),
                                ),
                            )
                        }
                    }
                }
                ParsedVoskUtterance(text = text, words = words)
            } catch (_: Throwable) {
                ParsedVoskUtterance("", emptyList())
            }
        }

        fun combinePartial(segments: List<String>, latestPartial: String): String {
            val prefix = segments.joinToString(" ").trim()
            val tail = latestPartial.trim()
            return when {
                prefix.isEmpty() -> tail
                tail.isEmpty() -> prefix
                else -> "$prefix $tail"
            }
        }

        fun buildRecognitionResult(
            segments: List<String>,
            words: List<WordRecognitionResult>,
            durationMs: Long,
            reachedMaxDuration: Boolean,
        ): SpeechRecognitionResult {
            val exactTranscript = segments.filter { it.isNotBlank() }.joinToString(" ").trim()
            val confidence = if (words.isEmpty()) {
                RecognitionConfidence()
            } else {
                RecognitionConfidence(
                    averageWordConfidence = words.map { it.confidence }.average(),
                    minWordConfidence = words.minOfOrNull { it.confidence },
                    wordCount = words.size,
                )
            }
            return SpeechRecognitionResult(
                transcript = exactTranscript,
                words = words.toList(),
                confidence = confidence,
                durationMs = durationMs,
                reachedMaxDuration = reachedMaxDuration,
            )
        }
    }
}

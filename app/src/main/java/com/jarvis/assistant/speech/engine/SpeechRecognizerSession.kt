package com.jarvis.assistant.speech.engine

import com.jarvis.assistant.speech.model.RecognitionConfidence
import com.jarvis.assistant.speech.model.SpeechAlternative
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import com.jarvis.assistant.speech.model.WordRecognitionResult
import org.json.JSONObject
import org.vosk.Model

data class ParsedVoskUtterance(
    val text: String,
    val words: List<WordRecognitionResult>,
    val alternatives: List<SpeechAlternative> = emptyList(),
    val parseError: String? = null,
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
    private val createdRecognizer: CreatedVoskRecognizer,
) : SpeechRecognizerSession {

    constructor(
        model: Model,
        sampleRateHz: Float,
        grammarSnapshot: VoiceCommandGrammarSnapshot? = null,
        factory: VoskRecognizerFactory<Model> = VoskRecognizerFactory.native(),
    ) : this(
        createdRecognizer = factory.create(
            model = model,
            sampleRateHz = sampleRateHz,
            grammarSnapshot = grammarSnapshot,
        ),
    )

    private val recognizer = createdRecognizer.handle
    private val accumulatedSegments = mutableListOf<String>()
    private val accumulatedWords = mutableListOf<WordRecognitionResult>()
    private var accumulatedAlternatives: List<SpeechAlternative> = emptyList()
    private var latestParseError: String? = null

    val recognitionMode: RecognitionMode get() = createdRecognizer.recognitionMode
    val grammarStatus: GrammarBuildStatus get() = createdRecognizer.grammarStatus
    val grammarPhraseCount: Int get() = createdRecognizer.grammarPhraseCount
    val grammarError: String? get() = createdRecognizer.errorMessage

    private val recognizerLock = Any()

    @Volatile
    private var closed = false

    override fun acceptAudioChunk(data: ByteArray, length: Int): String {
        if (length <= 0 || closed) return ""
        return synchronized(recognizerLock) {
            if (closed) return@synchronized ""
            try {
                if (recognizer.acceptWaveForm(data, length)) {
                    val parsed = parseResultJson(recognizer.result)
                    recordParsedUtterance(parsed)
                    accumulatedSegments.joinToString(" ")
                } else {
                    val partial = parsePartialJson(recognizer.partialResult)
                    combinePartial(accumulatedSegments, partial)
                }
            } catch (_: Throwable) {
                combinePartial(accumulatedSegments, "")
            }
        }
    }

    override fun finalizeResult(durationMs: Long, reachedMaxDuration: Boolean): SpeechRecognitionResult {
        return synchronized(recognizerLock) {
            if (!closed) {
                val finalParsed = try {
                    parseResultJson(recognizer.finalResult)
                } catch (t: Throwable) {
                    ParsedVoskUtterance(
                        text = "",
                        words = emptyList(),
                        parseError = "Recognizer finalResult error: ${t.message ?: t.javaClass.simpleName}",
                    )
                }
                recordParsedUtterance(finalParsed)
            }
            buildRecognitionResult(
                segments = accumulatedSegments,
                words = accumulatedWords,
                durationMs = durationMs,
                reachedMaxDuration = reachedMaxDuration,
                alternatives = accumulatedAlternatives,
                recognitionMode = createdRecognizer.recognitionMode,
                grammarStatus = createdRecognizer.grammarStatus,
                grammarPhraseCount = createdRecognizer.grammarPhraseCount,
                grammarError = createdRecognizer.errorMessage,
                parseError = latestParseError,
            )
        }
    }

    private fun recordParsedUtterance(parsed: ParsedVoskUtterance) {
        if (parsed.parseError != null) {
            latestParseError = parsed.parseError
        }
        if (parsed.text.isNotBlank()) {
            val priorPrefix = accumulatedSegments.joinToString(" ").trim()
            accumulatedSegments.add(parsed.text)
            accumulatedWords.addAll(parsed.words)
            accumulatedAlternatives = mergeSegmentAlternatives(
                existingPrefix = priorPrefix,
                existingAlternatives = accumulatedAlternatives,
                newPrimary = parsed.text,
                newAlternatives = parsed.alternatives,
            )
        } else if (accumulatedSegments.isEmpty() && parsed.alternatives.isNotEmpty() && accumulatedAlternatives.isEmpty()) {
            // Preserve raw alternatives (e.g., standalone "[unk]") for diagnostics even if primary is empty.
            accumulatedAlternatives = parsed.alternatives.take(MAX_TRACKED_ALTERNATIVES)
        }
    }

    override fun close() {
        synchronized(recognizerLock) {
            if (closed) return
            closed = true
            try {
                recognizer.close()
            } catch (_: Throwable) {
                // Safe cleanup
            }
        }
    }

    companion object {
        private const val MAX_TRACKED_ALTERNATIVES = 6
        private val UNKNOWN_TOKEN_REGEX = Regex("(?i)\\[unk\\]")
        private val REPEATED_SPACES_REGEX = Regex("\\s+")

        /**
         * Removes standalone Vosk `[unk]` markers from text before command evaluation
         * while preserving exact spoken words unchanged.
         */
        fun stripUnknownTokens(text: String): String =
            UNKNOWN_TOKEN_REGEX.replace(text, " ")
                .replace(REPEATED_SPACES_REGEX, " ")
                .trim()

        fun parsePartialJson(json: String?): String {
            if (json.isNullOrBlank()) return ""
            return try {
                val raw = JSONObject(json).optString("partial", "")
                stripUnknownTokens(raw)
            } catch (_: Throwable) {
                ""
            }
        }

        /**
         * Parses BOTH standard Vosk result JSON (`{"text": "...", "result": [...]}`)
         * and N-best Vosk result JSON (`{"alternatives": [{"text": "...", "confidence": ...}]}`).
         */
        fun parseResultJson(json: String?): ParsedVoskUtterance {
            if (json.isNullOrBlank()) return ParsedVoskUtterance("", emptyList())
            return try {
                val obj = JSONObject(json)

                val altArray = obj.optJSONArray("alternatives")
                val parsedAlternatives = buildList {
                    val seenTexts = mutableSetOf<String>()
                    if (altArray != null) {
                        for (i in 0 until altArray.length()) {
                            val item = altArray.optJSONObject(i) ?: continue
                            val rawAltText = item.optString("text", "").trim()
                            if (rawAltText.isEmpty()) continue
                            val dedupKey = rawAltText.lowercase()
                            if (!seenTexts.add(dedupKey)) continue
                            val conf = if (item.has("confidence") && !item.isNull("confidence")) {
                                item.optDouble("confidence").takeIf { !it.isNaN() }
                            } else {
                                null
                            }
                            add(SpeechAlternative(text = rawAltText, confidence = conf))
                        }
                    }
                }

                val topLevelText = obj.optString("text", "").trim()
                val rawPrimary = if (topLevelText.isNotEmpty()) {
                    topLevelText
                } else {
                    parsedAlternatives
                        .map { stripUnknownTokens(it.text) }
                        .firstOrNull { it.isNotEmpty() }
                        .orEmpty()
                }
                val cleanedPrimary = stripUnknownTokens(rawPrimary)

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

                ParsedVoskUtterance(
                    text = cleanedPrimary,
                    words = words,
                    alternatives = parsedAlternatives,
                    parseError = null,
                )
            } catch (t: Throwable) {
                ParsedVoskUtterance(
                    text = "",
                    words = emptyList(),
                    alternatives = emptyList(),
                    parseError = "Malformed Vosk JSON: ${t.message ?: t.javaClass.simpleName}",
                )
            }
        }

        fun mergeSegmentAlternatives(
            existingPrefix: String,
            existingAlternatives: List<SpeechAlternative>,
            newPrimary: String,
            newAlternatives: List<SpeechAlternative>,
        ): List<SpeechAlternative> {
            val cleanedNew = newAlternatives.filter { it.text.isNotBlank() }
            if (existingPrefix.isBlank()) {
                return cleanedNew.take(MAX_TRACKED_ALTERNATIVES)
            }
            val merged = mutableListOf<SpeechAlternative>()
            val seen = mutableSetOf<String>()

            fun addUnique(text: String, confidence: Double?) {
                val trimmed = text.trim()
                if (trimmed.isEmpty()) return
                if (seen.add(trimmed.lowercase())) {
                    merged.add(SpeechAlternative(text = trimmed, confidence = confidence))
                }
            }

            if (cleanedNew.isNotEmpty()) {
                for (alt in cleanedNew) {
                    val altText = stripUnknownTokens(alt.text)
                    if (altText.isNotEmpty()) {
                        addUnique("$existingPrefix $altText", alt.confidence)
                    }
                }
            }
            if (existingAlternatives.isNotEmpty()) {
                for (prev in existingAlternatives) {
                    val prevText = stripUnknownTokens(prev.text)
                    if (prevText.isNotEmpty()) {
                        addUnique("$prevText $newPrimary", prev.confidence)
                    }
                }
            }
            return merged.take(MAX_TRACKED_ALTERNATIVES)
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
            alternatives: List<SpeechAlternative> = emptyList(),
            recognitionMode: RecognitionMode = RecognitionMode.UNRESTRICTED_FALLBACK,
            grammarStatus: GrammarBuildStatus = GrammarBuildStatus.EMPTY,
            grammarPhraseCount: Int = 0,
            grammarError: String? = null,
            parseError: String? = null,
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
                alternatives = alternatives.toList(),
                recognitionMode = recognitionMode,
                grammarStatus = grammarStatus,
                grammarPhraseCount = grammarPhraseCount,
                grammarError = grammarError,
                parseError = parseError,
            )
        }
    }
}

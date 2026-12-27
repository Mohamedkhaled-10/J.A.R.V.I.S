package com.jarvis.assistant.speech.engine

import org.vosk.Model
import org.vosk.Recognizer

/**
 * Configuration shared between Foreground Voice Test and Background Assistant Vosk recognizers.
 */
data class VoskRecognizerConfig(
    val enableWords: Boolean = true,
    val maxAlternatives: Int = DEFAULT_MAX_ALTERNATIVES,
    val useCommandGrammar: Boolean = true,
) {
    companion object {
        const val DEFAULT_MAX_ALTERNATIVES = 3
    }
}

/**
 * Thin testable wrapper around `org.vosk.Recognizer` so factory fallback logic can be verified
 * deterministically in JVM/Robolectric tests without loading native `libvosk.so`.
 */
interface VoskRecognizerHandle : AutoCloseable {
    fun setWords(words: Boolean)
    fun setMaxAlternatives(maxAlternatives: Int)
    fun acceptWaveForm(data: ByteArray, length: Int): Boolean
    val result: String
    val partialResult: String
    val finalResult: String
    override fun close()
}

private class NativeVoskRecognizerHandle(
    private val delegate: Recognizer,
) : VoskRecognizerHandle {
    override fun setWords(words: Boolean) {
        delegate.setWords(words)
    }

    override fun setMaxAlternatives(maxAlternatives: Int) {
        delegate.setMaxAlternatives(maxAlternatives)
    }

    override fun acceptWaveForm(data: ByteArray, length: Int): Boolean =
        delegate.acceptWaveForm(data, length)

    override val result: String
        get() = delegate.result

    override val partialResult: String
        get() = delegate.partialResult

    override val finalResult: String
        get() = delegate.finalResult

    override fun close() {
        delegate.close()
    }
}

/**
 * Created recognizer paired with exact mode and diagnostic metadata.
 */
data class CreatedVoskRecognizer(
    val handle: VoskRecognizerHandle,
    val recognitionMode: RecognitionMode,
    val grammarStatus: GrammarBuildStatus,
    val grammarPhraseCount: Int,
    val nBestEnabled: Boolean,
    val maxAlternatives: Int,
    val fallbackReason: String? = null,
    val errorMessage: String? = null,
)

/**
 * Single shared factory creating Vosk recognizers for BOTH Foreground Voice Test and
 * Background Assistant command capture.
 *
 * Strategy:
 * - Attempts `Recognizer(model, sampleRateHz, grammarJson)` when a valid grammar snapshot exists.
 * - Configures `setWords(true)` and bounded `setMaxAlternatives(3)` safely (never crashes if a
 *   model or build rejects N-best configuration).
 * - On empty, over-limit, invalid, or failing grammar initialization, closes any partial handle
 *   and falls back cleanly to unrestricted `Recognizer(model, sampleRateHz)`.
 */
class VoskRecognizerFactory<M>(
    val config: VoskRecognizerConfig = VoskRecognizerConfig(),
    private val unrestrictedCreator: (M, Float) -> VoskRecognizerHandle,
    private val grammarCreator: (M, Float, String) -> VoskRecognizerHandle,
) {
    fun create(
        model: M,
        sampleRateHz: Float,
        grammarSnapshot: VoiceCommandGrammarSnapshot?,
    ): CreatedVoskRecognizer {
        var fallbackStatus: GrammarBuildStatus = grammarSnapshot?.status ?: GrammarBuildStatus.EMPTY
        var fallbackReason: String? = grammarSnapshot?.reason
            ?: if (!config.useCommandGrammar) "Command grammar disabled by configuration." else "Grammar snapshot unavailable."
        var fallbackPhraseCount = grammarSnapshot?.uniquePhraseCount ?: 0

        if (config.useCommandGrammar && grammarSnapshot != null && grammarSnapshot.isUsableForGrammar) {
            val grammarJson = grammarSnapshot.grammarJson!!
            var grammarHandle: VoskRecognizerHandle? = null
            try {
                grammarHandle = grammarCreator(model, sampleRateHz, grammarJson)
                val (nBestOk, nBestWarning) = configureRecognizer(grammarHandle)
                val compactNote = if (grammarSnapshot.isCompactGrammar) grammarSnapshot.reason else null
                val combinedNote = listOfNotNull(compactNote, nBestWarning)
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(" | ")
                return CreatedVoskRecognizer(
                    handle = grammarHandle,
                    recognitionMode = RecognitionMode.COMMAND_GRAMMAR,
                    grammarStatus = GrammarBuildStatus.READY,
                    grammarPhraseCount = grammarSnapshot.uniquePhraseCount,
                    nBestEnabled = nBestOk,
                    maxAlternatives = if (nBestOk) config.maxAlternatives else 0,
                    fallbackReason = null,
                    errorMessage = combinedNote,
                )
            } catch (t: Throwable) {
                try {
                    grammarHandle?.close()
                } catch (_: Throwable) {
                    // Safe cleanup before fallback
                }
                fallbackStatus = GrammarBuildStatus.INIT_FAILED
                fallbackReason = "Grammar recognizer init failed: ${t.message ?: t.javaClass.simpleName}"
                fallbackPhraseCount = grammarSnapshot.uniquePhraseCount
            }
        }

        val unrestrictedHandle = unrestrictedCreator(model, sampleRateHz)
        val (nBestOk, nBestWarning) = configureRecognizer(unrestrictedHandle)
        val combinedError = listOfNotNull(fallbackReason, nBestWarning)
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" | ")
        return CreatedVoskRecognizer(
            handle = unrestrictedHandle,
            recognitionMode = RecognitionMode.UNRESTRICTED_FALLBACK,
            grammarStatus = fallbackStatus,
            grammarPhraseCount = fallbackPhraseCount,
            nBestEnabled = nBestOk,
            maxAlternatives = if (nBestOk) config.maxAlternatives else 0,
            fallbackReason = fallbackReason,
            errorMessage = combinedError,
        )
    }

    private fun configureRecognizer(handle: VoskRecognizerHandle): Pair<Boolean, String?> {
        var nBestWarning: String? = null
        if (config.enableWords) {
            try {
                handle.setWords(true)
            } catch (t: Throwable) {
                nBestWarning = "setWords failed: ${t.message ?: t.javaClass.simpleName}"
            }
        }
        val nBestEnabled = if (config.maxAlternatives > 0) {
            try {
                handle.setMaxAlternatives(config.maxAlternatives)
                true
            } catch (t: Throwable) {
                val msg = "setMaxAlternatives failed: ${t.message ?: t.javaClass.simpleName}"
                nBestWarning = if (nBestWarning == null) msg else "$nBestWarning | $msg"
                false
            }
        } else {
            false
        }
        return nBestEnabled to nBestWarning
    }

    companion object {
        fun native(config: VoskRecognizerConfig = VoskRecognizerConfig()): VoskRecognizerFactory<Model> =
            VoskRecognizerFactory(
                config = config,
                unrestrictedCreator = { model, sampleRateHz ->
                    NativeVoskRecognizerHandle(Recognizer(model, sampleRateHz))
                },
                grammarCreator = { model, sampleRateHz, grammarJson ->
                    NativeVoskRecognizerHandle(Recognizer(model, sampleRateHz, grammarJson))
                },
            )
    }
}

package com.jarvis.assistant.speech.farfield

import com.jarvis.assistant.domain.interpreter.TextNormalizer
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.integration.TranscriptAcceptanceStatus
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.UUID
import kotlin.math.min

data class FarFieldBenchmarkRun(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long,
    val expectedPhrase: String,
    val actualTranscript: String,
    val selectedCandidate: String?,
    val distanceBand: BenchmarkDistanceBand,
    val acousticCondition: BenchmarkAcousticCondition,
    val profile: VoiceRecognitionProfile,
    val audioSourceLabel: String,
    val routedDeviceName: String,
    val modelId: String,
    val effectsSummary: String,
    val wordErrorRate: Double,
    val charErrorRate: Double,
    val exactMatch: Boolean,
    val commandMatched: Boolean,
    val falseAcceptance: Boolean,
    val acceptanceStatus: TranscriptAcceptanceStatus,
    val commandVerdictSummary: String,
    val endToEndLatencyMs: Long,
    val inputRms: Float,
    val peakAmplitude: Int,
    val ambientNoiseRms: Float,
    val clippingDetected: Boolean,
)

data class BenchmarkAggregateStats(
    val totalRuns: Int = 0,
    val exactMatchCount: Int = 0,
    val commandMatchCount: Int = 0,
    val falseAcceptanceCount: Int = 0,
    val averageWer: Double = 0.0,
    val averageCer: Double = 0.0,
    val averageLatencyMs: Long = 0L,
) {
    val exactMatchRate: Double
        get() = if (totalRuns == 0) 0.0 else exactMatchCount.toDouble() / totalRuns.toDouble()

    val commandAccuracyRate: Double
        get() = if (totalRuns == 0) 0.0 else commandMatchCount.toDouble() / totalRuns.toDouble()
}

data class FarFieldBenchmarkSessionState(
    val selectedPhrase: VoiceCorpusPhrase = VoiceAccuracyCorpus.PHRASES.first(),
    val selectedDistance: BenchmarkDistanceBand = BenchmarkDistanceBand.MID_1_0M,
    val selectedCondition: BenchmarkAcousticCondition = BenchmarkAcousticCondition.QUIET,
    val runs: List<FarFieldBenchmarkRun> = emptyList(),
    val stats: BenchmarkAggregateStats = BenchmarkAggregateStats(),
    val isCapturingRun: Boolean = false,
)

object BenchmarkMetricsCalculator {
    private val normalizer = TextNormalizer()

    fun normalizeForComparison(text: String): String =
        normalizer.normalize(text).basic
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun wordErrorRate(reference: String, hypothesis: String): Double {
        val refTokens = normalizeForComparison(reference).split(" ").filter { it.isNotEmpty() }
        val hypTokens = normalizeForComparison(hypothesis).split(" ").filter { it.isNotEmpty() }
        if (refTokens.isEmpty()) return if (hypTokens.isEmpty()) 0.0 else 1.0
        val dist = levenshtein(refTokens, hypTokens)
        return (dist.toDouble() / refTokens.size.toDouble()).coerceAtLeast(0.0)
    }

    fun charErrorRate(reference: String, hypothesis: String): Double {
        val refChars = normalizeForComparison(reference).toList()
        val hypChars = normalizeForComparison(hypothesis).toList()
        if (refChars.isEmpty()) return if (hypChars.isEmpty()) 0.0 else 1.0
        val dist = levenshtein(refChars, hypChars)
        return (dist.toDouble() / refChars.size.toDouble()).coerceAtLeast(0.0)
    }

    fun <T> levenshtein(a: List<T>, b: List<T>): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var prev = IntArray(b.size + 1) { it }
        var curr = IntArray(b.size + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = min(
                    min(curr[j] + 1, prev[j + 1] + 1),
                    prev[j] + cost,
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.size]
    }
}

/**
 * Session-scoped Far-Field Voice Accuracy benchmark engine.
 *
 * Strictly guarantees:
 * - Zero automatic command execution (evaluates command resolution ONLY; never calls CommandExecutionCoordinator).
 * - Zero raw PCM storage or network transmission.
 * - Real WER / CER / exact match / command acceptance / false-acceptance metrics derived strictly
 *   from actual recognition output and real audio telemetry.
 */
class FarFieldBenchmarkEngine(
    private val speechCommandBridge: SpeechCommandBridge,
    private val customCommandMatcher: ((String) -> String?)? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(FarFieldBenchmarkSessionState())
    val state: StateFlow<FarFieldBenchmarkSessionState> = _state.asStateFlow()

    fun selectPhrase(phrase: VoiceCorpusPhrase) {
        _state.value = _state.value.copy(selectedPhrase = phrase)
    }

    fun selectDistance(distance: BenchmarkDistanceBand) {
        _state.value = _state.value.copy(selectedDistance = distance)
    }

    fun selectCondition(condition: BenchmarkAcousticCondition) {
        _state.value = _state.value.copy(selectedCondition = condition)
    }

    fun setCapturingRun(capturing: Boolean) {
        _state.value = _state.value.copy(isCapturingRun = capturing)
    }

    suspend fun evaluateCapturedResult(
        result: SpeechRecognitionResult,
        telemetry: AudioCaptureTelemetry,
        settings: FarFieldSettings,
        modelId: String,
        commands: List<CommandItem>? = null,
    ): FarFieldBenchmarkRun {
        val current = _state.value
        val expected = current.selectedPhrase.phrase
        val actual = result.transcript.trim()

        val resolution = if (commands != null) {
            speechCommandBridge.resolveWithAlternativesAsync(result, commands)
        } else {
            speechCommandBridge.resolveWithAlternativesFromDatabase(result)
        }

        val expectedCanonical = resolveCanonicalCommandSignature(expected, commands)
        val actualCandidate = resolution.selectedTranscript ?: actual
        val actualCustomSig = customCommandMatcher?.invoke(actualCandidate)
        val actualCanonical = resolveCanonicalSignatureFromInterpretation(
            interpretation = resolution.interpretation,
            customSig = actualCustomSig,
        )

        val normExpected = BenchmarkMetricsCalculator.normalizeForComparison(expected)
        val normActual = BenchmarkMetricsCalculator.normalizeForComparison(actual)
        val exactMatch = normExpected.isNotEmpty() && normExpected == normActual
        val wer = BenchmarkMetricsCalculator.wordErrorRate(expected, actual)
        val cer = BenchmarkMetricsCalculator.charErrorRate(expected, actual)

        val verdictMatch = when {
            expectedCanonical != null && actualCanonical != null -> expectedCanonical == actualCanonical
            expectedCanonical == null && actualCustomSig != null -> {
                val expectedCustom = customCommandMatcher.invoke(expected)
                expectedCustom != null && expectedCustom == actualCustomSig
            }
            else -> exactMatch
        }

        val actualExecutedAccepted = resolution.acceptanceStatus == TranscriptAcceptanceStatus.ACCEPTED ||
            actualCustomSig != null
        val falseAcceptance = actualExecutedAccepted && !verdictMatch

        val verdictSummary = when {
            actualCustomSig != null -> "Companion Match: $actualCustomSig"
            else -> formatVerdictSummary(resolution.interpretation)
        }

        val run = FarFieldBenchmarkRun(
            timestampMs = clockMs(),
            expectedPhrase = expected,
            actualTranscript = actual,
            selectedCandidate = resolution.selectedTranscript,
            distanceBand = current.selectedDistance,
            acousticCondition = current.selectedCondition,
            profile = settings.profile,
            audioSourceLabel = telemetry.activeSourceLabel,
            routedDeviceName = telemetry.routedInputDeviceName,
            modelId = modelId,
            effectsSummary = telemetry.audioEffectsStatus.statusSummary,
            wordErrorRate = wer,
            charErrorRate = cer,
            exactMatch = exactMatch,
            commandMatched = verdictMatch,
            falseAcceptance = falseAcceptance,
            acceptanceStatus = if (actualCustomSig != null) TranscriptAcceptanceStatus.ACCEPTED else resolution.acceptanceStatus,
            commandVerdictSummary = verdictSummary,
            endToEndLatencyMs = result.durationMs,
            inputRms = telemetry.inputRms,
            peakAmplitude = telemetry.peakAmplitude,
            ambientNoiseRms = telemetry.ambientNoiseRms,
            clippingDetected = telemetry.clippingDetected,
        )

        val updatedRuns = listOf(run) + current.runs
        _state.value = current.copy(
            runs = updatedRuns,
            stats = computeAggregate(updatedRuns),
            isCapturingRun = false,
        )
        return run
    }

    fun clearResults() {
        _state.value = _state.value.copy(
            runs = emptyList(),
            stats = BenchmarkAggregateStats(),
        )
    }

    fun buildSummaryReport(): String {
        val snap = _state.value
        val stats = snap.stats
        if (snap.runs.isEmpty()) {
            return "No Voice Accuracy Lab runs recorded in this session."
        }
        return buildString {
            appendLine("J.A.R.V.I.S Far-Field Voice Accuracy Lab Summary (Session Only — Zero Audio Saved)")
            appendLine("Runs: ${stats.totalRuns}")
            appendLine("Exact Match Rate: ${(stats.exactMatchRate * 100).toInt()}%")
            appendLine("Command Verdict Accuracy: ${(stats.commandAccuracyRate * 100).toInt()}%")
            appendLine("False Acceptances: ${stats.falseAcceptanceCount}")
            appendLine("Avg WER: ${String.format(Locale.US, "%.2f", stats.averageWer)} | Avg CER: ${String.format(Locale.US, "%.2f", stats.averageCer)}")
            appendLine("Avg Capture-to-Final Window: ${stats.averageLatencyMs} ms")
            appendLine("---")
            snap.runs.take(20).forEachIndexed { idx, run ->
                appendLine(
                    "${idx + 1}. [${run.distanceBand.displayLabel} | ${run.acousticCondition.displayLabel} | ${run.profile.displayLabel}] " +
                        "Expected=\"${run.expectedPhrase}\" Actual=\"${run.actualTranscript}\" " +
                        "WER=${String.format(Locale.US, "%.2f", run.wordErrorRate)} " +
                        "CER=${String.format(Locale.US, "%.2f", run.charErrorRate)} " +
                        "Verdict=${run.commandVerdictSummary} (Match=${run.commandMatched}, FalseAcc=${run.falseAcceptance})",
                )
            }
        }.trim()
    }

    private suspend fun resolveCanonicalCommandSignature(
        phrase: String,
        commands: List<CommandItem>?,
    ): String? {
        customCommandMatcher?.invoke(phrase)?.let { return it }
        val synth = SpeechRecognitionResult(transcript = phrase)
        val res = if (commands != null) {
            speechCommandBridge.resolveWithAlternativesAsync(synth, commands)
        } else {
            speechCommandBridge.resolveWithAlternativesFromDatabase(synth)
        }
        return resolveCanonicalSignatureFromInterpretation(res.interpretation, null)
    }

    private fun resolveCanonicalSignatureFromInterpretation(
        interpretation: InterpretationResult,
        customSig: String?,
    ): String? {
        if (customSig != null) return customSig
        return when (interpretation) {
            is InterpretationResult.ConfirmedMatch ->
                if (interpretation.match.actionType == CommandActionType.CUSTOM) {
                    null
                } else {
                    "CMD:${interpretation.match.intentId}"
                }
            is InterpretationResult.DynamicIntent ->
                if (interpretation.actionType == CommandActionType.OPEN_APP) {
                    "APP:${interpretation.requestedAppName.lowercase(Locale.ROOT)}"
                } else {
                    null
                }
            else -> null
        }
    }

    private fun formatVerdictSummary(interpretation: InterpretationResult): String = when (interpretation) {
        is InterpretationResult.ConfirmedMatch -> "Confirmed: ${interpretation.match.displayName}"
        is InterpretationResult.DynamicIntent -> "Open App: ${interpretation.requestedAppName}"
        is InterpretationResult.Suggestion -> "Suggestion only (ignored): ${interpretation.candidate.displayName}"
        is InterpretationResult.Ambiguous -> "Ambiguous (blocked)"
        is InterpretationResult.NoMatch -> "No match"
        is InterpretationResult.InvalidInput -> "Invalid input"
    }

    private fun computeAggregate(runs: List<FarFieldBenchmarkRun>): BenchmarkAggregateStats {
        if (runs.isEmpty()) return BenchmarkAggregateStats()
        return BenchmarkAggregateStats(
            totalRuns = runs.size,
            exactMatchCount = runs.count { it.exactMatch },
            commandMatchCount = runs.count { it.commandMatched },
            falseAcceptanceCount = runs.count { it.falseAcceptance },
            averageWer = runs.map { it.wordErrorRate }.average(),
            averageCer = runs.map { it.charErrorRate }.average(),
            averageLatencyMs = runs.map { it.endToEndLatencyMs }.average().toLong(),
        )
    }
}

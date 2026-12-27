package com.jarvis.assistant.speech.integration

import com.jarvis.assistant.device.apps.AndroidInstalledAppResolver
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.InterpretationResult
import com.jarvis.assistant.speech.engine.VoskRecognizerSession
import com.jarvis.assistant.speech.model.CandidateSelectionReason
import com.jarvis.assistant.speech.model.SpeechAlternative
import com.jarvis.assistant.speech.model.SpeechRecognitionResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * High-level safety verdict for diagnostics in Voice Test and Background Assistant.
 */
enum class TranscriptAcceptanceStatus(val displayLabel: String) {
    ACCEPTED("ACCEPTED"),
    AMBIGUOUS("AMBIGUOUS"),
    REJECTED("REJECTED"),
}

/**
 * Auditable outcome of applying the bounded N-best recovery policy over Vosk results.
 */
data class TranscriptResolution(
    val primaryTranscript: String,
    val alternatives: List<SpeechAlternative>,
    val selectedTranscript: String?,
    val selectionReason: CandidateSelectionReason,
    val interpretation: InterpretationResult,
    val acceptanceStatus: TranscriptAcceptanceStatus,
)

/**
 * Bridge connecting exact Vosk final transcripts and bounded N-best alternatives to the
 * existing Phase 03 [CommandInterpreter]. Duplicates zero normalization, alias matching,
 * fuzzy, or safety logic — spoken and typed phrases follow the exact same interpretation rules.
 *
 * When [appResolver] is provided, dynamic `OPEN_APP` candidates are validated against the
 * actual installed launchable app catalog so syntactically valid but nonexistent names
 * (e.g. `"Open weight app"`) cannot short-circuit N-best recovery before checking real
 * installed alternatives (e.g. `"Open WhatsApp"`).
 */
class SpeechCommandBridge(
    private val commandInterpreter: CommandInterpreter,
    private val appResolver: ((targetPackageName: String?, targetAppName: String?) -> AppResolutionResult)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(
        commandInterpreter: CommandInterpreter,
        installedAppResolver: InstalledAppResolver,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        commandInterpreter = commandInterpreter,
        appResolver = { pkg, name -> installedAppResolver.resolve(pkg, name) },
        ioDispatcher = ioDispatcher,
    )

    fun interpretTranscript(
        transcript: String,
        commands: List<CommandItem>,
    ): InterpretationResult = commandInterpreter.interpret(
        rawInput = transcript,
        commands = commands,
    )

    suspend fun interpretTranscriptFromDatabase(transcript: String): InterpretationResult =
        commandInterpreter.interpretFromDatabase(transcript)

    /**
     * Evaluates primary Vosk transcript first, and only if it is NOT a valid executable exact
     * command match or uniquely-resolved installed dynamic `OPEN_APP` intent (and NOT itself
     * safety-ambiguous), checks bounded N-best alternatives via the exact same [CommandInterpreter].
     *
     * Safety invariants:
     * - Ignores `NoMatch`, `InvalidInput`, fuzzy `Suggestion`, `Ambiguous`, `CUSTOM` matches,
     *   unresolved dynamic `OPEN_APP` names, and dynamic actions other than `OPEN_APP`.
     * - When [appResolver] is provided, dynamic `OPEN_APP` candidates are accepted ONLY when
     *   they resolve uniquely to a real installed launchable application with zero ambiguity.
     * - Deduplicates alternatives resolving to the same canonical command/resolved package identity.
     * - Selects an alternative ONLY when **exactly one** distinct valid command/package exists.
     * - Multiple distinct valid commands/packages return [InterpretationResult.Ambiguous].
     */
    fun resolveWithAlternatives(
        result: SpeechRecognitionResult,
        commands: List<CommandItem>,
    ): TranscriptResolution {
        val cleanedPrimary = VoskRecognizerSession.stripUnknownTokens(result.transcript)
        val primaryInterpretation = commandInterpreter.interpret(
            rawInput = cleanedPrimary,
            commands = commands,
        )

        // Preserve safety disambiguation if primary transcript itself was ambiguous (e.g. "turn off the phone").
        if (primaryInterpretation is InterpretationResult.Ambiguous) {
            return TranscriptResolution(
                primaryTranscript = result.transcript,
                alternatives = result.alternatives,
                selectedTranscript = null,
                selectionReason = CandidateSelectionReason.PRIMARY_AMBIGUOUS,
                interpretation = primaryInterpretation,
                acceptanceStatus = TranscriptAcceptanceStatus.AMBIGUOUS,
            )
        }

        // Exact confirmed non-CUSTOM commands always retain primary priority.
        if (primaryInterpretation is InterpretationResult.ConfirmedMatch &&
            primaryInterpretation.match.actionType != CommandActionType.CUSTOM
        ) {
            return TranscriptResolution(
                primaryTranscript = result.transcript,
                alternatives = result.alternatives,
                selectedTranscript = cleanedPrimary.ifBlank { result.transcript },
                selectionReason = CandidateSelectionReason.PRIMARY_EXACT_MATCH,
                interpretation = primaryInterpretation,
                acceptanceStatus = TranscriptAcceptanceStatus.ACCEPTED,
            )
        }

        // Validate dynamic OPEN_APP primary against actual installed apps when a resolver is present.
        var unresolvedDynamicPrimaryReason: String? = null
        if (primaryInterpretation is InterpretationResult.DynamicIntent &&
            primaryInterpretation.actionType == CommandActionType.OPEN_APP
        ) {
            when (val validated = validateDynamicOpenApp(primaryInterpretation)) {
                is DynamicValidation.UniqueResolved -> {
                    return TranscriptResolution(
                        primaryTranscript = result.transcript,
                        alternatives = result.alternatives,
                        selectedTranscript = cleanedPrimary.ifBlank { result.transcript },
                        selectionReason = CandidateSelectionReason.PRIMARY_EXACT_MATCH,
                        interpretation = validated.interpretation,
                        acceptanceStatus = TranscriptAcceptanceStatus.ACCEPTED,
                    )
                }
                is DynamicValidation.AmbiguousApp -> {
                    return TranscriptResolution(
                        primaryTranscript = result.transcript,
                        alternatives = result.alternatives,
                        selectedTranscript = null,
                        selectionReason = CandidateSelectionReason.PRIMARY_AMBIGUOUS,
                        interpretation = InterpretationResult.Ambiguous(
                            originalInput = result.transcript,
                            normalizedInput = cleanedPrimary.lowercase(Locale.ROOT),
                            candidates = emptyList(),
                            explanation = validated.explanation,
                            requiresClarification = true,
                        ),
                        acceptanceStatus = TranscriptAcceptanceStatus.AMBIGUOUS,
                    )
                }
                is DynamicValidation.Unresolved -> {
                    // Do NOT short-circuit N-best recovery — inspect alternatives!
                    unresolvedDynamicPrimaryReason = validated.explanation
                }
            }
        }

        val normalizedPrimary = cleanedPrimary.lowercase(Locale.ROOT)
        val seenCandidateTexts = mutableSetOf<String>()
        if (normalizedPrimary.isNotEmpty()) {
            seenCandidateTexts.add(normalizedPrimary)
        }

        // Keyed by canonical action/package identity so equivalent aliases deduplicate cleanly.
        val distinctMatches = linkedMapOf<String, Pair<String, InterpretationResult>>()
        val ambiguousAppLabels = linkedSetOf<String>()
        for (alt in result.alternatives) {
            val cleanedAlt = VoskRecognizerSession.stripUnknownTokens(alt.text)
            if (cleanedAlt.isEmpty()) continue
            val dedupKey = cleanedAlt.lowercase(Locale.ROOT)
            if (!seenCandidateTexts.add(dedupKey)) continue

            val candidateInterpretation = commandInterpreter.interpret(
                rawInput = cleanedAlt,
                commands = commands,
            )

            when (candidateInterpretation) {
                is InterpretationResult.ConfirmedMatch -> {
                    if (candidateInterpretation.match.actionType == CommandActionType.CUSTOM) continue
                    val canonicalKey = "CMD:${candidateInterpretation.match.commandId}:${candidateInterpretation.match.intentId}"
                    if (!distinctMatches.containsKey(canonicalKey)) {
                        distinctMatches[canonicalKey] = cleanedAlt to candidateInterpretation
                    }
                }
                is InterpretationResult.DynamicIntent -> {
                    if (candidateInterpretation.actionType != CommandActionType.OPEN_APP) continue
                    when (val validated = validateDynamicOpenApp(candidateInterpretation)) {
                        is DynamicValidation.UniqueResolved -> {
                            if (!distinctMatches.containsKey(validated.canonicalKey)) {
                                distinctMatches[validated.canonicalKey] = cleanedAlt to validated.interpretation
                            }
                        }
                        is DynamicValidation.AmbiguousApp -> {
                            ambiguousAppLabels.add(candidateInterpretation.requestedAppName)
                        }
                        is DynamicValidation.Unresolved -> Unit
                    }
                }
                else -> Unit
            }
        }

        return when {
            distinctMatches.size == 1 && ambiguousAppLabels.isEmpty() -> {
                val (selectedText, selectedInterpretation) = distinctMatches.values.first()
                TranscriptResolution(
                    primaryTranscript = result.transcript,
                    alternatives = result.alternatives,
                    selectedTranscript = selectedText,
                    selectionReason = CandidateSelectionReason.ALTERNATIVE_RECOVERED,
                    interpretation = selectedInterpretation,
                    acceptanceStatus = TranscriptAcceptanceStatus.ACCEPTED,
                )
            }
            distinctMatches.size > 1 || (distinctMatches.isNotEmpty() && ambiguousAppLabels.isNotEmpty()) -> {
                val ambiguousCandidates = distinctMatches.values.mapNotNull { (_, interp) ->
                    when (interp) {
                        is InterpretationResult.ConfirmedMatch -> interp.match
                        is InterpretationResult.DynamicIntent -> null
                        else -> null
                    }
                }
                val candidateLabels = distinctMatches.values.map { (text, interp) ->
                    when (interp) {
                        is InterpretationResult.ConfirmedMatch -> "${interp.match.displayName} (\"$text\")"
                        is InterpretationResult.DynamicIntent -> "Open ${interp.requestedAppName} (\"$text\")"
                        else -> "\"$text\""
                    }
                }.joinToString(", ")
                TranscriptResolution(
                    primaryTranscript = result.transcript,
                    alternatives = result.alternatives,
                    selectedTranscript = null,
                    selectionReason = CandidateSelectionReason.AMBIGUOUS_ALTERNATIVES,
                    interpretation = InterpretationResult.Ambiguous(
                        originalInput = result.transcript,
                        normalizedInput = cleanedPrimary.lowercase(Locale.ROOT),
                        candidates = ambiguousCandidates,
                        explanation = "Multiple distinct valid commands appeared in N-best alternatives: $candidateLabels. Refusing to execute automatically.",
                        requiresClarification = true,
                    ),
                    acceptanceStatus = TranscriptAcceptanceStatus.AMBIGUOUS,
                )
            }
            ambiguousAppLabels.isNotEmpty() -> {
                val labels = ambiguousAppLabels.joinToString(", ")
                TranscriptResolution(
                    primaryTranscript = result.transcript,
                    alternatives = result.alternatives,
                    selectedTranscript = null,
                    selectionReason = CandidateSelectionReason.AMBIGUOUS_ALTERNATIVES,
                    interpretation = InterpretationResult.Ambiguous(
                        originalInput = result.transcript,
                        normalizedInput = cleanedPrimary.lowercase(Locale.ROOT),
                        candidates = emptyList(),
                        explanation = "Alternative application match is ambiguous ($labels). Refusing to select automatically.",
                        requiresClarification = true,
                    ),
                    acceptanceStatus = TranscriptAcceptanceStatus.AMBIGUOUS,
                )
            }
            unresolvedDynamicPrimaryReason != null -> {
                TranscriptResolution(
                    primaryTranscript = result.transcript,
                    alternatives = result.alternatives,
                    selectedTranscript = null,
                    selectionReason = CandidateSelectionReason.PRIMARY_REJECTED,
                    interpretation = InterpretationResult.NoMatch(
                        originalInput = result.transcript,
                        normalizedInput = cleanedPrimary.lowercase(Locale.ROOT),
                        explanation = unresolvedDynamicPrimaryReason,
                    ),
                    acceptanceStatus = TranscriptAcceptanceStatus.REJECTED,
                )
            }
            else -> {
                val reason = if (cleanedPrimary.isBlank() && result.alternatives.isEmpty()) {
                    CandidateSelectionReason.NO_CANDIDATES
                } else {
                    CandidateSelectionReason.PRIMARY_REJECTED
                }
                TranscriptResolution(
                    primaryTranscript = result.transcript,
                    alternatives = result.alternatives,
                    selectedTranscript = null,
                    selectionReason = reason,
                    interpretation = primaryInterpretation,
                    acceptanceStatus = TranscriptAcceptanceStatus.REJECTED,
                )
            }
        }
    }

    suspend fun resolveWithAlternativesAsync(
        result: SpeechRecognitionResult,
        commands: List<CommandItem>,
    ): TranscriptResolution = withContext(ioDispatcher) {
        resolveWithAlternatives(result = result, commands = commands)
    }

    suspend fun resolveWithAlternativesFromDatabase(
        result: SpeechRecognitionResult,
    ): TranscriptResolution = withContext(ioDispatcher) {
        val commands = try {
            commandInterpreter.loadCommandsSnapshot()
        } catch (_: Throwable) {
            emptyList()
        }
        resolveWithAlternatives(result = result, commands = commands)
    }

    private sealed interface DynamicValidation {
        data class UniqueResolved(
            val canonicalKey: String,
            val interpretation: InterpretationResult.DynamicIntent,
        ) : DynamicValidation

        data class AmbiguousApp(val explanation: String) : DynamicValidation
        data class Unresolved(val explanation: String) : DynamicValidation
    }

    private fun validateDynamicOpenApp(
        intent: InterpretationResult.DynamicIntent,
    ): DynamicValidation {
        val resolver = appResolver
            ?: return DynamicValidation.UniqueResolved(
                canonicalKey = "APP:${intent.requestedAppName.lowercase(Locale.ROOT).trim()}",
                interpretation = intent,
            )

        return when (val resolution = resolver.invoke(null, intent.requestedAppName)) {
            is AppResolutionResult.Resolved -> {
                val app = resolution.app
                // Reject approximate prefix/substring matches that would silently map one spoken
                // phrase onto a differently named application.
                val requestedNorm = AndroidInstalledAppResolver.normalizeLabel(intent.requestedAppName)
                val resolvedNorm = AndroidInstalledAppResolver.normalizeLabel(app.label)
                if (requestedNorm.isEmpty() || requestedNorm != resolvedNorm) {
                    DynamicValidation.Unresolved(
                        "No installed launchable app exactly matches \"${intent.requestedAppName}\".",
                    )
                } else {
                    DynamicValidation.UniqueResolved(
                        canonicalKey = "PKG:${app.packageName}",
                        interpretation = intent.copy(
                            requestedAppName = app.label,
                            explanation = "Validated unique installed application \"${app.label}\" (${app.packageName}).",
                        ),
                    )
                }
            }
            is AppResolutionResult.Ambiguous -> {
                val names = resolution.candidates.joinToString(", ") { "${it.label} (${it.packageName})" }
                DynamicValidation.AmbiguousApp(
                    "Multiple installed applications match \"${intent.requestedAppName}\": $names. Clarification required.",
                )
            }
            is AppResolutionResult.NotInstalled -> {
                DynamicValidation.Unresolved(
                    "No installed launchable app matches \"${intent.requestedAppName}\".",
                )
            }
            is AppResolutionResult.Disabled -> {
                DynamicValidation.Unresolved(
                    "Application \"${resolution.app.label}\" is currently disabled.",
                )
            }
            is AppResolutionResult.NoLaunchableActivity -> {
                DynamicValidation.Unresolved(
                    "Application \"${resolution.label}\" has no launchable activity.",
                )
            }
            is AppResolutionResult.InvalidAppName -> {
                DynamicValidation.Unresolved(resolution.reason)
            }
            is AppResolutionResult.InvalidPackage -> {
                DynamicValidation.Unresolved(
                    "Invalid application target \"${resolution.packageName}\".",
                )
            }
        }
    }
}

package com.jarvis.assistant.domain.usecase

import com.jarvis.assistant.core.common.AliasNormalizer
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandOperationResult

data class ValidatedCommandDraft(
    val id: Long?,
    val intentId: String,
    val displayName: String,
    val description: String,
    val targetAppName: String?,
    val targetPackageName: String?,
    val normalizedAliases: List<Pair<String, String>>,
    val source: CommandDraft,
)

class ValidateCommandDraftUseCase {
    operator fun invoke(draft: CommandDraft): Result<ValidatedCommandDraft> {
        val cleanName = draft.displayName.trim()
        if (cleanName.isEmpty()) {
            return Result.failure(
                ValidationException("Command name is required.", field = "displayName"),
            )
        }
        if (cleanName.length > 80) {
            return Result.failure(
                ValidationException("Command name must be 80 characters or fewer.", field = "displayName"),
            )
        }

        val cleanIntentId = AliasNormalizer.normalizeIntentId(draft.intentId)
        if (!AliasNormalizer.isValidIntentId(cleanIntentId)) {
            return Result.failure(
                ValidationException(
                    "Intent ID must start with a letter and use uppercase letters, numbers, or underscores (2–50 chars).",
                    field = "intentId",
                ),
            )
        }

        val cleanAliases = mutableListOf<Pair<String, String>>()
        val seenNormalized = mutableSetOf<String>()
        for (rawAlias in draft.aliases) {
            val trimmedOriginal = rawAlias.trim().replace(Regex("\\s+"), " ")
            val normalized = AliasNormalizer.normalize(trimmedOriginal)
            if (normalized.isEmpty()) {
                return Result.failure(
                    ValidationException("Alias phrases cannot be empty.", field = "aliases"),
                )
            }
            if (!seenNormalized.add(normalized)) {
                return Result.failure(
                    ValidationException(
                        "Duplicate alias \"$trimmedOriginal\" in this command.",
                        field = "aliases",
                    ),
                )
            }
            cleanAliases.add(trimmedOriginal to normalized)
        }

        if (cleanAliases.isEmpty()) {
            return Result.failure(
                ValidationException("Add at least one alias phrase.", field = "aliases"),
            )
        }

        val cleanPackage = draft.targetPackageName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanPackage != null && !PACKAGE_REGEX.matches(cleanPackage)) {
            return Result.failure(
                ValidationException(
                    "Package name must look like com.example.app.",
                    field = "targetPackageName",
                ),
            )
        }

        return Result.success(
            ValidatedCommandDraft(
                id = draft.id,
                intentId = cleanIntentId,
                displayName = cleanName,
                description = draft.description.trim(),
                targetAppName = draft.targetAppName?.trim()?.takeIf { it.isNotEmpty() },
                targetPackageName = cleanPackage,
                normalizedAliases = cleanAliases,
                source = draft,
            ),
        )
    }

    class ValidationException(
        override val message: String,
        val field: String? = null,
    ) : IllegalArgumentException(message) {
        fun toOperationError(): CommandOperationResult.ValidationError =
            CommandOperationResult.ValidationError(message = message, field = field)
    }

    companion object {
        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    }
}

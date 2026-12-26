package com.jarvis.assistant.data.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.jarvis.assistant.core.common.AliasNormalizer
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.database.SeedCommands
import com.jarvis.assistant.data.database.entities.AliasEntity
import com.jarvis.assistant.data.database.entities.CommandEntity
import com.jarvis.assistant.data.database.relations.CommandWithAliases
import com.jarvis.assistant.domain.model.CommandAlias
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.domain.usecase.ValidateCommandDraftUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class CommandRepositoryImpl(
    private val database: JarvisDatabase,
    private val validator: ValidateCommandDraftUseCase = ValidateCommandDraftUseCase(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : CommandRepository {

    private val commandDao = database.commandDao()
    private val aliasDao = database.aliasDao()
    private val seedMutex = Mutex()

    override fun observeCommands(
        query: String,
        category: CommandCategory?,
    ): Flow<List<CommandItem>> =
        commandDao.observeCommands(
            query = query.trim(),
            category = category,
        ).map { list -> list.map { it.toDomain() } }

    override fun observeCommandById(commandId: Long): Flow<CommandItem?> =
        commandDao.observeCommandById(commandId).map { it?.toDomain() }

    override fun observeSummary(): Flow<CommandSummary> =
        commandDao.observeSummary()

    override suspend fun ensureSeeded() {
        seedMutex.withLock {
            try {
                database.withTransaction {
                    val now = clock()
                    for (spec in SeedCommands.entries) {
                        // Never overwrite or duplicate existing built-in commands
                        if (commandDao.getCommandByIntentId(spec.intentId) != null) {
                            continue
                        }
                        val commandId = commandDao.insertCommand(
                            CommandEntity(
                                intentId = spec.intentId,
                                displayName = spec.displayName,
                                description = spec.description,
                                category = spec.category,
                                actionType = spec.actionType,
                                targetAppName = spec.targetAppName,
                                targetPackageName = spec.targetPackageName,
                                isEnabled = true,
                                isBuiltIn = true,
                                requiresConfirmation = spec.requiresConfirmation,
                                createdAt = now,
                                updatedAt = now,
                            ),
                        )
                        val aliasEntities = spec.aliases.map { phrase ->
                            val cleanOriginal = phrase.trim().replace(Regex("\\s+"), " ")
                            AliasEntity(
                                commandId = commandId,
                                originalPhrase = cleanOriginal,
                                normalizedPhrase = AliasNormalizer.normalize(cleanOriginal),
                                createdAt = now,
                            )
                        }
                        aliasDao.insertAliases(aliasEntities)
                    }
                }
            } catch (_: SQLiteConstraintException) {
                // Safe idempotency guard if another thread seeded concurrently.
            }
        }
    }

    override suspend fun getCommandByIntentId(intentId: String): CommandItem? =
        commandDao.getCommandByIntentId(AliasNormalizer.normalizeIntentId(intentId))?.toDomain()

    override suspend fun saveCommand(draft: CommandDraft): CommandOperationResult {
        val validation = validator(draft)
        val validated = validation.getOrElse { error ->
            return if (error is ValidateCommandDraftUseCase.ValidationException) {
                error.toOperationError()
            } else {
                CommandOperationResult.ValidationError(error.message ?: "Invalid command details.")
            }
        }

        return try {
            database.withTransaction {
                val now = clock()
                val existingById = validated.id?.let { commandDao.getCommandEntityById(it) }
                if (validated.id != null && existingById == null) {
                    return@withTransaction CommandOperationResult.Failure("Command no longer exists.")
                }

                // Preserve built-in intent identity when editing seeded commands.
                val effectiveIntentId = if (existingById?.isBuiltIn == true) {
                    existingById.intentId
                } else {
                    validated.intentId
                }

                // Enforce unique intent_id across commands.
                val intentConflict = commandDao.getCommandByIntentId(effectiveIntentId)
                if (intentConflict != null && intentConflict.command.id != existingById?.id) {
                    return@withTransaction CommandOperationResult.ValidationError(
                        message = "Intent ID \"$effectiveIntentId\" is already used by \"${intentConflict.command.displayName}\".",
                        field = "intentId",
                    )
                }

                // Enforce unique normalized aliases across the entire database.
                for ((original, normalized) in validated.normalizedAliases) {
                    val aliasConflict = aliasDao.findByNormalizedPhrase(normalized)
                    if (aliasConflict != null && aliasConflict.commandId != existingById?.id) {
                        val ownerName = commandDao.getCommandEntityById(aliasConflict.commandId)?.displayName
                            ?: "another command"
                        return@withTransaction CommandOperationResult.ValidationError(
                            message = "Alias \"$original\" is already assigned to \"$ownerName\".",
                            field = "aliases",
                        )
                    }
                }

                val targetCommandId = if (existingById == null) {
                    commandDao.insertCommand(
                        CommandEntity(
                            intentId = effectiveIntentId,
                            displayName = validated.displayName,
                            description = validated.description,
                            category = validated.source.category,
                            actionType = validated.source.actionType,
                            targetAppName = validated.targetAppName,
                            targetPackageName = validated.targetPackageName,
                            isEnabled = validated.source.isEnabled,
                            isBuiltIn = false,
                            requiresConfirmation = validated.source.requiresConfirmation,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                } else {
                    commandDao.updateCommand(
                        existingById.copy(
                            intentId = effectiveIntentId,
                            displayName = validated.displayName,
                            description = validated.description,
                            category = validated.source.category,
                            actionType = validated.source.actionType,
                            targetAppName = validated.targetAppName,
                            targetPackageName = validated.targetPackageName,
                            isEnabled = validated.source.isEnabled,
                            requiresConfirmation = validated.source.requiresConfirmation,
                            updatedAt = now,
                        ),
                    )
                    aliasDao.deleteAliasesForCommand(existingById.id)
                    existingById.id
                }

                val aliasEntities = validated.normalizedAliases.map { (original, normalized) ->
                    AliasEntity(
                        commandId = targetCommandId,
                        originalPhrase = original,
                        normalizedPhrase = normalized,
                        createdAt = now,
                    )
                }
                aliasDao.insertAliases(aliasEntities)

                val message = if (existingById == null) {
                    "Command \"${validated.displayName}\" saved locally."
                } else {
                    "Command \"${validated.displayName}\" updated."
                }
                CommandOperationResult.Success(commandId = targetCommandId, message = message)
            }
        } catch (constraint: SQLiteConstraintException) {
            CommandOperationResult.ValidationError(
                message = "Duplicate intent ID or alias rejected by local database.",
            )
        } catch (e: Exception) {
            CommandOperationResult.Failure(
                message = e.message ?: "Failed to save command to local database.",
                cause = e,
            )
        }
    }

    override suspend fun setCommandEnabled(
        commandId: Long,
        enabled: Boolean,
    ): CommandOperationResult = try {
        val updated = commandDao.updateEnabledState(
            commandId = commandId,
            enabled = enabled,
            updatedAt = clock(),
        )
        if (updated > 0) {
            CommandOperationResult.Success(
                commandId = commandId,
                message = if (enabled) "Command enabled." else "Command disabled.",
            )
        } else {
            CommandOperationResult.Failure("Command not found.")
        }
    } catch (e: Exception) {
        CommandOperationResult.Failure(
            message = e.message ?: "Failed to update command status.",
            cause = e,
        )
    }

    override suspend fun deleteCommand(commandId: Long): CommandOperationResult = try {
        database.withTransaction {
            val existing = commandDao.getCommandEntityById(commandId)
                ?: return@withTransaction CommandOperationResult.Failure("Command not found.")
            if (existing.isBuiltIn) {
                return@withTransaction CommandOperationResult.ValidationError(
                    message = "Built-in commands cannot be deleted. You can disable \"${existing.displayName}\" instead.",
                )
            }
            commandDao.deleteCommandById(commandId)
            CommandOperationResult.Success(
                commandId = commandId,
                message = "Command \"${existing.displayName}\" deleted.",
            )
        }
    } catch (e: Exception) {
        CommandOperationResult.Failure(
            message = e.message ?: "Failed to delete command.",
            cause = e,
        )
    }

    private fun CommandWithAliases.toDomain(): CommandItem = CommandItem(
        id = command.id,
        intentId = command.intentId,
        displayName = command.displayName,
        description = command.description,
        category = command.category,
        actionType = command.actionType,
        targetAppName = command.targetAppName,
        targetPackageName = command.targetPackageName,
        isEnabled = command.isEnabled,
        isBuiltIn = command.isBuiltIn,
        requiresConfirmation = command.requiresConfirmation,
        createdAt = command.createdAt,
        updatedAt = command.updatedAt,
        aliases = aliases
            .sortedBy { it.id }
            .map { alias ->
                CommandAlias(
                    id = alias.id,
                    commandId = alias.commandId,
                    originalPhrase = alias.originalPhrase,
                    normalizedPhrase = alias.normalizedPhrase,
                    createdAt = alias.createdAt,
                )
            },
    )
}

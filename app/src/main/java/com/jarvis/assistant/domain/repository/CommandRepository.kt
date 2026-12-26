package com.jarvis.assistant.domain.repository

import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandDraft
import com.jarvis.assistant.domain.model.CommandItem
import com.jarvis.assistant.domain.model.CommandOperationResult
import com.jarvis.assistant.domain.model.CommandSummary
import kotlinx.coroutines.flow.Flow

interface CommandRepository {
    fun observeCommands(
        query: String = "",
        category: CommandCategory? = null,
    ): Flow<List<CommandItem>>

    fun observeCommandById(commandId: Long): Flow<CommandItem?>

    fun observeSummary(): Flow<CommandSummary>

    suspend fun ensureSeeded()

    suspend fun getCommandByIntentId(intentId: String): CommandItem?

    suspend fun saveCommand(draft: CommandDraft): CommandOperationResult

    suspend fun setCommandEnabled(commandId: Long, enabled: Boolean): CommandOperationResult

    suspend fun deleteCommand(commandId: Long): CommandOperationResult
}

package com.jarvis.assistant.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.jarvis.assistant.data.database.entities.CommandEntity
import com.jarvis.assistant.data.database.relations.CommandWithAliases
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.domain.model.CommandSummary
import kotlinx.coroutines.flow.Flow

@Dao
interface CommandDao {
    @Transaction
    @Query(
        """
        SELECT DISTINCT c.* FROM commands c
        LEFT JOIN aliases a ON a.command_id = c.id
        WHERE (:category IS NULL OR c.category = :category)
          AND (
              :query = ''
              OR LOWER(c.display_name) LIKE '%' || LOWER(:query) || '%'
              OR LOWER(c.intent_id) LIKE '%' || LOWER(:query) || '%'
              OR LOWER(COALESCE(c.target_app_name, '')) LIKE '%' || LOWER(:query) || '%'
              OR LOWER(a.original_phrase) LIKE '%' || LOWER(:query) || '%'
              OR a.normalized_phrase LIKE '%' || LOWER(:query) || '%'
          )
        ORDER BY c.is_built_in DESC, LOWER(c.display_name) ASC
        """,
    )
    fun observeCommands(
        query: String,
        category: CommandCategory?,
    ): Flow<List<CommandWithAliases>>

    @Transaction
    @Query("SELECT * FROM commands WHERE id = :commandId LIMIT 1")
    fun observeCommandById(commandId: Long): Flow<CommandWithAliases?>

    @Query(
        """
        SELECT
            (SELECT COUNT(*) FROM commands) AS totalCommands,
            (SELECT COUNT(*) FROM aliases) AS totalAliases,
            (SELECT COUNT(*) FROM commands WHERE is_enabled = 1) AS enabledCommands,
            (SELECT COUNT(*) FROM commands WHERE is_enabled = 0) AS disabledCommands
        """,
    )
    fun observeSummary(): Flow<CommandSummary>

    @Transaction
    @Query("SELECT * FROM commands WHERE intent_id = :intentId LIMIT 1")
    suspend fun getCommandByIntentId(intentId: String): CommandWithAliases?

    @Query("SELECT * FROM commands WHERE id = :commandId LIMIT 1")
    suspend fun getCommandEntityById(commandId: Long): CommandEntity?

    @Query("SELECT COUNT(*) FROM commands")
    suspend fun getCommandCount(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCommand(command: CommandEntity): Long

    @Update
    suspend fun updateCommand(command: CommandEntity): Int

    @Query("UPDATE commands SET is_enabled = :enabled, updated_at = :updatedAt WHERE id = :commandId")
    suspend fun updateEnabledState(commandId: Long, enabled: Boolean, updatedAt: Long): Int

    @Query("DELETE FROM commands WHERE id = :commandId")
    suspend fun deleteCommandById(commandId: Long): Int
}

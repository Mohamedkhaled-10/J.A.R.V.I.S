package com.jarvis.assistant.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.jarvis.assistant.data.database.entities.AliasEntity

@Dao
interface AliasDao {
    @Query("SELECT * FROM aliases WHERE normalized_phrase = :normalizedPhrase LIMIT 1")
    suspend fun findByNormalizedPhrase(normalizedPhrase: String): AliasEntity?

    @Query("SELECT * FROM aliases WHERE command_id = :commandId ORDER BY id ASC")
    suspend fun getAliasesForCommand(commandId: Long): List<AliasEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAliases(aliases: List<AliasEntity>): List<Long>

    @Query("DELETE FROM aliases WHERE command_id = :commandId")
    suspend fun deleteAliasesForCommand(commandId: Long): Int
}

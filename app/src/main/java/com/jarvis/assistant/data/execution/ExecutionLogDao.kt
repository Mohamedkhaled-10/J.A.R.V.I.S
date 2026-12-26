package com.jarvis.assistant.data.execution

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.jarvis.assistant.device.control.ControlResultStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface ExecutionLogDao {

    @Query("SELECT * FROM execution_logs ORDER BY timestamp DESC, id DESC")
    fun observeAll(): Flow<List<ExecutionLogEntity>>

    @Query(
        "SELECT * FROM execution_logs " +
            "WHERE execution_status = :status " +
            "ORDER BY timestamp DESC, id DESC",
    )
    fun observeByStatus(status: ControlResultStatus): Flow<List<ExecutionLogEntity>>

    @Query("SELECT COUNT(*) FROM execution_logs")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entry: ExecutionLogEntity): Long

    @Query("DELETE FROM execution_logs")
    suspend fun clearAll()
}

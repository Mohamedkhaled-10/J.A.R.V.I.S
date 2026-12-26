package com.jarvis.assistant.data.execution

import androidx.room.withTransaction
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.device.control.ControlResult
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionLogRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface ExecutionHistoryRepository {
    fun observeHistory(statusFilter: ControlResultStatus? = null): Flow<List<ExecutionLogRecord>>
    fun observeCount(): Flow<Int>
    suspend fun recordExecution(result: ControlResult): Long
    suspend fun clearHistory()
}

class ExecutionHistoryRepositoryImpl(
    private val database: JarvisDatabase,
) : ExecutionHistoryRepository {

    private val dao = database.executionLogDao()

    override fun observeHistory(statusFilter: ControlResultStatus?): Flow<List<ExecutionLogRecord>> {
        val sourceFlow = if (statusFilter == null) {
            dao.observeAll()
        } else {
            dao.observeByStatus(statusFilter)
        }
        return sourceFlow.map { entities -> entities.map { it.toDomain() } }
    }

    override fun observeCount(): Flow<Int> = dao.observeCount()

    override suspend fun recordExecution(result: ControlResult): Long =
        database.withTransaction {
            dao.insert(
                ExecutionLogEntity(
                    commandId = result.commandId,
                    intentId = result.intentId,
                    displayName = result.displayName,
                    actionType = result.actionType,
                    originalInput = result.originalInput,
                    executionStatus = result.status,
                    executionSource = result.source,
                    errorExplanation = if (result.status.isSuccess) null else result.explanation,
                    timestamp = result.timestamp,
                ),
            )
        }

    override suspend fun clearHistory() {
        database.withTransaction {
            dao.clearAll()
        }
    }

    private fun ExecutionLogEntity.toDomain(): ExecutionLogRecord = ExecutionLogRecord(
        id = id,
        commandId = commandId,
        intentId = intentId,
        displayName = displayName,
        actionType = actionType,
        originalInput = originalInput,
        status = executionStatus,
        source = executionSource,
        errorExplanation = errorExplanation,
        timestamp = timestamp,
    )
}

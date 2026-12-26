package com.jarvis.assistant.data.execution

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionSource
import com.jarvis.assistant.domain.model.CommandActionType

/**
 * Local Room entity persisting actual device execution attempts (success & failure).
 * Interpretation-only operations are NEVER stored here.
 */
@Entity(
    tableName = "execution_logs",
    indices = [
        Index(value = ["timestamp"]),
        Index(value = ["execution_status"]),
    ],
)
data class ExecutionLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(name = "command_id")
    val commandId: Long?,

    @ColumnInfo(name = "intent_id")
    val intentId: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    @ColumnInfo(name = "action_type")
    val actionType: CommandActionType,

    @ColumnInfo(name = "original_input")
    val originalInput: String,

    @ColumnInfo(name = "execution_status")
    val executionStatus: ControlResultStatus,

    @ColumnInfo(name = "execution_source")
    val executionSource: ExecutionSource,

    @ColumnInfo(name = "error_explanation")
    val errorExplanation: String?,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long,
)

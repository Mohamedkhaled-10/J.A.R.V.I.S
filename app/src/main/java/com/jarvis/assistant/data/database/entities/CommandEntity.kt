package com.jarvis.assistant.data.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory

@Entity(
    tableName = "commands",
    indices = [
        Index(value = ["intent_id"], unique = true),
        Index(value = ["category"]),
        Index(value = ["is_enabled"]),
    ],
)
data class CommandEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,

    @ColumnInfo(name = "intent_id")
    val intentId: String,

    @ColumnInfo(name = "display_name")
    val displayName: String,

    @ColumnInfo(name = "description")
    val description: String,

    @ColumnInfo(name = "category")
    val category: CommandCategory,

    @ColumnInfo(name = "action_type")
    val actionType: CommandActionType,

    @ColumnInfo(name = "target_app_name")
    val targetAppName: String? = null,

    @ColumnInfo(name = "target_package_name")
    val targetPackageName: String? = null,

    @ColumnInfo(name = "is_enabled")
    val isEnabled: Boolean = true,

    @ColumnInfo(name = "is_built_in")
    val isBuiltIn: Boolean = false,

    @ColumnInfo(name = "requires_confirmation")
    val requiresConfirmation: Boolean = false,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)

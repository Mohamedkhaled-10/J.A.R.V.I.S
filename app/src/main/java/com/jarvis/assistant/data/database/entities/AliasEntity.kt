package com.jarvis.assistant.data.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "aliases",
    foreignKeys = [
        ForeignKey(
            entity = CommandEntity::class,
            parentColumns = ["id"],
            childColumns = ["command_id"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["command_id"]),
        Index(value = ["normalized_phrase"], unique = true),
    ],
)
data class AliasEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,

    @ColumnInfo(name = "command_id")
    val commandId: Long,

    @ColumnInfo(name = "original_phrase")
    val originalPhrase: String,

    @ColumnInfo(name = "normalized_phrase")
    val normalizedPhrase: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)

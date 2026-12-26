package com.jarvis.assistant.data.database.relations

import androidx.room.Embedded
import androidx.room.Relation
import com.jarvis.assistant.data.database.entities.AliasEntity
import com.jarvis.assistant.data.database.entities.CommandEntity

data class CommandWithAliases(
    @Embedded
    val command: CommandEntity,

    @Relation(
        parentColumn = "id",
        entityColumn = "command_id",
    )
    val aliases: List<AliasEntity>,
)

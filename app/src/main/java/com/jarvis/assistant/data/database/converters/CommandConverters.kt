package com.jarvis.assistant.data.database.converters

import androidx.room.TypeConverter
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionSource
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.domain.model.CommandCategory
import com.jarvis.assistant.notifications.model.ContentAvailability

class CommandConverters {
    @TypeConverter
    fun fromCategory(category: CommandCategory): String = category.name

    @TypeConverter
    fun toCategory(raw: String): CommandCategory =
        CommandCategory.entries.firstOrNull { it.name == raw }
            ?: throw IllegalArgumentException("Unknown CommandCategory persisted in database: $raw")

    @TypeConverter
    fun fromActionType(actionType: CommandActionType): String = actionType.name

    @TypeConverter
    fun toActionType(raw: String): CommandActionType =
        CommandActionType.entries.firstOrNull { it.name == raw }
            ?: throw IllegalArgumentException("Unknown CommandActionType persisted in database: $raw")

    @TypeConverter
    fun fromExecutionStatus(status: ControlResultStatus): String = status.name

    @TypeConverter
    fun toExecutionStatus(raw: String): ControlResultStatus =
        ControlResultStatus.entries.firstOrNull { it.name == raw }
            ?: throw IllegalArgumentException("Unknown ControlResultStatus persisted in database: $raw")

    @TypeConverter
    fun fromExecutionSource(source: ExecutionSource): String = source.name

    @TypeConverter
    fun toExecutionSource(raw: String): ExecutionSource =
        ExecutionSource.entries.firstOrNull { it.name == raw }
            ?: throw IllegalArgumentException("Unknown ExecutionSource persisted in database: $raw")

    @TypeConverter
    fun fromContentAvailability(availability: ContentAvailability): String = availability.name

    @TypeConverter
    fun toContentAvailability(raw: String): ContentAvailability =
        ContentAvailability.entries.firstOrNull { it.name == raw }
            ?: ContentAvailability.UNAVAILABLE
}

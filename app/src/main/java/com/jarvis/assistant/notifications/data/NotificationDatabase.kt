package com.jarvis.assistant.notifications.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.jarvis.assistant.notifications.model.ContentAvailability

class NotificationConverters {
    @TypeConverter
    fun fromContentAvailability(availability: ContentAvailability): String = availability.name

    @TypeConverter
    fun toContentAvailability(raw: String): ContentAvailability =
        ContentAvailability.entries.firstOrNull { it.name == raw }
            ?: ContentAvailability.UNAVAILABLE
}

/**
 * Dedicated local-first Room database for Phase 10 Notification Intelligence history.
 *
 * Isolated from [com.jarvis.assistant.data.database.JarvisDatabase] (`jarvis_local.db`) so that
 * notification metadata and encrypted notification content are excluded cleanly from Android
 * cloud backup, device-to-device transfer, cross-platform transfer, and legacy Auto Backup
 * without excluding unrelated commands, aliases, or execution history.
 *
 * Destructive migration fallback is intentionally NEVER enabled.
 */
@Database(
    entities = [
        NotificationHistoryEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
@TypeConverters(NotificationConverters::class)
abstract class NotificationDatabase : RoomDatabase() {
    abstract fun notificationHistoryDao(): NotificationHistoryDao

    companion object {
        const val DATABASE_NAME = "jarvis_notifications.db"

        @Volatile
        private var instance: NotificationDatabase? = null

        fun getInstance(context: Context): NotificationDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NotificationDatabase::class.java,
                    DATABASE_NAME,
                )
                    .build()
                    .also { instance = it }
            }
        }
    }
}

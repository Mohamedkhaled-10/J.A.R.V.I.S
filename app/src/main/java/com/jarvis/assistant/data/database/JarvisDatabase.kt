package com.jarvis.assistant.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.jarvis.assistant.data.database.converters.CommandConverters
import com.jarvis.assistant.data.database.entities.AliasEntity
import com.jarvis.assistant.data.database.entities.CommandEntity
import com.jarvis.assistant.data.execution.ExecutionLogDao
import com.jarvis.assistant.data.execution.ExecutionLogEntity

/**
 * Local-first Room database for J.A.R.V.I.S commands, aliases, and execution logs.
 *
 * Schema evolution strictly uses explicit [MIGRATIONS]. Destructive migration
 * fallback is intentionally NEVER enabled so user data is preserved safely.
 */
@Database(
    entities = [
        CommandEntity::class,
        AliasEntity::class,
        ExecutionLogEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
@TypeConverters(CommandConverters::class)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun commandDao(): CommandDao
    abstract fun aliasDao(): AliasDao
    abstract fun executionLogDao(): ExecutionLogDao

    companion object {
        const val DATABASE_NAME = "jarvis_local.db"

        /**
         * Explicit non-destructive migration from Phase 02 schema (v1) to Phase 04 schema (v2).
         * Adds the `execution_logs` table and indices without touching `commands` or `aliases`.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `execution_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `command_id` INTEGER,
                        `intent_id` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `action_type` TEXT NOT NULL,
                        `original_input` TEXT NOT NULL,
                        `execution_status` TEXT NOT NULL,
                        `execution_source` TEXT NOT NULL,
                        `error_explanation` TEXT,
                        `timestamp` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_execution_logs_timestamp` ON `execution_logs` (`timestamp`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_execution_logs_execution_status` ON `execution_logs` (`execution_status`)",
                )
            }
        }

        /**
         * Explicit migration registry for schema evolution.
         */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        @Volatile
        private var instance: JarvisDatabase? = null

        fun getInstance(context: Context): JarvisDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    JarvisDatabase::class.java,
                    DATABASE_NAME,
                )
                    .addMigrations(*MIGRATIONS)
                    .build()
                    .also { instance = it }
            }
        }
    }
}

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
 * Notification history was isolated into [com.jarvis.assistant.notifications.data.NotificationDatabase]
 * (`jarvis_notifications.db`) in Phase 10.1 (v4) so sensitive notification data can be excluded
 * from Android backups independently of commands, aliases, and execution logs.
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
    version = 4,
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
         * Explicit historical migration from v2 to Phase 10 v3.
         * Retained verbatim so v2→v3→v4 migration paths remain deterministic.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `notification_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `package_name` TEXT NOT NULL,
                        `app_label` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `notification_key` TEXT NOT NULL,
                        `dedup_fingerprint` TEXT NOT NULL,
                        `category` TEXT,
                        `content_availability` TEXT NOT NULL,
                        `has_content` INTEGER NOT NULL,
                        `encrypted_title` BLOB,
                        `title_iv` BLOB,
                        `encrypted_body` BLOB,
                        `body_iv` BLOB,
                        `was_announced` INTEGER NOT NULL,
                        `was_removed` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_notification_history_timestamp` ON `notification_history` (`timestamp`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_notification_history_package_name` ON `notification_history` (`package_name`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_notification_history_dedup_fingerprint` ON `notification_history` (`dedup_fingerprint`)",
                )
            }
        }

        /**
         * Guarded migration from Phase 10 v3 to Phase 10.1 v4.
         * Removes the legacy `notification_history` table and its indices ONLY if the table is
         * absent, empty, or [isLegacyNotificationCopyVerified] confirms verified relocation into
         * `jarvis_notifications.db`. Never touches `commands`, `aliases`, or `execution_logs`.
         */
        fun createMigration3To4(
            isLegacyNotificationCopyVerified: () -> Boolean,
            onLegacyTableDropped: () -> Unit = {},
        ): Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val tableExists = db.query(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'notification_history' LIMIT 1",
                ).use { cursor -> cursor.moveToFirst() }

                if (!tableExists) {
                    onLegacyTableDropped()
                    return
                }

                val rowCount = db.query("SELECT COUNT(*) FROM `notification_history`").use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else 0L
                }

                if (rowCount > 0L && !isLegacyNotificationCopyVerified()) {
                    throw IllegalStateException(
                        "Refusing to drop populated legacy notification_history ($rowCount rows) " +
                            "before verified migration to jarvis_notifications.db.",
                    )
                }

                db.execSQL("DROP INDEX IF EXISTS `index_notification_history_timestamp`")
                db.execSQL("DROP INDEX IF EXISTS `index_notification_history_package_name`")
                db.execSQL("DROP INDEX IF EXISTS `index_notification_history_dedup_fingerprint`")
                db.execSQL("DROP TABLE IF EXISTS `notification_history`")
                onLegacyTableDropped()
            }
        }

        /**
         * Default fail-closed MIGRATION_3_4: allows migrating v1/v2 or empty v3 databases,
         * and refuses to drop any populated v3 `notification_history` table without explicit
         * verified-copy authorization.
         */
        val MIGRATION_3_4: Migration = createMigration3To4(
            isLegacyNotificationCopyVerified = { false },
        )

        /**
         * Explicit migration registry for default schema evolution.
         */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        fun buildMigrations(
            isLegacyNotificationCopyVerified: () -> Boolean,
            onLegacyTableDropped: () -> Unit = {},
        ): Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            createMigration3To4(
                isLegacyNotificationCopyVerified = isLegacyNotificationCopyVerified,
                onLegacyTableDropped = onLegacyTableDropped,
            ),
        )

        @Volatile
        private var instance: JarvisDatabase? = null

        fun getInstance(
            context: Context,
            isLegacyNotificationCopyVerified: () -> Boolean = { false },
            onLegacyTableDropped: () -> Unit = {},
        ): JarvisDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    JarvisDatabase::class.java,
                    DATABASE_NAME,
                )
                    .addMigrations(
                        *buildMigrations(
                            isLegacyNotificationCopyVerified = isLegacyNotificationCopyVerified,
                            onLegacyTableDropped = onLegacyTableDropped,
                        ),
                    )
                    .build()
                    .also { instance = it }
            }
        }
    }
}

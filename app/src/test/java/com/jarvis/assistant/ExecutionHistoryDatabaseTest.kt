package com.jarvis.assistant

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.execution.ExecutionHistoryRepositoryImpl
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.device.control.ControlResult
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionSource
import com.jarvis.assistant.domain.model.CommandActionType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExecutionHistoryDatabaseTest {

    @Test
    fun executionHistory_persistsAcrossDatabaseCloseAndReopen() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "jarvis_phase04_history_test.db"
            context.deleteDatabase(dbName)

            val db1 = Room.databaseBuilder(context, JarvisDatabase::class.java, dbName)
                .addMigrations(*JarvisDatabase.MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            val historyRepo1 = ExecutionHistoryRepositoryImpl(db1)
            historyRepo1.recordExecution(
                ControlResult(
                    commandId = 1L,
                    intentId = "OPEN_SPOTIFY",
                    displayName = "Open Spotify",
                    actionType = CommandActionType.OPEN_APP,
                    originalInput = "Open Spotify",
                    timestamp = 1_760_000_001_000L,
                    status = ControlResultStatus.SUCCESS,
                    explanation = "Opened Spotify.",
                    source = ExecutionSource.TEXT_TEST,
                ),
            )
            historyRepo1.recordExecution(
                ControlResult(
                    commandId = null,
                    intentId = "DYNAMIC_OPEN_APP",
                    displayName = "Open WhatsApp",
                    actionType = CommandActionType.OPEN_APP,
                    originalInput = "Open WhatsApp",
                    timestamp = 1_760_000_002_000L,
                    status = ControlResultStatus.APP_NOT_INSTALLED,
                    explanation = "Application \"WhatsApp\" is not installed.",
                    source = ExecutionSource.TEXT_TEST,
                ),
            )
            db1.close()

            val db2 = Room.databaseBuilder(context, JarvisDatabase::class.java, dbName)
                .addMigrations(*JarvisDatabase.MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            val historyRepo2 = ExecutionHistoryRepositoryImpl(db2)
            val entries = historyRepo2.observeHistory().first()
            assertEquals(2, entries.size)
            assertEquals(ControlResultStatus.APP_NOT_INSTALLED, entries[0].status)
            assertNotNull(entries[0].errorExplanation)
            assertEquals(ControlResultStatus.SUCCESS, entries[1].status)
            db2.close()

            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun roomMigration_1To2_preservesExistingCommandsAndAliases() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dbName = "jarvis_migration_1_2_test.db"
            context.deleteDatabase(dbName)

            // Create a genuine Phase 02 v1 SQLite database manually with existing command + alias
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()
            val v1Db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            v1Db.execSQL(
                """
                CREATE TABLE `commands` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `intent_id` TEXT NOT NULL,
                    `display_name` TEXT NOT NULL,
                    `description` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `action_type` TEXT NOT NULL,
                    `target_app_name` TEXT,
                    `target_package_name` TEXT,
                    `is_enabled` INTEGER NOT NULL,
                    `is_built_in` INTEGER NOT NULL,
                    `requires_confirmation` INTEGER NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            v1Db.execSQL("CREATE UNIQUE INDEX `index_commands_intent_id` ON `commands` (`intent_id`)")
            v1Db.execSQL("CREATE INDEX `index_commands_category` ON `commands` (`category`)")
            v1Db.execSQL("CREATE INDEX `index_commands_is_enabled` ON `commands` (`is_enabled`)")
            v1Db.execSQL(
                """
                CREATE TABLE `aliases` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `command_id` INTEGER NOT NULL,
                    `original_phrase` TEXT NOT NULL,
                    `normalized_phrase` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    FOREIGN KEY(`command_id`) REFERENCES `commands`(`id`) ON UPDATE CASCADE ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            v1Db.execSQL("CREATE INDEX `index_aliases_command_id` ON `aliases` (`command_id`)")
            v1Db.execSQL("CREATE UNIQUE INDEX `index_aliases_normalized_phrase` ON `aliases` (`normalized_phrase`)")
            v1Db.execSQL(
                """
                INSERT INTO `commands`
                (`id`, `intent_id`, `display_name`, `description`, `category`, `action_type`, `target_app_name`, `target_package_name`, `is_enabled`, `is_built_in`, `requires_confirmation`, `created_at`, `updated_at`)
                VALUES (1, 'CUSTOM_NOTE', 'Custom Note', 'Saved in v1', 'GENERAL', 'CUSTOM', NULL, NULL, 1, 0, 0, 100, 100)
                """.trimIndent(),
            )
            v1Db.execSQL(
                """
                INSERT INTO `aliases`
                (`id`, `command_id`, `original_phrase`, `normalized_phrase`, `created_at`)
                VALUES (1, 1, 'Open my note', 'open my note', 100)
                """.trimIndent(),
            )
            v1Db.version = 1
            v1Db.close()

            // Open via Room v2 with explicit MIGRATION_1_2 (no destructive fallback!)
            val migrated = Room.databaseBuilder(context, JarvisDatabase::class.java, dbName)
                .addMigrations(*JarvisDatabase.MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            val commandRepo = CommandRepositoryImpl(migrated)
            val historyRepo = ExecutionHistoryRepositoryImpl(migrated)

            val preserved = commandRepo.getCommandByIntentId("CUSTOM_NOTE")
            assertNotNull(preserved)
            assertEquals("open my note", preserved!!.aliases.first().normalizedPhrase)

            // Ensure seeding still adds the 6 built-in commands cleanly without overwriting v1 custom command
            commandRepo.ensureSeeded()
            val summary = commandRepo.observeSummary().first()
            assertEquals(7, summary.totalCommands)
            assertEquals(27, summary.totalAliases)

            // Verify new execution_logs table is usable immediately after migration
            assertTrue(historyRepo.observeHistory().first().isEmpty())
            historyRepo.recordExecution(
                ControlResult(
                    commandId = preserved.id,
                    intentId = preserved.intentId,
                    displayName = preserved.displayName,
                    actionType = preserved.actionType,
                    originalInput = "Open my note",
                    timestamp = 200L,
                    status = ControlResultStatus.UNSUPPORTED_ACTION,
                    explanation = "CUSTOM unsupported.",
                ),
            )
            assertEquals(1, historyRepo.observeCount().first())

            migrated.close()
            context.deleteDatabase(dbName)
        }
    }
}

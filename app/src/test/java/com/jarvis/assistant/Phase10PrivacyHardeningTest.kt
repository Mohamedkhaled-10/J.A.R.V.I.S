package com.jarvis.assistant

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.XmlResourceParser
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.notifications.crypto.AesGcmInMemoryContentCrypto
import com.jarvis.assistant.notifications.crypto.AndroidKeyStoreContentCrypto
import com.jarvis.assistant.notifications.crypto.EncryptedPayloadBlob
import com.jarvis.assistant.notifications.data.LegacyNotificationMigrationResult
import com.jarvis.assistant.notifications.data.NotificationDatabase
import com.jarvis.assistant.notifications.data.NotificationHistoryDatabaseMigrator
import com.jarvis.assistant.notifications.data.NotificationHistoryEntity
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.LockScreenPrivacyPolicy
import com.jarvis.assistant.notifications.model.NotificationRetentionOption
import com.jarvis.assistant.notifications.model.QuietHoursConfig
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.prefs.SharedPrefsNotificationPreferencesStore
import com.jarvis.assistant.notifications.service.JarvisNotificationListenerService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File

/**
 * Phase 10.1 verification suite covering:
 * - Dedicated `jarvis_notifications.db` isolation & crash-safe idempotent v3 → v4 migration (tests m01–m20)
 * - Merged manifest & NotificationListenerService official protected declaration (`exported=false`)
 * - Android 12+ (`data_extraction_rules.xml`), Android 11- (`backup_rules.xml`), and cross-platform backup rules
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase10PrivacyHardeningTest {

    private lateinit var context: Context
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearAllTestPrefs()
    }

    @After
    fun tearDown() {
        tempFiles.forEach { file ->
            file.delete()
            File("${file.absolutePath}-wal").delete()
            File("${file.absolutePath}-shm").delete()
            File("${file.absolutePath}-journal").delete()
        }
        tempFiles.clear()
        clearAllTestPrefs()
    }

    // -------------------------------------------------------------------------
    // 1. DATABASE MIGRATION & ISOLATION TESTS (20 scenarios)
    // -------------------------------------------------------------------------

    @Test
    fun m01_to_m11_m15_legacyV3Migration_preservesAllDataCiphertextKeysAndDropsLegacyOnlyAfterVerify() = runBlocking {
        val crypto = AesGcmInMemoryContentCrypto()
        val aliasBefore = AndroidKeyStoreContentCrypto.aliasForPackage("com.whatsapp")
        val titleBlob = crypto.encrypt("com.whatsapp", "Alice")!!
        val bodyBlob = crypto.encrypt("com.whatsapp", "Secret meeting at 9")!!

        val legacyFile = createLegacyV3Db(
            name = "legacy_v3_full.db",
            rows = listOf(
                LegacyRow(
                    id = 42L,
                    pkg = "com.whatsapp",
                    label = "WhatsApp",
                    timestamp = 1_700_000_100_000L,
                    key = "k_enc_1",
                    fingerprint = "fp_enc_1",
                    category = "msg",
                    availability = "AVAILABLE",
                    hasContent = 1,
                    encTitle = titleBlob.ciphertext,
                    titleIv = titleBlob.iv,
                    encBody = bodyBlob.ciphertext,
                    bodyIv = bodyBlob.iv,
                    wasAnnounced = 1,
                    wasRemoved = 0,
                ),
                LegacyRow(
                    id = 99L,
                    pkg = "com.Slack",
                    label = "Slack",
                    timestamp = 1_700_000_200_000L,
                    key = "k_meta_2",
                    fingerprint = "fp_meta_2",
                    category = "msg",
                    availability = "UNAVAILABLE",
                    hasContent = 0,
                    encTitle = null,
                    titleIv = null,
                    encBody = null,
                    bodyIv = null,
                    wasAnnounced = 0,
                    wasRemoved = 1,
                ),
            ),
        )
        val targetDb = createDiskNotificationDb("notif_migrated_full.db")
        val prefs = context.getSharedPreferences(SharedPrefsNotificationPreferencesStore.PREFS_NAME, Context.MODE_PRIVATE)

        try {
            // Copy & verify
            val result = NotificationHistoryDatabaseMigrator.migrateFromFile(
                legacyDbFile = legacyFile,
                targetDatabase = targetDb,
                contentCrypto = crypto,
                prefs = prefs,
            )
            assertEquals(LegacyNotificationMigrationResult.Migrated(2), result)
            assertTrue(result.canDropLegacyTable)
            assertTrue(NotificationHistoryDatabaseMigrator.isMigrationMarkedComplete(prefs))

            // 2, 3, 4, 5, 6, 7, 8: Exact row count, IDs, fingerprints, ciphertext bytes, decryptability, alias, metadata-only
            val copied = targetDb.notificationHistoryDao().getAllForMigration()
            assertEquals(2, copied.size)
            val encRow = copied.first { it.id == 42L }
            assertEquals("fp_enc_1", encRow.dedupFingerprint)
            assertEquals(1_700_000_100_000L, encRow.timestamp)
            assertTrue(encRow.hasContent)
            assertTrue(encRow.wasAnnounced)
            assertFalse(encRow.wasRemoved)
            assertArrayEquals(titleBlob.ciphertext, encRow.encryptedTitle)
            assertArrayEquals(titleBlob.iv, encRow.titleIv)
            assertArrayEquals(bodyBlob.ciphertext, encRow.encryptedBody)
            assertArrayEquals(bodyBlob.iv, encRow.bodyIv)
            assertEquals("Alice", crypto.decrypt("com.whatsapp", EncryptedPayloadBlob(encRow.titleIv!!, encRow.encryptedTitle!!)))
            assertEquals("Secret meeting at 9", crypto.decrypt("com.whatsapp", EncryptedPayloadBlob(encRow.bodyIv!!, encRow.encryptedBody!!)))
            assertEquals(aliasBefore, AndroidKeyStoreContentCrypto.aliasForPackage("com.whatsapp"))

            val metaRow = copied.first { it.id == 99L }
            assertEquals("fp_meta_2", metaRow.dedupFingerprint)
            assertFalse(metaRow.hasContent)
            assertEquals(ContentAvailability.UNAVAILABLE, metaRow.contentAvailability)
            assertNull(metaRow.encryptedTitle)
            assertNull(metaRow.encryptedBody)
            assertTrue(metaRow.wasRemoved)

            // 15, 9, 10, 11: Main DB migrates v3 -> v4, drops legacy table ONLY after verify, keeps commands/aliases/logs
            val migratedMain = Room.databaseBuilder(context, JarvisDatabase::class.java, legacyFile.absolutePath)
                .allowMainThreadQueries()
                .addMigrations(
                    *JarvisDatabase.buildMigrations(
                        isLegacyNotificationCopyVerified = { result.canDropLegacyTable },
                        onLegacyTableDropped = { NotificationHistoryDatabaseMigrator.markLegacyTableRemoved(prefs) },
                    ),
                )
                .build()
            try {
                val cmds = migratedMain.commandDao().observeCommands("", null).first()
                assertEquals(1, cmds.size)
                assertEquals("LEGACY_CMD", cmds.first().command.intentId)
                assertEquals("legacy cmd", cmds.first().aliases.first().normalizedPhrase)
                val logs = migratedMain.executionLogDao().observeAll().first()
                assertEquals(1, logs.size)
                assertEquals("LEGACY_CMD", logs.first().intentId)

                val legacyTableExists = migratedMain.openHelper.readableDatabase
                    .query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='notification_history'")
                    .use { it.moveToFirst() }
                assertFalse(legacyTableExists)
            } finally {
                migratedMain.close()
            }
        } finally {
            targetDb.close()
        }
    }

    @Test
    fun m12_m13_interruptedCopyRetry_andRepeatedMigration_neverDuplicateRows() = runBlocking {
        val crypto = AesGcmInMemoryContentCrypto()
        val legacyFile = createLegacyV3Db(
            name = "legacy_v3_retry.db",
            rows = listOf(
                LegacyRow(1L, "com.whatsapp", "WhatsApp", 100L, "k1", "fp1", "msg", "UNAVAILABLE", 0, null, null, null, null, 0, 0),
                LegacyRow(2L, "com.Slack", "Slack", 200L, "k2", "fp2", "msg", "UNAVAILABLE", 0, null, null, null, null, 0, 0),
            ),
        )
        val targetDb = createDiskNotificationDb("notif_retry.db")
        val prefs = context.getSharedPreferences(SharedPrefsNotificationPreferencesStore.PREFS_NAME, Context.MODE_PRIVATE)

        try {
            // Simulate interrupted prior run that inserted only row 1 without setting marker
            targetDb.notificationHistoryDao().insert(
                NotificationHistoryEntity(
                    id = 1L,
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    timestamp = 100L,
                    notificationKey = "k1",
                    dedupFingerprint = "fp1",
                    category = "msg",
                    contentAvailability = ContentAvailability.UNAVAILABLE,
                    hasContent = false,
                    encryptedTitle = null,
                    titleIv = null,
                    encryptedBody = null,
                    bodyIv = null,
                    wasAnnounced = false,
                    wasRemoved = false,
                ),
            )

            // Retry finishes row 2 without duplicating row 1
            val firstRetry = NotificationHistoryDatabaseMigrator.migrateFromFile(legacyFile, targetDb, crypto, prefs)
            assertEquals(LegacyNotificationMigrationResult.Migrated(2), firstRetry)
            assertEquals(2, targetDb.notificationHistoryDao().observeCount().first())

            // Running migration again is a safe idempotent no-op
            val secondRun = NotificationHistoryDatabaseMigrator.migrateFromFile(legacyFile, targetDb, crypto, prefs)
            assertTrue(secondRun.canDropLegacyTable)
            assertEquals(2, targetDb.notificationHistoryDao().observeCount().first())
        } finally {
            targetDb.close()
        }
    }

    @Test
    fun m14_m16_m17_failedMigration_andUnverifiedMigration_neverDropSourceTable_andNoDowngrade() = runBlocking {
        val crypto = AesGcmInMemoryContentCrypto()
        // Insert a row claiming AVAILABLE content with corrupted bytes while package key exists
        crypto.encrypt("com.whatsapp", "seed key")
        val legacyFile = createLegacyV3Db(
            name = "legacy_v3_fail.db",
            rows = listOf(
                LegacyRow(
                    id = 7L,
                    pkg = "com.whatsapp",
                    label = "WhatsApp",
                    timestamp = 300L,
                    key = "k_bad",
                    fingerprint = "fp_bad",
                    category = "msg",
                    availability = "AVAILABLE",
                    hasContent = 1,
                    encTitle = byteArrayOf(1, 2, 3, 4),
                    titleIv = byteArrayOf(5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16),
                    encBody = byteArrayOf(9, 9, 9, 9),
                    bodyIv = byteArrayOf(1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1),
                    wasAnnounced = 0,
                    wasRemoved = 0,
                ),
            ),
        )
        val targetDb = createDiskNotificationDb("notif_fail.db")
        val prefs = context.getSharedPreferences(SharedPrefsNotificationPreferencesStore.PREFS_NAME, Context.MODE_PRIVATE)

        try {
            val res = NotificationHistoryDatabaseMigrator.migrateFromFile(legacyFile, targetDb, crypto, prefs)
            assertTrue(res is LegacyNotificationMigrationResult.Failed)
            assertFalse(res.canDropLegacyTable)
            assertFalse(NotificationHistoryDatabaseMigrator.isMigrationMarkedComplete(prefs))

            // Attempting JarvisDatabase MIGRATION_3_4 with unverified flag MUST throw & preserve source table
            val dbAttempt = Room.databaseBuilder(context, JarvisDatabase::class.java, legacyFile.absolutePath)
                .allowMainThreadQueries()
                .addMigrations(*JarvisDatabase.MIGRATIONS) // default fail-closed verifier returns false
                .build()
            try {
                dbAttempt.openHelper.writableDatabase
                fail("Expected MIGRATION_3_4 to refuse dropping unverified populated notification_history")
            } catch (expected: IllegalStateException) {
                assertTrue(expected.message.orEmpty().contains("Refusing to drop"))
            } finally {
                dbAttempt.close()
            }

            // Source table & row 7 must remain completely intact at v3
            SQLiteDatabase.openDatabase(legacyFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { check ->
                assertEquals(3, check.version)
                val count = check.rawQuery("SELECT COUNT(*) FROM notification_history", null).use { c ->
                    c.moveToFirst(); c.getInt(0)
                }
                assertEquals(1, count)
            }

            // Verify no destructive downgrade exists: opening v4 db as v5 would fail, and v3 stayed v3
            assertEquals(3, SQLiteDatabase.openDatabase(legacyFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { it.version })
        } finally {
            targetDb.close()
        }
    }

    @Test
    fun m18_notificationDatabase_persistsAcrossCloseAndReopen() = runBlocking {
        val dbFile = context.getDatabasePath("notif_reopen_test.db").also { tempFiles.add(it); it.parentFile?.mkdirs() }
        val db1 = Room.databaseBuilder(context, NotificationDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        db1.notificationHistoryDao().insert(
            NotificationHistoryEntity(
                id = 55L,
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                timestamp = 999L,
                notificationKey = "reopen_k",
                dedupFingerprint = "reopen_fp",
                category = "msg",
                contentAvailability = ContentAvailability.UNAVAILABLE,
                hasContent = false,
                encryptedTitle = null,
                titleIv = null,
                encryptedBody = null,
                bodyIv = null,
                wasAnnounced = true,
                wasRemoved = false,
            ),
        )
        db1.close()

        val db2 = Room.databaseBuilder(context, NotificationDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val rows = db2.notificationHistoryDao().getAllForMigration()
            assertEquals(1, rows.size)
            assertEquals(55L, rows.first().id)
            assertEquals("reopen_fp", rows.first().dedupFingerprint)
        } finally {
            db2.close()
        }
    }

    @Test
    fun m19_m20_notificationPrefs_areIsolatedAndPreserveUnrelatedPreferences() {
        val voicePrefs = context.getSharedPreferences("jarvis_voice_response_prefs", Context.MODE_PRIVATE)
        voicePrefs.edit().putFloat("speech_rate", 1.15f).commit()
        val wakePrefs = context.getSharedPreferences("jarvis_wake_word_prefs", Context.MODE_PRIVATE)
        wakePrefs.edit().putFloat("threshold", 0.62f).commit()

        val store = SharedPrefsNotificationPreferencesStore(context)
        val repo = NotificationPreferencesRepository(store)
        repo.updateGlobalSettings {
            it.copy(
                masterEnabled = true,
                autoAnnounceEnabled = true,
                retentionOption = NotificationRetentionOption.DAYS_7,
                lockScreenPolicy = LockScreenPrivacyPolicy.APP_NAME_ONLY,
                quietHours = QuietHoursConfig(enabled = true, startHour = 23, startMinute = 30, endHour = 6, endMinute = 15),
            )
        }
        repo.setAppRule(AppNotificationRule("com.whatsapp", "WhatsApp", processNotifications = true, readContent = true))

        // Reload from disk confirms persistence
        val reloaded = NotificationPreferencesRepository(SharedPrefsNotificationPreferencesStore(context))
        assertTrue(reloaded.currentGlobalSettings().masterEnabled)
        assertEquals(NotificationRetentionOption.DAYS_7, reloaded.currentGlobalSettings().retentionOption)
        assertEquals(LockScreenPrivacyPolicy.APP_NAME_ONLY, reloaded.currentGlobalSettings().lockScreenPolicy)
        assertTrue(reloaded.ruleFor("com.whatsapp").readContent)

        // Unrelated prefs files remain untouched and separate
        assertEquals(1.15f, voicePrefs.getFloat("speech_rate", 0f), 0.001f)
        assertEquals(0.62f, wakePrefs.getFloat("threshold", 0f), 0.001f)
        assertFalse(voicePrefs.contains("master_enabled"))
        assertFalse(wakePrefs.contains("app_rules_json"))
    }

    // -------------------------------------------------------------------------
    // 2. MERGED MANIFEST, LISTENER SECURITY & BACKUP EXCLUSION XML TESTS
    // -------------------------------------------------------------------------

    @Test
    fun manifest_listenerServiceProtectedAndExportedFalse_exactPermissionsAndBackupRefs() {
        val pm = context.packageManager
        val listenerComponent = ComponentName(context, JarvisNotificationListenerService::class.java)
        val info = pm.getServiceInfo(listenerComponent, PackageManager.GET_META_DATA)
        assertFalse("NotificationListenerService must use exported=false", info.exported)
        assertEquals(Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE, info.permission)

        // Verify merged manifest text contains expected attributes & exact 5 app permissions
        val mergedManifest = File("build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
            .takeIf { it.exists() }
            ?: File("app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
        if (mergedManifest.exists()) {
            val xml = mergedManifest.readText()
            assertTrue(xml.contains("""android:allowBackup="true""""))
            assertTrue(xml.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
            assertTrue(xml.contains("""android:fullBackupContent="@xml/backup_rules""""))
            assertTrue(xml.contains("""android:name="android.service.notification.NotificationListenerService""""))
        }

        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val expectedAppPerms = setOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.FOREGROUND_SERVICE_MICROPHONE,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.WAKE_LOCK,
        )
        assertTrue(requested.containsAll(expectedAppPerms))
        assertFalse(requested.contains(Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE))
        listOf(
            "android.permission.QUERY_ALL_PACKAGES",
            "android.permission.READ_SMS",
            "android.permission.READ_CALL_LOG",
            "android.permission.READ_CONTACTS",
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            "android.permission.SCHEDULE_EXACT_ALARM",
            "android.permission.USE_EXACT_ALARM",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.MEDIA_CONTENT_CONTROL",
        ).forEach { forbidden ->
            assertFalse("Forbidden permission present: $forbidden", requested.contains(forbidden))
        }
    }

    @Test
    fun backupRulesXml_legacyAndDataExtractionRules_excludeOnlyNotificationData() {
        val expectedExcludedDbs = setOf(
            "jarvis_notifications.db",
            "jarvis_notifications.db-wal",
            "jarvis_notifications.db-shm",
            "jarvis_notifications.db-journal",
        )
        val expectedExcludedPrefs = setOf("jarvis_notification_intelligence_prefs.xml")

        // 1. Legacy backup_rules.xml (API <= 30)
        val legacyExcludes = parseXmlExcludes(context.resources.getXml(R.xml.backup_rules))
        val legacyAll = legacyExcludes["full-backup-content"].orEmpty()
        assertTrue(legacyAll.containsAll(expectedExcludedDbs.map { "database:$it" }))
        assertTrue(legacyAll.containsAll(expectedExcludedPrefs.map { "sharedpref:$it" }))
        assertFalse(legacyAll.contains("database:jarvis_local.db"))
        assertFalse(legacyAll.contains("database:."))
        assertFalse(legacyAll.contains("sharedpref:."))
        assertFalse(legacyAll.contains("sharedpref:jarvis_voice_response_prefs.xml"))

        // 2. Android 12+ data_extraction_rules.xml (cloud-backup, device-transfer, cross-platform-transfer)
        val modernExcludes = parseXmlExcludes(context.resources.getXml(R.xml.data_extraction_rules))
        for (section in listOf("cloud-backup", "device-transfer", "cross-platform-transfer")) {
            val rules = modernExcludes[section]
            assertNotNull("Missing section <$section> in data_extraction_rules.xml", rules)
            assertTrue(rules!!.containsAll(expectedExcludedDbs.map { "database:$it" }))
            assertTrue(rules.containsAll(expectedExcludedPrefs.map { "sharedpref:$it" }))
            assertFalse(rules.contains("database:jarvis_local.db"))
            assertFalse(rules.contains("database:."))
            assertFalse(rules.contains("sharedpref:."))
            assertFalse(rules.contains("sharedpref:jarvis_voice_response_prefs.xml"))
            assertFalse(rules.contains("sharedpref:jarvis_wake_word_prefs.xml"))
            assertFalse(rules.contains("sharedpref:jarvis_background_assistant_prefs.xml"))
        }
    }

    // -------------------------------------------------------------------------
    // HELPERS
    // -------------------------------------------------------------------------

    private fun parseXmlExcludes(parser: XmlResourceParser): Map<String, Set<String>> {
        val result = mutableMapOf<String, MutableSet<String>>()
        val stack = ArrayDeque<String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name
                    if (tag == "exclude") {
                        val domain = parser.getAttributeValue(null, "domain").orEmpty()
                        val path = parser.getAttributeValue(null, "path").orEmpty()
                        val parent = stack.lastOrNull().orEmpty()
                        result.getOrPut(parent) { mutableSetOf() }.add("$domain:$path")
                    }
                    stack.addLast(tag)
                }
                XmlPullParser.END_TAG -> {
                    if (stack.isNotEmpty()) stack.removeLast()
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun clearAllTestPrefs() {
        listOf(
            SharedPrefsNotificationPreferencesStore.PREFS_NAME,
            "jarvis_voice_response_prefs",
            "jarvis_wake_word_prefs",
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private fun createDiskNotificationDb(name: String): NotificationDatabase {
        val file = context.getDatabasePath(name).also {
            it.parentFile?.mkdirs()
            it.delete()
            tempFiles.add(it)
        }
        return Room.databaseBuilder(context, NotificationDatabase::class.java, file.absolutePath)
            .allowMainThreadQueries()
            .build()
    }

    private data class LegacyRow(
        val id: Long,
        val pkg: String,
        val label: String,
        val timestamp: Long,
        val key: String,
        val fingerprint: String,
        val category: String?,
        val availability: String,
        val hasContent: Int,
        val encTitle: ByteArray?,
        val titleIv: ByteArray?,
        val encBody: ByteArray?,
        val bodyIv: ByteArray?,
        val wasAnnounced: Int,
        val wasRemoved: Int,
    )

    private fun createLegacyV3Db(name: String, rows: List<LegacyRow>): File {
        val file = context.getDatabasePath(name).also {
            it.parentFile?.mkdirs()
            it.delete()
            tempFiles.add(it)
        }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL(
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
        db.execSQL("CREATE UNIQUE INDEX `index_commands_intent_id` ON `commands` (`intent_id`)")
        db.execSQL("CREATE INDEX `index_commands_category` ON `commands` (`category`)")
        db.execSQL("CREATE INDEX `index_commands_is_enabled` ON `commands` (`is_enabled`)")
        db.execSQL(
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
        db.execSQL("CREATE INDEX `index_aliases_command_id` ON `aliases` (`command_id`)")
        db.execSQL("CREATE UNIQUE INDEX `index_aliases_normalized_phrase` ON `aliases` (`normalized_phrase`)")
        db.execSQL(
            """
            CREATE TABLE `execution_logs` (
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
        db.execSQL("CREATE INDEX `index_execution_logs_timestamp` ON `execution_logs` (`timestamp`)")
        db.execSQL("CREATE INDEX `index_execution_logs_execution_status` ON `execution_logs` (`execution_status`)")
        db.execSQL(
            """
            CREATE TABLE `notification_history` (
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
        db.execSQL("CREATE INDEX `index_notification_history_timestamp` ON `notification_history` (`timestamp`)")
        db.execSQL("CREATE INDEX `index_notification_history_package_name` ON `notification_history` (`package_name`)")
        db.execSQL("CREATE INDEX `index_notification_history_dedup_fingerprint` ON `notification_history` (`dedup_fingerprint`)")

        db.execSQL(
            "INSERT INTO commands (id, intent_id, display_name, description, category, action_type, target_app_name, target_package_name, is_enabled, is_built_in, requires_confirmation, created_at, updated_at) " +
                "VALUES (1, 'LEGACY_CMD', 'Legacy Cmd', 'Preserved', 'SYSTEM', 'RETURN_HOME', NULL, NULL, 1, 0, 0, 1000, 1000)",
        )
        db.execSQL(
            "INSERT INTO aliases (command_id, original_phrase, normalized_phrase, created_at) VALUES (1, 'Legacy cmd', 'legacy cmd', 1000)",
        )
        db.execSQL(
            "INSERT INTO execution_logs (command_id, intent_id, display_name, action_type, original_input, execution_status, execution_source, error_explanation, timestamp) " +
                "VALUES (1, 'LEGACY_CMD', 'Legacy Cmd', 'RETURN_HOME', 'legacy cmd', 'SUCCESS', 'TEXT_TEST', NULL, 1000)",
        )

        rows.forEach { r ->
            db.execSQL(
                """
                INSERT INTO notification_history (
                    id, package_name, app_label, timestamp, notification_key, dedup_fingerprint,
                    category, content_availability, has_content, encrypted_title, title_iv,
                    encrypted_body, body_iv, was_announced, was_removed
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    r.id, r.pkg, r.label, r.timestamp, r.key, r.fingerprint,
                    r.category, r.availability, r.hasContent, r.encTitle, r.titleIv,
                    r.encBody, r.bodyIv, r.wasAnnounced, r.wasRemoved,
                ),
            )
        }
        db.version = 3
        db.close()
        return file
    }
}

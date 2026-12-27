package com.jarvis.assistant.notifications.data

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import com.jarvis.assistant.notifications.crypto.EncryptedPayloadBlob
import com.jarvis.assistant.notifications.crypto.NotificationContentCrypto
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.prefs.SharedPrefsNotificationPreferencesStore
import java.io.File

sealed interface LegacyNotificationMigrationResult {
    val canDropLegacyTable: Boolean

    data object AlreadyCompleted : LegacyNotificationMigrationResult {
        override val canDropLegacyTable: Boolean = true
    }

    data object NoLegacyDatabase : LegacyNotificationMigrationResult {
        override val canDropLegacyTable: Boolean = true
    }

    data object NoLegacyTable : LegacyNotificationMigrationResult {
        override val canDropLegacyTable: Boolean = true
    }

    data object EmptyLegacyTable : LegacyNotificationMigrationResult {
        override val canDropLegacyTable: Boolean = true
    }

    data class Migrated(val rowCount: Int) : LegacyNotificationMigrationResult {
        override val canDropLegacyTable: Boolean = true
    }

    data class Failed(val errorMessage: String, val cause: Throwable? = null) : LegacyNotificationMigrationResult {
        override val canDropLegacyTable: Boolean = false
    }
}

/**
 * Crash-safe, idempotent migrator that relocates existing `notification_history` rows from the
 * legacy shared `jarvis_local.db` (Room v3) into the dedicated backup-excluded
 * `jarvis_notifications.db` (Room v1).
 *
 * Guarantees:
 * - Opens `jarvis_local.db` strictly READ_ONLY; never modifies or drops legacy data.
 * - Copies all columns verbatim including stable primary key `id`, `dedup_fingerprint`, metadata,
 *   and raw AES-256-GCM ciphertext/IV bytes.
 * - Does NOT regenerate or invalidate existing AndroidKeyStore key aliases.
 * - Uses `OnConflictStrategy.IGNORE` so retries after crashes never duplicate rows.
 * - Verifies row-by-row parity (IDs, fingerprints, metadata, byte-exact blobs) and decryptability
 *   for rows whose package key exists before persisting the completion marker via synchronous `commit()`.
 * - On any error, returns [LegacyNotificationMigrationResult.Failed] with `canDropLegacyTable = false`
 *   so `JarvisDatabase.MIGRATION_3_4` refuses to drop the source table.
 */
object NotificationHistoryDatabaseMigrator {
    const val KEY_LEGACY_DB_MIGRATED_V1 = "legacy_notification_db_migrated_v1"
    const val KEY_LEGACY_TABLE_REMOVED_V1 = "legacy_notification_table_removed_v1"
    private const val LEGACY_TABLE_NAME = "notification_history"

    fun migrateIfNeeded(
        context: Context,
        legacyDbName: String,
        targetDatabase: NotificationDatabase,
        contentCrypto: NotificationContentCrypto,
        prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
            SharedPrefsNotificationPreferencesStore.PREFS_NAME,
            Context.MODE_PRIVATE,
        ),
    ): LegacyNotificationMigrationResult {
        val legacyDbFile = context.applicationContext.getDatabasePath(legacyDbName)
        return migrateFromFile(
            legacyDbFile = legacyDbFile,
            targetDatabase = targetDatabase,
            contentCrypto = contentCrypto,
            prefs = prefs,
        )
    }

    suspend fun migrateIfNeededSuspend(
        legacyDbFile: File,
        targetDatabase: NotificationDatabase,
        contentCrypto: NotificationContentCrypto,
        prefs: SharedPreferences,
    ): LegacyNotificationMigrationResult {
        return runMigration(
            legacyDbFile = legacyDbFile,
            targetDatabase = targetDatabase,
            contentCrypto = contentCrypto,
            prefs = prefs,
        )
    }

    fun migrateFromFile(
        legacyDbFile: File,
        targetDatabase: NotificationDatabase,
        contentCrypto: NotificationContentCrypto,
        prefs: SharedPreferences,
    ): LegacyNotificationMigrationResult {
        return kotlinx.coroutines.runBlocking {
            runMigration(
                legacyDbFile = legacyDbFile,
                targetDatabase = targetDatabase,
                contentCrypto = contentCrypto,
                prefs = prefs,
            )
        }
    }

    fun markLegacyTableRemoved(prefs: SharedPreferences) {
        prefs.edit()
            .putBoolean(KEY_LEGACY_DB_MIGRATED_V1, true)
            .putBoolean(KEY_LEGACY_TABLE_REMOVED_V1, true)
            .commit()
    }

    fun isMigrationMarkedComplete(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_LEGACY_DB_MIGRATED_V1, false)

    private suspend fun runMigration(
        legacyDbFile: File,
        targetDatabase: NotificationDatabase,
        contentCrypto: NotificationContentCrypto,
        prefs: SharedPreferences,
    ): LegacyNotificationMigrationResult {
        if (prefs.getBoolean(KEY_LEGACY_TABLE_REMOVED_V1, false)) {
            return LegacyNotificationMigrationResult.AlreadyCompleted
        }

        if (!legacyDbFile.exists()) {
            prefs.edit()
                .putBoolean(KEY_LEGACY_DB_MIGRATED_V1, true)
                .putBoolean(KEY_LEGACY_TABLE_REMOVED_V1, true)
                .commit()
            return LegacyNotificationMigrationResult.NoLegacyDatabase
        }

        val sourceRows: List<NotificationHistoryEntity>
        try {
            sourceRows = readLegacyRows(legacyDbFile)
                ?: run {
                    // Legacy table does not exist (v1/v2 or already migrated v4)
                    prefs.edit()
                        .putBoolean(KEY_LEGACY_DB_MIGRATED_V1, true)
                        .putBoolean(KEY_LEGACY_TABLE_REMOVED_V1, true)
                        .commit()
                    return LegacyNotificationMigrationResult.NoLegacyTable
                }
        } catch (t: Throwable) {
            return LegacyNotificationMigrationResult.Failed(
                errorMessage = "Failed reading legacy notification_history from ${legacyDbFile.name}: ${t.message}",
                cause = t,
            )
        }

        if (sourceRows.isEmpty()) {
            prefs.edit()
                .putBoolean(KEY_LEGACY_DB_MIGRATED_V1, true)
                .commit()
            return LegacyNotificationMigrationResult.EmptyLegacyTable
        }

        return try {
            val dao = targetDatabase.notificationHistoryDao()
            targetDatabase.withTransaction {
                dao.insertAllIgnore(sourceRows)
            }

            val copiedById = dao.getAllForMigration().associateBy { it.id }
            verifyCopiedRows(sourceRows, copiedById, contentCrypto)

            val saved = prefs.edit()
                .putBoolean(KEY_LEGACY_DB_MIGRATED_V1, true)
                .commit()
            if (!saved) {
                return LegacyNotificationMigrationResult.Failed(
                    errorMessage = "Failed to persist notification migration completion marker.",
                )
            }
            LegacyNotificationMigrationResult.Migrated(rowCount = sourceRows.size)
        } catch (t: Throwable) {
            LegacyNotificationMigrationResult.Failed(
                errorMessage = "Failed migrating notification_history into ${NotificationDatabase.DATABASE_NAME}: ${t.message}",
                cause = t,
            )
        }
    }

    /**
     * Returns null if the legacy `notification_history` table does not exist.
     */
    private fun readLegacyRows(legacyDbFile: File): List<NotificationHistoryEntity>? {
        val db = SQLiteDatabase.openDatabase(
            legacyDbFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        )
        return db.use { readable ->
            val tableExists = readable.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                arrayOf(LEGACY_TABLE_NAME),
            ).use { cursor -> cursor.moveToFirst() }
            if (!tableExists) {
                return@use null
            }

            val rows = mutableListOf<NotificationHistoryEntity>()
            readable.rawQuery(
                """
                SELECT
                    id,
                    package_name,
                    app_label,
                    timestamp,
                    notification_key,
                    dedup_fingerprint,
                    category,
                    content_availability,
                    has_content,
                    encrypted_title,
                    title_iv,
                    encrypted_body,
                    body_iv,
                    was_announced,
                    was_removed
                FROM `$LEGACY_TABLE_NAME`
                ORDER BY id ASC
                """.trimIndent(),
                null,
            ).use { cursor ->
                val idxId = cursor.getColumnIndexOrThrow("id")
                val idxPkg = cursor.getColumnIndexOrThrow("package_name")
                val idxLabel = cursor.getColumnIndexOrThrow("app_label")
                val idxTimestamp = cursor.getColumnIndexOrThrow("timestamp")
                val idxKey = cursor.getColumnIndexOrThrow("notification_key")
                val idxFp = cursor.getColumnIndexOrThrow("dedup_fingerprint")
                val idxCategory = cursor.getColumnIndexOrThrow("category")
                val idxAvail = cursor.getColumnIndexOrThrow("content_availability")
                val idxHasContent = cursor.getColumnIndexOrThrow("has_content")
                val idxEncTitle = cursor.getColumnIndexOrThrow("encrypted_title")
                val idxTitleIv = cursor.getColumnIndexOrThrow("title_iv")
                val idxEncBody = cursor.getColumnIndexOrThrow("encrypted_body")
                val idxBodyIv = cursor.getColumnIndexOrThrow("body_iv")
                val idxAnnounced = cursor.getColumnIndexOrThrow("was_announced")
                val idxRemoved = cursor.getColumnIndexOrThrow("was_removed")

                while (cursor.moveToNext()) {
                    val availRaw = cursor.getString(idxAvail)
                    val availability = ContentAvailability.entries.firstOrNull { it.name == availRaw }
                        ?: ContentAvailability.UNAVAILABLE

                    rows.add(
                        NotificationHistoryEntity(
                            id = cursor.getLong(idxId),
                            packageName = cursor.getString(idxPkg),
                            appLabel = cursor.getString(idxLabel),
                            timestamp = cursor.getLong(idxTimestamp),
                            notificationKey = cursor.getString(idxKey),
                            dedupFingerprint = cursor.getString(idxFp),
                            category = if (cursor.isNull(idxCategory)) null else cursor.getString(idxCategory),
                            contentAvailability = availability,
                            hasContent = cursor.getInt(idxHasContent) != 0,
                            encryptedTitle = if (cursor.isNull(idxEncTitle)) null else cursor.getBlob(idxEncTitle),
                            titleIv = if (cursor.isNull(idxTitleIv)) null else cursor.getBlob(idxTitleIv),
                            encryptedBody = if (cursor.isNull(idxEncBody)) null else cursor.getBlob(idxEncBody),
                            bodyIv = if (cursor.isNull(idxBodyIv)) null else cursor.getBlob(idxBodyIv),
                            wasAnnounced = cursor.getInt(idxAnnounced) != 0,
                            wasRemoved = cursor.getInt(idxRemoved) != 0,
                        ),
                    )
                }
            }
            rows
        }
    }

    private fun verifyCopiedRows(
        sourceRows: List<NotificationHistoryEntity>,
        copiedById: Map<Long, NotificationHistoryEntity>,
        contentCrypto: NotificationContentCrypto,
    ) {
        for (source in sourceRows) {
            val target = copiedById[source.id]
                ?: throw IllegalStateException("Missing migrated notification row id=${source.id}")
            if (target != source) {
                throw IllegalStateException("Migrated row mismatch for id=${source.id} fingerprint=${source.dedupFingerprint}")
            }
            if (source.hasContent &&
                source.contentAvailability == ContentAvailability.AVAILABLE &&
                contentCrypto.hasKeyForApp(source.packageName)
            ) {
                val encTitle = target.encryptedTitle
                val titleIv = target.titleIv
                if (encTitle != null && titleIv != null) {
                    val decrypted = contentCrypto.decrypt(
                        source.packageName,
                        EncryptedPayloadBlob(iv = titleIv, ciphertext = encTitle),
                    ) ?: throw IllegalStateException("Encrypted title failed decrypt verification for id=${source.id}")
                    if (decrypted.isEmpty()) {
                        throw IllegalStateException("Encrypted title decrypted empty for id=${source.id}")
                    }
                }
                val encBody = target.encryptedBody
                val bodyIv = target.bodyIv
                if (encBody != null && bodyIv != null) {
                    val decrypted = contentCrypto.decrypt(
                        source.packageName,
                        EncryptedPayloadBlob(iv = bodyIv, ciphertext = encBody),
                    ) ?: throw IllegalStateException("Encrypted body failed decrypt verification for id=${source.id}")
                    if (decrypted.isEmpty()) {
                        throw IllegalStateException("Encrypted body decrypted empty for id=${source.id}")
                    }
                }
            }
        }
    }
}

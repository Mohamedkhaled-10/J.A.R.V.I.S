package com.jarvis.assistant.notifications.data

import androidx.room.withTransaction
import com.jarvis.assistant.notifications.crypto.EncryptedPayloadBlob
import com.jarvis.assistant.notifications.crypto.NotificationContentCrypto
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.NotificationHistoryRecord
import com.jarvis.assistant.notifications.model.NotificationPayloadSnapshot
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

interface NotificationHistoryRepository {
    fun observeHistory(limit: Int = MAX_HISTORY_ROWS): Flow<List<NotificationHistoryRecord>>
    fun observeCount(): Flow<Int>
    fun observePackagesWithStoredContent(): Flow<Set<String>>
    suspend fun hasStoredContentForApp(packageName: String): Boolean
    suspend fun saveSnapshot(
        snapshot: NotificationPayloadSnapshot,
        saveEncryptedContent: Boolean,
        wasAnnounced: Boolean = false,
        dedupWindowMs: Long = DEFAULT_DEDUP_WINDOW_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): SaveNotificationResult
    suspend fun markAnnounced(recordId: Long)
    suspend fun markRemovedByKey(notificationKey: String)
    suspend fun getRecentForVoiceQuery(
        packageName: String? = null,
        limit: Int = 5,
        nowMs: Long = System.currentTimeMillis(),
    ): List<NotificationHistoryRecord>
    suspend fun countActiveWithinRetention(nowMs: Long = System.currentTimeMillis()): Int
    suspend fun purgeContentForApp(packageName: String)
    suspend fun enforceRetentionAndCap(nowMs: Long = System.currentTimeMillis())
    suspend fun clearAllHistory()

    companion object {
        const val MAX_HISTORY_ROWS = 500
        const val DEFAULT_DEDUP_WINDOW_MS = 60_000L
    }
}

sealed interface SaveNotificationResult {
    data class Saved(val id: Long) : SaveNotificationResult
    data object Duplicate : SaveNotificationResult
    data object SkippedDisabled : SaveNotificationResult
}

class NotificationHistoryRepositoryImpl(
    private val database: NotificationDatabase,
    private val preferencesRepository: NotificationPreferencesRepository,
    private val contentCrypto: NotificationContentCrypto,
) : NotificationHistoryRepository {

    private val dao = database.notificationHistoryDao()

    override fun observeHistory(limit: Int): Flow<List<NotificationHistoryRecord>> =
        combine(
            dao.observeRecent(limit.coerceIn(1, NotificationHistoryRepository.MAX_HISTORY_ROWS)),
            preferencesRepository.globalSettings,
            preferencesRepository.appRules,
        ) { entities, global, _ ->
            if (!global.historyEnabled) {
                emptyList()
            } else {
                entities.map { entity -> entity.toDomain(forVoiceRead = false) }
            }
        }

    override fun observeCount(): Flow<Int> = dao.observeCount()

    override fun observePackagesWithStoredContent(): Flow<Set<String>> =
        dao.observePackagesWithStoredContent().map { it.toSet() }

    override suspend fun hasStoredContentForApp(packageName: String): Boolean =
        dao.countStoredContentForPackage(packageName) > 0

    override suspend fun saveSnapshot(
        snapshot: NotificationPayloadSnapshot,
        saveEncryptedContent: Boolean,
        wasAnnounced: Boolean,
        dedupWindowMs: Long,
        nowMs: Long,
    ): SaveNotificationResult {
        val global = preferencesRepository.currentGlobalSettings()
        val rule = preferencesRepository.ruleFor(snapshot.packageName, snapshot.appLabel)
        if (!global.masterEnabled || !global.historyEnabled || !rule.processNotifications) {
            return SaveNotificationResult.SkippedDisabled
        }

        // dedupFingerprint already includes notificationKey + postTimeMs + content digest, so distinct
        // messages with identical text have distinct fingerprints while late identical callbacks match.
        val existing = dao.findDuplicateByFingerprint(snapshot.dedupFingerprint)
        if (existing != null) {
            return SaveNotificationResult.Duplicate
        }

        val canEncryptContent = saveEncryptedContent &&
            rule.saveFullContent &&
            snapshot.contentAvailability == ContentAvailability.AVAILABLE

        val titleBlob = if (canEncryptContent && !snapshot.title.isNullOrBlank()) {
            contentCrypto.encrypt(snapshot.packageName, snapshot.title)
        } else {
            null
        }
        val bodyBlob = if (canEncryptContent && !snapshot.body.isNullOrBlank()) {
            contentCrypto.encrypt(snapshot.packageName, snapshot.body)
        } else {
            null
        }
        val hasEncryptedContent = titleBlob != null || bodyBlob != null

        val effectiveAvailability = when {
            snapshot.contentAvailability == ContentAvailability.REDACTED -> ContentAvailability.REDACTED
            hasEncryptedContent -> ContentAvailability.AVAILABLE
            else -> ContentAvailability.UNAVAILABLE
        }

        val entity = NotificationHistoryEntity(
            packageName = snapshot.packageName,
            appLabel = snapshot.appLabel,
            timestamp = snapshot.postTimeMs,
            notificationKey = snapshot.notificationKey,
            dedupFingerprint = snapshot.dedupFingerprint,
            category = snapshot.category,
            contentAvailability = effectiveAvailability,
            hasContent = hasEncryptedContent,
            encryptedTitle = titleBlob?.ciphertext,
            titleIv = titleBlob?.iv,
            encryptedBody = bodyBlob?.ciphertext,
            bodyIv = bodyBlob?.iv,
            wasAnnounced = wasAnnounced,
            wasRemoved = false,
        )

        val insertedId = database.withTransaction {
            val id = dao.insert(entity)
            enforceRetentionAndCapInternal(nowMs)
            id
        }
        return SaveNotificationResult.Saved(insertedId)
    }

    override suspend fun markAnnounced(recordId: Long) {
        if (recordId <= 0L) return
        dao.markAnnounced(recordId)
    }

    override suspend fun markRemovedByKey(notificationKey: String) {
        if (notificationKey.isBlank()) return
        dao.markRemovedByKey(notificationKey)
    }

    override suspend fun getRecentForVoiceQuery(
        packageName: String?,
        limit: Int,
        nowMs: Long,
    ): List<NotificationHistoryRecord> {
        val global = preferencesRepository.currentGlobalSettings()
        if (!global.historyEnabled) return emptyList()
        val cutoffMs = nowMs - global.retentionOption.retentionMs
        val entities = if (packageName.isNullOrBlank()) {
            dao.getRecent(NotificationHistoryRepository.MAX_HISTORY_ROWS)
        } else {
            dao.getRecentForPackage(packageName, NotificationHistoryRepository.MAX_HISTORY_ROWS)
        }
        return entities
            .filter { it.timestamp >= cutoffMs }
            .filter { preferencesRepository.ruleFor(it.packageName, it.appLabel).processNotifications }
            .take(limit.coerceIn(1, 20))
            .map { entity ->
                val record = entity.toDomain(forVoiceRead = true)
                val expectedDecrypt = entity.hasContent &&
                    entity.contentAvailability == ContentAvailability.AVAILABLE &&
                    preferencesRepository.ruleFor(entity.packageName, entity.appLabel).let { r ->
                        r.saveFullContent && r.readContent
                    }
                if (expectedDecrypt && !record.hasStoredEncryptedContent) {
                    dao.clearEncryptedContentForRow(entity.id)
                }
                record
            }
    }

    override suspend fun countActiveWithinRetention(nowMs: Long): Int {
        val global = preferencesRepository.currentGlobalSettings()
        if (!global.historyEnabled) return 0
        val cutoffMs = nowMs - global.retentionOption.retentionMs
        return dao.getRecent(NotificationHistoryRepository.MAX_HISTORY_ROWS)
            .count { entity ->
                entity.timestamp >= cutoffMs &&
                    preferencesRepository.ruleFor(entity.packageName, entity.appLabel).processNotifications
            }
    }

    override suspend fun purgeContentForApp(packageName: String) {
        database.withTransaction {
            dao.clearEncryptedContentForPackage(packageName)
        }
        contentCrypto.deleteKeyForApp(packageName)
    }

    override suspend fun enforceRetentionAndCap(nowMs: Long) {
        database.withTransaction {
            enforceRetentionAndCapInternal(nowMs)
        }
    }

    override suspend fun clearAllHistory() {
        database.withTransaction {
            dao.clearAll()
        }
        contentCrypto.deleteAllKeys()
    }

    private suspend fun enforceRetentionAndCapInternal(nowMs: Long) {
        val global = preferencesRepository.currentGlobalSettings()
        val cutoffMs = (nowMs - global.retentionOption.retentionMs).coerceAtLeast(0L)
        dao.deleteOlderThan(cutoffMs)
        dao.trimToMaxRows(NotificationHistoryRepository.MAX_HISTORY_ROWS)
    }

    private fun NotificationHistoryEntity.toDomain(forVoiceRead: Boolean): NotificationHistoryRecord {
        val global = preferencesRepository.currentGlobalSettings()
        val rule = preferencesRepository.ruleFor(packageName, appLabel)
        val allowDecrypt = global.historyEnabled &&
            rule.processNotifications &&
            rule.saveFullContent &&
            (!forVoiceRead || rule.readContent) &&
            hasContent &&
            contentAvailability == ContentAvailability.AVAILABLE

        val expectsTitle = allowDecrypt && encryptedTitle != null && titleIv != null
        val expectsBody = allowDecrypt && encryptedBody != null && bodyIv != null
        val decryptedTitle = if (expectsTitle) {
            contentCrypto.decrypt(packageName, EncryptedPayloadBlob(iv = titleIv, ciphertext = encryptedTitle))
        } else {
            null
        }
        val decryptedBody = if (expectsBody) {
            contentCrypto.decrypt(packageName, EncryptedPayloadBlob(iv = bodyIv, ciphertext = encryptedBody))
        } else {
            null
        }
        val decryptFailed = (expectsTitle && decryptedTitle == null) || (expectsBody && decryptedBody == null)
        val effectiveHasContent = if (decryptFailed) false else hasContent
        val effectiveAvailability = if (decryptFailed) ContentAvailability.UNAVAILABLE else contentAvailability

        return NotificationHistoryRecord(
            id = id,
            packageName = packageName,
            appLabel = appLabel,
            timestampMs = timestamp,
            notificationKey = notificationKey,
            dedupFingerprint = dedupFingerprint,
            category = category,
            contentAvailability = effectiveAvailability,
            hasStoredEncryptedContent = effectiveHasContent,
            wasAnnounced = wasAnnounced,
            wasRemoved = wasRemoved,
            title = if (decryptFailed) null else decryptedTitle,
            body = if (decryptFailed) null else decryptedBody,
        )
    }
}

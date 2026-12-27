package com.jarvis.assistant.notifications.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NotificationHistoryDao {
    @Query("SELECT * FROM notification_history ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 500): Flow<List<NotificationHistoryEntity>>

    @Query("SELECT * FROM notification_history ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 500): List<NotificationHistoryEntity>

    @Query(
        "SELECT * FROM notification_history WHERE package_name = :packageName ORDER BY timestamp DESC, id DESC LIMIT :limit",
    )
    suspend fun getRecentForPackage(packageName: String, limit: Int = 50): List<NotificationHistoryEntity>

    @Query("SELECT COUNT(*) FROM notification_history")
    fun observeCount(): Flow<Int>

    @Query("SELECT DISTINCT package_name FROM notification_history WHERE has_content = 1")
    fun observePackagesWithStoredContent(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM notification_history WHERE package_name = :packageName AND has_content = 1")
    suspend fun countStoredContentForPackage(packageName: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: NotificationHistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<NotificationHistoryEntity>)

    @Query("SELECT * FROM notification_history ORDER BY id ASC")
    suspend fun getAllForMigration(): List<NotificationHistoryEntity>

    @Query(
        "SELECT * FROM notification_history WHERE dedup_fingerprint = :fingerprint ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun findDuplicateByFingerprint(fingerprint: String): NotificationHistoryEntity?

    @Query(
        "SELECT * FROM notification_history WHERE dedup_fingerprint = :fingerprint AND timestamp >= :sinceMs ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun findDuplicateSince(fingerprint: String, sinceMs: Long): NotificationHistoryEntity?

    @Query("UPDATE notification_history SET was_announced = 1 WHERE id = :id")
    suspend fun markAnnounced(id: Long)

    @Query("UPDATE notification_history SET was_removed = 1 WHERE notification_key = :notificationKey")
    suspend fun markRemovedByKey(notificationKey: String)

    @Query(
        """
        UPDATE notification_history
        SET encrypted_title = NULL,
            title_iv = NULL,
            encrypted_body = NULL,
            body_iv = NULL,
            has_content = 0,
            content_availability = 'UNAVAILABLE'
        WHERE package_name = :packageName
        """,
    )
    suspend fun clearEncryptedContentForPackage(packageName: String)

    @Query(
        """
        UPDATE notification_history
        SET encrypted_title = NULL,
            title_iv = NULL,
            encrypted_body = NULL,
            body_iv = NULL,
            has_content = 0,
            content_availability = 'UNAVAILABLE'
        WHERE id = :id
        """,
    )
    suspend fun clearEncryptedContentForRow(id: Long)

    @Query("DELETE FROM notification_history WHERE timestamp < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query(
        """
        DELETE FROM notification_history
        WHERE id NOT IN (
            SELECT id FROM notification_history ORDER BY timestamp DESC, id DESC LIMIT :maxRows
        )
        """,
    )
    suspend fun trimToMaxRows(maxRows: Int): Int

    @Query("DELETE FROM notification_history")
    suspend fun clearAll()
}

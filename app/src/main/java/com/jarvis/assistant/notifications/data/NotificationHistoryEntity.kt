package com.jarvis.assistant.notifications.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.jarvis.assistant.notifications.model.ContentAvailability

/**
 * Local Room entity for privacy-aware notification history.
 *
 * By default, ONLY metadata columns are populated; [encryptedTitle] and [encryptedBody]
 * remain NULL unless the user explicitly enables "Save Full Notification Content" for that app.
 */
@Entity(
    tableName = "notification_history",
    indices = [
        Index(value = ["timestamp"]),
        Index(value = ["package_name"]),
        Index(value = ["dedup_fingerprint"]),
    ],
)
data class NotificationHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(name = "package_name")
    val packageName: String,

    @ColumnInfo(name = "app_label")
    val appLabel: String,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long,

    @ColumnInfo(name = "notification_key")
    val notificationKey: String,

    @ColumnInfo(name = "dedup_fingerprint")
    val dedupFingerprint: String,

    @ColumnInfo(name = "category")
    val category: String?,

    @ColumnInfo(name = "content_availability")
    val contentAvailability: ContentAvailability,

    @ColumnInfo(name = "has_content")
    val hasContent: Boolean,

    @ColumnInfo(name = "encrypted_title")
    val encryptedTitle: ByteArray?,

    @ColumnInfo(name = "title_iv")
    val titleIv: ByteArray?,

    @ColumnInfo(name = "encrypted_body")
    val encryptedBody: ByteArray?,

    @ColumnInfo(name = "body_iv")
    val bodyIv: ByteArray?,

    @ColumnInfo(name = "was_announced")
    val wasAnnounced: Boolean,

    @ColumnInfo(name = "was_removed")
    val wasRemoved: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NotificationHistoryEntity) return false
        return id == other.id &&
            packageName == other.packageName &&
            appLabel == other.appLabel &&
            timestamp == other.timestamp &&
            notificationKey == other.notificationKey &&
            dedupFingerprint == other.dedupFingerprint &&
            category == other.category &&
            contentAvailability == other.contentAvailability &&
            hasContent == other.hasContent &&
            encryptedTitle.contentEqualsNullable(other.encryptedTitle) &&
            titleIv.contentEqualsNullable(other.titleIv) &&
            encryptedBody.contentEqualsNullable(other.encryptedBody) &&
            bodyIv.contentEqualsNullable(other.bodyIv) &&
            wasAnnounced == other.wasAnnounced &&
            wasRemoved == other.wasRemoved
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + packageName.hashCode()
        result = 31 * result + appLabel.hashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + notificationKey.hashCode()
        result = 31 * result + dedupFingerprint.hashCode()
        result = 31 * result + (category?.hashCode() ?: 0)
        result = 31 * result + contentAvailability.hashCode()
        result = 31 * result + hasContent.hashCode()
        result = 31 * result + (encryptedTitle?.contentHashCode() ?: 0)
        result = 31 * result + (titleIv?.contentHashCode() ?: 0)
        result = 31 * result + (encryptedBody?.contentHashCode() ?: 0)
        result = 31 * result + (bodyIv?.contentHashCode() ?: 0)
        result = 31 * result + wasAnnounced.hashCode()
        result = 31 * result + wasRemoved.hashCode()
        return result
    }

    private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean =
        if (this == null && other == null) true
        else if (this == null || other == null) false
        else this.contentEquals(other)
}

package com.jarvis.assistant.notifications.extraction

import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.NotificationPayloadSnapshot
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

sealed interface ExtractionResult {
    data class Extracted(val snapshot: NotificationPayloadSnapshot) : ExtractionResult
    data class Ignored(val reason: String) : ExtractionResult
}

/**
 * Pure read-only notification extractor.
 *
 * Security & privacy invariants:
 * - Never inspects RemoteViews, Accessibility windows, or OCR.
 * - Never retains StatusBarNotification, Notification, or PendingIntent references.
 * - Never logs extracted notification text or private metadata to Logcat.
 * - Respects Android OS visibility / lockscreen redaction flags without bypass.
 */
class NotificationPayloadExtractor(
    private val selfPackageName: String,
    private val appLabelLookup: (String) -> String,
    private val isDeviceLockedProvider: () -> Boolean = { false },
) {
    constructor(
        context: Context,
        isDeviceLockedProvider: () -> Boolean = { false },
    ) : this(
        selfPackageName = context.packageName,
        appLabelLookup = { pkg -> resolveAppLabel(context.applicationContext, pkg) },
        isDeviceLockedProvider = isDeviceLockedProvider,
    )

    fun extract(
        sbn: StatusBarNotification,
        ranking: Ranking? = null,
        isInitialSync: Boolean = false,
        appLabelOverride: String? = null,
    ): ExtractionResult {
        val pkg = sbn.packageName?.trim().orEmpty()
        if (pkg.isEmpty()) {
            return ExtractionResult.Ignored("Empty package name.")
        }
        if (pkg.equals(selfPackageName, ignoreCase = true)) {
            return ExtractionResult.Ignored("Excluded self package ($selfPackageName).")
        }

        val notification = sbn.notification
            ?: return ExtractionResult.Ignored("Missing notification object.")

        val flags = notification.flags
        val isGroupSummary = (flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary) {
            return ExtractionResult.Ignored("Ignored group summary notification.")
        }
        val isOngoing = sbn.isOngoing ||
            (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        if (isOngoing) {
            return ExtractionResult.Ignored("Ignored ongoing/foreground service notification.")
        }

        val appLabel = appLabelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: appLabelLookup(pkg).ifBlank { pkg }
        val key = sbn.key?.takeIf { it.isNotBlank() } ?: "$pkg:${sbn.id}:${sbn.postTime}"
        val category = sanitizeField(notification.category, MAX_CATEGORY_CHARS)
        val deviceLocked = isDeviceLockedProvider()
        val osVisibility = ranking?.lockscreenVisibilityOverride?.takeIf { it != Ranking.VISIBILITY_NO_OVERRIDE }
            ?: notification.visibility

        val redactedByOs = osVisibility == Notification.VISIBILITY_SECRET ||
            (deviceLocked && osVisibility == Notification.VISIBILITY_PRIVATE)

        if (redactedByOs) {
            val fingerprint = computeDedupFingerprint(
                packageName = pkg,
                notificationKey = key,
                postTimeMs = sbn.postTime,
                category = category,
                title = null,
                body = null,
                availability = ContentAvailability.REDACTED,
            )
            return ExtractionResult.Extracted(
                NotificationPayloadSnapshot(
                    packageName = pkg,
                    appLabel = appLabel,
                    notificationKey = key,
                    postTimeMs = sbn.postTime,
                    category = category,
                    isOngoing = false,
                    isGroupSummary = false,
                    contentAvailability = ContentAvailability.REDACTED,
                    title = null,
                    body = null,
                    conversationTitle = null,
                    senderName = null,
                    isInitialSync = isInitialSync,
                    dedupFingerprint = fingerprint,
                ),
            )
        }

        val rawFields = extractFieldsFromExtras(notification.extras)
        val hasTitleOrBody = !rawFields.title.isNullOrBlank() || !rawFields.body.isNullOrBlank()
        val availability = if (hasTitleOrBody) {
            ContentAvailability.AVAILABLE
        } else {
            ContentAvailability.UNAVAILABLE
        }

        val fingerprint = computeDedupFingerprint(
            packageName = pkg,
            notificationKey = key,
            postTimeMs = sbn.postTime,
            category = category,
            title = rawFields.title,
            body = rawFields.body,
            availability = availability,
        )

        return ExtractionResult.Extracted(
            NotificationPayloadSnapshot(
                packageName = pkg,
                appLabel = appLabel,
                notificationKey = key,
                postTimeMs = sbn.postTime,
                category = category,
                isOngoing = false,
                isGroupSummary = false,
                contentAvailability = availability,
                title = rawFields.title,
                body = rawFields.body,
                conversationTitle = rawFields.conversationTitle,
                senderName = rawFields.senderName,
                isInitialSync = isInitialSync,
                dedupFingerprint = fingerprint,
            ),
        )
    }

    internal data class ExtractedFields(
        val title: String?,
        val body: String?,
        val conversationTitle: String?,
        val senderName: String?,
    )

    internal fun extractFieldsFromExtras(extras: Bundle?): ExtractedFields {
        if (extras == null) {
            return ExtractedFields(null, null, null, null)
        }

        val convTitle = sanitizeField(
            safeGetCharSequence(extras, Notification.EXTRA_CONVERSATION_TITLE),
            MAX_TITLE_CHARS,
        )
        val rawTitle = sanitizeField(
            safeGetCharSequence(extras, Notification.EXTRA_TITLE_BIG)
                ?: safeGetCharSequence(extras, Notification.EXTRA_TITLE),
            MAX_TITLE_CHARS,
        )

        val messageEntries = extractMessagingStyleEntries(extras)
        val latestMessage = messageEntries.lastOrNull()

        val bigText = sanitizeField(safeGetCharSequence(extras, Notification.EXTRA_BIG_TEXT), MAX_BODY_CHARS)
        val standardText = sanitizeField(safeGetCharSequence(extras, Notification.EXTRA_TEXT), MAX_BODY_CHARS)
        val subText = sanitizeField(safeGetCharSequence(extras, Notification.EXTRA_SUB_TEXT), MAX_BODY_CHARS)
        val textLines = extractTextLines(extras)

        val effectiveBody = when {
            latestMessage != null -> latestMessage.text
            !bigText.isNullOrBlank() -> bigText
            !textLines.isNullOrBlank() -> textLines
            !standardText.isNullOrBlank() -> standardText
            !subText.isNullOrBlank() -> subText
            else -> null
        }

        val effectiveSender = latestMessage?.sender
        val effectiveTitle = convTitle ?: rawTitle ?: effectiveSender

        return ExtractedFields(
            title = effectiveTitle,
            body = effectiveBody,
            conversationTitle = convTitle,
            senderName = effectiveSender,
        )
    }

    private data class MessageEntry(
        val sender: String?,
        val text: String,
    )

    private fun extractMessagingStyleEntries(extras: Bundle): List<MessageEntry> {
        val rawArray: Array<Parcelable>? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            }
        } catch (_: Throwable) {
            null
        }
        if (rawArray == null || rawArray.isEmpty()) return emptyList()

        val result = mutableListOf<MessageEntry>()
        val startIdx = (rawArray.size - MAX_MESSAGES_SCAN).coerceAtLeast(0)
        for (i in startIdx until rawArray.size) {
            val bundle = try {
                rawArray[i] as? Bundle
            } catch (_: Throwable) {
                null
            } ?: continue
            val text = sanitizeField(safeGetCharSequence(bundle, "text"), MAX_BODY_CHARS) ?: continue
            val senderPersonName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val person: Person? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        bundle.getParcelable("sender_person", Person::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        bundle.getParcelable("sender_person")
                    }
                    sanitizeField(person?.name, MAX_SENDER_CHARS)
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
            val senderLegacy = sanitizeField(safeGetCharSequence(bundle, "sender"), MAX_SENDER_CHARS)
            result.add(MessageEntry(sender = senderPersonName ?: senderLegacy, text = text))
        }
        return result
    }

    private fun safeGetCharSequence(bundle: Bundle, key: String): CharSequence? = try {
        bundle.getCharSequence(key)
    } catch (_: Throwable) {
        null
    }

    private fun extractTextLines(extras: Bundle): String? {
        val lines = try {
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        } catch (_: Throwable) {
            null
        } ?: return null
        val sanitized = lines.take(MAX_TEXT_LINES)
            .mapNotNull { sanitizeField(it, MAX_LINE_CHARS) }
        if (sanitized.isEmpty()) return null
        return sanitizeField(sanitized.joinToString("; "), MAX_BODY_CHARS)
    }

    companion object {
        const val MAX_TITLE_CHARS = 120
        const val MAX_BODY_CHARS = 500
        const val MAX_SENDER_CHARS = 80
        const val MAX_CATEGORY_CHARS = 48
        const val MAX_LINE_CHARS = 140
        const val MAX_TEXT_LINES = 5
        const val MAX_MESSAGES_SCAN = 5

        private val CONTROL_CHARS = Regex("[\\p{Cntrl}&&[^\n\t ]]")
        private val WHITESPACE = Regex("\\s+")

        fun sanitizeField(raw: CharSequence?, maxChars: Int): String? {
            if (raw == null) return null
            val plain = raw.toString()
            if (plain.isBlank()) return null
            val noCtrl = CONTROL_CHARS.replace(plain, " ")
            val normalized = WHITESPACE.replace(noCtrl, " ").trim()
            if (normalized.isEmpty()) return null
            return if (normalized.length > maxChars) {
                normalized.take(maxChars).trimEnd()
            } else {
                normalized
            }
        }

        fun computeDedupFingerprint(
            packageName: String,
            notificationKey: String,
            postTimeMs: Long,
            category: String?,
            title: String?,
            body: String?,
            availability: ContentAvailability,
        ): String {
            // Compute a metadata+digest fingerprint; raw notification text never appears in fingerprint.
            val contentDigest = sha256Hex("${title.orEmpty()}\u0000${body.orEmpty()}").take(24)
            val material = listOf(
                packageName.lowercase(Locale.ROOT),
                notificationKey,
                postTimeMs.toString(),
                category.orEmpty(),
                availability.name,
                contentDigest,
            ).joinToString("|")
            return sha256Hex(material)
        }

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { byte -> "%02x".format(byte) }
        }

        private fun resolveAppLabel(context: Context, packageName: String): String {
            val pm = context.packageManager
            return try {
                val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(packageName, 0)
                }
                pm.getApplicationLabel(appInfo).toString().trim().ifBlank { packageName }
            } catch (_: Throwable) {
                packageName
            }
        }
    }
}

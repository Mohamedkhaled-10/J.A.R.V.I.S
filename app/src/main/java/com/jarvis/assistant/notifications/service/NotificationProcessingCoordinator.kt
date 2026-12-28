package com.jarvis.assistant.notifications.service

import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.data.SaveNotificationResult
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.LockScreenPrivacyPolicy
import com.jarvis.assistant.notifications.model.NotificationPayloadSnapshot
import com.jarvis.assistant.notifications.policy.DeviceLockStateProvider
import com.jarvis.assistant.notifications.policy.QuietHoursEvaluator
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.voice.NotificationAnnouncementFormatter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class PendingNotificationAnnouncement(
    val id: String = UUID.randomUUID().toString(),
    val packageName: String,
    val notificationKeys: Set<String>,
    val recordIds: List<Long>,
    val spokenText: String,
    val appOnlySpokenText: String = spokenText,
    val includesContent: Boolean = false,
    val enqueuedAtMs: Long,
)

/**
 * Coordinates privacy-gated notification history storage, deduplication,
 * rapid notification grouping, lock-screen / quiet-hours enforcement, and
 * bounded FIFO queueing for offline voice announcements.
 */
class NotificationProcessingCoordinator(
    private val accessChecker: NotificationAccessChecker,
    private val preferencesRepository: NotificationPreferencesRepository,
    private val historyRepository: NotificationHistoryRepository,
    private val lockStateProvider: DeviceLockStateProvider,
    private val isBackgroundAssistantActive: () -> Boolean,
    private val backgroundAssistantStartedAtMs: () -> Long,
    private val isSpokenResponsesEnabled: () -> Boolean = { true },
    private val isModePermittingAutoAnnouncement: () -> Boolean = { true },
    private val onAnnouncementQueued: () -> Unit = {},
    private val onStopNotificationSpeechOnly: () -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val timeZone: TimeZone = TimeZone.getDefault(),
    private val rapidGroupingWindowMs: Long = DEFAULT_RAPID_GROUPING_WINDOW_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val queueLock = Any()
    private val groupingLock = Any()
    private val pendingQueue = ArrayDeque<PendingNotificationAnnouncement>()
    private val removedKeys = ConcurrentHashMap<String, Long>()
    private val recentFingerprints = ConcurrentHashMap<String, Long>()
    private val groupingBuffer = mutableMapOf<String, MutableList<Pair<NotificationPayloadSnapshot, Long>>>()
    private val groupingJobs = mutableMapOf<String, Job>()

    private val _queuedCount = MutableStateFlow(0)
    val queuedCount: StateFlow<Int> = _queuedCount.asStateFlow()

    suspend fun onNotificationReceived(snapshot: NotificationPayloadSnapshot) {
        val global = preferencesRepository.currentGlobalSettings()
        if (!global.masterEnabled) return
        if (preferencesRepository.isSelfPackage(snapshot.packageName)) return

        val rule = preferencesRepository.ruleFor(snapshot.packageName, snapshot.appLabel)
        if (!rule.processNotifications) return

        val now = clockMs()
        cleanupExpiredCaches(now)

        // Memory-level fast dedup (also protects initial active snapshot sync)
        val prevFingerprintMs = recentFingerprints[snapshot.dedupFingerprint]
        if (prevFingerprintMs != null && (now - prevFingerprintMs) < NotificationHistoryRepository.DEFAULT_DEDUP_WINDOW_MS) {
            return
        }
        recentFingerprints[snapshot.dedupFingerprint] = now

        // Persist local history if enabled (metadata always, encrypted content ONLY when saveFullContent == true)
        var savedRecordId = -1L
        if (global.historyEnabled) {
            when (
                val saveRes = historyRepository.saveSnapshot(
                    snapshot = snapshot,
                    saveEncryptedContent = rule.saveFullContent,
                    wasAnnounced = false,
                    nowMs = now,
                )
            ) {
                is SaveNotificationResult.Saved -> savedRecordId = saveRes.id
                SaveNotificationResult.Duplicate -> return
                SaveNotificationResult.SkippedDisabled -> Unit
            }
        }

        // Initial active-notification snapshot upon listener connect MUST NEVER auto-speak.
        if (snapshot.isInitialSync) return

        if (!shouldEligibleForAutomaticAnnouncement(snapshot, rule, now)) {
            return
        }

        if (global.groupRapidEnabled && rapidGroupingWindowMs > 0L) {
            enqueueIntoGroupingWindow(snapshot, savedRecordId)
        } else {
            enqueueSingleOrBatch(listOf(snapshot to savedRecordId), rule)
        }
    }

    suspend fun onNotificationRemoved(notificationKey: String) {
        if (notificationKey.isBlank()) return
        removedKeys[notificationKey] = clockMs()
        historyRepository.markRemovedByKey(notificationKey)
        synchronized(groupingLock) {
            groupingBuffer.values.forEach { list ->
                list.removeAll { (snap, _) -> snap.notificationKey == notificationKey }
            }
        }
        synchronized(queueLock) {
            val iterator = pendingQueue.iterator()
            var removedAny = false
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (item.notificationKeys.contains(notificationKey)) {
                    iterator.remove()
                    removedAny = true
                }
            }
            if (removedAny) {
                _queuedCount.value = pendingQueue.size
            }
        }
    }

    fun pollNextPlayableAnnouncement(): PendingNotificationAnnouncement? {
        val now = clockMs()
        val global = preferencesRepository.currentGlobalSettings()
        if (!global.masterEnabled || !global.autoAnnounceEnabled) {
            clearPendingAnnouncements()
            return null
        }
        if (!accessChecker.isNotificationAccessGranted()) {
            clearPendingAnnouncements()
            return null
        }
        if (!isBackgroundAssistantActive() || !isSpokenResponsesEnabled() || !isModePermittingAutoAnnouncement()) {
            return null
        }
        if (QuietHoursEvaluator.isQuietHoursActive(global.quietHours, now, timeZone)) {
            return null
        }
        val locked = lockStateProvider.isDeviceLocked()
        if (locked && global.lockScreenPolicy == LockScreenPrivacyPolicy.SILENCE) {
            return null
        }

        synchronized(queueLock) {
            while (pendingQueue.isNotEmpty()) {
                val head = pendingQueue.removeFirst()
                val ageMs = now - head.enqueuedAtMs
                if (ageMs > MAX_PENDING_AGE_MS) continue
                val allRemoved = head.notificationKeys.all { removedKeys.containsKey(it) }
                if (allRemoved) continue
                val rule = preferencesRepository.ruleFor(head.packageName)
                if (!rule.processNotifications || !rule.automaticAnnouncement) continue
                _queuedCount.value = pendingQueue.size

                // Re-enforce privacy at playback time in case lock state or settings tightened while queued.
                val allowContentNow = rule.readContent &&
                    (!locked || global.lockScreenPolicy == LockScreenPrivacyPolicy.ALLOW_CONTENT)
                return if (head.includesContent && !allowContentNow) {
                    head.copy(spokenText = head.appOnlySpokenText, includesContent = false)
                } else {
                    head
                }
            }
            _queuedCount.value = 0
            return null
        }
    }

    suspend fun markAnnouncementSpoken(announcement: PendingNotificationAnnouncement) {
        announcement.recordIds.filter { it > 0L }.forEach { id ->
            historyRepository.markAnnounced(id)
        }
    }

    fun clearPendingAnnouncements() {
        synchronized(groupingLock) {
            groupingJobs.values.forEach { it.cancel() }
            groupingJobs.clear()
            groupingBuffer.clear()
        }
        synchronized(queueLock) {
            pendingQueue.clear()
            _queuedCount.value = 0
        }
    }

    fun stopNotificationReadingOnly() {
        clearPendingAnnouncements()
        onStopNotificationSpeechOnly()
    }

    fun pendingQueueSize(): Int = synchronized(queueLock) { pendingQueue.size }

    private fun shouldEligibleForAutomaticAnnouncement(
        snapshot: NotificationPayloadSnapshot,
        rule: AppNotificationRule,
        nowMs: Long,
    ): Boolean {
        val global = preferencesRepository.currentGlobalSettings()
        if (!global.masterEnabled || !global.autoAnnounceEnabled) return false
        if (!rule.processNotifications || !rule.automaticAnnouncement) return false
        if (!accessChecker.isNotificationAccessGranted()) return false
        // NEVER auto-speak notifications or wake microphone if Background Assistant is STOPPED.
        if (!isBackgroundAssistantActive()) return false
        // Pre-start backlog before Background Assistant started must NEVER be spoken automatically.
        val startedAt = backgroundAssistantStartedAtMs()
        if (startedAt > 0L && snapshot.postTimeMs < startedAt) return false
        if (!isSpokenResponsesEnabled() || !isModePermittingAutoAnnouncement()) return false

        // Lock-screen policy check
        val locked = lockStateProvider.isDeviceLocked()
        if (locked && global.lockScreenPolicy == LockScreenPrivacyPolicy.SILENCE) {
            return false
        }

        // Quiet hours check (suppresses automatic announcements only)
        if (QuietHoursEvaluator.isQuietHoursActive(global.quietHours, nowMs, timeZone)) {
            return false
        }
        return true
    }

    private fun enqueueIntoGroupingWindow(
        snapshot: NotificationPayloadSnapshot,
        recordId: Long,
    ) {
        val pkg = snapshot.packageName
        synchronized(groupingLock) {
            val list = groupingBuffer.getOrPut(pkg) { mutableListOf() }
            list.add(snapshot to recordId)
            groupingJobs.remove(pkg)?.cancel()
            groupingJobs[pkg] = scope.launch {
                delay(rapidGroupingWindowMs)
                val batch = synchronized(groupingLock) {
                    groupingJobs.remove(pkg)
                    groupingBuffer.remove(pkg)?.toList().orEmpty()
                }
                if (batch.isEmpty()) return@launch
                val rule = preferencesRepository.ruleFor(pkg, batch.first().first.appLabel)
                enqueueSingleOrBatch(batch, rule)
            }
        }
    }

    private fun enqueueSingleOrBatch(
        items: List<Pair<NotificationPayloadSnapshot, Long>>,
        rule: AppNotificationRule,
    ) {
        if (items.isEmpty()) return
        val now = clockMs()
        val global = preferencesRepository.currentGlobalSettings()
        if (!global.masterEnabled || !global.autoAnnounceEnabled) return
        if (!accessChecker.isNotificationAccessGranted()) return
        if (!isBackgroundAssistantActive() || !isSpokenResponsesEnabled() || !isModePermittingAutoAnnouncement()) return
        if (!rule.processNotifications || !rule.automaticAnnouncement) return

        val locked = lockStateProvider.isDeviceLocked()
        if (locked && global.lockScreenPolicy == LockScreenPrivacyPolicy.SILENCE) return
        if (QuietHoursEvaluator.isQuietHoursActive(global.quietHours, now, timeZone)) return

        val validItems = items.filter { (snap, _) -> !removedKeys.containsKey(snap.notificationKey) }
        if (validItems.isEmpty()) return

        val allowContent = rule.readContent &&
            (!locked || global.lockScreenPolicy == LockScreenPrivacyPolicy.ALLOW_CONTENT)

        val appOnlyText = if (validItems.size == 1) {
            NotificationAnnouncementFormatter.formatSingleAnnouncement(
                snapshot = validItems.first().first,
                includeContent = false,
            )
        } else {
            NotificationAnnouncementFormatter.formatGroupedAnnouncement(
                snapshots = validItems.map { it.first },
                includeContentFlags = mapOf(rule.packageName to false),
            )
        }

        val spokenText = if (validItems.size == 1) {
            NotificationAnnouncementFormatter.formatSingleAnnouncement(
                snapshot = validItems.first().first,
                includeContent = allowContent,
            )
        } else {
            NotificationAnnouncementFormatter.formatGroupedAnnouncement(
                snapshots = validItems.map { it.first },
                includeContentFlags = mapOf(rule.packageName to allowContent),
            )
        }
        if (spokenText.isBlank()) return

        val entry = PendingNotificationAnnouncement(
            packageName = rule.packageName,
            notificationKeys = validItems.map { it.first.notificationKey }.toSet(),
            recordIds = validItems.map { it.second },
            spokenText = spokenText,
            appOnlySpokenText = appOnlyText,
            includesContent = allowContent && validItems.size == 1,
            enqueuedAtMs = now,
        )

        synchronized(queueLock) {
            // Bounded FIFO queue (max 10 items, drop expired first then oldest if still full)
            while (pendingQueue.isNotEmpty() && (now - pendingQueue.first().enqueuedAtMs) > MAX_PENDING_AGE_MS) {
                pendingQueue.removeFirst()
            }
            while (pendingQueue.size >= MAX_PENDING_QUEUE_SIZE) {
                pendingQueue.removeFirst()
            }
            pendingQueue.addLast(entry)
            _queuedCount.value = pendingQueue.size
        }
        onAnnouncementQueued()
    }

    private fun cleanupExpiredCaches(nowMs: Long) {
        recentFingerprints.entries.removeIf { (_, ts) -> (nowMs - ts) > MAX_PENDING_AGE_MS }
        removedKeys.entries.removeIf { (_, ts) -> (nowMs - ts) > MAX_PENDING_AGE_MS }
    }

    companion object {
        const val MAX_PENDING_QUEUE_SIZE = 10
        const val MAX_PENDING_AGE_MS = 300_000L // 5 minutes
        const val DEFAULT_RAPID_GROUPING_WINDOW_MS = 1_500L
    }
}

package com.jarvis.assistant.notifications.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.assistant.di.JarvisAppContainer
import com.jarvis.assistant.notifications.extraction.ExtractionResult
import com.jarvis.assistant.notifications.extraction.NotificationPayloadExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Official Android [NotificationListenerService] bridge for Phase 10 Notification Intelligence.
 *
 * Lifecycle & security rules:
 * - Never auto-starts Background Assistant or opens the microphone.
 * - Extracts only immutable snapshots immediately on callback and offloads work onto a bounded IO scope.
 * - Initial active notification snapshot upon [onListenerConnected] is synced safely without auto-speaking.
 * - Zero private notification content is logged to Logcat.
 */
class JarvisNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1),
    )

    @Volatile
    private var connected: Boolean = false

    @Volatile
    private var extractor: NotificationPayloadExtractor? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        val container = JarvisAppContainer.getInstance(applicationContext)
        container.notificationAccessChecker?.setListenerConnected(true)

        val prefs = container.notificationPreferencesRepository
        val historyRepo = container.notificationHistoryRepository
        val coordinator = container.notificationProcessingCoordinator

        serviceScope.launch {
            try {
                historyRepo?.enforceRetentionAndCap()
            } catch (_: Throwable) {
                // Safe non-fatal maintenance
            }
        }

        if (prefs == null || coordinator == null || !prefs.currentGlobalSettings().masterEnabled) {
            return
        }

        val currentExtractor = getOrCreateExtractor(container)
        val initialSnapshots = try {
            activeNotifications.orEmpty()
                .take(MAX_INITIAL_SYNC_COUNT)
                .mapNotNull { sbn ->
                    val pkg = sbn?.packageName?.trim().orEmpty()
                    if (pkg.isEmpty() || prefs.isSelfPackage(pkg)) return@mapNotNull null
                    val rule = prefs.ruleFor(pkg)
                    if (!rule.processNotifications) return@mapNotNull null
                    when (
                        val res = currentExtractor.extract(
                            sbn = sbn,
                            ranking = null,
                            isInitialSync = true,
                            appLabelOverride = rule.appLabel,
                        )
                    ) {
                        is ExtractionResult.Extracted -> res.snapshot
                        is ExtractionResult.Ignored -> null
                    }
                }
        } catch (_: Throwable) {
            emptyList()
        }

        if (initialSnapshots.isNotEmpty()) {
            serviceScope.launch {
                for (snapshot in initialSnapshots) {
                    try {
                        coordinator.onNotificationReceived(snapshot)
                    } catch (_: Throwable) {
                        // Safe non-fatal isolation per notification
                    }
                }
            }
        }
    }

    override fun onListenerDisconnected() {
        connected = false
        super.onListenerDisconnected()
        try {
            JarvisAppContainer.getInstance(applicationContext)
                .notificationAccessChecker
                ?.setListenerConnected(false)
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }

    override fun onNotificationPosted(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
    ) {
        if (!connected || sbn == null) return
        val pkg = sbn.packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return

        val container = JarvisAppContainer.getInstance(applicationContext)
        val coordinator = container.notificationProcessingCoordinator ?: return
        val prefs = container.notificationPreferencesRepository ?: return
        if (!prefs.currentGlobalSettings().masterEnabled) return
        if (prefs.isSelfPackage(pkg)) return

        val rule = prefs.ruleFor(pkg)
        if (!rule.processNotifications) return

        val ranking = try {
            rankingMap?.let { map ->
                Ranking().also { out -> map.getRanking(sbn.key, out) }
            }
        } catch (_: Throwable) {
            null
        }

        // Pass stored rule label so zero PackageManager binder work occurs synchronously in the callback.
        val result = getOrCreateExtractor(container).extract(
            sbn = sbn,
            ranking = ranking,
            isInitialSync = false,
            appLabelOverride = rule.appLabel,
        )
        if (result !is ExtractionResult.Extracted) return

        serviceScope.launch {
            try {
                coordinator.onNotificationReceived(result.snapshot)
            } catch (_: Throwable) {
                // Safe non-fatal processing
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        onNotificationPosted(sbn, null)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (!connected) return
        val key = sbn?.key?.takeIf { it.isNotBlank() } ?: return
        val coordinator = try {
            JarvisAppContainer.getInstance(applicationContext).notificationProcessingCoordinator
        } catch (_: Throwable) {
            null
        } ?: return

        serviceScope.launch {
            try {
                coordinator.onNotificationRemoved(key)
            } catch (_: Throwable) {
                // Safe non-fatal removal tracking
            }
        }
    }

    override fun onDestroy() {
        connected = false
        try {
            JarvisAppContainer.getInstance(applicationContext)
                .notificationAccessChecker
                ?.setListenerConnected(false)
        } catch (_: Throwable) {
            // Safe cleanup
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun getOrCreateExtractor(container: JarvisAppContainer): NotificationPayloadExtractor {
        return extractor ?: NotificationPayloadExtractor(
            context = applicationContext,
            isDeviceLockedProvider = {
                container.deviceLockStateProvider?.isDeviceLocked() ?: true
            },
        ).also { extractor = it }
    }

    companion object {
        private const val MAX_INITIAL_SYNC_COUNT = 50
    }
}

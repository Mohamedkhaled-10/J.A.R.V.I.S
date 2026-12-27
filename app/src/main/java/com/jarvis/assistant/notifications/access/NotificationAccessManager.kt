package com.jarvis.assistant.notifications.access

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.jarvis.assistant.notifications.model.NotificationAccessStatus
import com.jarvis.assistant.notifications.service.JarvisNotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class NotificationAccessSnapshot(
    val accessGranted: Boolean = false,
    val listenerConnected: Boolean = false,
    val status: NotificationAccessStatus = NotificationAccessStatus.DENIED,
)

interface NotificationAccessChecker {
    val snapshot: StateFlow<NotificationAccessSnapshot>
    fun isNotificationAccessGranted(): Boolean
    fun isListenerConnected(): Boolean
    fun refresh(): NotificationAccessSnapshot
    fun setListenerConnected(connected: Boolean)
    fun openNotificationListenerSettings(): Boolean
}

class AndroidNotificationAccessManager(
    context: Context,
) : NotificationAccessChecker {

    private val appContext = context.applicationContext
    private val notificationManager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    private val listenerComponent = ComponentName(
        appContext,
        JarvisNotificationListenerService::class.java,
    )

    @Volatile
    private var liveConnected: Boolean = false

    private val _snapshot = MutableStateFlow(computeSnapshot())
    override val snapshot: StateFlow<NotificationAccessSnapshot> = _snapshot.asStateFlow()

    private sealed interface AccessCheckResult {
        data object Granted : AccessCheckResult
        data object Denied : AccessCheckResult
        data object Unavailable : AccessCheckResult
    }

    private fun checkAccessInternal(): AccessCheckResult {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && notificationManager != null) {
                if (notificationManager.isNotificationListenerAccessGranted(listenerComponent)) {
                    AccessCheckResult.Granted
                } else {
                    AccessCheckResult.Denied
                }
            } else {
                val flat = Settings.Secure.getString(
                    appContext.contentResolver,
                    "enabled_notification_listeners",
                ).orEmpty()
                val target = listenerComponent.flattenToString()
                val shortTarget = listenerComponent.flattenToShortString()
                val found = flat.split(':').any { entry ->
                    entry.equals(target, ignoreCase = true) ||
                        entry.equals(shortTarget, ignoreCase = true)
                }
                if (found) AccessCheckResult.Granted else AccessCheckResult.Denied
            }
        } catch (_: Throwable) {
            AccessCheckResult.Unavailable
        }
    }

    override fun isNotificationAccessGranted(): Boolean =
        checkAccessInternal() is AccessCheckResult.Granted

    override fun isListenerConnected(): Boolean = liveConnected && isNotificationAccessGranted()

    override fun refresh(): NotificationAccessSnapshot {
        val next = computeSnapshot()
        _snapshot.value = next
        return next
    }

    override fun setListenerConnected(connected: Boolean) {
        liveConnected = connected
        refresh()
    }

    override fun openNotificationListenerSettings(): Boolean {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            if (intent.resolveActivity(appContext.packageManager) != null) {
                appContext.startActivity(intent)
                true
            } else {
                appContext.startActivity(intent)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun computeSnapshot(): NotificationAccessSnapshot {
        return when (checkAccessInternal()) {
            AccessCheckResult.Granted -> {
                val connected = liveConnected
                NotificationAccessSnapshot(
                    accessGranted = true,
                    listenerConnected = connected,
                    status = if (connected) {
                        NotificationAccessStatus.GRANTED_CONNECTED
                    } else {
                        NotificationAccessStatus.GRANTED_DISCONNECTED
                    },
                )
            }
            AccessCheckResult.Denied -> NotificationAccessSnapshot(
                accessGranted = false,
                listenerConnected = false,
                status = NotificationAccessStatus.DENIED,
            )
            AccessCheckResult.Unavailable -> NotificationAccessSnapshot(
                accessGranted = false,
                listenerConnected = false,
                status = NotificationAccessStatus.CHECK_UNAVAILABLE,
            )
        }
    }
}

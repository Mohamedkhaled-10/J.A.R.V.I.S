package com.jarvis.assistant.background.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.core.common.AppConstants

/**
 * Manages the `jarvis_assistant_service` notification channel and live status updates.
 */
class JarvisNotificationManager(
    context: Context,
    private val factory: JarvisNotificationFactory = JarvisNotificationFactory(context),
) {
    private val appContext = context.applicationContext
    private val systemManager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun ensureChannelCreated(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    AppConstants.BACKGROUND_SERVICE_CHANNEL_ID,
                    AppConstants.BACKGROUND_SERVICE_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Persistent status while JARVIS local background microphone listening is active."
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
                systemManager.createNotificationChannel(channel)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun buildNotification(snapshot: BackgroundAssistantSnapshot): Notification =
        factory.buildNotification(snapshot)

    fun updateNotification(snapshot: BackgroundAssistantSnapshot) {
        try {
            ensureChannelCreated()
            systemManager.notify(
                JarvisNotificationFactory.NOTIFICATION_ID,
                factory.buildNotification(snapshot),
            )
        } catch (_: Throwable) {
            // Surfacing channel/notify errors safely without crashing the foreground service
        }
    }

    fun cancelNotification() {
        try {
            systemManager.cancel(JarvisNotificationFactory.NOTIFICATION_ID)
        } catch (_: Throwable) {
            // Safe cleanup
        }
    }
}

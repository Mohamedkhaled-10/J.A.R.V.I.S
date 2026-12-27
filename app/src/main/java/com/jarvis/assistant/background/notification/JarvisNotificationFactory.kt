package com.jarvis.assistant.background.notification

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.jarvis.assistant.background.service.JarvisBackgroundAssistantService
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.core.common.AppConstants

/**
 * Builds transparent, state-accurate persistent notifications for the microphone Foreground Service
 * using explicit immutable PendingIntents (zero exported receivers, zero replayable confirmations).
 */
class JarvisNotificationFactory(
    private val context: Context,
    private val launchIntentProvider: (String) -> Intent? = { pkg ->
        context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
    },
) {
    fun buildNotification(snapshot: BackgroundAssistantSnapshot): Notification {
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            context,
            REQ_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(context, JarvisBackgroundAssistantService::class.java).apply {
            action = JarvisBackgroundAssistantService.ACTION_STOP_ASSISTANT
        }
        val stopPendingIntent = PendingIntent.getService(
            context,
            REQ_STOP_ASSISTANT,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pendingLaunch = snapshot.pendingAppLaunch
        val hasPendingLaunch = pendingLaunch != null &&
            snapshot.serviceState != AssistantServiceState.AWAITING_CONFIRMATION
        val isAlerting = snapshot.serviceState == AssistantServiceState.AWAITING_CONFIRMATION || hasPendingLaunch

        val builder = NotificationCompat.Builder(context, AppConstants.BACKGROUND_SERVICE_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(NOTIFICATION_TITLE)
            .setContentText(snapshot.notificationText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(snapshot.notificationText))
            .setOngoing(snapshot.serviceState.isActive)
            .setOnlyAlertOnce(!isAlerting)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppPendingIntent)

        val pending = snapshot.pendingConfirmation
        if (snapshot.serviceState == AssistantServiceState.AWAITING_CONFIRMATION && pending != null) {
            val baseReqCode = ((pending.sessionId + pending.token).hashCode() and 0x3FFFFFFF)
            val confirmIntent = Intent(context, JarvisBackgroundAssistantService::class.java).apply {
                action = JarvisBackgroundAssistantService.ACTION_CONFIRM_PENDING
                putExtra(JarvisBackgroundAssistantService.EXTRA_SESSION_ID, pending.sessionId)
                putExtra(JarvisBackgroundAssistantService.EXTRA_CONFIRM_TOKEN, pending.token)
            }
            val cancelIntent = Intent(context, JarvisBackgroundAssistantService::class.java).apply {
                action = JarvisBackgroundAssistantService.ACTION_CANCEL_PENDING
                putExtra(JarvisBackgroundAssistantService.EXTRA_SESSION_ID, pending.sessionId)
                putExtra(JarvisBackgroundAssistantService.EXTRA_CONFIRM_TOKEN, pending.token)
            }
            builder.addAction(
                0,
                ACTION_LABEL_CONFIRM,
                PendingIntent.getService(
                    context,
                    baseReqCode,
                    confirmIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            builder.addAction(
                0,
                ACTION_LABEL_CANCEL,
                PendingIntent.getService(
                    context,
                    baseReqCode + 1,
                    cancelIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        } else if (hasPendingLaunch) {
            val launchIntent = launchIntentProvider(pendingLaunch.packageName)
            if (launchIntent != null) {
                val reqCode = REQ_OPEN_REQUESTED_APP + (pendingLaunch.packageName.hashCode() and 0xFFF)
                val targetPendingIntent = PendingIntent.getActivity(
                    context,
                    reqCode,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(
                    0,
                    "OPEN ${pendingLaunch.label.uppercase(java.util.Locale.ROOT)}",
                    targetPendingIntent,
                )
            } else {
                builder.addAction(0, ACTION_LABEL_OPEN, openAppPendingIntent)
            }
        } else {
            builder.addAction(0, ACTION_LABEL_OPEN, openAppPendingIntent)
        }

        builder.addAction(0, ACTION_LABEL_STOP, stopPendingIntent)
        return builder.build()
    }

    companion object {
        const val NOTIFICATION_ID = 7001
        const val NOTIFICATION_TITLE = "J.A.R.V.I.S ACTIVE"
        const val ACTION_LABEL_STOP = "STOP ASSISTANT"
        const val ACTION_LABEL_OPEN = "OPEN JARVIS"
        const val ACTION_LABEL_CONFIRM = "CONFIRM"
        const val ACTION_LABEL_CANCEL = "CANCEL"

        private const val REQ_OPEN_APP = 7101
        private const val REQ_STOP_ASSISTANT = 7102
        private const val REQ_OPEN_REQUESTED_APP = 7200
    }
}

package com.jarvis.assistant.weather

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

enum class MorningNotificationPostResult {
    POSTED,
    NOTIFICATIONS_DISABLED,
    PERMISSION_DENIED,
    SECURITY_EXCEPTION,
    FAILED,
}

/**
 * Optional, disabled-by-default inexact morning briefing reminder using Android's [JobScheduler].
 *
 * Guarantees:
 * - Zero `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM` / `RECEIVE_BOOT_COMPLETED` permissions.
 * - Notification-only: opens Morning Briefing screen strictly on user tap.
 * - NEVER starts the microphone, foreground assistant, or automatic spoken audio when locked.
 */
class MorningBriefingScheduler(
    context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val appContext = context.applicationContext

    fun applySchedule(settings: MorningReminderSettings): Boolean {
        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return false
        if (!settings.enabled) {
            scheduler.cancel(JOB_ID)
            return true
        }
        val delayMs = computeNextDelayMs(
            nowMs = clockMs(),
            targetHour = settings.hour,
            targetMinute = settings.minute,
        )
        val jobInfo = JobInfo.Builder(
            JOB_ID,
            ComponentName(appContext, MorningReminderJobService::class.java),
        )
            .setMinimumLatency(delayMs)
            .setOverrideDeadline(delayMs + INEXACT_WINDOW_MS)
            .build()
        return scheduler.schedule(jobInfo) == JobScheduler.RESULT_SUCCESS
    }

    /**
     * Safely refreshes an enabled reminder job when the app opens (e.g. after a device reboot,
     * since `RECEIVE_BOOT_COMPLETED` is intentionally not declared). Never starts the microphone
     * and never modifies user preferences.
     */
    fun refreshIfEnabled(settings: MorningReminderSettings): Boolean {
        if (!settings.enabled) return false
        return try {
            applySchedule(settings)
        } catch (_: Throwable) {
            false
        }
    }

    fun cancel() {
        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
        scheduler?.cancel(JOB_ID)
    }

    companion object {
        const val JOB_ID = 11_075
        const val NOTIFICATION_ID = 7105
        const val CHANNEL_ID = "jarvis_morning_briefing"
        const val CHANNEL_NAME = "Morning Briefing Reminder"
        const val EXTRA_OPEN_MORNING_BRIEFING = "com.jarvis.assistant.extra.OPEN_MORNING_BRIEFING"
        const val INEXACT_WINDOW_MS = 20L * 60L * 1_000L

        fun computeNextDelayMs(
            nowMs: Long,
            targetHour: Int,
            targetMinute: Int,
        ): Long {
            val nowCairo = Instant.ofEpochMilli(nowMs).atZone(MorningBriefingGenerator.CAIRO_ZONE)
            var nextTarget: ZonedDateTime = nowCairo
                .withHour(targetHour.coerceIn(0, 23))
                .withMinute(targetMinute.coerceIn(0, 59))
                .withSecond(0)
                .withNano(0)
            if (!nextTarget.isAfter(nowCairo)) {
                nextTarget = nextTarget.plusDays(1)
            }
            return Duration.between(nowCairo, nextTarget).toMillis().coerceAtLeast(60_000L)
        }

        /**
         * Safely posts the Morning Briefing notification with defensive checks for disabled
         * notifications, API 33+ `POST_NOTIFICATIONS` permission, and `SecurityException`.
         * Never throws and never alters user preferences.
         */
        fun postNotificationSafely(
            sdkInt: Int = Build.VERSION.SDK_INT,
            areNotificationsEnabled: () -> Boolean,
            hasPostPermission: () -> Boolean,
            dispatchNotify: () -> Unit,
        ): MorningNotificationPostResult {
            val enabled = try {
                areNotificationsEnabled()
            } catch (_: Throwable) {
                false
            }
            if (!enabled) {
                return MorningNotificationPostResult.NOTIFICATIONS_DISABLED
            }
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
                val granted = try {
                    hasPostPermission()
                } catch (_: Throwable) {
                    false
                }
                if (!granted) {
                    return MorningNotificationPostResult.PERMISSION_DENIED
                }
            }
            return try {
                dispatchNotify()
                MorningNotificationPostResult.POSTED
            } catch (_: SecurityException) {
                MorningNotificationPostResult.SECURITY_EXCEPTION
            } catch (_: Throwable) {
                MorningNotificationPostResult.FAILED
            }
        }
    }
}

class MorningReminderJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        try {
            val store = SharedPrefsWeatherStore(applicationContext)
            val settings = store.loadReminderSettings()
            if (settings.enabled) {
                postReminderNotification(settings)
                MorningBriefingScheduler(applicationContext).applySchedule(settings)
            }
        } catch (_: Throwable) {
            // Never crash the JobService or alter user preferences.
        } finally {
            jobFinished(params, false)
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    internal fun postReminderNotification(settings: MorningReminderSettings): MorningNotificationPostResult {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return MorningNotificationPostResult.FAILED
        val compat = NotificationManagerCompat.from(applicationContext)
        return MorningBriefingScheduler.postNotificationSafely(
            sdkInt = Build.VERSION.SDK_INT,
            areNotificationsEnabled = { compat.areNotificationsEnabled() },
            hasPostPermission = {
                ContextCompat.checkSelfPermission(
                    applicationContext,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            },
            dispatchNotify = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val channel = NotificationChannel(
                        MorningBriefingScheduler.CHANNEL_ID,
                        MorningBriefingScheduler.CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "Optional morning weather & clothing briefing reminder (tap to open)."
                    }
                    nm.createNotificationChannel(channel)
                }

                val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MorningBriefingScheduler.EXTRA_OPEN_MORNING_BRIEFING, true)
                }
                val openPending = PendingIntent.getActivity(
                    applicationContext,
                    MorningBriefingScheduler.NOTIFICATION_ID,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val notification: Notification = NotificationCompat.Builder(
                    applicationContext,
                    MorningBriefingScheduler.CHANNEL_ID,
                )
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Morning Briefing Ready")
                    .setContentText("Tap to view ${settings.locationType.displayLabel} weather, commute rain risk, and clothing advice.")
                    .setAutoCancel(true)
                    .setContentIntent(openPending)
                    .build()

                nm.notify(MorningBriefingScheduler.NOTIFICATION_ID, notification)
            },
        )
    }
}

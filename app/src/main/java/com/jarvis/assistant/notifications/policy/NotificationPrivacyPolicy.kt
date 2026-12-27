package com.jarvis.assistant.notifications.policy

import android.app.KeyguardManager
import android.content.Context
import com.jarvis.assistant.notifications.model.QuietHoursConfig
import java.util.Calendar
import java.util.TimeZone

interface DeviceLockStateProvider {
    /**
     * Returns true when device is locked/keyguard-restricted OR when lock state cannot be verified
     * safely (fail-closed privacy guarantee).
     */
    fun isDeviceLocked(): Boolean
}

class AndroidDeviceLockStateProvider(
    context: Context,
) : DeviceLockStateProvider {
    private val keyguardManager =
        context.applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager

    override fun isDeviceLocked(): Boolean {
        val km = keyguardManager ?: return true
        return try {
            km.isDeviceLocked || km.isKeyguardLocked
        } catch (_: Throwable) {
            true
        }
    }
}

object QuietHoursEvaluator {
    fun isQuietHoursActive(
        config: QuietHoursConfig,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Boolean {
        if (!config.enabled) return false
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        return isQuietHoursActiveAtLocalTime(config, hour, minute)
    }

    fun isQuietHoursActiveAtLocalTime(
        config: QuietHoursConfig,
        localHour: Int,
        localMinute: Int,
    ): Boolean {
        if (!config.enabled) return false
        val validated = config.validated()
        val nowMin = (localHour.coerceIn(0, 23) * 60) + localMinute.coerceIn(0, 59)
        val startMin = (validated.startHour * 60) + validated.startMinute
        val endMin = (validated.endHour * 60) + validated.endMinute

        return when {
            startMin == endMin -> false
            startMin < endMin -> nowMin in startMin until endMin
            else -> nowMin >= startMin || nowMin < endMin
        }
    }
}

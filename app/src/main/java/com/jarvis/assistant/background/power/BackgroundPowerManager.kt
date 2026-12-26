package com.jarvis.assistant.background.power

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import com.jarvis.assistant.background.state.BackgroundAssistantRepository

/**
 * Coordinates screen-on/off partial WakeLock policy and honest battery telemetry for the
 * background assistant service. Never requests battery-optimization exemptions.
 */
class BackgroundPowerManager(
    context: Context,
    private val wakeLockController: PartialWakeLockController,
    private val repository: BackgroundAssistantRepository,
) {
    private val appContext = context.applicationContext
    private val powerManager =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    fun isScreenInteractive(): Boolean = powerManager?.isInteractive ?: true

    fun readBatteryPercent(): Int? {
        return try {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) (level * 100) / scale else null
        } catch (_: Throwable) {
            null
        }
    }

    fun applyScreenState(
        screenOff: Boolean,
        serviceActive: Boolean,
    ) {
        val allowScreenOff = repository.currentSettings().continueListeningWithScreenOff
        if (screenOff && serviceActive && allowScreenOff) {
            wakeLockController.acquireIfNeeded()
        } else {
            wakeLockController.release()
        }
        repository.updateSnapshot {
            it.copy(
                screenOff = screenOff,
                wakeLockHeld = wakeLockController.isHeld.value,
                wakeLockError = wakeLockController.lastError.value,
            )
        }
    }

    fun renewIfNeeded(serviceActive: Boolean, audioHealthy: Boolean) {
        val snap = repository.currentSnapshot()
        val allowScreenOff = repository.currentSettings().continueListeningWithScreenOff
        if (snap.screenOff && serviceActive && allowScreenOff && audioHealthy) {
            wakeLockController.renewIfActive(serviceActive = true, audioHealthy = true)
        } else if (!serviceActive || !snap.screenOff || !allowScreenOff) {
            wakeLockController.release()
        }
        repository.updateSnapshot {
            it.copy(
                wakeLockHeld = wakeLockController.isHeld.value,
                wakeLockError = wakeLockController.lastError.value,
            )
        }
    }

    fun onBatteryPercentChanged(percent: Int?): Boolean {
        val settings = repository.currentSettings()
        val isCritical = percent != null &&
            settings.stopOnCriticalBattery &&
            percent <= settings.criticalBatteryPercent
        repository.updateSnapshot {
            it.copy(batteryPercent = percent)
        }
        return isCritical
    }

    fun releaseAll() {
        wakeLockController.release()
        repository.updateSnapshot {
            it.copy(
                wakeLockHeld = false,
                wakeLockError = wakeLockController.lastError.value,
            )
        }
    }

    companion object {
        const val SCREEN_OFF_BATTERY_WARNING =
            "Screen-off detection may increase battery consumption because JARVIS must keep the CPU available for local audio inference."
    }
}

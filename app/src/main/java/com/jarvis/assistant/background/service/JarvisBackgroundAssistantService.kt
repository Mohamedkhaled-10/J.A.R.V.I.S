package com.jarvis.assistant.background.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.jarvis.assistant.background.lifecycle.ScreenStateMonitor
import com.jarvis.assistant.background.notification.JarvisNotificationFactory
import com.jarvis.assistant.background.notification.JarvisNotificationManager
import com.jarvis.assistant.background.power.BackgroundPowerManager
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantCoordinator
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.di.JarvisAppContainer

/**
 * Genuine local-first Android microphone Foreground Service (`foregroundServiceType="microphone"`).
 *
 * Guarantees:
 * - Non-exported, no external binding (`onBind` returns null), no boot receiver.
 * - `START_NOT_STICKY` — never silently restarts after process death or Task Manager stop.
 * - Immediately promotes to foreground with `ServiceCompat.startForeground(...)` and initializing notification.
 * - All recognition & ONNX inference run off the main thread inside [BackgroundAssistantCoordinator].
 */
class JarvisBackgroundAssistantService : Service() {

    private lateinit var container: JarvisAppContainer
    private lateinit var notificationManager: JarvisNotificationManager
    private lateinit var powerManager: BackgroundPowerManager
    private lateinit var coordinator: BackgroundAssistantCoordinator
    private var screenStateMonitor: ScreenStateMonitor? = null

    override fun onCreate() {
        super.onCreate()
        container = JarvisAppContainer.getInstance(applicationContext)
        notificationManager = requireNotNull(container.backgroundNotificationManager)
        powerManager = requireNotNull(container.backgroundPowerManager)
        coordinator = requireNotNull(container.backgroundAssistantCoordinator)
        container.onBackgroundNotificationUpdate = { snapshot ->
            notificationManager.updateNotification(snapshot)
            powerManager.renewIfNeeded(
                serviceActive = coordinator.isRunning(),
                audioHealthy = coordinator.isAudioPipelineHealthy(),
            )
        }
        notificationManager.ensureChannelCreated()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_ASSISTANT -> handleStart()
            ACTION_STOP_ASSISTANT -> handleStop("Assistant stopped by user")
            ACTION_STAND_BY -> {
                if (coordinator.isRunning()) {
                    coordinator.requestStandBy()
                }
            }
            ACTION_CONFIRM_PENDING -> {
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val token = intent.getStringExtra(EXTRA_CONFIRM_TOKEN)
                coordinator.confirmPendingAction(sessionId, token)
            }
            ACTION_CANCEL_PENDING -> {
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
                val token = intent.getStringExtra(EXTRA_CONFIRM_TOKEN)
                coordinator.cancelPendingAction(sessionId, token)
            }
            else -> {
                // Unexpected null/unknown action under START_NOT_STICKY: do not run covertly.
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun handleStart() {
        val channelOk = notificationManager.ensureChannelCreated()
        val initialSnap = BackgroundAssistantSnapshot(
            serviceState = AssistantServiceState.STARTING,
            currentModeLabel = "INITIALIZING",
            notificationText = "Initializing local assistant…",
            notificationPermissionGranted = container.notificationPermissionChecker?.isGranted() ?: false,
            microphonePermissionGranted = container.microphonePermissionManager?.isGranted() ?: false,
        )
        val initialNotification = notificationManager.buildNotification(initialSnap)

        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(
                this,
                JarvisNotificationFactory.NOTIFICATION_ID,
                initialNotification,
                fgType,
            )
        } catch (t: Throwable) {
            container.backgroundAssistantRepository?.updateSnapshot {
                it.copy(
                    serviceState = AssistantServiceState.ERROR,
                    notificationText = "Unable to enter foreground microphone mode",
                    lastErrorMessage = "startForeground failed: ${t.message ?: t.javaClass.simpleName}",
                )
            }
            stopSelf()
            return
        }

        if (!channelOk) {
            container.backgroundAssistantRepository?.updateSnapshot {
                it.copy(lastErrorMessage = "Notification channel creation failed.")
            }
        }

        registerScreenMonitor()
        powerManager.onBatteryPercentChanged(powerManager.readBatteryPercent())
        powerManager.applyScreenState(
            screenOff = !powerManager.isScreenInteractive(),
            serviceActive = true,
        )
        coordinator.start()
    }

    private fun handleStop(reason: String) {
        unregisterScreenMonitor()
        container.audioOutputCoordinator?.stopAllOutput()
        coordinator.stop(reason)
        powerManager.releaseAll()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        notificationManager.cancelNotification()
        stopSelf()
    }

    private fun registerScreenMonitor() {
        if (screenStateMonitor != null) return
        val monitor = ScreenStateMonitor(
            context = applicationContext,
            onScreenOff = {
                powerManager.applyScreenState(screenOff = true, serviceActive = coordinator.isRunning())
            },
            onScreenOn = {
                powerManager.applyScreenState(screenOff = false, serviceActive = coordinator.isRunning())
            },
            onBatteryPercent = { percent ->
                val isCritical = powerManager.onBatteryPercentChanged(percent)
                if (isCritical && coordinator.isRunning()) {
                    coordinator.pauseForLowBattery(percent)
                }
            },
        )
        monitor.start()
        screenStateMonitor = monitor
    }

    private fun unregisterScreenMonitor() {
        screenStateMonitor?.stop()
        screenStateMonitor = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Explicit user Task Manager stop: clean up immediately and DO NOT restart.
        handleStop("Assistant stopped (task removed)")
        super.onTaskRemoved(rootIntent)
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        container.backgroundAssistantRepository?.updateSnapshot {
            it.copy(statusDetail = "Low memory warning received by Android.")
        }
    }

    override fun onDestroy() {
        unregisterScreenMonitor()
        if (::coordinator.isInitialized && coordinator.isRunning()) {
            coordinator.stop("Assistant stopped")
        }
        if (::powerManager.isInitialized) {
            powerManager.releaseAll()
        }
        if (::container.isInitialized) {
            container.audioOutputCoordinator?.stopAllOutput()
            container.onBackgroundNotificationUpdate = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_ASSISTANT = "com.jarvis.assistant.action.START_BACKGROUND_ASSISTANT"
        const val ACTION_STOP_ASSISTANT = "com.jarvis.assistant.action.STOP_BACKGROUND_ASSISTANT"
        const val ACTION_STAND_BY = "com.jarvis.assistant.action.STAND_BY_CONVERSATION"
        const val ACTION_CONFIRM_PENDING = "com.jarvis.assistant.action.CONFIRM_PENDING_ACTION"
        const val ACTION_CANCEL_PENDING = "com.jarvis.assistant.action.CANCEL_PENDING_ACTION"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_CONFIRM_TOKEN = "extra_confirm_token"
    }
}

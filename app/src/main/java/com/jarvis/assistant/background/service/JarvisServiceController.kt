package com.jarvis.assistant.background.service

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.assistant.background.lifecycle.ServiceLifecycleManager
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager

/**
 * Typed result for explicit user requests to start the microphone Foreground Service.
 */
sealed interface ServiceStartResult {
    data object Started : ServiceStartResult
    data class Rejected(val reason: String, val requiresNotificationPermission: Boolean = false, val requiresMicPermission: Boolean = false) : ServiceStartResult
}

/**
 * Gatekeeper enforcing strict Android 14–16 foreground microphone service start requirements.
 *
 * - Never starts from `Application.onCreate()`, boot receivers, or background contexts.
 * - Requires visible Activity, `RECORD_AUDIO`, and `POST_NOTIFICATIONS` (API 33+).
 * - Catches `ForegroundServiceStartNotAllowedException` and `SecurityException` explicitly.
 */
class JarvisServiceController(
    context: Context,
    private val lifecycleManager: ServiceLifecycleManager,
    private val microphonePermissionManager: MicrophonePermissionManager,
    private val notificationPermissionChecker: NotificationPermissionChecker,
    private val repository: BackgroundAssistantRepository,
    private val serviceStarter: (Intent) -> Unit = { intent ->
        ContextCompat.startForegroundService(context.applicationContext, intent)
    },
    private val serviceStopper: (Intent) -> Unit = { intent ->
        context.applicationContext.startService(intent)
    },
    private val usageModeManager: AssistantUsageModeManager? = null,
) {
    private val appContext = context.applicationContext

    fun requestStartFromForeground(): ServiceStartResult {
        if (!lifecycleManager.isActivityVisible()) {
            val msg = "Open J.A.R.V.I.S before starting background microphone listening."
            repository.updateSnapshot { it.copy(lastErrorMessage = msg) }
            return ServiceStartResult.Rejected(msg)
        }
        if (!microphonePermissionManager.isGranted()) {
            val msg = "Microphone permission (RECORD_AUDIO) is required before starting background listening."
            repository.updateSnapshot {
                it.copy(
                    microphonePermissionGranted = false,
                    lastErrorMessage = msg,
                )
            }
            return ServiceStartResult.Rejected(msg, requiresMicPermission = true)
        }
        if (!notificationPermissionChecker.isGranted()) {
            val msg = "Notification permission is required so JARVIS can display a persistent microphone indicator."
            repository.updateSnapshot {
                it.copy(
                    notificationPermissionGranted = false,
                    lastErrorMessage = msg,
                )
            }
            return ServiceStartResult.Rejected(msg, requiresNotificationPermission = true)
        }

        val modeGate = usageModeManager?.canStartBackgroundListening()
        if (modeGate != null && !modeGate.first) {
            val msg = modeGate.second ?: "Current usage mode does not allow background listening."
            repository.updateSnapshot { it.copy(lastErrorMessage = msg) }
            return ServiceStartResult.Rejected(msg)
        }

        val intent = Intent(appContext, JarvisBackgroundAssistantService::class.java).apply {
            action = JarvisBackgroundAssistantService.ACTION_START_ASSISTANT
        }
        return try {
            serviceStarter(intent)
            ServiceStartResult.Started
        } catch (e: SecurityException) {
            val msg = "Android blocked microphone foreground service start: ${e.message ?: "SecurityException"}"
            repository.updateSnapshot {
                it.copy(
                    serviceState = AssistantServiceState.ERROR,
                    lastErrorMessage = msg,
                )
            }
            ServiceStartResult.Rejected(msg)
        } catch (t: Throwable) {
            val isNotAllowed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                t is ForegroundServiceStartNotAllowedException
            val msg = if (isNotAllowed) {
                "Open J.A.R.V.I.S to start background listening (Android restricted background service launch)."
            } else {
                "Failed to start background assistant service: ${t.message ?: t.javaClass.simpleName}"
            }
            repository.updateSnapshot {
                it.copy(
                    serviceState = AssistantServiceState.ERROR,
                    lastErrorMessage = msg,
                )
            }
            ServiceStartResult.Rejected(msg)
        }
    }

    fun requestStandBy() {
        val intent = Intent(appContext, JarvisBackgroundAssistantService::class.java).apply {
            action = JarvisBackgroundAssistantService.ACTION_STAND_BY
        }
        try {
            serviceStopper(intent)
        } catch (_: Throwable) {
            // Safe no-op if service is already stopped.
        }
    }

    fun requestStop() {
        val intent = Intent(appContext, JarvisBackgroundAssistantService::class.java).apply {
            action = JarvisBackgroundAssistantService.ACTION_STOP_ASSISTANT
        }
        try {
            serviceStopper(intent)
        } catch (_: Throwable) {
            // If service is already stopped, keep UI honest.
            repository.updateSnapshot {
                it.copy(
                    serviceState = AssistantServiceState.STOPPED,
                    currentModeLabel = "INACTIVE",
                    notificationText = "Assistant stopped",
                )
            }
        }
    }

    fun openAppNotificationSettings(): Boolean {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.fromParts("package", appContext.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return try {
            appContext.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openAppDetailsSettings(): Boolean {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = android.net.Uri.fromParts("package", appContext.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appContext.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}

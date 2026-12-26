package com.jarvis.assistant.speech.permissions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat

enum class MicrophonePermissionStatus(val displayLabel: String) {
    GRANTED("GRANTED"),
    DENIED("NOT GRANTED"),
    PERMANENTLY_DENIED("BLOCKED — OPEN SETTINGS"),
}

interface MicrophonePermissionManager {
    fun getStatus(): MicrophonePermissionStatus
    fun isGranted(): Boolean = getStatus() == MicrophonePermissionStatus.GRANTED
    fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus
    fun openAppSettings()
}

class AndroidMicrophonePermissionManager(
    private val context: Context,
) : MicrophonePermissionManager {

    private var hasBeenDeniedOnce = false
    private var permanentlyDenied = false

    override fun getStatus(): MicrophonePermissionStatus {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            hasBeenDeniedOnce = false
            permanentlyDenied = false
            return MicrophonePermissionStatus.GRANTED
        }
        return if (permanentlyDenied) {
            MicrophonePermissionStatus.PERMANENTLY_DENIED
        } else {
            MicrophonePermissionStatus.DENIED
        }
    }

    override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus {
        if (!shouldShowRationale && hasBeenDeniedOnce) {
            permanentlyDenied = true
            return MicrophonePermissionStatus.PERMANENTLY_DENIED
        }
        hasBeenDeniedOnce = true
        permanentlyDenied = false
        return MicrophonePermissionStatus.DENIED
    }

    override fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    companion object {
        const val PERMISSION = Manifest.permission.RECORD_AUDIO
        const val RATIONALE_PRIMARY =
            "JARVIS needs microphone access to recognize English voice commands locally on your device."
    }
}

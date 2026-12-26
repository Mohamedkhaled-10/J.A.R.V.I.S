package com.jarvis.assistant.wakeword.audio

import com.jarvis.assistant.speech.audio.AudioOwner
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus

sealed interface WakeWordAudioAcquireResult {
    data object Acquired : WakeWordAudioAcquireResult
    data class PermissionRequired(val status: MicrophonePermissionStatus) : WakeWordAudioAcquireResult
    data class Busy(val currentOwner: AudioOwner) : WakeWordAudioAcquireResult
}

/**
 * Coordinates microphone permission checks and exclusive [AudioOwner.WAKE_WORD] ownership
 * with the shared [AudioOwnershipCoordinator].
 */
class WakeWordAudioController(
    private val permissionManager: MicrophonePermissionManager,
    private val ownershipCoordinator: AudioOwnershipCoordinator,
) {
    fun permissionStatus(): MicrophonePermissionStatus = permissionManager.getStatus()

    fun recordPermissionDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus =
        permissionManager.recordDenial(shouldShowRationale)

    fun openAppSettings() {
        permissionManager.openAppSettings()
    }

    fun tryAcquireMicrophone(): WakeWordAudioAcquireResult {
        val status = permissionManager.getStatus()
        if (status != MicrophonePermissionStatus.GRANTED) {
            return WakeWordAudioAcquireResult.PermissionRequired(status)
        }
        return if (ownershipCoordinator.tryAcquire(AudioOwner.WAKE_WORD)) {
            WakeWordAudioAcquireResult.Acquired
        } else {
            WakeWordAudioAcquireResult.Busy(ownershipCoordinator.activeOwner())
        }
    }

    fun releaseMicrophone() {
        ownershipCoordinator.release(AudioOwner.WAKE_WORD)
    }

    fun isOwnedByWakeWord(): Boolean = ownershipCoordinator.isOwnedBy(AudioOwner.WAKE_WORD)
}

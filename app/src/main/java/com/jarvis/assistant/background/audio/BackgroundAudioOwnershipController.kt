package com.jarvis.assistant.background.audio

import com.jarvis.assistant.background.session.BackgroundMicOwnershipState
import com.jarvis.assistant.speech.audio.AudioOwner
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Enforces strict single-recorder ownership transfers on top of the centralized
 * Phase 06 [AudioOwnershipCoordinator].
 *
 * Only ONE AudioRecord instance may ever exist across foreground and background subsystems.
 */
class BackgroundAudioOwnershipController(
    private val coordinator: AudioOwnershipCoordinator,
) {
    private val _ownershipState = MutableStateFlow(BackgroundMicOwnershipState.MICROPHONE_RELEASED)
    val ownershipState: StateFlow<BackgroundMicOwnershipState> = _ownershipState.asStateFlow()

    fun tryAcquireForWakeWord(): Boolean {
        return if (coordinator.tryAcquire(AudioOwner.BACKGROUND_WAKE_WORD)) {
            _ownershipState.value = BackgroundMicOwnershipState.WAKE_WORD_OWNS_MICROPHONE
            true
        } else {
            _ownershipState.value = BackgroundMicOwnershipState.AUDIO_ERROR
            false
        }
    }

    fun beginTransferToVosk() {
        _ownershipState.value = BackgroundMicOwnershipState.TRANSFERRING_TO_VOSK
    }

    fun releaseWakeWordOwnership() {
        coordinator.release(AudioOwner.BACKGROUND_WAKE_WORD)
        if (coordinator.activeOwner() == AudioOwner.NONE) {
            _ownershipState.value = BackgroundMicOwnershipState.MICROPHONE_RELEASED
        }
    }

    fun tryAcquireForVosk(): Boolean {
        return if (coordinator.tryAcquire(AudioOwner.BACKGROUND_VOSK)) {
            _ownershipState.value = BackgroundMicOwnershipState.VOSK_OWNS_MICROPHONE
            true
        } else {
            _ownershipState.value = BackgroundMicOwnershipState.AUDIO_ERROR
            false
        }
    }

    fun beginTransferToWakeWord() {
        _ownershipState.value = BackgroundMicOwnershipState.TRANSFERRING_TO_WAKE_WORD
    }

    fun releaseVoskOwnership() {
        coordinator.release(AudioOwner.BACKGROUND_VOSK)
        if (coordinator.activeOwner() == AudioOwner.NONE) {
            _ownershipState.value = BackgroundMicOwnershipState.MICROPHONE_RELEASED
        }
    }

    fun releaseAllBackgroundOwnership() {
        coordinator.release(AudioOwner.BACKGROUND_WAKE_WORD)
        coordinator.release(AudioOwner.BACKGROUND_VOSK)
        if (coordinator.activeOwner() == AudioOwner.NONE) {
            _ownershipState.value = BackgroundMicOwnershipState.MICROPHONE_RELEASED
        }
    }

    fun markAudioError() {
        _ownershipState.value = BackgroundMicOwnershipState.AUDIO_ERROR
    }

    fun isReleased(): Boolean =
        coordinator.activeOwner() == AudioOwner.NONE &&
            _ownershipState.value == BackgroundMicOwnershipState.MICROPHONE_RELEASED

    fun currentState(): BackgroundMicOwnershipState = _ownershipState.value

    fun activeGlobalOwner(): AudioOwner = coordinator.activeOwner()
}

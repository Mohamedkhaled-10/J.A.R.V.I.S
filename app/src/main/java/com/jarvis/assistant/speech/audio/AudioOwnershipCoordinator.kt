package com.jarvis.assistant.speech.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Exclusive hardware microphone owner across all local audio subsystems.
 *
 * Guarantees that Vosk speech recognition and openWakeWord never attempt
 * to open [android.media.AudioRecord] simultaneously.
 */
enum class AudioOwner(val displayLabel: String) {
    NONE("IDLE"),
    VOSK_STT("VOSK VOICE TEST"),
    WAKE_WORD("WAKE WORD TEST"),
    BACKGROUND_WAKE_WORD("BG WAKE WORD"),
    BACKGROUND_VOSK("BG VOSK STT"),
}

/**
 * Thread-safe centralized microphone ownership arbiter.
 */
class AudioOwnershipCoordinator {
    private val lock = Any()
    private val _currentOwner = MutableStateFlow(AudioOwner.NONE)
    val currentOwner: StateFlow<AudioOwner> = _currentOwner.asStateFlow()

    /**
     * Attempts to atomically claim exclusive microphone ownership for [owner].
     * Re-entrant calls by the same [owner] return true; competing owners return false.
     */
    fun tryAcquire(owner: AudioOwner): Boolean {
        if (owner == AudioOwner.NONE) return false
        synchronized(lock) {
            val active = _currentOwner.value
            if (active == AudioOwner.NONE || active == owner) {
                _currentOwner.value = owner
                return true
            }
            return false
        }
    }

    /**
     * Releases ownership only if [owner] currently holds the lock.
     */
    fun release(owner: AudioOwner) {
        synchronized(lock) {
            if (_currentOwner.value == owner) {
                _currentOwner.value = AudioOwner.NONE
            }
        }
    }

    /**
     * Returns true if [owner] currently holds exclusive microphone ownership.
     */
    fun isOwnedBy(owner: AudioOwner): Boolean = _currentOwner.value == owner

    /**
     * Returns the current owner snapshot.
     */
    fun activeOwner(): AudioOwner = _currentOwner.value
}

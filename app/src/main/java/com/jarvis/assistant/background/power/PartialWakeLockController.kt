package com.jarvis.assistant.background.power

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Abstract wake lock operations for safe JVM/Robolectric unit testing.
 */
interface WakeLockHandle {
    val isHeld: Boolean
    fun acquire(timeoutMs: Long)
    fun release()
}

interface PartialWakeLockProvider {
    fun createPartialWakeLock(tag: String): WakeLockHandle
}

class AndroidPartialWakeLockProvider(context: Context) : PartialWakeLockProvider {
    private val powerManager =
        context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    override fun createPartialWakeLock(tag: String): WakeLockHandle {
        // Strictly PARTIAL_WAKE_LOCK only — NEVER wakes the screen or uses FULL_WAKE_LOCK.
        val lock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
            setReferenceCounted(false)
        }
        return object : WakeLockHandle {
            override val isHeld: Boolean get() = lock.isHeld
            override fun acquire(timeoutMs: Long) {
                lock.acquire(timeoutMs)
            }
            override fun release() {
                if (lock.isHeld) {
                    lock.release()
                }
            }
        }
    }
}

/**
 * Controlled single-instance PARTIAL_WAKE_LOCK manager for screen-off local audio inference.
 *
 * Guarantees:
 * - Never acquires multiple WakeLocks concurrently.
 * - Uses timed acquisition ([DEFAULT_TIMEOUT_MS]) and only renews when explicitly requested while active.
 * - Never wakes the display.
 * - Tracks genuine held state and surfaces acquisition failures honestly.
 * - Always releases immediately on stop, screen-on (when released by policy), or error.
 */
class PartialWakeLockController(
    private val provider: PartialWakeLockProvider,
    private val tag: String = WAKELOCK_TAG,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    private val lock = Any()
    private var handle: WakeLockHandle? = null

    private val _isHeld = MutableStateFlow(false)
    val isHeld: StateFlow<Boolean> = _isHeld.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    fun acquireIfNeeded(): Boolean = synchronized(lock) {
        try {
            val current = handle ?: provider.createPartialWakeLock(tag).also { handle = it }
            if (current.isHeld) {
                _isHeld.value = true
                return true
            }
            current.acquire(timeoutMs)
            val held = current.isHeld
            _isHeld.value = held
            _lastError.value = if (held) null else "Partial WakeLock did not report held state."
            held
        } catch (t: Throwable) {
            _isHeld.value = false
            _lastError.value = "WakeLock acquisition failed: ${t.message ?: t.javaClass.simpleName}"
            false
        }
    }

    /**
     * Safely renews the timed WakeLock only while the caller confirms the service is active
     * and audio inference is healthy.
     */
    fun renewIfActive(serviceActive: Boolean, audioHealthy: Boolean): Boolean = synchronized(lock) {
        if (!serviceActive || !audioHealthy) {
            release()
            return false
        }
        return try {
            val current = handle ?: provider.createPartialWakeLock(tag).also { handle = it }
            current.acquire(timeoutMs)
            val held = current.isHeld
            _isHeld.value = held
            _lastError.value = if (held) null else "Partial WakeLock renewal failed."
            held
        } catch (t: Throwable) {
            _isHeld.value = false
            _lastError.value = "WakeLock renewal failed: ${t.message ?: t.javaClass.simpleName}"
            false
        }
    }

    fun release() = synchronized(lock) {
        val current = handle
        try {
            if (current != null && current.isHeld) {
                current.release()
            }
        } catch (t: Throwable) {
            _lastError.value = "WakeLock release warning: ${t.message ?: t.javaClass.simpleName}"
        } finally {
            _isHeld.value = current?.isHeld == true
            if (!_isHeld.value) {
                handle = null
            }
        }
    }

    companion object {
        const val WAKELOCK_TAG = "Jarvis:BackgroundAssistantPartialLock"
        const val DEFAULT_TIMEOUT_MS = 10 * 60_000L // 10 minutes timed cap
    }
}

package com.jarvis.assistant.background.lifecycle

import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks whether an app Activity is currently visibly started in the foreground.
 *
 * Enforces Android 14–16 while-in-use microphone Foreground Service restrictions:
 * starting the microphone service is ONLY permitted when [isActivityVisible] is true.
 */
class ServiceLifecycleManager {
    private val visibleActivityCount = AtomicInteger(0)

    fun onActivityStarted() {
        visibleActivityCount.incrementAndGet()
    }

    fun onActivityStopped() {
        val next = visibleActivityCount.decrementAndGet()
        if (next < 0) {
            visibleActivityCount.set(0)
        }
    }

    fun isActivityVisible(): Boolean = visibleActivityCount.get() > 0

    fun resetForTesting() {
        visibleActivityCount.set(0)
    }
}

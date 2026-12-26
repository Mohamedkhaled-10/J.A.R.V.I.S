package com.jarvis.assistant.wakeword.session

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine

/**
 * Ensures foreground-only wake word detection immediately stops and releases
 * microphone hardware whenever the host Activity/screen pauses or stops.
 */
class WakeWordLifecycleController(
    private val engine: WakeWordDetectionEngine,
) : LifecycleEventObserver {

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_PAUSE,
            Lifecycle.Event.ON_STOP,
            -> engine.onAppBackgrounded()
            Lifecycle.Event.ON_RESUME -> engine.refreshStatus()
            else -> Unit
        }
    }
}

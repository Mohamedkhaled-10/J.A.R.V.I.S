package com.jarvis.assistant.wakeword.session

import com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine
import com.jarvis.assistant.wakeword.model.WakeWordDetectionEvent
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Reusable, UI-independent session coordinator designed to be reused cleanly
 * if a future authorized phase (Phase 07+) introduces a foreground service.
 */
class WakeWordSessionCoordinator(
    private val engine: WakeWordDetectionEngine,
) {
    val snapshot: StateFlow<WakeWordEngineSnapshot> = engine.snapshot
    val detectionEvents: SharedFlow<WakeWordDetectionEvent> = engine.detectionEvents

    suspend fun initialize(): Boolean = engine.loadModel()
    fun startForegroundSession(): Boolean = engine.startListening()
    fun stopSession() = engine.stopListening()
    fun resetSession() = engine.resetTest()
    fun release() = engine.unloadModel()
    fun onHostBackgrounded() = engine.onAppBackgrounded()
}

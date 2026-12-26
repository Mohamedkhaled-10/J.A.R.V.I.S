package com.jarvis.assistant.wakeword.model

/**
 * Structured event emitted when the local openWakeWord model detects the configured wake phrase.
 *
 * Note: [score] is an uncalibrated raw model score (not a statistical probability or accuracy rate).
 */
data class WakeWordDetectionEvent(
    val phrase: String = WakeWordConfiguration.PHRASE,
    val score: Float,
    val timestampMs: Long,
    val engine: String = WakeWordConfiguration.ENGINE_NAME,
    val visualGreeting: String = DEFAULT_VISUAL_GREETING,
) {
    companion object {
        const val DEFAULT_VISUAL_GREETING = "WELCOME, SIR."
    }
}

/**
 * Extension contract reserved for future local spoken greeting integration (Phase 07+).
 * Phase 06 only displays a visual HUD greeting and never synthesizes audio.
 */
fun interface WakeWordResponseHandler {
    fun onWakeDetected(event: WakeWordDetectionEvent)
}

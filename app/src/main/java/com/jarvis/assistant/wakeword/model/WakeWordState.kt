package com.jarvis.assistant.wakeword.model

/**
 * Explicit lifecycle states for the foreground-only local wake word engine.
 *
 * State transitions never fake model readiness or background listening.
 */
enum class WakeWordState(val displayLabel: String) {
    NOT_INITIALIZED("NOT INITIALIZED"),
    MODEL_FILE_MISSING("MODEL MISSING"),
    INITIALIZING("INITIALIZING"),
    READY("READY"),
    STARTING("STARTING"),
    LISTENING_FOREGROUND("LISTENING (FG)"),
    WAKE_DETECTED("WAKE DETECTED"),
    STOPPING("STOPPING"),
    STOPPED("STOPPED"),
    COOLDOWN("COOLDOWN"),
    ERROR("ERROR"),
}

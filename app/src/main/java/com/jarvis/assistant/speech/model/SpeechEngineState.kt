package com.jarvis.assistant.speech.model

/**
 * Accurate lifecycle states for the local foreground Vosk speech recognition engine.
 * [LISTENING] is allowed ONLY while Android AudioRecord is actively recording.
 */
enum class SpeechEngineState(val displayLabel: String) {
    NOT_INITIALIZED("NOT LOADED"),
    LOADING_MODEL("LOADING MODEL"),
    READY("VOICE ENGINE READY"),
    REQUESTING_PERMISSION("PERMISSION REQUIRED"),
    LISTENING("LISTENING"),
    PROCESSING("PROCESSING"),
    RESULT_AVAILABLE("TRANSCRIPT READY"),
    ERROR("ERROR"),
    UNLOADED("UNLOADED"),
}

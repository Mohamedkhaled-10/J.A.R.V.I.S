package com.jarvis.assistant.speech.model

enum class SpeechErrorCode(val label: String) {
    MODEL_ASSETS_MISSING("Model Assets Missing"),
    MODEL_EXTRACTION_FAILED("Extraction Failed"),
    MODEL_INVALID("Invalid Model"),
    MODEL_CORRUPT("Corrupt Model"),
    NATIVE_LIBRARY_ERROR("Native Library Error"),
    OUT_OF_MEMORY("Insufficient Memory"),
    MODEL_INIT_FAILED("Model Init Failed"),
    PERMISSION_DENIED("Permission Denied"),
    PERMISSION_PERMANENTLY_DENIED("Permission Blocked"),
    AUDIO_INIT_FAILED("Microphone Init Failed"),
    AUDIO_IN_USE("Microphone In Use"),
    AUDIO_HARDWARE_ERROR("Audio Read Error"),
    RECOGNITION_FAILED("Recognition Error"),
    CANCELLED("Cancelled"),
}

data class SpeechRecognitionError(
    val code: SpeechErrorCode,
    val message: String,
    val recoverable: Boolean = true,
)

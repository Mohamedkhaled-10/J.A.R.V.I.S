package com.jarvis.assistant.wakeword.model

/**
 * Validated configuration for local foreground openWakeWord detection.
 *
 * Threshold and debounce values are constrained to safe operational ranges.
 */
data class WakeWordConfiguration(
    val phrase: String = PHRASE,
    val language: String = LANGUAGE,
    val engine: String = ENGINE_NAME,
    val modelFileName: String = MODEL_FILE_NAME,
    val modelAssetPath: String = MODEL_ASSET_PATH,
    val modelSourceUrl: String = MODEL_SOURCE_URL,
    val threshold: Float = DEFAULT_THRESHOLD,
    val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    init {
        require(threshold in MIN_THRESHOLD..MAX_THRESHOLD) {
            "Wake word threshold must be between $MIN_THRESHOLD and $MAX_THRESHOLD."
        }
        require(debounceMs in MIN_DEBOUNCE_MS..MAX_DEBOUNCE_MS) {
            "Wake word debounce must be between $MIN_DEBOUNCE_MS ms and $MAX_DEBOUNCE_MS ms."
        }
    }

    companion object {
        const val PHRASE = "Jarvis"
        const val LANGUAGE = "en-US"
        const val ENGINE_NAME = "openWakeWord"
        const val MODEL_FILE_NAME = "jarvis.onnx"
        const val MODEL_ORIGINAL_NAME = "Jarvis_20260313_215039.onnx"
        const val MODEL_ASSET_PATH = "wakeword/jarvis.onnx"
        const val MODEL_PROJECT_PATH = "app/src/main/assets/wakeword/jarvis.onnx"
        const val MODEL_SOURCE_URL = "https://openwakeword.com/library/422"
        const val MODEL_LICENSE_NOTE =
            "Custom Jarvis model (Jarvis_20260313_215039.onnx) is licensed for personal and non-commercial use by default."

        const val DEFAULT_THRESHOLD = 0.50f
        const val MIN_THRESHOLD = 0.20f
        const val MAX_THRESHOLD = 0.95f

        const val DEFAULT_DEBOUNCE_MS = 2_000L
        const val MIN_DEBOUNCE_MS = 500L
        const val MAX_DEBOUNCE_MS = 10_000L

        val EXPECTED_INPUT_SHAPE: LongArray = longArrayOf(1, 16, 96)
        val EXPECTED_OUTPUT_SHAPE: LongArray = longArrayOf(1, 1)

        fun clampThreshold(value: Float): Float = value.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD)
        fun clampDebounceMs(value: Long): Long = value.coerceIn(MIN_DEBOUNCE_MS, MAX_DEBOUNCE_MS)
    }
}

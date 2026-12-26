package com.jarvis.assistant.domain.model

/**
 * Extensible assistant lifecycle state machine prepared for future phases.
 *
 * In Foundation 1.0, only [OFFLINE] (and reserved UI metadata) reflects actual
 * runtime capabilities. [LISTENING], [PROCESSING], and [EXECUTING] are NEVER
 * activated until the real local speech and execution engines exist.
 */
enum class AssistantState(
    val displayLabel: String,
    val isAvailableInFoundation: Boolean,
) {
    OFFLINE(displayLabel = "OFFLINE", isAvailableInFoundation = true),
    READY(displayLabel = "READY", isAvailableInFoundation = false),
    LISTENING(displayLabel = "LISTENING", isAvailableInFoundation = false),
    PROCESSING(displayLabel = "PROCESSING", isAvailableInFoundation = false),
    EXECUTING(displayLabel = "EXECUTING", isAvailableInFoundation = false),
    ERROR(displayLabel = "ERROR", isAvailableInFoundation = true),
}

data class SubsystemStatusItem(
    val label: String,
    val value: String,
    val active: Boolean,
    val phaseTag: String? = null,
)

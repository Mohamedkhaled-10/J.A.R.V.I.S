package com.jarvis.assistant.domain.model

enum class ExecutionStatus(val label: String) {
    COMPLETED("Completed"),
    PENDING("Pending"),
    FAILED("Failed"),
    BLOCKED("Blocked"),
}

/**
 * Schema model prepared for future execution history entries.
 * Zero fictional entries are generated in Foundation 1.0.
 */
data class ActivityRecord(
    val id: String,
    val commandPhrase: String,
    val category: CommandCategory,
    val status: ExecutionStatus,
    val timestampMillis: Long,
    val summary: String,
)

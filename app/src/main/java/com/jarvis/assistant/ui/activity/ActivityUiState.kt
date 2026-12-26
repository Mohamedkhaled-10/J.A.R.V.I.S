package com.jarvis.assistant.ui.activity

import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.ExecutionLogRecord

data class ActivityUiState(
    val entries: List<ExecutionLogRecord> = emptyList(),
    val selectedStatus: ControlResultStatus? = null,
    val totalCount: Int = 0,
) {
    val filterLabel: String
        get() = selectedStatus?.label ?: "All"
}

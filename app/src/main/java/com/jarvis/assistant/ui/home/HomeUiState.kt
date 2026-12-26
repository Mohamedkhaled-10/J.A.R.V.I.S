package com.jarvis.assistant.ui.home

import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.core.common.DeviceTelemetry
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.domain.model.AssistantState
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.model.SubsystemStatusItem

data class HomeUiState(
    val assistantState: AssistantState = AssistantState.OFFLINE,
    val subsystemStatuses: List<SubsystemStatusItem> = emptyList(),
    val telemetry: DeviceTelemetry? = null,
    val commandSummary: CommandSummary = CommandSummary(),
    val capabilities: ControlCapabilitiesSnapshot = ControlCapabilitiesSnapshot(),
    val speechSnapshot: com.jarvis.assistant.speech.engine.SpeechEngineSnapshot =
        com.jarvis.assistant.speech.engine.SpeechEngineSnapshot(),
    val wakeWordSnapshot: com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot =
        com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot(),
    val backgroundSnapshot: BackgroundAssistantSnapshot = BackgroundAssistantSnapshot(),
    val backgroundSettings: BackgroundAssistantSettings = BackgroundAssistantSettings(),
    val backgroundAvailable: Boolean = false,
    val serviceStartError: String? = null,
    val showNotificationRationaleDialog: Boolean = false,
    val showMicRationaleDialog: Boolean = false,
    val notificationPermissionPermanentlyDenied: Boolean = false,
    val activityLogCount: Int = 0,
    val voiceEngineConfigured: Boolean = true,
    val backgroundWakeWordConfigured: Boolean = true,
)

package com.jarvis.assistant.ui.home

import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.companion.audio.AudioRouteState
import com.jarvis.assistant.companion.media.ActiveMediaSnapshot
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.SpokenOutputPolicy
import com.jarvis.assistant.companion.mode.UsageModeSettings
import com.jarvis.assistant.core.common.DeviceTelemetry
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.domain.model.AssistantState
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.model.SubsystemStatusItem
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.speech.farfield.FarFieldSettings
import com.jarvis.assistant.weather.MorningBriefingSnapshot
import com.jarvis.assistant.weather.WeatherRepositoryState

data class CompanionHomeUiState(
    val available: Boolean = false,
    val usageModeSettings: UsageModeSettings = UsageModeSettings(),
    val spokenOutputPolicy: SpokenOutputPolicy = AssistantUsageModeManager.computePolicy(
        UsageModeSettings(),
        headphonesConnected = false,
    ),
    val audioRouteState: AudioRouteState = AudioRouteState(),
    val farFieldSettings: FarFieldSettings = FarFieldSettings.STABLE_DEFAULT,
    val activeMediaSnapshot: ActiveMediaSnapshot = ActiveMediaSnapshot(
        hasNotificationAccess = false,
        hasActiveSession = false,
        isPlaying = false,
        statusMessage = "Media controls require Notification Access.",
    ),
    val weatherState: WeatherRepositoryState = WeatherRepositoryState(),
    val morningBriefing: MorningBriefingSnapshot? = null,
    val highlightBriefingCard: Boolean = false,
    val statusNotice: String? = null,
)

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
    val notificationIntelligenceAvailable: Boolean = false,
    val notificationAccessSnapshot: NotificationAccessSnapshot = NotificationAccessSnapshot(),
    val notificationGlobalSettings: NotificationGlobalSettings = NotificationGlobalSettings(),
    val notificationAllowedAppsCount: Int = 0,
    val notificationHistoryCount: Int = 0,
    val companion: CompanionHomeUiState = CompanionHomeUiState(),
)

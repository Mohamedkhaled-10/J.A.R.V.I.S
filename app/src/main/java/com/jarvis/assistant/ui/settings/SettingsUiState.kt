package com.jarvis.assistant.ui.settings

import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.domain.model.FutureFeaturePreview
import com.jarvis.assistant.domain.model.PermissionOverviewItem
import com.jarvis.assistant.domain.model.ThemeSwatchItem
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.model.AppNotificationConfigItem
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceResponseSnapshot
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot

data class SettingsUiState(
    val voiceFeaturePreviews: List<FutureFeaturePreview> = emptyList(),
    val permissionOverview: List<PermissionOverviewItem> = emptyList(),
    val themeSwatches: List<ThemeSwatchItem> = emptyList(),
    val capabilities: ControlCapabilitiesSnapshot = ControlCapabilitiesSnapshot(),
    val wakeWordSnapshot: WakeWordEngineSnapshot = WakeWordEngineSnapshot(),
    val wakeWordAvailable: Boolean = false,
    val backgroundSnapshot: BackgroundAssistantSnapshot = BackgroundAssistantSnapshot(),
    val backgroundSettings: BackgroundAssistantSettings = BackgroundAssistantSettings(),
    val backgroundAvailable: Boolean = false,
    val voiceResponseSnapshot: VoiceResponseSnapshot = VoiceResponseSnapshot(),
    val voiceConfiguration: VoiceConfiguration = VoiceConfiguration(),
    val voiceAudioAvailable: Boolean = false,
    val ttsLaunchError: String? = null,
    val permissionsExpanded: Boolean = false,
    val showConsentDialog: Boolean = false,
    val settingsLaunchError: String? = null,
    val notificationIntelligenceAvailable: Boolean = false,
    val notificationAccessSnapshot: NotificationAccessSnapshot = NotificationAccessSnapshot(),
    val notificationGlobalSettings: NotificationGlobalSettings = NotificationGlobalSettings(),
    val notificationAppItems: List<AppNotificationConfigItem> = emptyList(),
    val notificationAppSearchQuery: String = "",
    val notificationHistoryCount: Int = 0,
    val showNotificationAccessDisclosureDialog: Boolean = false,
    val pendingPurgeAppItem: AppNotificationConfigItem? = null,
    val showClearNotificationHistoryDialog: Boolean = false,
    val notificationSettingsLaunchError: String? = null,
)

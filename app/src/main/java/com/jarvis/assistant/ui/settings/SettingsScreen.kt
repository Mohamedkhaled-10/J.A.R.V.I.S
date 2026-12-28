package com.jarvis.assistant.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.BuildConfig
import com.example.R
import com.jarvis.assistant.core.design.DeepNavy
import com.jarvis.assistant.core.design.ElectricCyan
import com.jarvis.assistant.core.design.HolographicBlue
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.MetallicGold
import com.jarvis.assistant.core.design.ScreenTitleHeader
import com.jarvis.assistant.core.design.StatusPill
import com.jarvis.assistant.core.design.VoidBlack
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.domain.model.FutureFeaturePreview
import com.jarvis.assistant.domain.model.PermissionOverviewItem
import com.jarvis.assistant.domain.model.ThemeSwatchItem
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.SwitchableSpeechModelManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.AndroidTextToSpeechEngine
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.weather.MorningBriefingScheduler
import com.jarvis.assistant.weather.WeatherRepository

@Composable
fun SettingsScreen(
    deviceActionExecutor: com.jarvis.assistant.device.control.DeviceActionExecutor,
    wakeWordDetectionEngine: com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine? = null,
    backgroundAssistantRepository: BackgroundAssistantRepository? = null,
    serviceController: JarvisServiceController? = null,
    notificationPermissionChecker: NotificationPermissionChecker? = null,
    microphonePermissionManager: MicrophonePermissionManager? = null,
    audioOutputCoordinator: JarvisAudioOutputCoordinator? = null,
    modifier: Modifier = Modifier,
    notificationAccessChecker: NotificationAccessChecker? = null,
    notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    notificationHistoryRepository: NotificationHistoryRepository? = null,
    installedAppResolver: InstalledAppResolver? = null,
    onOpenNotificationHistory: () -> Unit = {},
    usageModeManager: AssistantUsageModeManager? = null,
    audioRouteMonitor: AudioRouteMonitor? = null,
    weatherRepository: WeatherRepository? = null,
    morningBriefingScheduler: MorningBriefingScheduler? = null,
    mediaSessionControlManager: MediaSessionControlManager? = null,
    farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    switchableSpeechModelManager: SwitchableSpeechModelManager<*>? = null,
    onOpenVoiceAccuracyLab: () -> Unit = {},
    viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
            deviceActionExecutor = deviceActionExecutor,
            wakeWordDetectionEngine = wakeWordDetectionEngine,
            backgroundAssistantRepository = backgroundAssistantRepository,
            serviceController = serviceController,
            notificationPermissionChecker = notificationPermissionChecker,
            microphonePermissionManager = microphonePermissionManager,
            audioOutputCoordinator = audioOutputCoordinator,
            notificationAccessChecker = notificationAccessChecker,
            notificationPreferencesRepository = notificationPreferencesRepository,
            notificationHistoryRepository = notificationHistoryRepository,
            installedAppResolver = installedAppResolver,
            usageModeManager = usageModeManager,
            audioRouteMonitor = audioRouteMonitor,
            weatherRepository = weatherRepository,
            morningBriefingScheduler = morningBriefingScheduler,
            mediaSessionControlManager = mediaSessionControlManager,
            farFieldSettingsRepository = farFieldSettingsRepository,
            switchableSpeechModelManager = switchableSpeechModelManager,
        ),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = JarvisThemeTokens.extended
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshControlStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .testTag("settings_screen_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                ScreenTitleHeader(
                    title = stringResource(R.string.settings_screen_title),
                    subtitle = stringResource(R.string.settings_screen_subtitle),
                    badgeLabel = "LOCAL FIRST",
                    badgeColor = MaterialTheme.colorScheme.primary,
                )
            }

            // Device Control & Accessibility Configuration
            item {
                val caps = uiState.capabilities
                HudPanel(
                    accentBorder = caps.deviceControlReady,
                    modifier = Modifier.testTag("settings_device_control_panel"),
                ) {
                    HudSectionHeader(
                        title = stringResource(R.string.settings_section_device_control),
                        trailingLabel = "API ${caps.apiLevel}",
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    StatusPill(
                        label = caps.accessibilityState.label.uppercase(),
                        accentColor = if (caps.deviceControlReady) extended.statusComplete else extended.statusAmber,
                        showIndicatorDot = true,
                        modifier = Modifier.testTag("settings_accessibility_status_pill"),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.consent_primary_statement),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    caps.actions.forEachIndexed { idx, action ->
                        KeyValueRow(
                            label = action.label,
                            value = action.statusDetail,
                            valueColor = if (action.available) extended.statusComplete else extended.textMuted,
                            showDivider = idx < caps.actions.lastIndex,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.material3.Button(
                            onClick = viewModel::openConsentDialog,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("settings_open_consent_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_control_review_consent),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        androidx.compose.material3.OutlinedButton(
                            onClick = viewModel::refreshControlStatus,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.panelStroke),
                            modifier = Modifier
                                .weight(0.9f)
                                .testTag("settings_refresh_status_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_control_refresh),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    uiState.settingsLaunchError?.let { errorMsg ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = errorMsg,
                            style = MaterialTheme.typography.labelSmall,
                            color = extended.statusDanger,
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_control_limitations),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                    )
                }
            }

            // Phase 07 Background Assistant Service Settings & Vivo Funtouch OS Guide
            item {
                BackgroundAssistantSettingsPanel(
                    snapshot = uiState.backgroundSnapshot,
                    settings = uiState.backgroundSettings,
                    backgroundAvailable = uiState.backgroundAvailable,
                    onToggleScreenOff = viewModel::setContinueListeningWithScreenOff,
                    onToggleLowBatteryPause = viewModel::setStopOnCriticalBattery,
                    onStopService = viewModel::stopBackgroundAssistant,
                    onOpenNotificationSettings = viewModel::openNotificationSettings,
                    onOpenAppSettings = viewModel::openAppDetailsSettings,
                )
            }

            // Phase 06 Wake Word Engine Settings
            item {
                val wake = uiState.wakeWordSnapshot
                val cfg = wake.config
                HudPanel(
                    accentBorder = wake.isModelLoaded,
                    modifier = Modifier.testTag("settings_wake_word_panel"),
                ) {
                    HudSectionHeader(
                        title = stringResource(R.string.settings_section_wake_word),
                        trailingLabel = "FOREGROUND ONLY",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = "Wake Phrase",
                        value = "\"${cfg.phrase}\" (${cfg.language})",
                        valueColor = MaterialTheme.colorScheme.primary,
                    )
                    KeyValueRow(
                        label = "Engine",
                        value = "${cfg.engine} (Local ONNX)",
                    )
                    KeyValueRow(
                        label = "Model Status",
                        value = wake.modelStatusLabel,
                        valueColor = when {
                            wake.isModelLoaded -> extended.statusComplete
                            wake.modelFilePresent -> MaterialTheme.colorScheme.secondary
                            else -> extended.statusAmber
                        },
                    )
                    KeyValueRow(
                        label = "Model Filename",
                        value = cfg.modelFileName,
                    )
                    KeyValueRow(
                        label = "Required Asset Path",
                        value = com.jarvis.assistant.wakeword.model.WakeWordConfiguration.MODEL_PROJECT_PATH,
                    )
                    KeyValueRow(
                        label = "Library Source",
                        value = cfg.modelSourceUrl,
                        valueColor = MaterialTheme.colorScheme.secondary,
                    )
                    KeyValueRow(
                        label = "Background Service",
                        value = uiState.backgroundSnapshot.serviceState.displayLabel,
                        valueColor = if (uiState.backgroundSnapshot.serviceState.isActive) {
                            extended.statusComplete
                        } else {
                            extended.statusOffline
                        },
                        showDivider = false,
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Detection Threshold: ${String.format(java.util.Locale.US, "%.2f", cfg.threshold)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    androidx.compose.material3.Slider(
                        value = cfg.threshold,
                        onValueChange = viewModel::updateWakeWordThreshold,
                        valueRange = com.jarvis.assistant.wakeword.model.WakeWordConfiguration.MIN_THRESHOLD..
                            com.jarvis.assistant.wakeword.model.WakeWordConfiguration.MAX_THRESHOLD,
                        enabled = uiState.wakeWordAvailable,
                        modifier = Modifier.testTag("settings_wake_word_threshold_slider"),
                    )
                    Text(
                        text = stringResource(R.string.wake_word_raw_score_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Debounce / Cooldown: ${cfg.debounceMs} ms",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    androidx.compose.material3.Slider(
                        value = cfg.debounceMs.toFloat(),
                        onValueChange = { viewModel.updateWakeWordDebounceMs(it.toLong()) },
                        valueRange = com.jarvis.assistant.wakeword.model.WakeWordConfiguration.MIN_DEBOUNCE_MS.toFloat()..
                            com.jarvis.assistant.wakeword.model.WakeWordConfiguration.MAX_DEBOUNCE_MS.toFloat(),
                        enabled = uiState.wakeWordAvailable,
                        modifier = Modifier.testTag("settings_wake_word_debounce_slider"),
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = viewModel::unloadWakeWordModel,
                            enabled = wake.isModelLoaded,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.panelStroke),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_wake_word_unload_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.wake_word_unload),
                                maxLines = 1,
                            )
                        }
                        androidx.compose.material3.OutlinedButton(
                            onClick = viewModel::resetWakeWordDefaults,
                            enabled = uiState.wakeWordAvailable,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.cyanStroke),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_wake_word_reset_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.settings_wake_word_reset_defaults),
                                maxLines = 1,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_wake_word_privacy_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                    )
                }
            }

            // Phase 08 Voice & Audio Settings + Test Console (placed after wake word panel to keep index stability)
            item {
                VoiceResponseSettingsPanel(
                    snapshot = uiState.voiceResponseSnapshot,
                    config = uiState.voiceConfiguration,
                    audioAvailable = uiState.voiceAudioAvailable,
                    launchError = uiState.ttsLaunchError,
                    onRefreshStatus = viewModel::refreshVoiceAudioStatus,
                    onPlayGreeting = viewModel::playOriginalGreetingTest,
                    onTestOfflineTts = viewModel::testOfflineTtsPreview,
                    onTestCommandSuccess = viewModel::testCommandSuccessResponse,
                    onTestErrorResponse = viewModel::testErrorResponse,
                    onStopPlayback = viewModel::stopVoiceAudioPlayback,
                    onToggleSpokenResponses = { enabled ->
                        viewModel.updateVoiceConfiguration { it.copy(spokenResponsesEnabled = enabled) }
                    },
                    onSelectVoiceId = { voiceId ->
                        viewModel.updateVoiceConfiguration { it.copy(selectedVoiceId = voiceId) }
                    },
                    onUpdateSpeechRate = { rate ->
                        viewModel.updateVoiceConfiguration { it.copy(speechRate = rate) }
                    },
                    onUpdatePitch = { pitch ->
                        viewModel.updateVoiceConfiguration { it.copy(pitch = pitch) }
                    },
                    onUpdateMasterVolume = { vol ->
                        viewModel.updateVoiceConfiguration { it.copy(masterVolume = vol) }
                    },
                    onToggleRespectSystemVolume = { respect ->
                        viewModel.updateVoiceConfiguration { it.copy(respectSystemVolume = respect) }
                    },
                    onToggleDuckOtherMedia = { duck ->
                        viewModel.updateVoiceConfiguration { it.copy(duckOtherMedia = duck) }
                    },
                    onToggleStopOnShutdown = { stop ->
                        viewModel.updateVoiceConfiguration { it.copy(stopSpeechOnShutdown = stop) }
                    },
                    onOpenInstallVoiceData = {
                        val opened = AndroidTextToSpeechEngine.openInstallTtsDataScreen(context)
                        viewModel.reportTtsInstallLaunchResult(opened)
                    },
                    backgroundSnapshot = uiState.backgroundSnapshot,
                    conversationTimeoutOption = uiState.backgroundSettings.conversationTimeoutOption,
                    backgroundAvailable = uiState.backgroundAvailable,
                    onSelectConversationTimeout = viewModel::setConversationTimeout,
                    onStandByClicked = viewModel::standByBackgroundAssistant,
                )
            }

            // Phase 10 Notification Intelligence & Privacy-Aware Voice Announcements (placed at index 5)
            item {
                NotificationIntelligenceSettingsPanel(
                    accessSnapshot = uiState.notificationAccessSnapshot,
                    globalSettings = uiState.notificationGlobalSettings,
                    appItems = uiState.notificationAppItems,
                    appSearchQuery = uiState.notificationAppSearchQuery,
                    historyCount = uiState.notificationHistoryCount,
                    available = uiState.notificationIntelligenceAvailable,
                    launchError = uiState.notificationSettingsLaunchError,
                    onRequestNotificationAccess = viewModel::openNotificationAccessDisclosure,
                    onRefreshAccessStatus = viewModel::refreshNotificationAccessStatus,
                    onToggleMaster = viewModel::setNotificationMasterEnabled,
                    onToggleAutoAnnounce = viewModel::setNotificationAutoAnnounceEnabled,
                    onToggleGroupRapid = viewModel::setNotificationGroupRapidEnabled,
                    onToggleHistoryEnabled = viewModel::setNotificationHistoryEnabled,
                    onSelectRetention = viewModel::selectNotificationRetention,
                    onSelectLockScreenPolicy = viewModel::selectNotificationLockScreenPolicy,
                    onToggleQuietHours = viewModel::setQuietHoursEnabled,
                    onAdjustQuietStartHour = viewModel::adjustQuietHoursStartHour,
                    onAdjustQuietEndHour = viewModel::adjustQuietHoursEndHour,
                    onSearchAppsChange = viewModel::updateNotificationAppSearchQuery,
                    onUpdateAppRule = viewModel::updateAppNotificationRule,
                    onRequestDisableSaveContentWithStoredData = viewModel::requestDisableSaveContentWithStoredData,
                    onOpenHistory = onOpenNotificationHistory,
                    onRequestClearAllHistory = viewModel::openClearNotificationHistoryDialog,
                )
            }

            // Phase 11 Daily Companion Modes, Open-Meteo Cities, Headset Route & Reminder (index 6)
            if (uiState.companion.available) {
                item {
                    DailyCompanionSettingsPanel(
                        state = uiState.companion,
                        headsetMicPreference = uiState.farField.settings.headsetMicPreference,
                        onSelectMode = viewModel::selectUsageMode,
                        onToggleAutoCommute = viewModel::setAutoCommuteOnHeadset,
                        onToggleCampusWakeAllowed = viewModel::setCampusWakeWordAllowed,
                        onSelectHeadsetMicPreference = viewModel::selectHeadsetMicPreference,
                        onCityQueryChange = viewModel::updateCitySearchQuery,
                        onSearchCity = viewModel::searchWeatherCities,
                        onSaveCandidate = viewModel::saveWeatherCandidate,
                        onRemoveSavedLocation = viewModel::removeWeatherLocation,
                        onRefreshWeather = viewModel::refreshAllWeather,
                        onToggleMorningReminder = viewModel::setMorningBriefingReminderEnabled,
                        onSelectReminderLocation = viewModel::selectMorningReminderLocation,
                    )
                }
            }

            // Phase 11 Far-Field Voice Intelligence & Accuracy Lab (index 7)
            if (uiState.farField.available) {
                item {
                    VoiceRecognitionAdvancedPanel(
                        state = uiState.farField,
                        onSelectProfile = viewModel::selectVoiceProfile,
                        onSelectInputSource = viewModel::selectAudioInputSource,
                        onToggleAdaptiveVad = viewModel::setAdaptiveVadEnabled,
                        onToggleNoiseSuppressor = viewModel::setNoiseSuppressorEnabled,
                        onToggleAutomaticGainControl = viewModel::setAutomaticGainControlEnabled,
                        onSelectModelTier = viewModel::selectSpeechModelTier,
                        onResetToStableDefault = viewModel::resetFarFieldToStableDefault,
                        onOpenVoiceAccuracyLab = onOpenVoiceAccuracyLab,
                    )
                }
            }

            // Identity & Runtime Configuration
            item {
                HudPanel {
                    HudSectionHeader(title = stringResource(R.string.settings_section_identity))
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = stringResource(R.string.settings_assistant_name_label),
                        value = stringResource(R.string.settings_assistant_name_value),
                        valueColor = MaterialTheme.colorScheme.primary,
                    )
                    KeyValueRow(
                        label = stringResource(R.string.settings_language_label),
                        value = stringResource(R.string.settings_language_value),
                    )
                    KeyValueRow(
                        label = stringResource(R.string.settings_mode_label),
                        value = stringResource(R.string.settings_mode_value),
                        valueColor = extended.statusComplete,
                    )
                    KeyValueRow(
                        label = stringResource(R.string.settings_cloud_label),
                        value = stringResource(R.string.settings_cloud_value),
                        valueColor = extended.goldAccent,
                    )
                    KeyValueRow(
                        label = "App Version",
                        value = stringResource(
                            R.string.app_version_label,
                            BuildConfig.VERSION_NAME,
                            BuildConfig.VERSION_CODE,
                        ),
                        showDivider = false,
                    )
                }
            }

            // Visual Theme Information
            item {
                HudPanel {
                    HudSectionHeader(
                        title = stringResource(R.string.settings_section_theme),
                        trailingLabel = "DARK HUD",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = stringResource(R.string.settings_theme_label),
                        value = stringResource(R.string.settings_theme_value),
                    )
                    KeyValueRow(
                        label = stringResource(R.string.settings_font_label),
                        value = stringResource(R.string.settings_font_value),
                        showDivider = false,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        uiState.themeSwatches.forEach { swatch ->
                            ThemeSwatchTile(
                                item = swatch,
                                color = swatchColor(swatch.hexLabel),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // Voice & Future Phases Preview (read-only, honest Deferred labels)
            item {
                HudPanel {
                    HudSectionHeader(
                        title = stringResource(R.string.settings_section_voice),
                        trailingLabel = stringResource(R.string.settings_phase_badge),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    uiState.voiceFeaturePreviews.forEachIndexed { index, preview ->
                        FutureFeatureRow(
                            preview = preview,
                            showDivider = index < uiState.voiceFeaturePreviews.lastIndex,
                        )
                    }
                }
            }

            // Permission Overview — honest zero declared / zero granted
            item {
                HudPanel(
                    accentBorder = true,
                    modifier = Modifier.testTag("settings_permissions_panel"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = viewModel::togglePermissionsExpanded)
                            .padding(vertical = 4.dp)
                            .testTag("settings_permissions_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.settings_section_permissions),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            imageVector = if (uiState.permissionsExpanded) {
                                Icons.Outlined.ExpandLess
                            } else {
                                Icons.Outlined.ExpandMore
                            },
                            contentDescription = stringResource(R.string.settings_section_permissions),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    StatusPill(
                        label = stringResource(R.string.settings_permissions_summary),
                        accentColor = extended.statusComplete,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_permissions_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    AnimatedVisibility(visible = uiState.permissionsExpanded) {
                        Column(modifier = Modifier.padding(top = 10.dp)) {
                            uiState.permissionOverview.forEachIndexed { index, permission ->
                                PermissionRow(
                                    item = permission,
                                    showDivider = index < uiState.permissionOverview.lastIndex,
                                )
                            }
                        }
                    }
                }
            }

            // About Section
            item {
                HudPanel(showCornerTicks = true) {
                    HudSectionHeader(title = stringResource(R.string.settings_section_about))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.settings_about_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_about_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = extended.goldSurface.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, extended.goldMuted.copy(alpha = 0.65f)),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_next_phase_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = extended.goldAccent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }

    if (uiState.showConsentDialog) {
        AccessibilityConsentDialog(
            onConsentAndOpenSettings = {
                val opened = openAndroidAccessibilitySettings(context)
                viewModel.reportSettingsLaunchResult(opened)
            },
            onDismiss = viewModel::dismissConsentDialog,
        )
    }

    if (uiState.showNotificationAccessDisclosureDialog) {
        NotificationAccessDisclosureDialog(
            onAcceptAndOpenSettings = viewModel::proceedToNotificationAccessSettings,
            onDismiss = viewModel::dismissNotificationAccessDisclosure,
        )
    }

    uiState.pendingPurgeAppItem?.let { appItem ->
        PurgeStoredContentConfirmDialog(
            appItem = appItem,
            onConfirmPurge = viewModel::confirmDisableSaveContentAndPurge,
            onDismiss = viewModel::dismissPurgeAppDialog,
        )
    }

    if (uiState.showClearNotificationHistoryDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = viewModel::dismissClearNotificationHistoryDialog,
            title = { Text(stringResource(R.string.notif_clear_all_title)) },
            text = { Text(stringResource(R.string.notif_clear_all_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = viewModel::confirmClearNotificationHistory,
                    modifier = Modifier.testTag("settings_notif_clear_all_confirm_button"),
                ) {
                    Text(
                        text = stringResource(R.string.notif_clear_all_confirm),
                        color = extended.statusDanger,
                    )
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = viewModel::dismissClearNotificationHistoryDialog,
                    modifier = Modifier.testTag("settings_notif_clear_all_cancel_button"),
                ) {
                    Text(stringResource(R.string.commands_cancel))
                }
            },
        )
    }
}

@Composable
private fun ThemeSwatchTile(
    item: ThemeSwatchItem,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .background(color, RoundedCornerShape(4.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(4.dp)),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = item.hexLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FutureFeatureRow(
    preview: FutureFeaturePreview,
    showDivider: Boolean,
) {
    val extended = JarvisThemeTokens.extended
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preview.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = preview.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            StatusPill(
                label = preview.plannedPhase.uppercase(),
                accentColor = extended.goldAccent,
            )
        }
        if (showDivider) {
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            )
        }
    }
}

@Composable
private fun PermissionRow(
    item: PermissionOverviewItem,
    showDivider: Boolean,
) {
    val extended = JarvisThemeTokens.extended
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.permissionName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.purpose,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            StatusPill(
                label = item.statusLabel,
                accentColor = if (item.statusLabel.contains("NOT DECLARED", ignoreCase = true)) {
                    extended.statusOffline
                } else {
                    extended.statusComplete
                },
            )
        }
        if (showDivider) {
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            )
        }
    }
}

private fun swatchColor(hexLabel: String): Color = when (hexLabel) {
    "#02060D" -> VoidBlack
    "#050D1A" -> DeepNavy
    "#00E5FF" -> ElectricCyan
    "#38BDF8" -> HolographicBlue
    "#D4AF37" -> MetallicGold
    else -> DeepNavy
}

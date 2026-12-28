package com.jarvis.assistant.ui.home

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.jarvis.assistant.core.common.AppConstants
import com.jarvis.assistant.core.design.HolographicCoreOrb
import com.jarvis.assistant.core.design.HudPanel
import com.jarvis.assistant.core.design.HudSectionHeader
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.core.design.KeyValueRow
import com.jarvis.assistant.core.design.StatusPill
import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.weather.WeatherRepository
import com.jarvis.assistant.domain.model.SubsystemStatusItem
import com.jarvis.assistant.navigation.JarvisDestination
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.model.NotificationAccessStatus
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import kotlinx.coroutines.flow.StateFlow

@Composable
fun HomeScreen(
    onNavigate: (JarvisDestination) -> Unit,
    commandRepository: com.jarvis.assistant.domain.repository.CommandRepository,
    foundationRepository: com.jarvis.assistant.data.FoundationRepository,
    executionHistoryRepository: com.jarvis.assistant.data.execution.ExecutionHistoryRepository,
    deviceActionExecutor: com.jarvis.assistant.device.control.DeviceActionExecutor,
    speechRecognitionEngine: com.jarvis.assistant.speech.engine.SpeechRecognitionEngine,
    wakeWordDetectionEngine: com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine? = null,
    backgroundAssistantRepository: BackgroundAssistantRepository? = null,
    serviceController: JarvisServiceController? = null,
    notificationPermissionChecker: NotificationPermissionChecker? = null,
    microphonePermissionManager: MicrophonePermissionManager? = null,
    modifier: Modifier = Modifier,
    notificationAccessChecker: NotificationAccessChecker? = null,
    notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    notificationHistoryRepository: NotificationHistoryRepository? = null,
    onOpenNotificationHistory: () -> Unit = {},
    usageModeManager: AssistantUsageModeManager? = null,
    audioRouteMonitor: AudioRouteMonitor? = null,
    weatherRepository: WeatherRepository? = null,
    mediaSessionControlManager: MediaSessionControlManager? = null,
    farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    morningBriefingOpenTrigger: StateFlow<Int>? = null,
    onOpenVoiceAccuracyLab: () -> Unit = {},
    viewModel: HomeViewModel = viewModel(
        factory = HomeViewModel.factory(
            foundationRepository = foundationRepository,
            commandRepository = commandRepository,
            executionHistoryRepository = executionHistoryRepository,
            deviceActionExecutor = deviceActionExecutor,
            speechRecognitionEngine = speechRecognitionEngine,
            wakeWordDetectionEngine = wakeWordDetectionEngine,
            backgroundAssistantRepository = backgroundAssistantRepository,
            serviceController = serviceController,
            notificationPermissionChecker = notificationPermissionChecker,
            microphonePermissionManager = microphonePermissionManager,
            notificationAccessChecker = notificationAccessChecker,
            notificationPreferencesRepository = notificationPreferencesRepository,
            notificationHistoryRepository = notificationHistoryRepository,
            usageModeManager = usageModeManager,
            audioRouteMonitor = audioRouteMonitor,
            weatherRepository = weatherRepository,
            mediaSessionControlManager = mediaSessionControlManager,
            farFieldSettingsRepository = farFieldSettingsRepository,
            morningBriefingOpenTrigger = morningBriefingOpenTrigger,
        ),
    ),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = JarvisThemeTokens.extended
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = context as? Activity
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val shouldShowRationale = activity?.let {
            ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.RECORD_AUDIO)
        } ?: false
        viewModel.onMicPermissionResult(granted = granted, shouldShowRationale = shouldShowRationale)
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val shouldShowRationale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity?.let {
                ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.POST_NOTIFICATIONS)
            } ?: false
        } else {
            false
        }
        viewModel.onNotificationPermissionResult(granted = granted, shouldShowRationale = shouldShowRationale)
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshCapabilities()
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
                .testTag("home_screen_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Identity & Phase header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.app_brand_tagline),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                        )
                    }
                    StatusPill(
                        label = AppConstants.FOUNDATION_PHASE_LABEL,
                        accentColor = extended.goldAccent,
                    )
                }
            }

            // Central Holographic Core Orb + Honest Standby & Control State Banners
            item {
                HudPanel(
                    accentBorder = true,
                    showCornerTicks = true,
                    modifier = Modifier.testTag("home_core_panel"),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        StatusPill(
                            label = stringResource(R.string.app_foundation_badge),
                            accentColor = extended.goldAccent,
                            showIndicatorDot = true,
                            modifier = Modifier.testTag("foundation_mode_badge"),
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        HolographicCoreOrb(
                            stateLabel = uiState.assistantState.displayLabel,
                            orbSize = 192.dp,
                            modifier = Modifier.testTag("assistant_core_orb"),
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        // Honest background service status strip
                        val bgState = uiState.backgroundSnapshot.serviceState
                        val bgActive = bgState.isActive
                        val bgBannerText = stringResource(
                            R.string.home_bg_service_status_fmt,
                            bgState.displayLabel,
                        )
                        val bgBannerAccent = if (bgActive) extended.statusComplete else extended.statusOffline
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
                            border = BorderStroke(1.dp, bgBannerAccent.copy(alpha = 0.45f)),
                            modifier = Modifier.testTag("voice_engine_unconfigured_banner"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MicOff,
                                    contentDescription = bgBannerText,
                                    tint = bgBannerAccent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = bgBannerText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Honest real-state Device Control readiness indicator
                        val controlReady = uiState.capabilities.deviceControlReady
                        val controlStatusLabel = when (uiState.capabilities.accessibilityState) {
                            com.jarvis.assistant.device.accessibility.AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED ->
                                stringResource(R.string.home_control_ready)
                            com.jarvis.assistant.device.accessibility.AccessibilityServiceState.SERVICE_ENABLED_BUT_DISCONNECTED ->
                                stringResource(R.string.home_control_disconnected)
                            com.jarvis.assistant.device.accessibility.AccessibilityServiceState.SERVICE_DISABLED ->
                                stringResource(R.string.home_control_disabled)
                        }
                        StatusPill(
                            label = controlStatusLabel,
                            accentColor = if (controlReady) extended.statusComplete else extended.statusAmber,
                            showIndicatorDot = true,
                            modifier = Modifier.testTag("home_control_status_badge"),
                        )
                    }
                }
            }

            // Phase 07 Background Assistant Control Panel
            item {
                BackgroundAssistantHomePanel(
                    snapshot = uiState.backgroundSnapshot,
                    settings = uiState.backgroundSettings,
                    backgroundAvailable = uiState.backgroundAvailable,
                    errorMessage = uiState.serviceStartError,
                    onStartClicked = viewModel::onStartBackgroundAssistantClicked,
                    onStopClicked = viewModel::onStopBackgroundAssistantClicked,
                    onStandByClicked = viewModel::onStandByClicked,
                    onOpenNotificationSettings = viewModel::openNotificationSettings,
                )
            }

            // Phase 11 Daily Companion Modes, Open-Meteo Briefing & Media Bar
            if (uiState.companion.available) {
                item {
                    CompanionHomePanel(
                        companion = uiState.companion,
                        serviceActive = uiState.backgroundSnapshot.serviceState.isActive,
                        onSelectMode = viewModel::selectUsageMode,
                        onToggleDiscreetPause = viewModel::toggleDiscreetPause,
                        onRefreshWeather = viewModel::refreshWeather,
                        onRefreshMedia = viewModel::refreshMediaAndRoute,
                        onMediaPlay = viewModel::mediaPlay,
                        onMediaPause = viewModel::mediaPause,
                        onMediaPrevious = viewModel::mediaPrevious,
                        onMediaNext = viewModel::mediaNext,
                        onMediaVolumeDown = viewModel::mediaVolumeDown,
                        onMediaVolumeUp = viewModel::mediaVolumeUp,
                        onOpenSettings = { onNavigate(JarvisDestination.SETTINGS) },
                        onOpenVoiceAccuracyLab = onOpenVoiceAccuracyLab,
                    )
                }
            }

            // Subsystem status 2x2 matrix
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HudSectionHeader(
                        title = stringResource(R.string.home_subsystem_title),
                        trailingLabel = "STATE: ${uiState.assistantState.displayLabel}",
                    )
                    val rows = uiState.subsystemStatuses.chunked(2)
                    rows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            rowItems.forEach { item ->
                                SubsystemMetricCard(
                                    item = item,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (rowItems.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            // Live Room Command Registry summary
            item {
                val summary = uiState.commandSummary
                HudPanel(
                    accentBorder = summary.totalCommands > 0,
                    modifier = Modifier.testTag("home_command_registry_summary"),
                ) {
                    HudSectionHeader(
                        title = stringResource(R.string.home_registry_title),
                        trailingLabel = AppConstants.DATABASE_PHASE_LABEL,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RegistryStatTile(
                            label = stringResource(R.string.home_registry_total),
                            value = summary.totalCommands.toString(),
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_stat_total_commands"),
                        )
                        RegistryStatTile(
                            label = stringResource(R.string.home_registry_aliases),
                            value = summary.totalAliases.toString(),
                            accent = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_stat_total_aliases"),
                        )
                        RegistryStatTile(
                            label = stringResource(R.string.home_registry_enabled),
                            value = summary.enabledCommands.toString(),
                            accent = extended.statusComplete,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_stat_enabled_commands"),
                        )
                        RegistryStatTile(
                            label = stringResource(R.string.home_registry_disabled),
                            value = summary.disabledCommands.toString(),
                            accent = extended.statusOffline,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_stat_disabled_commands"),
                        )
                    }
                }
            }

            // Real device & runtime telemetry
            item {
                val telemetry = uiState.telemetry
                HudPanel {
                    HudSectionHeader(
                        title = stringResource(R.string.home_system_info_title),
                        trailingLabel = AppConstants.OPERATING_MODE.uppercase(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (telemetry != null) {
                        KeyValueRow(
                            label = stringResource(R.string.telemetry_device),
                            value = telemetry.displayDeviceName,
                        )
                        KeyValueRow(
                            label = stringResource(R.string.telemetry_android),
                            value = "Android ${telemetry.androidVersion}",
                        )
                        KeyValueRow(
                            label = stringResource(R.string.telemetry_api),
                            value = "API ${telemetry.apiLevel}",
                        )
                        KeyValueRow(
                            label = stringResource(R.string.telemetry_architecture),
                            value = telemetry.primaryAbi,
                        )
                        KeyValueRow(
                            label = stringResource(R.string.telemetry_package),
                            value = telemetry.packageId,
                            valueColor = MaterialTheme.colorScheme.primary,
                            showDivider = false,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.telemetry_target_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = extended.textMuted,
                    )
                }
            }

            // Device Control capability breakdown
            item {
                val caps = uiState.capabilities
                HudPanel(
                    accentBorder = caps.deviceControlReady,
                    modifier = Modifier.testTag("home_device_control_panel"),
                ) {
                    HudSectionHeader(
                        title = stringResource(R.string.home_control_title),
                        trailingLabel = "${caps.supportedActionCount}/${caps.actions.size} AVAILABLE",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = "Accessibility Service",
                        value = caps.accessibilityState.label,
                        valueColor = if (caps.deviceControlReady) extended.statusComplete else extended.statusAmber,
                    )
                    KeyValueRow(
                        label = "Control Engine",
                        value = if (caps.deviceControlReady) "READY" else "LIMITED (APP LAUNCH ONLY)",
                        valueColor = if (caps.deviceControlReady) extended.statusComplete else MaterialTheme.colorScheme.secondary,
                    )
                    val availableLabels = caps.actions.filter { it.available }.joinToString(", ") { it.label }
                    KeyValueRow(
                        label = "Active Actions",
                        value = availableLabels.ifBlank { "None" },
                        showDivider = false,
                    )
                }
            }

            // Speech Recognition availability card (explicitly separate from wake word)
            item {
                val speech = uiState.speechSnapshot
                HudPanel(
                    accentBorder = speech.isModelLoaded,
                    modifier = Modifier.testTag("home_speech_status_panel"),
                ) {
                    HudSectionHeader(
                        title = stringResource(R.string.home_voice_title),
                        trailingLabel = speech.engineState.displayLabel,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = "Voice Engine",
                        value = if (speech.isModelLoaded) "LOADED (${speech.modelId})" else "NOT LOADED",
                        valueColor = if (speech.isModelLoaded) extended.statusComplete else extended.statusOffline,
                    )
                    KeyValueRow(
                        label = "Microphone Permission",
                        value = speech.permissionStatus.displayLabel,
                        valueColor = when (speech.permissionStatus) {
                            com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.GRANTED -> extended.statusComplete
                            com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.DENIED -> extended.statusAmber
                            com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.PERMANENTLY_DENIED -> extended.statusDanger
                        },
                    )
                    KeyValueRow(
                        label = "Speech Capability",
                        value = if (speech.modelAssetsPresent) "VOSK OFFLINE (FG ONLY)" else "MODEL MISSING",
                        valueColor = if (speech.modelAssetsPresent) MaterialTheme.colorScheme.primary else extended.statusDanger,
                    )
                    KeyValueRow(
                        label = "Background Wake Word",
                        value = uiState.backgroundSnapshot.serviceState.displayLabel,
                        valueColor = if (uiState.backgroundSnapshot.serviceState.isActive) {
                            extended.statusComplete
                        } else {
                            extended.statusOffline
                        },
                        showDivider = false,
                    )
                }
            }

            // Phase 06 Wake Word honest status card
            item {
                val wake = uiState.wakeWordSnapshot
                val detectionAvailable = wake.modelFilePresent && wake.isModelLoaded
                HudPanel(
                    accentBorder = wake.isListening || wake.isModelLoaded,
                    modifier = Modifier.testTag("home_wake_word_status_panel"),
                ) {
                    HudSectionHeader(
                        title = stringResource(R.string.home_wake_word_title),
                        trailingLabel = wake.state.displayLabel,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = "Wake Word Model",
                        value = when {
                            wake.isModelLoaded -> "LOADED (${wake.config.modelFileName})"
                            wake.modelFilePresent -> "NOT LOADED (${wake.config.modelFileName})"
                            else -> "MODEL MISSING (${wake.config.modelFileName})"
                        },
                        valueColor = when {
                            wake.isModelLoaded -> extended.statusComplete
                            wake.modelFilePresent -> MaterialTheme.colorScheme.secondary
                            else -> extended.statusAmber
                        },
                    )
                    KeyValueRow(
                        label = "Detection Available",
                        value = if (detectionAvailable) "YES (FOREGROUND ONLY)" else "UNAVAILABLE",
                        valueColor = if (detectionAvailable) extended.statusComplete else extended.statusOffline,
                    )
                    KeyValueRow(
                        label = "Foreground Wake Test",
                        value = if (wake.isListening) "ACTIVE" else "STOPPED",
                        valueColor = if (wake.isListening) MaterialTheme.colorScheme.primary else extended.statusOffline,
                    )
                    KeyValueRow(
                        label = "Background Wake Service",
                        value = uiState.backgroundSnapshot.serviceState.displayLabel,
                        valueColor = if (uiState.backgroundSnapshot.serviceState.isActive) {
                            extended.statusComplete
                        } else {
                            extended.statusOffline
                        },
                        showDivider = false,
                    )
                }
            }

            // Phase 10 Notification Intelligence honest status card
            item {
                val access = uiState.notificationAccessSnapshot
                val global = uiState.notificationGlobalSettings
                HudPanel(
                    accentBorder = access.accessGranted && global.masterEnabled,
                    modifier = Modifier.testTag("home_notification_intelligence_panel"),
                ) {
                    HudSectionHeader(
                        title = stringResource(R.string.notif_home_card_title),
                        trailingLabel = if (global.masterEnabled) "ACTIVE" else "OFF BY DEFAULT",
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    KeyValueRow(
                        label = "Notification Access",
                        value = access.status.displayLabel,
                        valueColor = when (access.status) {
                            NotificationAccessStatus.GRANTED_CONNECTED -> extended.statusComplete
                            NotificationAccessStatus.GRANTED_DISCONNECTED -> extended.statusAmber
                            NotificationAccessStatus.CHECK_UNAVAILABLE -> extended.statusAmber
                            NotificationAccessStatus.DENIED -> extended.statusOffline
                        },
                    )
                    KeyValueRow(
                        label = "Voice Auto-Announcements",
                        value = if (global.masterEnabled && global.autoAnnounceEnabled) {
                            "ENABLED (${global.lockScreenPolicy.displayLabel})"
                        } else {
                            "DISABLED"
                        },
                    )
                    KeyValueRow(
                        label = "Allowed Apps / History",
                        value = "${uiState.notificationAllowedAppsCount} apps • ${uiState.notificationHistoryCount} saved",
                        showDivider = false,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = onOpenNotificationHistory,
                            enabled = uiState.notificationIntelligenceAvailable,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.cyanStroke),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_notif_open_history_button"),
                        ) {
                            Text(
                                text = "History",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        androidx.compose.material3.OutlinedButton(
                            onClick = { onNavigate(JarvisDestination.SETTINGS) },
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, extended.panelStroke),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_notif_configure_button"),
                        ) {
                            Text(
                                text = "Configure",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Real navigation shortcuts to the remaining three modules
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HudSectionHeader(title = stringResource(R.string.home_shortcuts_title))

                    ShortcutCard(
                        icon = Icons.Outlined.Terminal,
                        title = stringResource(R.string.nav_commands),
                        subtitle = stringResource(R.string.home_shortcut_commands_sub),
                        badge = uiState.commandSummary.totalCommands.toString(),
                        onClick = { onNavigate(JarvisDestination.COMMANDS) },
                        modifier = Modifier.testTag("shortcut_commands_card"),
                    )
                    ShortcutCard(
                        icon = Icons.Outlined.History,
                        title = stringResource(R.string.nav_activity),
                        subtitle = stringResource(R.string.home_shortcut_activity_sub),
                        badge = uiState.activityLogCount.toString(),
                        onClick = { onNavigate(JarvisDestination.ACTIVITY) },
                        modifier = Modifier.testTag("shortcut_activity_card"),
                    )
                    ShortcutCard(
                        icon = Icons.Outlined.Settings,
                        title = stringResource(R.string.nav_settings),
                        subtitle = stringResource(R.string.home_shortcut_settings_sub),
                        badge = "LOCAL",
                        onClick = { onNavigate(JarvisDestination.SETTINGS) },
                        modifier = Modifier.testTag("shortcut_settings_card"),
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }

    if (uiState.showMicRationaleDialog) {
        BackgroundMicRationaleDialog(
            onRequestPermission = {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            onOpenAppSettings = viewModel::openAppSettings,
            onDismiss = viewModel::dismissMicRationaleDialog,
        )
    }

    if (uiState.showNotificationRationaleDialog) {
        BackgroundNotificationRationaleDialog(
            permanentlyDenied = uiState.notificationPermissionPermanentlyDenied,
            onRequestPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.onNotificationPermissionResult(granted = true, shouldShowRationale = false)
                }
            },
            onOpenNotificationSettings = viewModel::openNotificationSettings,
            onDismiss = viewModel::dismissNotificationRationaleDialog,
        )
    }
}

@Composable
private fun SubsystemMetricCard(
    item: SubsystemStatusItem,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    val accent = if (item.active) MaterialTheme.colorScheme.primary else extended.statusOffline

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(
            width = 1.dp,
            color = if (item.active) extended.cyanStroke else extended.panelStroke,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = item.label.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = item.value,
                style = MaterialTheme.typography.labelLarge,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.phaseTag != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = item.phaseTag,
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.textMuted,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ShortcutCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extended = JarvisThemeTokens.extended
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f),
        border = BorderStroke(1.dp, extended.panelStroke),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, extended.cyanStroke),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            StatusPill(
                label = badge,
                accentColor = MaterialTheme.colorScheme.secondary,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun RegistryStatTile(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.65f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                color = accent,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}


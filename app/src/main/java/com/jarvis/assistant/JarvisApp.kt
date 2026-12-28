package com.jarvis.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.jarvis.assistant.core.design.HudBackground
import com.jarvis.assistant.core.design.JarvisTheme
import com.jarvis.assistant.core.design.JarvisThemeTokens
import com.jarvis.assistant.navigation.JarvisDestination
import com.jarvis.assistant.navigation.JarvisNavHost
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun JarvisApp(
    navController: NavHostController = rememberNavController(),
    commandRepository: com.jarvis.assistant.domain.repository.CommandRepository? = null,
    foundationRepository: com.jarvis.assistant.data.FoundationRepository? = null,
    commandInterpreter: com.jarvis.assistant.domain.interpreter.CommandInterpreter? = null,
    executionHistoryRepository: com.jarvis.assistant.data.execution.ExecutionHistoryRepository? = null,
    deviceActionExecutor: com.jarvis.assistant.device.control.DeviceActionExecutor? = null,
    executionCoordinator: com.jarvis.assistant.device.control.CommandExecutionCoordinator? = null,
    speechRecognitionEngine: com.jarvis.assistant.speech.engine.SpeechRecognitionEngine? = null,
    wakeWordDetectionEngine: com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine? = null,
    backgroundAssistantRepository: com.jarvis.assistant.background.state.BackgroundAssistantRepository? = null,
    serviceController: com.jarvis.assistant.background.service.JarvisServiceController? = null,
    notificationPermissionChecker: com.jarvis.assistant.background.state.NotificationPermissionChecker? = null,
    microphonePermissionManager: com.jarvis.assistant.speech.permissions.MicrophonePermissionManager? = null,
    audioOutputCoordinator: com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator? = null,
    notificationAccessChecker: com.jarvis.assistant.notifications.access.NotificationAccessChecker? = null,
    notificationPreferencesRepository: com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository? = null,
    notificationHistoryRepository: com.jarvis.assistant.notifications.data.NotificationHistoryRepository? = null,
    installedAppResolver: com.jarvis.assistant.device.apps.InstalledAppResolver? = null,
    usageModeManager: com.jarvis.assistant.companion.mode.AssistantUsageModeManager? = null,
    audioRouteMonitor: com.jarvis.assistant.companion.audio.AudioRouteMonitor? = null,
    weatherRepository: com.jarvis.assistant.weather.WeatherRepository? = null,
    morningBriefingScheduler: com.jarvis.assistant.weather.MorningBriefingScheduler? = null,
    mediaSessionControlManager: com.jarvis.assistant.companion.media.MediaSessionControlManager? = null,
    farFieldSettingsRepository: com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository? = null,
    switchableSpeechModelManager: com.jarvis.assistant.speech.farfield.SwitchableSpeechModelManager<*>? = null,
    farFieldBenchmarkEngine: com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine? = null,
    morningBriefingOpenTrigger: kotlinx.coroutines.flow.StateFlow<Int>? = null,
    companionVoiceCommandHandler: com.jarvis.assistant.companion.voice.CompanionVoiceCommandHandler? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val needsContainer = commandRepository == null ||
        foundationRepository == null ||
        commandInterpreter == null ||
        executionHistoryRepository == null ||
        deviceActionExecutor == null ||
        executionCoordinator == null ||
        speechRecognitionEngine == null ||
        wakeWordDetectionEngine == null ||
        backgroundAssistantRepository == null ||
        serviceController == null ||
        notificationPermissionChecker == null ||
        microphonePermissionManager == null ||
        audioOutputCoordinator == null ||
        notificationAccessChecker == null ||
        notificationPreferencesRepository == null ||
        notificationHistoryRepository == null ||
        installedAppResolver == null ||
        usageModeManager == null ||
        audioRouteMonitor == null ||
        weatherRepository == null ||
        morningBriefingScheduler == null ||
        mediaSessionControlManager == null ||
        farFieldSettingsRepository == null ||
        switchableSpeechModelManager == null ||
        farFieldBenchmarkEngine == null ||
        morningBriefingOpenTrigger == null ||
        companionVoiceCommandHandler == null
    val resolvedContainer = if (needsContainer) {
        androidx.compose.runtime.remember(context) {
            com.jarvis.assistant.di.JarvisAppContainer.getInstance(context)
        }
    } else {
        null
    }
    val activeCommandRepository = commandRepository ?: resolvedContainer!!.commandRepository
    val activeFoundationRepository = foundationRepository ?: resolvedContainer!!.foundationRepository
    val activeCommandInterpreter = commandInterpreter ?: resolvedContainer!!.commandInterpreter
    val activeHistoryRepository = executionHistoryRepository ?: resolvedContainer!!.executionHistoryRepository
    val activeDeviceExecutor = deviceActionExecutor ?: resolvedContainer!!.deviceActionExecutor
    val activeExecutionCoordinator = executionCoordinator ?: resolvedContainer!!.executionCoordinator
    val activeSpeechEngine = speechRecognitionEngine ?: resolvedContainer!!.speechRecognitionEngine
    val activeWakeWordEngine = wakeWordDetectionEngine ?: resolvedContainer?.wakeWordDetectionEngine
    val activeBgRepository = backgroundAssistantRepository ?: resolvedContainer?.backgroundAssistantRepository
    val activeServiceController = serviceController ?: resolvedContainer?.serviceController
    val activeNotifChecker = notificationPermissionChecker ?: resolvedContainer?.notificationPermissionChecker
    val activeMicPermManager = microphonePermissionManager ?: resolvedContainer?.microphonePermissionManager
    val activeAudioOutputCoordinator = audioOutputCoordinator ?: resolvedContainer?.audioOutputCoordinator
    val activeNotifAccessChecker = notificationAccessChecker ?: resolvedContainer?.notificationAccessChecker
    val activeNotifPrefsRepo = notificationPreferencesRepository ?: resolvedContainer?.notificationPreferencesRepository
    val activeNotifHistoryRepo = notificationHistoryRepository ?: resolvedContainer?.notificationHistoryRepository
    val activeInstalledAppResolver = installedAppResolver ?: resolvedContainer?.installedAppResolver
    val activeUsageModeManager = usageModeManager ?: resolvedContainer?.usageModeManager
    val activeAudioRouteMonitor = audioRouteMonitor ?: resolvedContainer?.audioRouteMonitor
    val activeWeatherRepository = weatherRepository ?: resolvedContainer?.weatherRepository
    val activeMorningScheduler = morningBriefingScheduler ?: resolvedContainer?.morningBriefingScheduler
    val activeMediaControlManager = mediaSessionControlManager ?: resolvedContainer?.mediaSessionControlManager
    val activeFarFieldSettingsRepo = farFieldSettingsRepository ?: resolvedContainer?.farFieldSettingsRepository
    val activeSwitchableModelManager = switchableSpeechModelManager ?: resolvedContainer?.switchableSpeechModelManager
    val activeFarFieldBenchmarkEngine = farFieldBenchmarkEngine ?: resolvedContainer?.farFieldBenchmarkEngine
    val activeMorningTrigger = morningBriefingOpenTrigger ?: resolvedContainer?.morningBriefingOpenTrigger
    val activeCompanionVoiceHandler = companionVoiceCommandHandler ?: resolvedContainer?.companionVoiceCommandHandler

    JarvisTheme {
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = navBackStackEntry?.destination?.route ?: JarvisDestination.HOME.route

        if (activeCompanionVoiceHandler != null) {
            val pendingOpenLab by activeCompanionVoiceHandler.pendingOpenVoiceAccuracyLab.collectAsStateWithLifecycle()
            androidx.compose.runtime.LaunchedEffect(pendingOpenLab, currentRoute) {
                if (pendingOpenLab) {
                    if (currentRoute != com.jarvis.assistant.navigation.ROUTE_VOICE_ACCURACY_LAB) {
                        navController.navigate(com.jarvis.assistant.navigation.ROUTE_VOICE_ACCURACY_LAB) {
                            launchSingleTop = true
                        }
                    }
                    activeCompanionVoiceHandler.acknowledgeOpenVoiceAccuracyLabRequest()
                }
            }
        }

        val navigateToDestination: (JarvisDestination) -> Unit = { destination ->
            navController.navigate(destination.route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        HudBackground {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useNavigationRail = maxWidth >= 840.dp

                if (useNavigationRail) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing),
                    ) {
                        JarvisNavigationRail(
                            currentRoute = currentRoute,
                            onSelectDestination = navigateToDestination,
                        )
                        VerticalDivider(
                            thickness = 1.dp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                        )
                        JarvisNavHost(
                            navController = navController,
                            commandRepository = activeCommandRepository,
                            commandInterpreter = activeCommandInterpreter,
                            foundationRepository = activeFoundationRepository,
                            executionHistoryRepository = activeHistoryRepository,
                            deviceActionExecutor = activeDeviceExecutor,
                            executionCoordinator = activeExecutionCoordinator,
                            speechRecognitionEngine = activeSpeechEngine,
                            wakeWordDetectionEngine = activeWakeWordEngine,
                            backgroundAssistantRepository = activeBgRepository,
                            serviceController = activeServiceController,
                            notificationPermissionChecker = activeNotifChecker,
                            microphonePermissionManager = activeMicPermManager,
                            audioOutputCoordinator = activeAudioOutputCoordinator,
                            onNavigateToDestination = navigateToDestination,
                            notificationAccessChecker = activeNotifAccessChecker,
                            notificationPreferencesRepository = activeNotifPrefsRepo,
                            notificationHistoryRepository = activeNotifHistoryRepo,
                            installedAppResolver = activeInstalledAppResolver,
                            usageModeManager = activeUsageModeManager,
                            audioRouteMonitor = activeAudioRouteMonitor,
                            weatherRepository = activeWeatherRepository,
                            morningBriefingScheduler = activeMorningScheduler,
                            mediaSessionControlManager = activeMediaControlManager,
                            farFieldSettingsRepository = activeFarFieldSettingsRepo,
                            switchableSpeechModelManager = activeSwitchableModelManager,
                            farFieldBenchmarkEngine = activeFarFieldBenchmarkEngine,
                            morningBriefingOpenTrigger = activeMorningTrigger,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                    }
                } else {
                    Scaffold(
                        containerColor = Color.Transparent,
                        contentWindowInsets = WindowInsets.safeDrawing,
                        bottomBar = {
                            JarvisBottomNavigationBar(
                                currentRoute = currentRoute,
                                onSelectDestination = navigateToDestination,
                            )
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        ) {
                            JarvisNavHost(
                                navController = navController,
                                commandRepository = activeCommandRepository,
                                commandInterpreter = activeCommandInterpreter,
                                foundationRepository = activeFoundationRepository,
                                executionHistoryRepository = activeHistoryRepository,
                                deviceActionExecutor = activeDeviceExecutor,
                                executionCoordinator = activeExecutionCoordinator,
                                speechRecognitionEngine = activeSpeechEngine,
                                wakeWordDetectionEngine = activeWakeWordEngine,
                                backgroundAssistantRepository = activeBgRepository,
                                serviceController = activeServiceController,
                                notificationPermissionChecker = activeNotifChecker,
                                microphonePermissionManager = activeMicPermManager,
                                audioOutputCoordinator = activeAudioOutputCoordinator,
                                onNavigateToDestination = navigateToDestination,
                                notificationAccessChecker = activeNotifAccessChecker,
                                notificationPreferencesRepository = activeNotifPrefsRepo,
                                notificationHistoryRepository = activeNotifHistoryRepo,
                                installedAppResolver = activeInstalledAppResolver,
                                usageModeManager = activeUsageModeManager,
                                audioRouteMonitor = activeAudioRouteMonitor,
                                weatherRepository = activeWeatherRepository,
                                morningBriefingScheduler = activeMorningScheduler,
                                mediaSessionControlManager = activeMediaControlManager,
                                farFieldSettingsRepository = activeFarFieldSettingsRepo,
                                switchableSpeechModelManager = activeSwitchableModelManager,
                                farFieldBenchmarkEngine = activeFarFieldBenchmarkEngine,
                                morningBriefingOpenTrigger = activeMorningTrigger,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JarvisBottomNavigationBar(
    currentRoute: String,
    onSelectDestination: (JarvisDestination) -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)),
    ) {
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.26f),
        )
        NavigationBar(
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            windowInsets = WindowInsets.navigationBars,
            modifier = Modifier.testTag("bottom_navigation_bar"),
        ) {
            JarvisDestination.entries.forEach { destination ->
                val selected = currentRoute == destination.route
                val label = stringResource(destination.labelRes)
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelectDestination(destination) },
                    modifier = Modifier.testTag(destination.testTag),
                    icon = {
                        Icon(
                            imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                            contentDescription = stringResource(R.string.cd_nav_icon, label),
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    label = {
                        Text(
                            text = label.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        unselectedIconColor = extended.statusOffline,
                        unselectedTextColor = extended.statusOffline,
                    ),
                )
            }
        }
    }
}

@Composable
private fun JarvisNavigationRail(
    currentRoute: String,
    onSelectDestination: (JarvisDestination) -> Unit,
) {
    val extended = JarvisThemeTokens.extended
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        modifier = Modifier
            .fillMaxHeight()
            .testTag("side_navigation_rail"),
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        JarvisDestination.entries.forEach { destination ->
            val selected = currentRoute == destination.route
            val label = stringResource(destination.labelRes)
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectDestination(destination) },
                modifier = Modifier.testTag(destination.testTag),
                icon = {
                    Icon(
                        imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                        contentDescription = stringResource(R.string.cd_nav_icon, label),
                        modifier = Modifier.size(22.dp),
                    )
                },
                label = {
                    Text(
                        text = label.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    unselectedIconColor = extended.statusOffline,
                    unselectedTextColor = extended.statusOffline,
                ),
            )
        }
    }
}

package com.jarvis.assistant.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.data.FoundationRepository
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.SwitchableSpeechModelManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.ui.activity.ActivityScreen
import com.jarvis.assistant.ui.commands.CommandsScreen
import com.jarvis.assistant.ui.home.HomeScreen
import com.jarvis.assistant.ui.lab.VoiceAccuracyLabScreen
import com.jarvis.assistant.ui.notifications.NotificationHistoryScreen
import com.jarvis.assistant.ui.settings.SettingsScreen
import com.jarvis.assistant.weather.MorningBriefingScheduler
import com.jarvis.assistant.weather.WeatherRepository
import kotlinx.coroutines.flow.StateFlow

const val ROUTE_NOTIFICATION_HISTORY = "notification_history"
const val ROUTE_VOICE_ACCURACY_LAB = "voice_accuracy_lab"

@Composable
fun JarvisNavHost(
    navController: NavHostController,
    commandRepository: CommandRepository,
    commandInterpreter: CommandInterpreter,
    foundationRepository: FoundationRepository,
    executionHistoryRepository: ExecutionHistoryRepository,
    deviceActionExecutor: DeviceActionExecutor,
    executionCoordinator: CommandExecutionCoordinator,
    speechRecognitionEngine: com.jarvis.assistant.speech.engine.SpeechRecognitionEngine,
    wakeWordDetectionEngine: com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine? = null,
    backgroundAssistantRepository: BackgroundAssistantRepository? = null,
    serviceController: JarvisServiceController? = null,
    notificationPermissionChecker: NotificationPermissionChecker? = null,
    microphonePermissionManager: MicrophonePermissionManager? = null,
    audioOutputCoordinator: JarvisAudioOutputCoordinator? = null,
    onNavigateToDestination: (JarvisDestination) -> Unit,
    modifier: Modifier = Modifier,
    notificationAccessChecker: NotificationAccessChecker? = null,
    notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    notificationHistoryRepository: NotificationHistoryRepository? = null,
    installedAppResolver: InstalledAppResolver? = null,
    usageModeManager: AssistantUsageModeManager? = null,
    audioRouteMonitor: AudioRouteMonitor? = null,
    weatherRepository: WeatherRepository? = null,
    morningBriefingScheduler: MorningBriefingScheduler? = null,
    mediaSessionControlManager: MediaSessionControlManager? = null,
    farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    switchableSpeechModelManager: SwitchableSpeechModelManager<*>? = null,
    farFieldBenchmarkEngine: FarFieldBenchmarkEngine? = null,
    morningBriefingOpenTrigger: StateFlow<Int>? = null,
) {
    val openNotificationHistory: () -> Unit = {
        navController.navigate(ROUTE_NOTIFICATION_HISTORY) {
            launchSingleTop = true
        }
    }
    val openVoiceAccuracyLab: () -> Unit = {
        navController.navigate(ROUTE_VOICE_ACCURACY_LAB) {
            launchSingleTop = true
        }
    }

    NavHost(
        navController = navController,
        startDestination = JarvisDestination.HOME.route,
        modifier = modifier,
        enterTransition = {
            fadeIn(animationSpec = tween(220)) +
                slideInVertically(animationSpec = tween(220), initialOffsetY = { it / 28 })
        },
        exitTransition = {
            fadeOut(animationSpec = tween(160))
        },
        popEnterTransition = {
            fadeIn(animationSpec = tween(200))
        },
        popExitTransition = {
            fadeOut(animationSpec = tween(160))
        },
    ) {
        composable(JarvisDestination.HOME.route) {
            HomeScreen(
                onNavigate = onNavigateToDestination,
                commandRepository = commandRepository,
                foundationRepository = foundationRepository,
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
                onOpenNotificationHistory = openNotificationHistory,
                usageModeManager = usageModeManager,
                audioRouteMonitor = audioRouteMonitor,
                weatherRepository = weatherRepository,
                mediaSessionControlManager = mediaSessionControlManager,
                farFieldSettingsRepository = farFieldSettingsRepository,
                morningBriefingOpenTrigger = morningBriefingOpenTrigger,
                onOpenVoiceAccuracyLab = openVoiceAccuracyLab,
            )
        }
        composable(JarvisDestination.COMMANDS.route) {
            CommandsScreen(
                commandRepository = commandRepository,
                commandInterpreter = commandInterpreter,
                executionCoordinator = executionCoordinator,
                deviceActionExecutor = deviceActionExecutor,
                speechRecognitionEngine = speechRecognitionEngine,
                wakeWordDetectionEngine = wakeWordDetectionEngine,
            )
        }
        composable(JarvisDestination.ACTIVITY.route) {
            ActivityScreen(
                historyRepository = executionHistoryRepository,
            )
        }
        composable(JarvisDestination.SETTINGS.route) {
            SettingsScreen(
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
                onOpenNotificationHistory = openNotificationHistory,
                usageModeManager = usageModeManager,
                audioRouteMonitor = audioRouteMonitor,
                weatherRepository = weatherRepository,
                morningBriefingScheduler = morningBriefingScheduler,
                mediaSessionControlManager = mediaSessionControlManager,
                farFieldSettingsRepository = farFieldSettingsRepository,
                switchableSpeechModelManager = switchableSpeechModelManager,
                onOpenVoiceAccuracyLab = openVoiceAccuracyLab,
            )
        }
        composable(ROUTE_NOTIFICATION_HISTORY) {
            NotificationHistoryScreen(
                onBack = { navController.popBackStack() },
                historyRepository = notificationHistoryRepository,
                preferencesRepository = notificationPreferencesRepository,
                accessChecker = notificationAccessChecker,
            )
        }
        composable(ROUTE_VOICE_ACCURACY_LAB) {
            val labBenchmark = farFieldBenchmarkEngine ?: androidx.compose.runtime.remember(commandInterpreter) {
                FarFieldBenchmarkEngine(
                    com.jarvis.assistant.speech.integration.SpeechCommandBridge(commandInterpreter),
                )
            }
            VoiceAccuracyLabScreen(
                onBack = { navController.popBackStack() },
                speechRecognitionEngine = speechRecognitionEngine,
                farFieldBenchmarkEngine = labBenchmark,
                farFieldSettingsRepository = farFieldSettingsRepository,
                audioRouteMonitor = audioRouteMonitor,
                commandRepository = commandRepository,
                usageModeManager = usageModeManager,
            )
        }
    }
}

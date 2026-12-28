package com.jarvis.assistant.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.service.ServiceStartResult
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.ConversationState
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.audio.AudioRouteState
import com.jarvis.assistant.companion.media.ActiveMediaSnapshot
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.UsageModeSettings
import com.jarvis.assistant.data.FoundationRepository
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.device.accessibility.AccessibilityControlBridge
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.domain.model.AssistantState
import com.jarvis.assistant.domain.model.CommandSummary
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.speech.farfield.FarFieldSettings
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot
import com.jarvis.assistant.wakeword.model.WakeWordState
import com.jarvis.assistant.weather.MorningBriefingGenerator
import com.jarvis.assistant.weather.SavedLocationType
import com.jarvis.assistant.weather.WeatherRepository
import com.jarvis.assistant.weather.WeatherRepositoryState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private data class HomeOverlayState(
    val serviceStartError: String? = null,
    val showNotificationRationaleDialog: Boolean = false,
    val showMicRationaleDialog: Boolean = false,
    val notificationPermissionPermanentlyDenied: Boolean = false,
    val companionNotice: String? = null,
    val mediaTick: Int = 0,
    val highlightBriefing: Boolean = false,
)

class HomeViewModel(
    private val foundationRepository: FoundationRepository,
    private val commandRepository: CommandRepository,
    private val executionHistoryRepository: ExecutionHistoryRepository,
    private val deviceActionExecutor: DeviceActionExecutor,
    private val speechRecognitionEngine: SpeechRecognitionEngine,
    private val wakeWordDetectionEngine: WakeWordDetectionEngine? = null,
    private val backgroundAssistantRepository: BackgroundAssistantRepository? = null,
    private val serviceController: JarvisServiceController? = null,
    private val notificationPermissionChecker: NotificationPermissionChecker? = null,
    private val microphonePermissionManager: MicrophonePermissionManager? = null,
    private val notificationAccessChecker: NotificationAccessChecker? = null,
    private val notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    private val notificationHistoryRepository: NotificationHistoryRepository? = null,
    private val usageModeManager: AssistantUsageModeManager? = null,
    private val audioRouteMonitor: AudioRouteMonitor? = null,
    private val weatherRepository: WeatherRepository? = null,
    private val mediaSessionControlManager: MediaSessionControlManager? = null,
    private val farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    private val morningBriefingOpenTrigger: StateFlow<Int>? = null,
) : ViewModel() {

    private val initialTelemetry = foundationRepository.getDeviceTelemetry()
    private val initialAssistantState = foundationRepository.getAssistantState()
    private val capabilitiesRefreshTick = MutableStateFlow(0)
    private val overlayState = MutableStateFlow(HomeOverlayState())

    private val wakeWordFlow = wakeWordDetectionEngine?.snapshot
        ?: flowOf(WakeWordEngineSnapshot(state = WakeWordState.MODEL_FILE_MISSING))

    private val bgSnapshotFlow = backgroundAssistantRepository?.snapshot
        ?: flowOf(BackgroundAssistantSnapshot())

    private val bgSettingsFlow = backgroundAssistantRepository?.settings
        ?: flowOf(BackgroundAssistantSettings())

    private val baseFlow = combine(
        commandRepository.observeSummary(),
        executionHistoryRepository.observeCount(),
        AccessibilityControlBridge.state,
        speechRecognitionEngine.snapshot,
        capabilitiesRefreshTick,
    ) { summary, logCount, _, speechSnap, _ ->
        Triple(summary, logCount, speechSnap)
    }

    private val bgFlow = combine(
        bgSnapshotFlow,
        bgSettingsFlow,
        overlayState,
    ) { bgSnap, bgSettings, overlay ->
        Triple(bgSnap, bgSettings, overlay)
    }

    private val notifAccessFlow = notificationAccessChecker?.snapshot
        ?: flowOf(NotificationAccessSnapshot())
    private val notifGlobalFlow = notificationPreferencesRepository?.globalSettings
        ?: flowOf(NotificationGlobalSettings())
    private val notifRulesFlow = notificationPreferencesRepository?.appRules
        ?: flowOf(emptyMap())
    private val notifHistoryCountFlow = notificationHistoryRepository?.observeCount()
        ?: flowOf(0)

    private val notifFlow = combine(
        notifAccessFlow,
        notifGlobalFlow,
        notifRulesFlow,
        notifHistoryCountFlow,
    ) { access, global, rules, histCount ->
        val allowedApps = rules.values.count { it.processNotifications }
        Triple(access, global, allowedApps to histCount)
    }

    private val companionAvailable = usageModeManager != null ||
        audioRouteMonitor != null ||
        weatherRepository != null ||
        mediaSessionControlManager != null ||
        farFieldSettingsRepository != null

    private val usageModeSettingsFlow = usageModeManager?.settings ?: flowOf(UsageModeSettings())
    private val usageModePolicyFlow = usageModeManager?.policy
        ?: flowOf(AssistantUsageModeManager.computePolicy(UsageModeSettings(), false))
    private val audioRouteFlow = audioRouteMonitor?.state ?: flowOf(AudioRouteState())
    private val weatherStateFlow = weatherRepository?.state ?: flowOf(WeatherRepositoryState())
    private val farFieldSettingsFlow = farFieldSettingsRepository?.settings ?: flowOf(FarFieldSettings.STABLE_DEFAULT)

    private val companionBaseFlow = combine(
        usageModeSettingsFlow,
        usageModePolicyFlow,
        audioRouteFlow,
        weatherStateFlow,
        farFieldSettingsFlow,
    ) { modeSettings, modePolicy, route, weather, farField ->
        CompanionRawTuple(modeSettings, modePolicy, route, weather, farField)
    }

    private val companionFlow = combine(
        companionBaseFlow,
        overlayState,
        notifHistoryCountFlow,
    ) { raw, overlay, notifCount ->
        val mediaSnap = mediaSessionControlManager?.inspectActiveMedia() ?: ActiveMediaSnapshot(
            hasNotificationAccess = false,
            hasActiveSession = false,
            isPlaying = false,
            statusMessage = "Media controls unavailable.",
        )
        val reminderType = raw.weather.reminderSettings.locationType
        val targetType = when {
            raw.weather.locations.containsKey(reminderType) -> reminderType
            raw.weather.locations.containsKey(SavedLocationType.HOME) -> SavedLocationType.HOME
            else -> SavedLocationType.UNIVERSITY
        }
        val targetLoc = raw.weather.locations[targetType]
        val briefing = if (raw.weather.locations.isNotEmpty() || overlay.highlightBriefing) {
            MorningBriefingGenerator.build(
                weatherResult = raw.weather.forecasts[targetType],
                locationType = targetType,
                savedLocation = targetLoc,
                unreadNotificationCount = notifCount,
                notificationSummaryText = if (notifCount > 0) "$notifCount recent notifications saved." else "",
                activeModeLabel = raw.modeSettings.activeMode.shortLabel,
            )
        } else {
            null
        }
        CompanionHomeUiState(
            available = companionAvailable,
            usageModeSettings = raw.modeSettings,
            spokenOutputPolicy = raw.modePolicy,
            audioRouteState = raw.route,
            farFieldSettings = raw.farField,
            activeMediaSnapshot = mediaSnap,
            weatherState = raw.weather,
            morningBriefing = briefing,
            highlightBriefingCard = overlay.highlightBriefing,
            statusNotice = overlay.companionNotice,
        )
    }

    val uiState: StateFlow<HomeUiState> = combine(
        baseFlow,
        wakeWordFlow,
        bgFlow,
        notifFlow,
        companionFlow,
    ) { (summary, logCount, speechSnap), wakeSnap, (bgSnap, bgSettings, overlay), (notifAccess, notifGlobal, notifCounts), companionUi ->
        val caps = deviceActionExecutor.getCapabilities()
        val notifGranted = notificationPermissionChecker?.isGranted() ?: bgSnap.notificationPermissionGranted
        val micGranted = microphonePermissionManager?.isGranted()
            ?: (speechSnap.permissionStatus == com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus.GRANTED)
        val mergedBgSnap = bgSnap.copy(
            notificationPermissionGranted = notifGranted,
            microphonePermissionGranted = micGranted,
            wakeModelAvailable = bgSnap.wakeModelAvailable || wakeSnap.modelFilePresent,
            voskModelAvailable = bgSnap.voskModelAvailable || speechSnap.modelAssetsPresent,
            wakeModelLoaded = bgSnap.wakeModelLoaded || wakeSnap.isModelLoaded,
            voskModelLoaded = bgSnap.voskModelLoaded || speechSnap.isModelLoaded,
        )
        val effectiveAssistantState = when (mergedBgSnap.conversationState) {
            ConversationState.WAKE_WORD_STANDBY,
            ConversationState.CONVERSATION_ACTIVE,
            ConversationState.RETURNING_TO_STANDBY,
            -> AssistantState.READY
            ConversationState.INITIAL_GREETING,
            ConversationState.SPEAKING_RESPONSE,
            -> AssistantState.EXECUTING
            ConversationState.LISTENING_FOR_COMMAND -> AssistantState.LISTENING
            ConversationState.PROCESSING_COMMAND -> AssistantState.PROCESSING
            ConversationState.SERVICE_STOPPED -> when (mergedBgSnap.serviceState) {
                AssistantServiceState.STANDBY_LISTENING,
                AssistantServiceState.STARTING,
                AssistantServiceState.LOADING_MODELS,
                AssistantServiceState.STARTING_WAKE_DETECTION,
                AssistantServiceState.RETURNING_TO_STANDBY,
                -> AssistantState.READY
                AssistantServiceState.WAKE_DETECTED,
                AssistantServiceState.COMMAND_LISTENING,
                -> AssistantState.LISTENING
                AssistantServiceState.COMMAND_PROCESSING,
                AssistantServiceState.AWAITING_CONFIRMATION,
                -> AssistantState.PROCESSING
                AssistantServiceState.COMMAND_EXECUTING -> AssistantState.EXECUTING
                AssistantServiceState.ERROR -> AssistantState.ERROR
                else -> initialAssistantState
            }
        }
        HomeUiState(
            assistantState = effectiveAssistantState,
            subsystemStatuses = foundationRepository.getSubsystemStatuses(
                commandSummary = summary,
                deviceControlReady = caps.deviceControlReady,
                accessibilityStateLabel = when (caps.accessibilityState) {
                    AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED -> "READY"
                    AccessibilityServiceState.SERVICE_ENABLED_BUT_DISCONNECTED -> "DISCONNECTED"
                    AccessibilityServiceState.SERVICE_DISABLED -> "DISABLED"
                },
                voiceEngineLoaded = mergedBgSnap.voskModelLoaded,
                voiceEngineLabel = if (mergedBgSnap.voskModelLoaded) "LOADED" else speechSnap.engineState.displayLabel,
                wakeWordLoaded = mergedBgSnap.wakeModelLoaded,
                wakeWordLabel = if (mergedBgSnap.serviceState.isActive) {
                    mergedBgSnap.serviceState.displayLabel
                } else {
                    wakeSnap.modelStatusLabel
                },
            ),
            telemetry = initialTelemetry,
            commandSummary = summary,
            capabilities = caps,
            speechSnapshot = speechSnap,
            wakeWordSnapshot = wakeSnap,
            backgroundSnapshot = mergedBgSnap,
            backgroundSettings = bgSettings,
            backgroundAvailable = serviceController != null,
            serviceStartError = overlay.serviceStartError ?: mergedBgSnap.lastErrorMessage,
            showNotificationRationaleDialog = overlay.showNotificationRationaleDialog,
            showMicRationaleDialog = overlay.showMicRationaleDialog,
            notificationPermissionPermanentlyDenied = overlay.notificationPermissionPermanentlyDenied,
            activityLogCount = logCount,
            voiceEngineConfigured = true,
            backgroundWakeWordConfigured = serviceController != null,
            notificationIntelligenceAvailable = notificationPreferencesRepository != null || notificationAccessChecker != null,
            notificationAccessSnapshot = notifAccess,
            notificationGlobalSettings = notifGlobal,
            notificationAllowedAppsCount = notifCounts.first,
            notificationHistoryCount = notifCounts.second,
            companion = companionUi,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(
            assistantState = initialAssistantState,
            subsystemStatuses = foundationRepository.getSubsystemStatuses(CommandSummary()),
            telemetry = initialTelemetry,
            commandSummary = CommandSummary(),
            capabilities = ControlCapabilitiesSnapshot(),
            speechSnapshot = speechRecognitionEngine.snapshot.value,
            wakeWordSnapshot = wakeWordDetectionEngine?.snapshot?.value
                ?: WakeWordEngineSnapshot(state = WakeWordState.MODEL_FILE_MISSING),
            backgroundSnapshot = backgroundAssistantRepository?.currentSnapshot() ?: BackgroundAssistantSnapshot(),
            backgroundSettings = backgroundAssistantRepository?.currentSettings() ?: BackgroundAssistantSettings(),
            backgroundAvailable = serviceController != null,
            activityLogCount = 0,
            voiceEngineConfigured = true,
            backgroundWakeWordConfigured = serviceController != null,
            notificationIntelligenceAvailable = notificationPreferencesRepository != null || notificationAccessChecker != null,
            notificationAccessSnapshot = notificationAccessChecker?.snapshot?.value ?: NotificationAccessSnapshot(),
            notificationGlobalSettings = notificationPreferencesRepository?.currentGlobalSettings()
                ?: NotificationGlobalSettings(),
            companion = CompanionHomeUiState(available = companionAvailable),
        ),
    )

    init {
        viewModelScope.launch {
            commandRepository.ensureSeeded()
        }
        notificationHistoryRepository?.let { repo ->
            viewModelScope.launch {
                try {
                    repo.enforceRetentionAndCap()
                } catch (_: Throwable) {
                    // Safe non-fatal startup maintenance
                }
            }
        }
        morningBriefingOpenTrigger?.let { trigger ->
            viewModelScope.launch {
                var lastSeen = trigger.value
                if (lastSeen > 0) {
                    onOpenedFromMorningBriefingReminder()
                }
                trigger.collect { value ->
                    if (value > lastSeen) {
                        lastSeen = value
                        onOpenedFromMorningBriefingReminder()
                    }
                }
            }
        }
        refreshCapabilities()
    }

    private fun onOpenedFromMorningBriefingReminder() {
        overlayState.update { it.copy(highlightBriefing = true) }
        refreshWeather()
    }

    fun refreshCapabilities() {
        deviceActionExecutor.refreshCapabilities()
        speechRecognitionEngine.refreshPermissionStatus()
        wakeWordDetectionEngine?.refreshStatus()
        notificationAccessChecker?.refresh()
        audioRouteMonitor?.refresh()
        backgroundAssistantRepository?.updateSnapshot { snap ->
            snap.copy(
                notificationPermissionGranted = notificationPermissionChecker?.isGranted() ?: snap.notificationPermissionGranted,
                microphonePermissionGranted = microphonePermissionManager?.isGranted() ?: snap.microphonePermissionGranted,
            )
        }
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1) }
        capabilitiesRefreshTick.value += 1
    }

    fun selectUsageMode(mode: AssistantUsageMode) {
        val manager = usageModeManager ?: return
        manager.selectMode(mode)
        overlayState.update { it.copy(companionNotice = "${mode.displayName} active") }
    }

    fun toggleDiscreetPause() {
        val manager = usageModeManager ?: return
        val current = manager.currentSettings().activeMode
        if (current == AssistantUsageMode.DISCREET) {
            val restored = manager.exitDiscreetMode()
            overlayState.update { it.copy(companionNotice = "Exited Discreet Mode -> ${restored.activeMode.shortLabel}") }
            if (serviceController != null) {
                onStartBackgroundAssistantClicked()
            }
        } else {
            manager.selectMode(AssistantUsageMode.DISCREET)
            overlayState.update { it.copy(companionNotice = "Discreet Mode enabled — listening paused & audio muted") }
        }
    }

    fun refreshWeather() {
        val repo = weatherRepository ?: return
        viewModelScope.launch {
            val locs = repo.current().locations
            if (locs.containsKey(SavedLocationType.HOME)) {
                repo.getWeather(SavedLocationType.HOME, forceNetwork = true)
            }
            if (locs.containsKey(SavedLocationType.UNIVERSITY)) {
                repo.getWeather(SavedLocationType.UNIVERSITY, forceNetwork = true)
            }
        }
    }

    fun refreshMediaAndRoute() {
        audioRouteMonitor?.refresh()
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1, companionNotice = null) }
    }

    fun mediaPlay() {
        val mgr = mediaSessionControlManager ?: return
        val outcome = mgr.playMusic()
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1, companionNotice = outcome.spokenFeedback) }
    }

    fun mediaPause() {
        val mgr = mediaSessionControlManager ?: return
        val outcome = mgr.pauseMusic()
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1, companionNotice = outcome.spokenFeedback) }
    }

    fun mediaNext() {
        val mgr = mediaSessionControlManager ?: return
        val outcome = mgr.nextTrack()
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1, companionNotice = outcome.spokenFeedback) }
    }

    fun mediaPrevious() {
        val mgr = mediaSessionControlManager ?: return
        val outcome = mgr.previousTrack()
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1, companionNotice = outcome.spokenFeedback) }
    }

    fun mediaVolumeUp() {
        val mgr = mediaSessionControlManager ?: return
        val outcome = mgr.volumeUp()
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1, companionNotice = outcome.spokenFeedback) }
    }

    fun mediaVolumeDown() {
        val mgr = mediaSessionControlManager ?: return
        val outcome = mgr.volumeDown()
        overlayState.update { it.copy(mediaTick = it.mediaTick + 1, companionNotice = outcome.spokenFeedback) }
    }

    fun onStartBackgroundAssistantClicked() {
        val controller = serviceController ?: return
        overlayState.update { it.copy(serviceStartError = null) }

        val micGranted = microphonePermissionManager?.isGranted() ?: true
        if (!micGranted) {
            overlayState.update { it.copy(showMicRationaleDialog = true) }
            return
        }

        val notifGranted = notificationPermissionChecker?.isGranted() ?: true
        if (!notifGranted) {
            overlayState.update { it.copy(showNotificationRationaleDialog = true) }
            return
        }

        attemptStartService(controller)
    }

    fun onStopBackgroundAssistantClicked() {
        overlayState.update { it.copy(serviceStartError = null) }
        serviceController?.requestStop()
    }

    fun onStandByClicked() {
        overlayState.update { it.copy(serviceStartError = null) }
        serviceController?.requestStandBy()
    }

    fun dismissMicRationaleDialog() {
        overlayState.update { it.copy(showMicRationaleDialog = false) }
    }

    fun dismissNotificationRationaleDialog() {
        overlayState.update { it.copy(showNotificationRationaleDialog = false) }
    }

    fun onMicPermissionResult(granted: Boolean, shouldShowRationale: Boolean) {
        overlayState.update { it.copy(showMicRationaleDialog = false) }
        if (!granted) {
            microphonePermissionManager?.recordDenial(shouldShowRationale)
            overlayState.update {
                it.copy(
                    serviceStartError = "Microphone permission is required before starting background listening.",
                )
            }
            refreshCapabilities()
            return
        }
        refreshCapabilities()
        val notifGranted = notificationPermissionChecker?.isGranted() ?: true
        if (!notifGranted) {
            overlayState.update { it.copy(showNotificationRationaleDialog = true) }
            return
        }
        serviceController?.let { attemptStartService(it) }
    }

    fun onNotificationPermissionResult(granted: Boolean, shouldShowRationale: Boolean) {
        overlayState.update {
            it.copy(
                showNotificationRationaleDialog = false,
                notificationPermissionPermanentlyDenied = !granted && !shouldShowRationale,
            )
        }
        if (!granted) {
            overlayState.update {
                it.copy(
                    serviceStartError = "Notification permission is required so JARVIS can display a persistent indicator while listening.",
                )
            }
            refreshCapabilities()
            return
        }
        refreshCapabilities()
        serviceController?.let { attemptStartService(it) }
    }

    fun openNotificationSettings() {
        overlayState.update { it.copy(showNotificationRationaleDialog = false) }
        serviceController?.openAppNotificationSettings()
    }

    fun openAppSettings() {
        overlayState.update { it.copy(showMicRationaleDialog = false) }
        serviceController?.openAppDetailsSettings()
    }

    private fun attemptStartService(controller: JarvisServiceController) {
        when (val result = controller.requestStartFromForeground()) {
            ServiceStartResult.Started -> {
                overlayState.update { it.copy(serviceStartError = null) }
            }
            is ServiceStartResult.Rejected -> {
                overlayState.update {
                    it.copy(
                        serviceStartError = result.reason,
                        showNotificationRationaleDialog = result.requiresNotificationPermission,
                        showMicRationaleDialog = result.requiresMicPermission,
                    )
                }
            }
        }
    }

    companion object {
        fun factory(
            foundationRepository: FoundationRepository,
            commandRepository: CommandRepository,
            executionHistoryRepository: ExecutionHistoryRepository,
            deviceActionExecutor: DeviceActionExecutor,
            speechRecognitionEngine: SpeechRecognitionEngine,
            wakeWordDetectionEngine: WakeWordDetectionEngine? = null,
            backgroundAssistantRepository: BackgroundAssistantRepository? = null,
            serviceController: JarvisServiceController? = null,
            notificationPermissionChecker: NotificationPermissionChecker? = null,
            microphonePermissionManager: MicrophonePermissionManager? = null,
            notificationAccessChecker: NotificationAccessChecker? = null,
            notificationPreferencesRepository: NotificationPreferencesRepository? = null,
            notificationHistoryRepository: NotificationHistoryRepository? = null,
            usageModeManager: AssistantUsageModeManager? = null,
            audioRouteMonitor: AudioRouteMonitor? = null,
            weatherRepository: WeatherRepository? = null,
            mediaSessionControlManager: MediaSessionControlManager? = null,
            farFieldSettingsRepository: FarFieldSettingsRepository? = null,
            morningBriefingOpenTrigger: StateFlow<Int>? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return HomeViewModel(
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
                ) as T
            }
        }
    }
}

private data class CompanionRawTuple(
    val modeSettings: UsageModeSettings,
    val modePolicy: com.jarvis.assistant.companion.mode.SpokenOutputPolicy,
    val route: AudioRouteState,
    val weather: WeatherRepositoryState,
    val farField: FarFieldSettings,
)

package com.jarvis.assistant.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.ConversationTimeoutOption
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.ActiveMediaSnapshot
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.UsageModeSettings
import com.jarvis.assistant.data.FoundationRepository
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.model.AppNotificationConfigItem
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.LockScreenPrivacyPolicy
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.notifications.model.NotificationRetentionOption
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.speech.farfield.AudioInputSourceOption
import com.jarvis.assistant.speech.farfield.FarFieldSettings
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.HeadsetMicPreference
import com.jarvis.assistant.speech.farfield.ModelSwitchResult
import com.jarvis.assistant.speech.farfield.SpeechModelTier
import com.jarvis.assistant.speech.farfield.SwitchableSpeechModelManager
import com.jarvis.assistant.speech.farfield.VoiceRecognitionProfile
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceResponseSnapshot
import com.jarvis.assistant.speech.response.VoiceResponseTemplate
import com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot
import com.jarvis.assistant.wakeword.model.WakeWordState
import com.jarvis.assistant.weather.GeocodingCandidate
import com.jarvis.assistant.weather.GeocodingSearchResult
import com.jarvis.assistant.weather.MorningBriefingScheduler
import com.jarvis.assistant.weather.SavedLocationType
import com.jarvis.assistant.weather.WeatherFetchResult
import com.jarvis.assistant.weather.WeatherRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(
    private val deviceActionExecutor: DeviceActionExecutor,
    private val wakeWordDetectionEngine: WakeWordDetectionEngine? = null,
    private val backgroundAssistantRepository: BackgroundAssistantRepository? = null,
    private val serviceController: JarvisServiceController? = null,
    private val notificationPermissionChecker: NotificationPermissionChecker? = null,
    private val microphonePermissionManager: MicrophonePermissionManager? = null,
    private val audioOutputCoordinator: JarvisAudioOutputCoordinator? = null,
    repository: FoundationRepository = FoundationRepository(),
    private val notificationAccessChecker: NotificationAccessChecker? = null,
    private val notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    private val notificationHistoryRepository: NotificationHistoryRepository? = null,
    private val installedAppResolver: InstalledAppResolver? = null,
    private val usageModeManager: AssistantUsageModeManager? = null,
    private val audioRouteMonitor: AudioRouteMonitor? = null,
    private val weatherRepository: WeatherRepository? = null,
    private val morningBriefingScheduler: MorningBriefingScheduler? = null,
    private val mediaSessionControlManager: MediaSessionControlManager? = null,
    private val farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    private val switchableSpeechModelManager: SwitchableSpeechModelManager<*>? = null,
) : ViewModel() {

    private val installedAppsFlow = MutableStateFlow<List<InstalledAppModel>>(emptyList())

    private val companionAvailable = usageModeManager != null ||
        audioRouteMonitor != null ||
        weatherRepository != null ||
        mediaSessionControlManager != null

    private val farFieldAvailable = farFieldSettingsRepository != null ||
        switchableSpeechModelManager != null

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            voiceFeaturePreviews = repository.getVoiceFeaturePreviews(),
            permissionOverview = repository.getPermissionOverview(),
            themeSwatches = repository.getThemeSwatches(),
            capabilities = deviceActionExecutor.getCapabilities(),
            wakeWordSnapshot = wakeWordDetectionEngine?.snapshot?.value
                ?: WakeWordEngineSnapshot(state = WakeWordState.MODEL_FILE_MISSING),
            wakeWordAvailable = wakeWordDetectionEngine != null,
            backgroundSnapshot = (backgroundAssistantRepository?.currentSnapshot() ?: BackgroundAssistantSnapshot()).copy(
                notificationPermissionGranted = notificationPermissionChecker?.isGranted() ?: false,
                microphonePermissionGranted = microphonePermissionManager?.isGranted() ?: false,
            ),
            backgroundSettings = backgroundAssistantRepository?.currentSettings() ?: BackgroundAssistantSettings(),
            backgroundAvailable = backgroundAssistantRepository != null || serviceController != null,
            voiceResponseSnapshot = audioOutputCoordinator?.snapshot?.value ?: VoiceResponseSnapshot(),
            voiceConfiguration = audioOutputCoordinator?.configuration?.value ?: VoiceConfiguration(),
            voiceAudioAvailable = audioOutputCoordinator != null,
            notificationIntelligenceAvailable = notificationPreferencesRepository != null || notificationAccessChecker != null,
            notificationAccessSnapshot = notificationAccessChecker?.snapshot?.value ?: NotificationAccessSnapshot(),
            notificationGlobalSettings = notificationPreferencesRepository?.currentGlobalSettings()
                ?: NotificationGlobalSettings(),
            companion = CompanionSettingsUiState(
                available = companionAvailable,
                usageModeSettings = usageModeManager?.currentSettings() ?: UsageModeSettings(),
                spokenOutputPolicy = usageModeManager?.currentPolicy()
                    ?: AssistantUsageModeManager.computePolicy(UsageModeSettings(), false),
                audioRouteState = audioRouteMonitor?.currentState() ?: com.jarvis.assistant.companion.audio.AudioRouteState(),
                activeMediaSnapshot = mediaSessionControlManager?.inspectActiveMedia() ?: ActiveMediaSnapshot(
                    hasNotificationAccess = false,
                    hasActiveSession = false,
                    isPlaying = false,
                    statusMessage = "Media controls require Notification Access.",
                ),
                weatherState = weatherRepository?.current() ?: com.jarvis.assistant.weather.WeatherRepositoryState(),
            ),
            farField = FarFieldSettingsUiState(
                available = farFieldAvailable,
                settings = farFieldSettingsRepository?.current() ?: FarFieldSettings.STABLE_DEFAULT,
                availableModels = switchableSpeechModelManager?.discoverAvailableModels().orEmpty(),
            ),
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        usageModeManager?.let { mgr ->
            viewModelScope.launch {
                combine(mgr.settings, mgr.policy) { modeCfg, policy ->
                    modeCfg to policy
                }.collect { (modeCfg, policy) ->
                    _uiState.update { state ->
                        state.copy(
                            companion = state.companion.copy(
                                usageModeSettings = modeCfg,
                                spokenOutputPolicy = policy,
                            ),
                        )
                    }
                }
            }
        }
        audioRouteMonitor?.let { monitor ->
            viewModelScope.launch {
                monitor.state.collect { route ->
                    _uiState.update { state ->
                        state.copy(companion = state.companion.copy(audioRouteState = route))
                    }
                }
            }
        }
        weatherRepository?.let { repo ->
            viewModelScope.launch {
                repo.state.collect { wState ->
                    _uiState.update { state ->
                        state.copy(companion = state.companion.copy(weatherState = wState))
                    }
                }
            }
        }
        farFieldSettingsRepository?.let { repo ->
            viewModelScope.launch {
                repo.settings.collect { cfg ->
                    _uiState.update { state ->
                        state.copy(
                            farField = state.farField.copy(
                                settings = cfg,
                                availableModels = switchableSpeechModelManager?.discoverAvailableModels().orEmpty(),
                            ),
                        )
                    }
                }
            }
        }
        wakeWordDetectionEngine?.let { engine ->
            viewModelScope.launch {
                engine.snapshot.collect { snap ->
                    _uiState.update { it.copy(wakeWordSnapshot = snap) }
                }
            }
        }
        backgroundAssistantRepository?.let { bgRepo ->
            viewModelScope.launch {
                bgRepo.snapshot.collect { snap ->
                    _uiState.update { state ->
                        state.copy(
                            backgroundSnapshot = snap.copy(
                                notificationPermissionGranted = notificationPermissionChecker?.isGranted()
                                    ?: snap.notificationPermissionGranted,
                                microphonePermissionGranted = microphonePermissionManager?.isGranted()
                                    ?: snap.microphonePermissionGranted,
                            ),
                        )
                    }
                }
            }
            viewModelScope.launch {
                bgRepo.settings.collect { settings ->
                    _uiState.update { it.copy(backgroundSettings = settings) }
                }
            }
        }
        audioOutputCoordinator?.let { audioCoord ->
            viewModelScope.launch {
                audioCoord.snapshot.collect { snap ->
                    _uiState.update { it.copy(voiceResponseSnapshot = snap) }
                }
            }
            viewModelScope.launch {
                audioCoord.configuration.collect { cfg ->
                    _uiState.update { it.copy(voiceConfiguration = cfg) }
                }
            }
        }
        notificationAccessChecker?.let { checker ->
            viewModelScope.launch {
                checker.snapshot.collect { snap ->
                    _uiState.update { it.copy(notificationAccessSnapshot = snap) }
                }
            }
        }
        if (notificationPreferencesRepository != null || notificationHistoryRepository != null || installedAppResolver != null) {
            refreshInstalledAppsCatalog()
            val globalFlow = notificationPreferencesRepository?.globalSettings ?: flowOf(NotificationGlobalSettings())
            val rulesFlow = notificationPreferencesRepository?.appRules ?: flowOf(emptyMap())
            val storedPkgsFlow = notificationHistoryRepository?.observePackagesWithStoredContent() ?: flowOf(emptySet())
            val countFlow = notificationHistoryRepository?.observeCount() ?: flowOf(0)
            viewModelScope.launch {
                combine(
                    installedAppsFlow,
                    globalFlow,
                    rulesFlow,
                    storedPkgsFlow,
                    countFlow,
                ) { apps, global, rules, storedPkgs, historyCount ->
                    val mergedItems = buildAppNotificationItems(apps, rules, storedPkgs)
                    Triple(global, mergedItems, historyCount)
                }.collect { (global, mergedItems, historyCount) ->
                    _uiState.update { state ->
                        state.copy(
                            notificationGlobalSettings = global,
                            notificationAppItems = mergedItems,
                            notificationHistoryCount = historyCount,
                        )
                    }
                }
            }
        }
    }

    private fun refreshInstalledAppsCatalog() {
        val resolver = installedAppResolver ?: return
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                resolver.listLaunchableApps()
            }
            installedAppsFlow.value = apps
        }
    }

    private fun buildAppNotificationItems(
        installedApps: List<InstalledAppModel>,
        rules: Map<String, AppNotificationRule>,
        storedContentPackages: Set<String>,
    ): List<AppNotificationConfigItem> {
        val byPkg = linkedMapOf<String, AppNotificationConfigItem>()
        installedApps.forEach { app ->
            val pkg = app.packageName
            if (notificationPreferencesRepository?.isSelfPackage(pkg) == true) return@forEach
            val rule = rules[pkg] ?: AppNotificationRule(packageName = pkg, appLabel = app.label)
            byPkg[pkg] = AppNotificationConfigItem(
                packageName = pkg,
                appLabel = app.label.ifBlank { pkg },
                normalizedLabel = app.normalizedLabel,
                rule = rule,
                hasStoredEncryptedContent = storedContentPackages.contains(pkg),
            )
        }
        rules.values.forEach { rule ->
            val pkg = rule.packageName
            if (notificationPreferencesRepository?.isSelfPackage(pkg) == true) return@forEach
            if (!byPkg.containsKey(pkg)) {
                byPkg[pkg] = AppNotificationConfigItem(
                    packageName = pkg,
                    appLabel = rule.appLabel.ifBlank { pkg },
                    normalizedLabel = rule.appLabel.lowercase(),
                    rule = rule,
                    hasStoredEncryptedContent = storedContentPackages.contains(pkg),
                )
            }
        }
        return byPkg.values.sortedWith(
            compareByDescending<AppNotificationConfigItem> { it.rule.processNotifications }
                .thenBy { it.appLabel.lowercase() },
        )
    }

    fun togglePermissionsExpanded() {
        _uiState.update { it.copy(permissionsExpanded = !it.permissionsExpanded) }
    }

    fun refreshControlStatus() {
        val refreshed = deviceActionExecutor.refreshCapabilities()
        wakeWordDetectionEngine?.refreshStatus()
        val notifAccessSnap = notificationAccessChecker?.refresh() ?: _uiState.value.notificationAccessSnapshot
        audioRouteMonitor?.refresh()
        refreshInstalledAppsCatalog()
        val notifGranted = notificationPermissionChecker?.isGranted()
            ?: _uiState.value.backgroundSnapshot.notificationPermissionGranted
        val micGranted = microphonePermissionManager?.isGranted()
            ?: _uiState.value.backgroundSnapshot.microphonePermissionGranted
        backgroundAssistantRepository?.updateSnapshot {
            it.copy(
                notificationPermissionGranted = notifGranted,
                microphonePermissionGranted = micGranted,
            )
        }
        val mediaSnap = mediaSessionControlManager?.inspectActiveMedia()
            ?: _uiState.value.companion.activeMediaSnapshot
        _uiState.update {
            it.copy(
                capabilities = refreshed,
                notificationAccessSnapshot = notifAccessSnap,
                backgroundSnapshot = it.backgroundSnapshot.copy(
                    notificationPermissionGranted = notifGranted,
                    microphonePermissionGranted = micGranted,
                ),
                companion = it.companion.copy(activeMediaSnapshot = mediaSnap),
            )
        }
    }

    fun openConsentDialog() {
        _uiState.update { it.copy(showConsentDialog = true, settingsLaunchError = null) }
    }

    fun dismissConsentDialog() {
        _uiState.update { it.copy(showConsentDialog = false) }
    }

    fun reportSettingsLaunchResult(opened: Boolean) {
        _uiState.update {
            it.copy(
                showConsentDialog = false,
                settingsLaunchError = if (opened) null else "Unable to open Android Accessibility Settings on this device.",
            )
        }
    }

    fun updateWakeWordThreshold(threshold: Float) {
        wakeWordDetectionEngine?.updateThreshold(threshold)
    }

    fun updateWakeWordDebounceMs(debounceMs: Long) {
        wakeWordDetectionEngine?.updateDebounceMs(debounceMs)
    }

    fun resetWakeWordDefaults() {
        wakeWordDetectionEngine?.resetConfigurationDefaults()
    }

    fun unloadWakeWordModel() {
        wakeWordDetectionEngine?.unloadModel()
    }

    fun setContinueListeningWithScreenOff(enabled: Boolean) {
        backgroundAssistantRepository?.setContinueListeningWithScreenOff(enabled)
    }

    fun setStopOnCriticalBattery(enabled: Boolean) {
        backgroundAssistantRepository?.setStopOnCriticalBattery(enabled)
    }

    fun setConversationTimeout(option: ConversationTimeoutOption) {
        backgroundAssistantRepository?.setConversationTimeout(option)
    }

    fun standByBackgroundAssistant() {
        serviceController?.requestStandBy()
    }

    fun stopBackgroundAssistant() {
        serviceController?.requestStop()
    }

    fun openNotificationSettings() {
        serviceController?.openAppNotificationSettings()
    }

    fun openAppDetailsSettings() {
        serviceController?.openAppDetailsSettings()
    }

    fun refreshVoiceAudioStatus() {
        val audioCoord = audioOutputCoordinator ?: return
        viewModelScope.launch {
            audioCoord.refreshGreetingAndVoices()
        }
    }

    fun playOriginalGreetingTest() {
        val audioCoord = audioOutputCoordinator ?: return
        viewModelScope.launch {
            audioCoord.playOriginalGreeting(priority = PlaybackPriority.PREVIEW)
        }
    }

    fun testOfflineTtsPreview() {
        val audioCoord = audioOutputCoordinator ?: return
        viewModelScope.launch {
            audioCoord.speakTextAndWait(
                text = VoiceResponseTemplate.TEST_TTS_PREVIEW,
                priority = PlaybackPriority.PREVIEW,
            )
        }
    }

    fun testCommandSuccessResponse() {
        val audioCoord = audioOutputCoordinator ?: return
        viewModelScope.launch {
            audioCoord.speakTextAndWait(
                text = VoiceResponseTemplate.RETURN_HOME_SUCCESS,
                priority = PlaybackPriority.PREVIEW,
            )
        }
    }

    fun testErrorResponse() {
        val audioCoord = audioOutputCoordinator ?: return
        viewModelScope.launch {
            audioCoord.speakTextAndWait(
                text = VoiceResponseTemplate.ACTION_FAILURE,
                priority = PlaybackPriority.PREVIEW,
            )
        }
    }

    fun stopVoiceAudioPlayback() {
        audioOutputCoordinator?.stopAllOutput()
    }

    fun updateVoiceConfiguration(transform: (VoiceConfiguration) -> VoiceConfiguration) {
        val audioCoord = audioOutputCoordinator ?: return
        val updated = transform(audioCoord.configuration.value)
        audioCoord.updateConfiguration(updated)
    }

    fun reportTtsInstallLaunchResult(opened: Boolean) {
        _uiState.update {
            it.copy(
                ttsLaunchError = if (opened) null else "Unable to open Android TTS voice data settings on this device.",
            )
        }
    }

    // Phase 10 Notification Intelligence Actions
    fun openNotificationAccessDisclosure() {
        _uiState.update {
            it.copy(
                showNotificationAccessDisclosureDialog = true,
                notificationSettingsLaunchError = null,
            )
        }
    }

    fun dismissNotificationAccessDisclosure() {
        _uiState.update { it.copy(showNotificationAccessDisclosureDialog = false) }
    }

    fun proceedToNotificationAccessSettings() {
        val opened = notificationAccessChecker?.openNotificationListenerSettings() ?: false
        _uiState.update {
            it.copy(
                showNotificationAccessDisclosureDialog = false,
                notificationSettingsLaunchError = if (opened) null else {
                    "Unable to open Android Notification Access Settings on this device."
                },
            )
        }
    }

    fun refreshNotificationAccessStatus() {
        val snap = notificationAccessChecker?.refresh() ?: return
        _uiState.update { it.copy(notificationAccessSnapshot = snap) }
        refreshInstalledAppsCatalog()
    }

    fun setNotificationMasterEnabled(enabled: Boolean) {
        notificationPreferencesRepository?.updateGlobalSettings { it.copy(masterEnabled = enabled) }
    }

    fun setNotificationAutoAnnounceEnabled(enabled: Boolean) {
        notificationPreferencesRepository?.updateGlobalSettings { it.copy(autoAnnounceEnabled = enabled) }
    }

    fun setNotificationGroupRapidEnabled(enabled: Boolean) {
        notificationPreferencesRepository?.updateGlobalSettings { it.copy(groupRapidEnabled = enabled) }
    }

    fun setNotificationHistoryEnabled(enabled: Boolean) {
        notificationPreferencesRepository?.updateGlobalSettings { it.copy(historyEnabled = enabled) }
    }

    fun selectNotificationRetention(option: NotificationRetentionOption) {
        notificationPreferencesRepository?.updateGlobalSettings { it.copy(retentionOption = option) }
        notificationHistoryRepository?.let { repo ->
            viewModelScope.launch {
                repo.enforceRetentionAndCap()
            }
        }
    }

    fun selectNotificationLockScreenPolicy(policy: LockScreenPrivacyPolicy) {
        notificationPreferencesRepository?.updateGlobalSettings { it.copy(lockScreenPolicy = policy) }
    }

    fun setQuietHoursEnabled(enabled: Boolean) {
        notificationPreferencesRepository?.updateGlobalSettings {
            it.copy(quietHours = it.quietHours.copy(enabled = enabled).validated())
        }
    }

    fun adjustQuietHoursStartHour(delta: Int) {
        notificationPreferencesRepository?.updateGlobalSettings { settings ->
            val nextHour = ((settings.quietHours.startHour + delta) % 24 + 24) % 24
            settings.copy(quietHours = settings.quietHours.copy(startHour = nextHour).validated())
        }
    }

    fun adjustQuietHoursEndHour(delta: Int) {
        notificationPreferencesRepository?.updateGlobalSettings { settings ->
            val nextHour = ((settings.quietHours.endHour + delta) % 24 + 24) % 24
            settings.copy(quietHours = settings.quietHours.copy(endHour = nextHour).validated())
        }
    }

    fun updateNotificationAppSearchQuery(query: String) {
        _uiState.update { it.copy(notificationAppSearchQuery = query) }
    }

    fun updateAppNotificationRule(rule: AppNotificationRule) {
        notificationPreferencesRepository?.setAppRule(rule)
    }

    fun requestDisableSaveContentWithStoredData(item: AppNotificationConfigItem) {
        _uiState.update { it.copy(pendingPurgeAppItem = item) }
    }

    fun dismissPurgeAppDialog() {
        _uiState.update { it.copy(pendingPurgeAppItem = null) }
    }

    fun confirmDisableSaveContentAndPurge() {
        val item = _uiState.value.pendingPurgeAppItem ?: return
        _uiState.update { it.copy(pendingPurgeAppItem = null) }
        notificationPreferencesRepository?.setAppRule(
            item.rule.copy(saveFullContent = false).enforceDependencies(),
        )
        notificationHistoryRepository?.let { repo ->
            viewModelScope.launch {
                repo.purgeContentForApp(item.packageName)
            }
        }
    }

    fun openClearNotificationHistoryDialog() {
        _uiState.update { it.copy(showClearNotificationHistoryDialog = true) }
    }

    fun dismissClearNotificationHistoryDialog() {
        _uiState.update { it.copy(showClearNotificationHistoryDialog = false) }
    }

    fun confirmClearNotificationHistory() {
        _uiState.update { it.copy(showClearNotificationHistoryDialog = false) }
        notificationHistoryRepository?.let { repo ->
            viewModelScope.launch {
                repo.clearAllHistory()
            }
        }
    }

    // Phase 11 Daily Companion & Far-Field Voice Intelligence Actions
    fun selectUsageMode(mode: AssistantUsageMode) {
        usageModeManager?.selectMode(mode)
    }

    fun setAutoCommuteOnHeadset(enabled: Boolean) {
        usageModeManager?.setAutoCommuteOnHeadset(enabled)
    }

    fun setCampusWakeWordAllowed(allowed: Boolean) {
        usageModeManager?.setCampusWakeWordAllowed(allowed)
    }

    fun selectHeadsetMicPreference(preference: HeadsetMicPreference) {
        farFieldSettingsRepository?.selectHeadsetMicPreference(preference)
    }

    fun updateCitySearchQuery(query: String) {
        _uiState.update {
            it.copy(
                companion = it.companion.copy(
                    citySearchQuery = query,
                    weatherActionMessage = null,
                ),
            )
        }
    }

    fun searchWeatherCities() {
        val repo = weatherRepository ?: return
        val query = _uiState.value.companion.citySearchQuery.trim()
        if (query.length < 2) return
        _uiState.update {
            it.copy(companion = it.companion.copy(isSearchingCities = true, weatherActionMessage = null))
        }
        viewModelScope.launch {
            when (val res = repo.searchCities(query)) {
                is GeocodingSearchResult.Success -> {
                    _uiState.update {
                        it.copy(
                            companion = it.companion.copy(
                                isSearchingCities = false,
                                citySearchResults = res.candidates,
                                weatherActionMessage = if (res.candidates.isEmpty()) {
                                    "No matching cities found on Open-Meteo."
                                } else {
                                    "Found ${res.candidates.size} location(s). Select Home or University."
                                },
                            ),
                        )
                    }
                }
                is GeocodingSearchResult.Error -> {
                    _uiState.update {
                        it.copy(
                            companion = it.companion.copy(
                                isSearchingCities = false,
                                citySearchResults = emptyList(),
                                weatherActionMessage = res.message,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun saveWeatherCandidate(candidate: GeocodingCandidate, type: SavedLocationType) {
        val repo = weatherRepository ?: return
        val saved = candidate.toSavedLocation(type)
        repo.saveLocation(saved)
        _uiState.update {
            it.copy(
                companion = it.companion.copy(
                    citySearchResults = emptyList(),
                    weatherActionMessage = "Saved ${type.displayLabel}: ${saved.displayName}. Refreshing forecast…",
                ),
            )
        }
        viewModelScope.launch {
            when (val res = repo.getWeather(type, forceNetwork = true)) {
                is WeatherFetchResult.Available -> {
                    _uiState.update {
                        it.copy(
                            companion = it.companion.copy(
                                weatherActionMessage = "${saved.shortLabel()} weather updated.",
                            ),
                        )
                    }
                }
                is WeatherFetchResult.Unavailable -> {
                    _uiState.update {
                        it.copy(
                            companion = it.companion.copy(
                                weatherActionMessage = res.reason,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun removeWeatherLocation(type: SavedLocationType) {
        weatherRepository?.removeLocation(type)
        _uiState.update {
            it.copy(
                companion = it.companion.copy(
                    weatherActionMessage = "Removed ${type.displayLabel} city.",
                ),
            )
        }
    }

    fun refreshAllWeather() {
        val repo = weatherRepository ?: return
        viewModelScope.launch {
            val locs = repo.current().locations
            if (locs.isEmpty()) return@launch
            var latestMsg: String? = null
            locs.keys.forEach { locType ->
                when (val r = repo.getWeather(locType, forceNetwork = true)) {
                    is WeatherFetchResult.Available -> latestMsg = "Weather refreshed via Open-Meteo."
                    is WeatherFetchResult.Unavailable -> latestMsg = r.reason
                }
            }
            _uiState.update {
                it.copy(companion = it.companion.copy(weatherActionMessage = latestMsg))
            }
        }
    }

    fun setMorningBriefingReminderEnabled(enabled: Boolean) {
        val repo = weatherRepository ?: return
        val updated = repo.current().reminderSettings.copy(enabled = enabled)
        repo.updateReminderSettings(updated)
        morningBriefingScheduler?.applySchedule(updated)
    }

    fun selectMorningReminderLocation(type: SavedLocationType) {
        val repo = weatherRepository ?: return
        val updated = repo.current().reminderSettings.copy(locationType = type)
        repo.updateReminderSettings(updated)
        if (updated.enabled) {
            morningBriefingScheduler?.applySchedule(updated)
        }
    }

    fun selectVoiceProfile(profile: VoiceRecognitionProfile) {
        farFieldSettingsRepository?.selectProfile(profile)
    }

    fun selectAudioInputSource(option: AudioInputSourceOption) {
        farFieldSettingsRepository?.selectInputSource(option)
    }

    fun setAdaptiveVadEnabled(enabled: Boolean) {
        farFieldSettingsRepository?.setAdaptiveVadEnabled(enabled)
    }

    fun setNoiseSuppressorEnabled(enabled: Boolean) {
        farFieldSettingsRepository?.setNoiseSuppressorEnabled(enabled)
    }

    fun setAutomaticGainControlEnabled(enabled: Boolean) {
        farFieldSettingsRepository?.setAutomaticGainControlEnabled(enabled)
    }

    fun selectSpeechModelTier(tier: SpeechModelTier) {
        val mgr = switchableSpeechModelManager ?: return
        viewModelScope.launch {
            val msg = when (val res = withContext(Dispatchers.IO) { mgr.switchToTier(tier) }) {
                is ModelSwitchResult.Switched -> {
                    farFieldSettingsRepository?.selectPreferredModelTier(res.activeTier)
                    "Active speech model: ${res.activeModelId}"
                }
                is ModelSwitchResult.FallbackRestored -> {
                    farFieldSettingsRepository?.selectPreferredModelTier(res.restoredTier)
                    "Restored ${res.restoredModelId}: ${res.reason}"
                }
                is ModelSwitchResult.Failed -> res.error.message
            }
            _uiState.update {
                it.copy(
                    farField = it.farField.copy(
                        availableModels = mgr.discoverAvailableModels(),
                        statusMessage = msg,
                    ),
                )
            }
        }
    }

    fun resetFarFieldToStableDefault() {
        farFieldSettingsRepository?.resetToStableDefault()
        val mgr = switchableSpeechModelManager
        if (mgr != null && mgr.activeTierSnapshot() != SpeechModelTier.STANDARD) {
            selectSpeechModelTier(SpeechModelTier.STANDARD)
        } else {
            _uiState.update {
                it.copy(farField = it.farField.copy(statusMessage = "Restored Stable Default voice settings."))
            }
        }
    }

    companion object {
        fun factory(
            deviceActionExecutor: DeviceActionExecutor,
            wakeWordDetectionEngine: WakeWordDetectionEngine? = null,
            backgroundAssistantRepository: BackgroundAssistantRepository? = null,
            serviceController: JarvisServiceController? = null,
            notificationPermissionChecker: NotificationPermissionChecker? = null,
            microphonePermissionManager: MicrophonePermissionManager? = null,
            audioOutputCoordinator: JarvisAudioOutputCoordinator? = null,
            repository: FoundationRepository = FoundationRepository(),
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
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(
                    deviceActionExecutor = deviceActionExecutor,
                    wakeWordDetectionEngine = wakeWordDetectionEngine,
                    backgroundAssistantRepository = backgroundAssistantRepository,
                    serviceController = serviceController,
                    notificationPermissionChecker = notificationPermissionChecker,
                    microphonePermissionManager = microphonePermissionManager,
                    audioOutputCoordinator = audioOutputCoordinator,
                    repository = repository,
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
                ) as T
            }
        }
    }
}

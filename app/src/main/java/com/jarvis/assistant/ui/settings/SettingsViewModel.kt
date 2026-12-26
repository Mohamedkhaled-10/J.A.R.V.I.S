package com.jarvis.assistant.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.data.FoundationRepository
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceResponseSnapshot
import com.jarvis.assistant.speech.response.VoiceResponseTemplate
import com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine
import com.jarvis.assistant.wakeword.model.WakeWordEngineSnapshot
import com.jarvis.assistant.wakeword.model.WakeWordState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val deviceActionExecutor: DeviceActionExecutor,
    private val wakeWordDetectionEngine: WakeWordDetectionEngine? = null,
    private val backgroundAssistantRepository: BackgroundAssistantRepository? = null,
    private val serviceController: JarvisServiceController? = null,
    private val notificationPermissionChecker: NotificationPermissionChecker? = null,
    private val microphonePermissionManager: MicrophonePermissionManager? = null,
    private val audioOutputCoordinator: JarvisAudioOutputCoordinator? = null,
    repository: FoundationRepository = FoundationRepository(),
) : ViewModel() {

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
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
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
    }

    fun togglePermissionsExpanded() {
        _uiState.update { it.copy(permissionsExpanded = !it.permissionsExpanded) }
    }

    fun refreshControlStatus() {
        val refreshed = deviceActionExecutor.refreshCapabilities()
        wakeWordDetectionEngine?.refreshStatus()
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
        _uiState.update {
            it.copy(
                capabilities = refreshed,
                backgroundSnapshot = it.backgroundSnapshot.copy(
                    notificationPermissionGranted = notifGranted,
                    microphonePermissionGranted = micGranted,
                ),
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
                ) as T
            }
        }
    }
}

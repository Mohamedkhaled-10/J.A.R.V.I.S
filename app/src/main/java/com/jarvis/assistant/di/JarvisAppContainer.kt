package com.jarvis.assistant.di

import android.content.Context
import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.lifecycle.ServiceLifecycleManager
import com.jarvis.assistant.background.notification.JarvisNotificationManager
import com.jarvis.assistant.background.power.AndroidPartialWakeLockProvider
import com.jarvis.assistant.background.power.BackgroundPowerManager
import com.jarvis.assistant.background.power.PartialWakeLockController
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.session.BackgroundAssistantCoordinator
import com.jarvis.assistant.background.session.BackgroundAssistantSnapshot
import com.jarvis.assistant.background.session.OpenWakeWordBackgroundWakeSession
import com.jarvis.assistant.background.session.VoskBackgroundCommandCaptureSession
import com.jarvis.assistant.background.state.AndroidNotificationPermissionChecker
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.background.state.SharedPrefsBackgroundSettingsStore
import com.jarvis.assistant.companion.audio.AndroidAudioDeviceRegistry
import com.jarvis.assistant.companion.audio.AudioRouteMonitor
import com.jarvis.assistant.companion.media.AndroidMediaPlatformGateway
import com.jarvis.assistant.companion.media.MediaSessionControlManager
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.SharedPrefsUsageModeStore
import com.jarvis.assistant.companion.mode.SpeechOutputCategory
import com.jarvis.assistant.companion.voice.CompanionVoiceCommandHandler
import com.jarvis.assistant.companion.voice.CompanionVoiceCommandMatchers
import com.jarvis.assistant.data.FoundationRepository
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.execution.ExecutionHistoryRepository
import com.jarvis.assistant.data.execution.ExecutionHistoryRepositoryImpl
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.device.accessibility.AndroidAccessibilityActionExecutor
import com.jarvis.assistant.device.apps.AndroidApplicationLauncher
import com.jarvis.assistant.device.apps.AndroidInstalledAppResolver
import com.jarvis.assistant.device.control.AndroidControlEngine
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.repository.CommandRepository
import com.jarvis.assistant.notifications.access.AndroidNotificationAccessManager
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.crypto.AndroidKeyStoreContentCrypto
import com.jarvis.assistant.notifications.crypto.NotificationContentCrypto
import com.jarvis.assistant.notifications.data.LegacyNotificationMigrationResult
import com.jarvis.assistant.notifications.data.NotificationDatabase
import com.jarvis.assistant.notifications.data.NotificationHistoryDatabaseMigrator
import com.jarvis.assistant.notifications.data.NotificationHistoryRepository
import com.jarvis.assistant.notifications.data.NotificationHistoryRepositoryImpl
import com.jarvis.assistant.notifications.policy.AndroidDeviceLockStateProvider
import com.jarvis.assistant.notifications.policy.DeviceLockStateProvider
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.prefs.SharedPrefsNotificationPreferencesStore
import com.jarvis.assistant.notifications.service.NotificationProcessingCoordinator
import com.jarvis.assistant.notifications.voice.NotificationVoiceQueryHandler
import com.jarvis.assistant.speech.audio.AndroidAudioCaptureController
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.speech.engine.VoiceCommandGrammarProvider
import com.jarvis.assistant.speech.engine.VoskRecognizerFactory
import com.jarvis.assistant.speech.engine.VoskRecognizerSession
import com.jarvis.assistant.speech.engine.VoskSpeechModelManager
import com.jarvis.assistant.speech.engine.VoskSpeechRecognitionEngine
import com.jarvis.assistant.speech.farfield.FarFieldBenchmarkEngine
import com.jarvis.assistant.speech.farfield.FarFieldSettingsRepository
import com.jarvis.assistant.speech.farfield.SharedPrefsFarFieldSettingsStore
import com.jarvis.assistant.speech.farfield.SwitchableSpeechModelManager
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.permissions.AndroidMicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.response.AndroidAudioFocusController
import com.jarvis.assistant.speech.response.AndroidGreetingAssetSource
import com.jarvis.assistant.speech.response.AndroidTextToSpeechEngine
import com.jarvis.assistant.speech.response.GreetingAudioManager
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.SharedPrefsVoiceConfigurationStore
import com.jarvis.assistant.wakeword.audio.WakeWordAudioController
import com.jarvis.assistant.wakeword.diagnostic.WakeWordDiagnosticTracker
import com.jarvis.assistant.wakeword.engine.AndroidOpenWakeWordDetectorFactory
import com.jarvis.assistant.wakeword.engine.AndroidWakeWordModelManager
import com.jarvis.assistant.wakeword.engine.OpenWakeWordDetectionEngine
import com.jarvis.assistant.wakeword.engine.WakeWordDetectionEngine
import com.jarvis.assistant.wakeword.repository.SharedPrefsWakeWordSettingsRepository
import com.jarvis.assistant.wakeword.repository.WakeWordSettingsRepository
import com.jarvis.assistant.wakeword.session.WakeWordSessionCoordinator
import com.jarvis.assistant.weather.MorningBriefingScheduler
import com.jarvis.assistant.weather.SharedPrefsWeatherStore
import com.jarvis.assistant.weather.WeatherApiClient
import com.jarvis.assistant.weather.WeatherRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.vosk.Model

/**
 * Lightweight manual dependency container keeping J.A.R.V.I.S free of heavy DI frameworks.
 * Note: Neither the Vosk model nor the openWakeWord model is loaded at app startup, and the
 * background microphone service is NEVER started automatically.
 */
class JarvisAppContainer(
    val foundationRepository: FoundationRepository,
    val commandRepository: CommandRepository,
    val executionHistoryRepository: ExecutionHistoryRepository,
    val deviceActionExecutor: DeviceActionExecutor,
    val speechRecognitionEngine: SpeechRecognitionEngine,
    val wakeWordDetectionEngine: WakeWordDetectionEngine? = null,
    val wakeWordSettingsRepository: WakeWordSettingsRepository? = null,
    val audioOwnershipCoordinator: AudioOwnershipCoordinator = AudioOwnershipCoordinator(),
    val commandInterpreter: CommandInterpreter = CommandInterpreter(commandRepository),
    val speechCommandBridge: SpeechCommandBridge = SpeechCommandBridge(commandInterpreter),
    val executionCoordinator: CommandExecutionCoordinator = CommandExecutionCoordinator(
        commandRepository = commandRepository,
        deviceExecutor = deviceActionExecutor,
        historyRepository = executionHistoryRepository,
    ),
    val microphonePermissionManager: MicrophonePermissionManager? = null,
    val notificationPermissionChecker: NotificationPermissionChecker? = null,
    val serviceLifecycleManager: ServiceLifecycleManager = ServiceLifecycleManager(),
    val backgroundAssistantRepository: BackgroundAssistantRepository? = null,
    val backgroundNotificationManager: JarvisNotificationManager? = null,
    val partialWakeLockController: PartialWakeLockController? = null,
    val backgroundPowerManager: BackgroundPowerManager? = null,
    val backgroundAssistantCoordinator: BackgroundAssistantCoordinator? = null,
    val serviceController: JarvisServiceController? = null,
    val greetingAudioManager: GreetingAudioManager? = null,
    val voiceResponseEngine: AndroidTextToSpeechEngine? = null,
    val audioOutputCoordinator: JarvisAudioOutputCoordinator? = null,
    val notificationAccessChecker: NotificationAccessChecker? = null,
    val notificationPreferencesRepository: NotificationPreferencesRepository? = null,
    val notificationContentCrypto: NotificationContentCrypto? = null,
    val notificationHistoryRepository: NotificationHistoryRepository? = null,
    val notificationProcessingCoordinator: NotificationProcessingCoordinator? = null,
    val notificationVoiceQueryHandler: NotificationVoiceQueryHandler? = null,
    val deviceLockStateProvider: DeviceLockStateProvider? = null,
    val installedAppResolver: com.jarvis.assistant.device.apps.InstalledAppResolver? = null,
    val notificationMigrationResult: LegacyNotificationMigrationResult? = null,
    // Phase 11 Daily Companion & Far-Field Voice Intelligence
    val farFieldSettingsRepository: FarFieldSettingsRepository? = null,
    val switchableSpeechModelManager: SwitchableSpeechModelManager<Model>? = null,
    val farFieldBenchmarkEngine: FarFieldBenchmarkEngine? = null,
    val audioRouteMonitor: AudioRouteMonitor? = null,
    val usageModeManager: AssistantUsageModeManager? = null,
    val weatherRepository: WeatherRepository? = null,
    val morningBriefingScheduler: MorningBriefingScheduler? = null,
    val mediaSessionControlManager: MediaSessionControlManager? = null,
    val companionVoiceCommandHandler: CompanionVoiceCommandHandler? = null,
) {
    val wakeWordSessionCoordinator: WakeWordSessionCoordinator? =
        wakeWordDetectionEngine?.let { WakeWordSessionCoordinator(it) }

    private val _morningBriefingOpenTrigger = MutableStateFlow(0)
    val morningBriefingOpenTrigger: StateFlow<Int> = _morningBriefingOpenTrigger.asStateFlow()

    fun notifyOpenMorningBriefingFromReminder() {
        _morningBriefingOpenTrigger.value += 1
    }

    @Volatile
    var onBackgroundNotificationUpdate: ((BackgroundAssistantSnapshot) -> Unit)? = null

    companion object {
        @Volatile
        private var instance: JarvisAppContainer? = null

        fun getInstance(context: Context): JarvisAppContainer {
            return instance ?: synchronized(this) {
                instance ?: run {
                    val appContext = context.applicationContext
                    // Phase 10.1: Dedicated backup-excluded notification DB & crash-safe relocation
                    // MUST run before JarvisDatabase.getInstance so MIGRATION_3_4 never drops uncopied rows.
                    val notifCrypto = AndroidKeyStoreContentCrypto()
                    val notificationDatabase = NotificationDatabase.getInstance(appContext)
                    val notifMigrationPrefs = appContext.getSharedPreferences(
                        SharedPrefsNotificationPreferencesStore.PREFS_NAME,
                        Context.MODE_PRIVATE,
                    )
                    val notifMigrationResult = NotificationHistoryDatabaseMigrator.migrateIfNeeded(
                        context = appContext,
                        legacyDbName = JarvisDatabase.DATABASE_NAME,
                        targetDatabase = notificationDatabase,
                        contentCrypto = notifCrypto,
                        prefs = notifMigrationPrefs,
                    )
                    val database = JarvisDatabase.getInstance(
                        context = appContext,
                        isLegacyNotificationCopyVerified = { notifMigrationResult.canDropLegacyTable },
                        onLegacyTableDropped = {
                            NotificationHistoryDatabaseMigrator.markLegacyTableRemoved(notifMigrationPrefs)
                        },
                    )
                    val commandRepo = CommandRepositoryImpl(database)
                    val historyRepo = ExecutionHistoryRepositoryImpl(database)
                    val lifecycleManager = ServiceLifecycleManager()
                    val installedAppResolver = AndroidInstalledAppResolver(appContext)
                    val appLauncher = AndroidApplicationLauncher(
                        context = appContext,
                        isAppVisible = lifecycleManager::isActivityVisible,
                    )
                    val controlEngine = AndroidControlEngine(
                        appResolver = installedAppResolver,
                        appLauncher = appLauncher,
                        accessibilityExecutor = AndroidAccessibilityActionExecutor(appContext),
                    )
                    val interpreter = CommandInterpreter(commandRepo)
                    val bridge = SpeechCommandBridge(interpreter, installedAppResolver)
                    val executionCoord = CommandExecutionCoordinator(
                        commandRepository = commandRepo,
                        deviceExecutor = controlEngine,
                        historyRepository = historyRepo,
                    )
                    val permissionManager = AndroidMicrophonePermissionManager(appContext)
                    val audioOwnership = AudioOwnershipCoordinator()

                    // Phase 11: Audio route monitor & Daily Usage Modes (zero automatic mic activation)
                    val audioRouteMonitor = AudioRouteMonitor(AndroidAudioDeviceRegistry(appContext)).apply {
                        start()
                    }
                    val usageModeManager = AssistantUsageModeManager(
                        store = SharedPrefsUsageModeStore(appContext),
                        initialHeadphonesConnected = audioRouteMonitor.currentState().headphonesConnected,
                        liveHeadphonesConnectedProvider = { audioRouteMonitor.hasActiveHeadphoneOutput() },
                    )
                    audioRouteMonitor.onHeadphonesConnectionChanged = { connected ->
                        usageModeManager.onHeadsetConnectionChanged(connected)
                    }

                    // Phase 11: Isolated Weather Service & Local Morning Briefing Scheduler
                    val weatherStore = SharedPrefsWeatherStore(appContext)
                    val weatherRepository = WeatherRepository(
                        apiClient = WeatherApiClient(),
                        store = weatherStore,
                    )
                    val morningBriefingScheduler = MorningBriefingScheduler(
                        context = appContext,
                    )

                    // Phase 11: Far-Field Settings & Switchable Single-Model Vosk Manager
                    val farFieldSettingsRepo = FarFieldSettingsRepository(
                        store = SharedPrefsFarFieldSettingsStore(appContext),
                    )
                    val standardVoskManager = VoskSpeechModelManager(appContext)
                    val highAccuracyVoskManager = VoskSpeechModelManager(
                        context = appContext,
                        modelId = com.jarvis.assistant.speech.farfield.SpeechModelTier.HIGH_ACCURACY.modelId,
                        assetFolderName = "model-en-us-lgraph",
                        targetFolderName = "vosk_model_lgraph",
                    )
                    val switchableVoskManager = SwitchableSpeechModelManager(
                        standardManager = standardVoskManager,
                        highAccuracyManager = highAccuracyVoskManager,
                        initialTier = farFieldSettingsRepo.current().preferredModelTier,
                    )

                    // Phase 10: Local Notification Preferences (declared early so grammar refreshes on rule edits)
                    val notifAccessMgr = AndroidNotificationAccessManager(appContext)
                    val notifPrefsStore = SharedPrefsNotificationPreferencesStore(appContext)
                    var grammarProviderRef: VoiceCommandGrammarProvider? = null
                    val notifPrefsRepo = NotificationPreferencesRepository(
                        store = notifPrefsStore,
                        excludedSelfPackageName = appContext.packageName,
                        onRulesChanged = { grammarProviderRef?.invalidateCommands() },
                    )

                    // Phase 05 + 08 + 11 Refinement: Shared lazy Vosk model manager, dynamic command
                    // grammar provider, and recognizer factory reused by both Voice Test & BG Service.
                    val grammarProvider = VoiceCommandGrammarProvider(
                        commandRepository = commandRepo,
                        installedAppResolver = installedAppResolver,
                        notificationPreferencesRepository = notifPrefsRepo,
                        companionCommandsEnabled = true,
                    ).also { grammarProviderRef = it }
                    val voskRecognizerFactory = VoskRecognizerFactory.native()
                    val audioController = AndroidAudioCaptureController(
                        permissionManager = permissionManager,
                        farFieldSettingsProvider = farFieldSettingsRepo::current,
                        preferredInputDeviceProvider = audioRouteMonitor::resolvePreferredInputDevice,
                    )
                    val speechEngine = VoskSpeechRecognitionEngine(
                        modelManager = switchableVoskManager,
                        audioCaptureController = audioController,
                        permissionManager = permissionManager,
                        sessionFactory = { model, sampleRate ->
                            VoskRecognizerSession(
                                model = model,
                                sampleRateHz = sampleRate,
                                grammarSnapshot = grammarProvider.currentSnapshot(),
                                factory = voskRecognizerFactory,
                            )
                        },
                        audioOwnershipCoordinator = audioOwnership,
                        grammarProvider = grammarProvider,
                        grammarAwareSessionFactory = { model, sampleRate, grammarSnapshot ->
                            VoskRecognizerSession(
                                model = model,
                                sampleRateHz = sampleRate,
                                grammarSnapshot = grammarSnapshot,
                                factory = voskRecognizerFactory,
                            )
                        },
                        listeningAllowedChecker = {
                            if (usageModeManager.currentSettings().activeMode ==
                                com.jarvis.assistant.companion.mode.AssistantUsageMode.DISCREET
                            ) {
                                false to "Discreet Mode is active. Exit Discreet Mode before starting voice capture."
                            } else {
                                true to null
                            }
                        },
                    )
                    val farFieldBenchmarkEngine = FarFieldBenchmarkEngine(
                        speechCommandBridge = bridge,
                        customCommandMatcher = { transcript ->
                            CompanionVoiceCommandMatchers.match(transcript)?.javaClass?.simpleName
                        },
                    )

                    // Phase 06: Shared wake word configuration, model manager & diagnostic tracker
                    val wakeWordSettings = SharedPrefsWakeWordSettingsRepository(appContext)
                    val wakeWordModelManager = AndroidWakeWordModelManager(appContext)
                    val wakeWordAudioController = WakeWordAudioController(
                        permissionManager = permissionManager,
                        ownershipCoordinator = audioOwnership,
                    )
                    val wakeWordDiagnosticTracker = WakeWordDiagnosticTracker()
                    val wakeWordEngine = OpenWakeWordDetectionEngine(
                        modelManager = wakeWordModelManager,
                        audioController = wakeWordAudioController,
                        settingsRepository = wakeWordSettings,
                        detectorFactory = AndroidOpenWakeWordDetectorFactory(
                            context = appContext,
                            diagnosticTracker = wakeWordDiagnosticTracker,
                        ),
                        diagnosticTracker = wakeWordDiagnosticTracker,
                        listeningAllowedChecker = { usageModeManager.canStartBackgroundListening() },
                    )

                    // Phase 07/09: Background listening service components (never auto-started)
                    val notificationPermChecker = AndroidNotificationPermissionChecker(appContext)
                    val bgSettingsStore = SharedPrefsBackgroundSettingsStore(appContext)
                    val bgRepository = BackgroundAssistantRepository(bgSettingsStore)
                    val bgNotificationManager = JarvisNotificationManager(
                        context = appContext,
                        factory = com.jarvis.assistant.background.notification.JarvisNotificationFactory(
                            context = appContext,
                            launchIntentProvider = appLauncher::buildLaunchIntent,
                        ),
                    )
                    val wakeLockController = PartialWakeLockController(
                        provider = AndroidPartialWakeLockProvider(appContext),
                    )
                    val bgPowerManager = BackgroundPowerManager(
                        context = appContext,
                        wakeLockController = wakeLockController,
                        repository = bgRepository,
                    )
                    val bgOwnershipController = BackgroundAudioOwnershipController(audioOwnership)
                    val bgWakeSession = OpenWakeWordBackgroundWakeSession(
                        context = appContext,
                        modelManager = wakeWordModelManager,
                        settingsRepository = wakeWordSettings,
                        diagnosticTracker = wakeWordDiagnosticTracker,
                    )
                    val bgCommandCaptureSession = VoskBackgroundCommandCaptureSession(
                        modelManager = switchableVoskManager,
                        grammarProvider = grammarProvider,
                        recognizerFactory = voskRecognizerFactory,
                        farFieldSettingsProvider = farFieldSettingsRepo::current,
                        preferredInputDeviceProvider = audioRouteMonitor::resolvePreferredInputDevice,
                    )
                    val bgServiceController = JarvisServiceController(
                        context = appContext,
                        lifecycleManager = lifecycleManager,
                        microphonePermissionManager = permissionManager,
                        notificationPermissionChecker = notificationPermChecker,
                        repository = bgRepository,
                        usageModeManager = usageModeManager,
                    )

                    // Phase 08: Local-only Greeting & Offline Android TextToSpeech coordinator
                    val greetingMgr = GreetingAudioManager(
                        assetSource = AndroidGreetingAssetSource(appContext),
                    )
                    val voiceConfigStore = SharedPrefsVoiceConfigurationStore(appContext)
                    val ttsEngine = AndroidTextToSpeechEngine(
                        context = appContext,
                        configStore = voiceConfigStore,
                    )
                    val audioOutputCoord = JarvisAudioOutputCoordinator(
                        greetingAudioManager = greetingMgr,
                        ttsEngine = ttsEngine,
                        audioFocusController = AndroidAudioFocusController(appContext),
                        outputAllowedChecker = { priority ->
                            val category = when (priority) {
                                com.jarvis.assistant.speech.response.PlaybackPriority.GREETING ->
                                    SpeechOutputCategory.GREETING
                                com.jarvis.assistant.speech.response.PlaybackPriority.NOTIFICATION_ANNOUNCEMENT ->
                                    SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT
                                com.jarvis.assistant.speech.response.PlaybackPriority.COMMAND_RESPONSE,
                                com.jarvis.assistant.speech.response.PlaybackPriority.PREVIEW,
                                -> SpeechOutputCategory.COMMAND_RESPONSE
                                com.jarvis.assistant.speech.response.PlaybackPriority.USER_STOP,
                                com.jarvis.assistant.speech.response.PlaybackPriority.EMERGENCY_SHUTDOWN,
                                -> SpeechOutputCategory.COMMAND_RESPONSE
                            }
                            usageModeManager.canSpeak(category)
                        },
                    )
                    bgRepository.updateSnapshot { snap ->
                        snap.copy(
                            greetingStatusLabel = audioOutputCoord.snapshot.value.greetingInfo.status.displayLabel,
                        )
                    }

                    val notifHistoryRepo = NotificationHistoryRepositoryImpl(
                        database = notificationDatabase,
                        preferencesRepository = notifPrefsRepo,
                        contentCrypto = notifCrypto,
                    )
                    val lockStateProvider = AndroidDeviceLockStateProvider(appContext)

                    lateinit var containerRef: JarvisAppContainer
                    lateinit var bgCoordinatorRef: BackgroundAssistantCoordinator
                    val notifProcessingCoord = NotificationProcessingCoordinator(
                        accessChecker = notifAccessMgr,
                        preferencesRepository = notifPrefsRepo,
                        historyRepository = notifHistoryRepo,
                        lockStateProvider = lockStateProvider,
                        isBackgroundAssistantActive = { bgCoordinatorRef.isRunning() },
                        backgroundAssistantStartedAtMs = { bgCoordinatorRef.startedAtMs() },
                        isSpokenResponsesEnabled = { audioOutputCoord.configuration.value.spokenResponsesEnabled },
                        isModePermittingAutoAnnouncement = {
                            usageModeManager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT)
                        },
                        onAnnouncementQueued = { bgCoordinatorRef.notifyNotificationQueued() },
                        onStopNotificationSpeechOnly = { audioOutputCoord.stopNotificationPlaybackOnly() },
                    )
                    val notifVoiceQueryHandler = NotificationVoiceQueryHandler(
                        accessChecker = notifAccessMgr,
                        preferencesRepository = notifPrefsRepo,
                        historyRepository = notifHistoryRepo,
                        installedAppResolver = installedAppResolver,
                        onStopNotificationSpeechOnly = { notifProcessingCoord.stopNotificationReadingOnly() },
                    )

                    val mediaControlManager = MediaSessionControlManager(
                        accessChecker = notifAccessMgr,
                        gateway = AndroidMediaPlatformGateway(appContext),
                    )
                    val companionVoiceHandler = CompanionVoiceCommandHandler(
                        weatherRepository = weatherRepository,
                        usageModeManager = usageModeManager,
                        audioRouteMonitor = audioRouteMonitor,
                        mediaControlManager = mediaControlManager,
                        farFieldSettingsRepository = farFieldSettingsRepo,
                        notificationPreferencesRepository = notifPrefsRepo,
                        notificationVoiceQueryHandler = notifVoiceQueryHandler,
                        isUiVisibleProvider = lifecycleManager::isActivityVisible,
                    )

                    val bgCoordinator = BackgroundAssistantCoordinator(
                        wakeSession = bgWakeSession,
                        commandCaptureSession = bgCommandCaptureSession,
                        ownershipController = bgOwnershipController,
                        speechCommandBridge = bridge,
                        executionCoordinator = executionCoord,
                        microphonePermissionManager = permissionManager,
                        notificationPermissionChecker = notificationPermChecker,
                        repository = bgRepository,
                        wakeLockController = wakeLockController,
                        audioOutputCoordinator = audioOutputCoord,
                        onNotificationUpdate = { snapshot ->
                            containerRef.onBackgroundNotificationUpdate?.invoke(snapshot)
                        },
                        notificationProcessingCoordinator = notifProcessingCoord,
                        notificationVoiceQueryHandler = notifVoiceQueryHandler,
                        usageModeManager = usageModeManager,
                        companionVoiceCommandHandler = companionVoiceHandler,
                    ).also { bgCoordinatorRef = it }
                    bgRepository.onConversationTimeoutChanged = { option ->
                        bgCoordinator.onConversationTimeoutChanged(option)
                    }
                    usageModeManager.onStopListeningRequired = { reason ->
                        if (bgCoordinator.isRunning()) {
                            bgCoordinator.stop(reason)
                        }
                    }
                    usageModeManager.onDiscreetModeActivated = { reason ->
                        if (bgCoordinator.isRunning()) {
                            bgCoordinator.stop(reason)
                        }
                        speechEngine.cancelListening()
                        wakeWordEngine.onAppBackgrounded()
                        audioOutputCoord.stopAllOutput()
                    }
                    usageModeManager.onSilenceNotificationAudioRequired = {
                        notifProcessingCoord.stopNotificationReadingOnly()
                    }
                    usageModeManager.onSilenceAllSpokenOutputRequired = {
                        audioOutputCoord.stopAllOutput()
                    }

                    containerRef = JarvisAppContainer(
                        foundationRepository = FoundationRepository(),
                        commandRepository = commandRepo,
                        executionHistoryRepository = historyRepo,
                        deviceActionExecutor = controlEngine,
                        speechRecognitionEngine = speechEngine,
                        wakeWordDetectionEngine = wakeWordEngine,
                        wakeWordSettingsRepository = wakeWordSettings,
                        audioOwnershipCoordinator = audioOwnership,
                        commandInterpreter = interpreter,
                        speechCommandBridge = bridge,
                        executionCoordinator = executionCoord,
                        microphonePermissionManager = permissionManager,
                        notificationPermissionChecker = notificationPermChecker,
                        serviceLifecycleManager = lifecycleManager,
                        backgroundAssistantRepository = bgRepository,
                        backgroundNotificationManager = bgNotificationManager,
                        partialWakeLockController = wakeLockController,
                        backgroundPowerManager = bgPowerManager,
                        backgroundAssistantCoordinator = bgCoordinator,
                        serviceController = bgServiceController,
                        greetingAudioManager = greetingMgr,
                        voiceResponseEngine = ttsEngine,
                        audioOutputCoordinator = audioOutputCoord,
                        notificationAccessChecker = notifAccessMgr,
                        notificationPreferencesRepository = notifPrefsRepo,
                        notificationContentCrypto = notifCrypto,
                        notificationHistoryRepository = notifHistoryRepo,
                        notificationProcessingCoordinator = notifProcessingCoord,
                        notificationVoiceQueryHandler = notifVoiceQueryHandler,
                        deviceLockStateProvider = lockStateProvider,
                        installedAppResolver = installedAppResolver,
                        notificationMigrationResult = notifMigrationResult,
                        farFieldSettingsRepository = farFieldSettingsRepo,
                        switchableSpeechModelManager = switchableVoskManager,
                        farFieldBenchmarkEngine = farFieldBenchmarkEngine,
                        audioRouteMonitor = audioRouteMonitor,
                        usageModeManager = usageModeManager,
                        weatherRepository = weatherRepository,
                        morningBriefingScheduler = morningBriefingScheduler,
                        mediaSessionControlManager = mediaControlManager,
                        companionVoiceCommandHandler = companionVoiceHandler,
                    )
                    instance = containerRef
                    containerRef
                }
            }
        }
    }
}

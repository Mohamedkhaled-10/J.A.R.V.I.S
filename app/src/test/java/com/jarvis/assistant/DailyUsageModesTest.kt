package com.jarvis.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.background.lifecycle.ServiceLifecycleManager
import com.jarvis.assistant.background.service.JarvisServiceController
import com.jarvis.assistant.background.service.ServiceStartResult
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.BackgroundSettingsStore
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.companion.mode.AssistantUsageMode
import com.jarvis.assistant.companion.mode.AssistantUsageModeManager
import com.jarvis.assistant.companion.mode.InMemoryUsageModeStore
import com.jarvis.assistant.companion.mode.SharedPrefsUsageModeStore
import com.jarvis.assistant.companion.mode.SpeechOutputCategory
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.crypto.AesGcmInMemoryContentCrypto
import com.jarvis.assistant.notifications.data.NotificationDatabase
import com.jarvis.assistant.notifications.data.NotificationHistoryRepositoryImpl
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.notifications.model.NotificationPayloadSnapshot
import com.jarvis.assistant.notifications.policy.DeviceLockStateProvider
import com.jarvis.assistant.notifications.prefs.InMemoryNotificationPreferencesStore
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.service.NotificationProcessingCoordinator
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DailyUsageModesTest {

    @Test
    fun `discreet mode silences all spoken output stops listening and restores prior mode without auto start`() {
        val stopReasons = mutableListOf<String>()
        var silencedAll = 0
        val manager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = true,
        ).apply {
            onStopListeningRequired = { reason -> stopReasons.add(reason) }
            onSilenceAllSpokenOutputRequired = { silencedAll++ }
        }

        manager.selectMode(AssistantUsageMode.CAMPUS)
        manager.selectMode(AssistantUsageMode.DISCREET)

        val discreetPolicy = manager.currentPolicy()
        assertFalse(discreetPolicy.allowWakeWordListening)
        assertFalse(discreetPolicy.allowNotificationAnnouncements)
        assertTrue(discreetPolicy.blockAllSpokenOutput)
        assertFalse(manager.canSpeak(SpeechOutputCategory.COMMAND_RESPONSE))
        assertFalse(manager.canSpeak(SpeechOutputCategory.GREETING))
        assertFalse(manager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT))
        assertTrue(silencedAll >= 1)
        assertTrue(stopReasons.any { it.contains("Discreet", ignoreCase = true) })

        val gate = manager.canStartBackgroundListening()
        assertFalse(gate.first)

        val restored = manager.exitDiscreetMode()
        assertEquals(AssistantUsageMode.CAMPUS, restored.activeMode)
        assertEquals(AssistantUsageMode.CAMPUS, manager.currentSettings().previousNonDiscreetMode)
    }

    @Test
    fun `commute mode requires headphones for alerts and suppresses speaker fallback on unplug`() {
        var silenceNotifCalls = 0
        var silenceAllCalls = 0
        val manager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = true,
        ).apply {
            onSilenceNotificationAudioRequired = { silenceNotifCalls++ }
            onSilenceAllSpokenOutputRequired = { silenceAllCalls++ }
        }

        manager.selectMode(AssistantUsageMode.COMMUTE)
        assertTrue(manager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT))

        manager.onHeadsetConnectionChanged(false)
        assertFalse(manager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT))
        assertEquals(1, silenceNotifCalls)
        assertEquals(1, silenceAllCalls)

        manager.selectMode(AssistantUsageMode.HOME)
        manager.setAutoCommuteOnHeadset(true)
        manager.onHeadsetConnectionChanged(true)
        assertEquals(AssistantUsageMode.COMMUTE, manager.currentSettings().activeMode)
        assertTrue(manager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT))
    }

    @Test
    fun `campus mode enforces public etiquette defaults and blocks background start while wake disabled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = false,
        )

        manager.selectMode(AssistantUsageMode.CAMPUS)
        assertFalse(manager.currentSettings().campusWakeWordAllowed)
        assertFalse(manager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT))
        assertFalse(manager.canSpeak(SpeechOutputCategory.GREETING))
        assertFalse(manager.canSpeak(SpeechOutputCategory.WAKE_ACKNOWLEDGEMENT))

        val lifecycle = ServiceLifecycleManager().apply { onActivityStarted() }
        val micMgr = object : MicrophonePermissionManager {
            override fun getStatus(): MicrophonePermissionStatus = MicrophonePermissionStatus.GRANTED
            override fun recordDenial(shouldShowRationale: Boolean): MicrophonePermissionStatus =
                MicrophonePermissionStatus.GRANTED
            override fun openAppSettings() = Unit
        }
        val notifChecker = object : NotificationPermissionChecker {
            override fun isGranted(): Boolean = true
            override fun requiresRuntimePermission(): Boolean = true
        }
        val repo = BackgroundAssistantRepository(
            object : BackgroundSettingsStore {
                private var value = BackgroundAssistantSettings()
                override fun load(): BackgroundAssistantSettings = value
                override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
                    value = settings
                    return settings
                }
            },
        )
        var serviceStartAttempts = 0
        val controller = JarvisServiceController(
            context = context,
            lifecycleManager = lifecycle,
            microphonePermissionManager = micMgr,
            notificationPermissionChecker = notifChecker,
            repository = repo,
            serviceStarter = { serviceStartAttempts++ },
            usageModeManager = manager,
        )

        val rejected = controller.requestStartFromForeground()
        assertTrue(rejected is ServiceStartResult.Rejected)
        assertEquals(0, serviceStartAttempts)

        manager.onHeadsetConnectionChanged(true)
        assertTrue(manager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT))
        manager.setCampusWakeWordAllowed(true)
        val started = controller.requestStartFromForeground()
        assertTrue(started is ServiceStartResult.Started)
        assertEquals(1, serviceStartAttempts)
    }

    @Test
    fun `notification coordinator saves history silently while usage mode blocks speaker announcement`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val modeManager = AssistantUsageModeManager(
            store = InMemoryUsageModeStore(),
            initialHeadphonesConnected = false,
        )
        modeManager.selectMode(AssistantUsageMode.COMMUTE)

        val prefsStore = InMemoryNotificationPreferencesStore().apply {
            saveGlobal(
                NotificationGlobalSettings(
                    masterEnabled = true,
                    autoAnnounceEnabled = true,
                    historyEnabled = true,
                ),
            )
            saveAppRules(
                mapOf(
                    "com.whatsapp" to AppNotificationRule(
                        packageName = "com.whatsapp",
                        appLabel = "WhatsApp",
                        processNotifications = true,
                        automaticAnnouncement = true,
                        readContent = false,
                        saveFullContent = false,
                    ),
                ),
            )
        }
        val prefsRepo = NotificationPreferencesRepository(
            store = prefsStore,
            excludedSelfPackageName = "com.jarvis.assistant",
        )
        val notifDb = Room.inMemoryDatabaseBuilder(context, NotificationDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyRepo = NotificationHistoryRepositoryImpl(
            database = notifDb,
            preferencesRepository = prefsRepo,
            contentCrypto = AesGcmInMemoryContentCrypto(),
        )
        var queuedNotifications = 0
        val coordinator = NotificationProcessingCoordinator(
            accessChecker = object : NotificationAccessChecker {
                private val snap = MutableStateFlow(NotificationAccessSnapshot())
                override val snapshot: StateFlow<NotificationAccessSnapshot> = snap
                override fun isNotificationAccessGranted(): Boolean = true
                override fun isListenerConnected(): Boolean = true
                override fun refresh(): NotificationAccessSnapshot = snap.value
                override fun setListenerConnected(connected: Boolean) = Unit
                override fun openNotificationListenerSettings(): Boolean = true
            },
            preferencesRepository = prefsRepo,
            historyRepository = historyRepo,
            lockStateProvider = object : DeviceLockStateProvider {
                override fun isDeviceLocked(): Boolean = false
            },
            isBackgroundAssistantActive = { true },
            backgroundAssistantStartedAtMs = { 100L },
            isSpokenResponsesEnabled = { true },
            isModePermittingAutoAnnouncement = {
                modeManager.canSpeak(SpeechOutputCategory.NOTIFICATION_ANNOUNCEMENT)
            },
            onAnnouncementQueued = { queuedNotifications++ },
            rapidGroupingWindowMs = 0L,
            clockMs = { 1_000L },
        )

        try {
            coordinator.onNotificationReceived(
                NotificationPayloadSnapshot(
                    notificationKey = "k1",
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    category = "msg",
                    isOngoing = false,
                    isGroupSummary = false,
                    contentAvailability = ContentAvailability.AVAILABLE,
                    title = "Friend",
                    body = "On my way",
                    postTimeMs = 900L,
                    isInitialSync = false,
                    dedupFingerprint = "fp1",
                ),
            )

            val saved = historyRepo.observeHistory(10).first()
            assertEquals(1, saved.size)
            assertEquals(0, queuedNotifications)
            assertEquals(0, coordinator.pendingQueueSize())
        } finally {
            notifDb.close()
        }
    }

    @Test
    fun `shared prefs usage mode store persists mode settings cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SharedPrefsUsageModeStore(context)
        val manager = AssistantUsageModeManager(store = store)
        manager.selectMode(AssistantUsageMode.MORNING)
        manager.setAutoCommuteOnHeadset(true)
        manager.setCampusWakeWordAllowed(true)
        manager.selectMode(AssistantUsageMode.DISCREET)

        val reloaded = AssistantUsageModeManager(store = SharedPrefsUsageModeStore(context)).currentSettings()
        assertEquals(AssistantUsageMode.DISCREET, reloaded.activeMode)
        assertEquals(AssistantUsageMode.MORNING, reloaded.previousNonDiscreetMode)
        assertTrue(reloaded.autoCommuteOnHeadset)
        assertTrue(reloaded.campusWakeWordAllowed)
    }
}

package com.jarvis.assistant

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Process
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.text.SpannableString
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jarvis.assistant.background.audio.BackgroundAudioOwnershipController
import com.jarvis.assistant.background.session.AssistantServiceState
import com.jarvis.assistant.background.session.BackgroundAssistantCoordinator
import com.jarvis.assistant.background.session.BackgroundAssistantSettings
import com.jarvis.assistant.background.session.CommandCaptureConfig
import com.jarvis.assistant.background.session.CommandCaptureResult
import com.jarvis.assistant.background.session.CommandCaptureSession
import com.jarvis.assistant.background.session.ConversationMatchers
import com.jarvis.assistant.background.session.ConversationState
import com.jarvis.assistant.background.session.WakeModelInitResult
import com.jarvis.assistant.background.session.WakeSession
import com.jarvis.assistant.background.state.BackgroundAssistantRepository
import com.jarvis.assistant.background.state.BackgroundSettingsStore
import com.jarvis.assistant.background.state.NotificationPermissionChecker
import com.jarvis.assistant.data.database.JarvisDatabase
import com.jarvis.assistant.data.execution.ExecutionHistoryRepositoryImpl
import com.jarvis.assistant.data.repository.CommandRepositoryImpl
import com.jarvis.assistant.device.accessibility.AccessibilityServiceState
import com.jarvis.assistant.device.apps.AppLaunchOutcome
import com.jarvis.assistant.device.apps.AppResolutionResult
import com.jarvis.assistant.device.apps.InstalledAppModel
import com.jarvis.assistant.device.apps.InstalledAppResolver
import com.jarvis.assistant.device.control.CommandExecutionCoordinator
import com.jarvis.assistant.device.control.ControlCapabilitiesSnapshot
import com.jarvis.assistant.device.control.ControlResultStatus
import com.jarvis.assistant.device.control.DeviceActionExecutor
import com.jarvis.assistant.domain.interpreter.CommandInterpreter
import com.jarvis.assistant.domain.model.CommandActionType
import com.jarvis.assistant.notifications.access.AndroidNotificationAccessManager
import com.jarvis.assistant.notifications.access.NotificationAccessChecker
import com.jarvis.assistant.notifications.access.NotificationAccessSnapshot
import com.jarvis.assistant.notifications.crypto.AesGcmInMemoryContentCrypto
import com.jarvis.assistant.notifications.crypto.EncryptedPayloadBlob
import com.jarvis.assistant.notifications.data.NotificationDatabase
import com.jarvis.assistant.notifications.data.NotificationHistoryRepositoryImpl
import com.jarvis.assistant.notifications.extraction.ExtractionResult
import com.jarvis.assistant.notifications.extraction.NotificationPayloadExtractor
import com.jarvis.assistant.notifications.model.AppNotificationRule
import com.jarvis.assistant.notifications.model.ContentAvailability
import com.jarvis.assistant.notifications.model.LockScreenPrivacyPolicy
import com.jarvis.assistant.notifications.model.NotificationAccessStatus
import com.jarvis.assistant.notifications.model.NotificationGlobalSettings
import com.jarvis.assistant.notifications.model.NotificationPayloadSnapshot
import com.jarvis.assistant.notifications.model.NotificationRetentionOption
import com.jarvis.assistant.notifications.model.QuietHoursConfig
import com.jarvis.assistant.notifications.policy.AndroidDeviceLockStateProvider
import com.jarvis.assistant.notifications.policy.DeviceLockStateProvider
import com.jarvis.assistant.notifications.policy.QuietHoursEvaluator
import com.jarvis.assistant.notifications.prefs.InMemoryNotificationPreferencesStore
import com.jarvis.assistant.notifications.prefs.NotificationPreferencesRepository
import com.jarvis.assistant.notifications.prefs.SharedPrefsNotificationPreferencesStore
import com.jarvis.assistant.notifications.service.JarvisNotificationListenerService
import com.jarvis.assistant.notifications.service.NotificationProcessingCoordinator
import com.jarvis.assistant.notifications.voice.NotificationAnnouncementFormatter
import com.jarvis.assistant.notifications.voice.NotificationCommandMatchers
import com.jarvis.assistant.notifications.voice.NotificationVoiceCommand
import com.jarvis.assistant.notifications.voice.NotificationVoiceQueryHandler
import com.jarvis.assistant.speech.audio.AudioOwnershipCoordinator
import com.jarvis.assistant.speech.engine.GrammarBuildStatus
import com.jarvis.assistant.speech.engine.VoiceCommandGrammarProvider
import com.jarvis.assistant.speech.integration.SpeechCommandBridge
import com.jarvis.assistant.speech.permissions.MicrophonePermissionManager
import com.jarvis.assistant.speech.permissions.MicrophonePermissionStatus
import com.jarvis.assistant.speech.response.AndroidTextToSpeechEngine
import com.jarvis.assistant.speech.response.AudioFocusController
import com.jarvis.assistant.speech.response.GreetingAssetSource
import com.jarvis.assistant.speech.response.GreetingAudioManager
import com.jarvis.assistant.speech.response.JarvisAudioOutputCoordinator
import com.jarvis.assistant.speech.response.OfflineVoiceResolver
import com.jarvis.assistant.speech.response.PlaybackPriority
import com.jarvis.assistant.speech.response.SpeechPlaybackResult
import com.jarvis.assistant.speech.response.TtsPlatformAdapter
import com.jarvis.assistant.speech.response.VoiceConfiguration
import com.jarvis.assistant.speech.response.VoiceConfigurationStore
import com.jarvis.assistant.speech.response.VoiceResponseQueue
import com.jarvis.assistant.data.FoundationRepository
import com.jarvis.assistant.speech.engine.SpeechEngineSnapshot
import com.jarvis.assistant.speech.engine.SpeechRecognitionEngine
import com.jarvis.assistant.ui.home.HomeScreen
import com.jarvis.assistant.ui.notifications.NotificationHistoryScreen
import com.jarvis.assistant.ui.settings.SettingsScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.Collections
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xhdpi")
class NotificationIntelligenceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: JarvisDatabase
    private lateinit var notificationDatabase: NotificationDatabase
    private lateinit var commandRepository: CommandRepositoryImpl
    private lateinit var executionHistoryRepository: ExecutionHistoryRepositoryImpl
    private lateinit var prefsRepository: NotificationPreferencesRepository
    private lateinit var contentCrypto: AesGcmInMemoryContentCrypto
    private lateinit var notifHistoryRepository: NotificationHistoryRepositoryImpl
    private lateinit var fakeAccessChecker: FakeNotifAccessChecker
    private lateinit var fakeLockProvider: FakeLockStateProvider
    private lateinit var fakeAppResolver: FakeInstalledAppResolver
    private var fakeClockMs = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        notificationDatabase = Room.inMemoryDatabaseBuilder(context, NotificationDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        commandRepository = CommandRepositoryImpl(database)
        runBlocking { commandRepository.ensureSeeded() }
        executionHistoryRepository = ExecutionHistoryRepositoryImpl(database)
        prefsRepository = NotificationPreferencesRepository(InMemoryNotificationPreferencesStore())
        contentCrypto = AesGcmInMemoryContentCrypto()
        notifHistoryRepository = NotificationHistoryRepositoryImpl(
            database = notificationDatabase,
            preferencesRepository = prefsRepository,
            contentCrypto = contentCrypto,
        )
        fakeAccessChecker = FakeNotifAccessChecker(granted = true, connected = true)
        fakeLockProvider = FakeLockStateProvider(locked = false)
        fakeAppResolver = FakeInstalledAppResolver(
            listOf(
                InstalledAppModel("com.whatsapp", "WhatsApp", "whatsapp"),
                InstalledAppModel("com.Slack", "Slack", "slack"),
                InstalledAppModel("com.spotify.music", "Spotify", "spotify"),
            ),
        )
        fakeClockMs = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        notificationDatabase.close()
        database.close()
    }

    // -------------------------------------------------------------------------
    // 1. ACCESS STATUS & DISCLOSURE FLOW
    // -------------------------------------------------------------------------

    @Test
    fun t01_androidNotificationAccessManager_transitionsDeniedGrantedDisconnectedConnected() {
        val manager = AndroidNotificationAccessManager(context)
        assertEquals(NotificationAccessStatus.DENIED, manager.refresh().status)
        assertFalse(manager.isNotificationAccessGranted())

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val component = ComponentName(context, JarvisNotificationListenerService::class.java)
        shadowOf(nm).setNotificationListenerAccessGranted(component, true)

        assertTrue(manager.isNotificationAccessGranted())
        assertEquals(NotificationAccessStatus.GRANTED_DISCONNECTED, manager.refresh().status)

        manager.setListenerConnected(true)
        assertEquals(NotificationAccessStatus.GRANTED_CONNECTED, manager.snapshot.value.status)
        assertTrue(manager.isListenerConnected())

        manager.setListenerConnected(false)
        assertEquals(NotificationAccessStatus.GRANTED_DISCONNECTED, manager.snapshot.value.status)
    }

    // -------------------------------------------------------------------------
    // 2. PREFERENCES, DEPENDENCY ENFORCEMENT, SELF EXCLUSION & GRAMMAR
    // -------------------------------------------------------------------------

    @Test
    fun t02_perAppRules_defaultOff_selfExcluded_andEnforceDependencies() {
        val defaults = prefsRepository.ruleFor("com.whatsapp", "WhatsApp")
        assertFalse(defaults.processNotifications)
        assertFalse(defaults.automaticAnnouncement)
        assertFalse(defaults.readContent)
        assertFalse(defaults.saveFullContent)

        // Enabling sub-toggles without processNotifications MUST be stripped by enforceDependencies()
        val orphanAttempt = prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = false,
                automaticAnnouncement = true,
                readContent = true,
                saveFullContent = true,
            ),
        )
        assertFalse(orphanAttempt.processNotifications)
        assertFalse(orphanAttempt.automaticAnnouncement)
        assertFalse(orphanAttempt.readContent)
        assertFalse(orphanAttempt.saveFullContent)

        // Turning processNotifications OFF after sub-toggles were ON disables all 3 dependent toggles
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
                automaticAnnouncement = true,
                readContent = true,
                saveFullContent = true,
            ),
        )
        val disabledParent = prefsRepository.updateAppToggle("com.whatsapp", "WhatsApp") {
            it.copy(processNotifications = false)
        }
        assertFalse(disabledParent.processNotifications)
        assertFalse(disabledParent.automaticAnnouncement)
        assertFalse(disabledParent.readContent)
        assertFalse(disabledParent.saveFullContent)

        // Self-package (com.jarvis.assistant) can NEVER be enabled
        val selfRule = prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.jarvis.assistant",
                appLabel = "J.A.R.V.I.S",
                processNotifications = true,
                automaticAnnouncement = true,
                readContent = true,
                saveFullContent = true,
            ),
        )
        assertFalse(selfRule.processNotifications)
        assertFalse(prefsRepository.currentAppRules().containsKey("com.jarvis.assistant"))
    }

    @Test
    fun t03_sharedPrefsNotificationStore_persistsGlobalAndAppRulesSafely() {
        val store = SharedPrefsNotificationPreferencesStore(context)
        val repo = NotificationPreferencesRepository(store)
        repo.updateGlobalSettings {
            it.copy(
                masterEnabled = true,
                autoAnnounceEnabled = true,
                groupRapidEnabled = false,
                historyEnabled = true,
                retentionOption = NotificationRetentionOption.DAYS_7,
                lockScreenPolicy = LockScreenPrivacyPolicy.APP_NAME_ONLY,
                quietHours = QuietHoursConfig(enabled = true, startHour = 23, endHour = 6),
            )
        }
        repo.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
                automaticAnnouncement = true,
                readContent = false,
                saveFullContent = true,
            ),
        )

        val reloaded = NotificationPreferencesRepository(SharedPrefsNotificationPreferencesStore(context))
        val global = reloaded.currentGlobalSettings()
        assertTrue(global.masterEnabled)
        assertTrue(global.autoAnnounceEnabled)
        assertFalse(global.groupRapidEnabled)
        assertEquals(NotificationRetentionOption.DAYS_7, global.retentionOption)
        assertEquals(LockScreenPrivacyPolicy.APP_NAME_ONLY, global.lockScreenPolicy)
        assertEquals(23, global.quietHours.startHour)
        assertEquals(6, global.quietHours.endHour)

        val rule = reloaded.ruleFor("com.whatsapp")
        assertTrue(rule.processNotifications)
        assertTrue(rule.automaticAnnouncement)
        assertFalse(rule.readContent)
        assertTrue(rule.saveFullContent)
    }

    @Test
    fun t04_grammarProvider_addsNotificationQueriesForAllowedApps_andPreservesEmptyStatus() {
        var invalidated = false
        lateinit var grammarProvider: VoiceCommandGrammarProvider
        val repoWithInvalidation = NotificationPreferencesRepository(
            store = InMemoryNotificationPreferencesStore(),
            onRulesChanged = {
                invalidated = true
                grammarProvider.invalidateCommands()
            },
        )
        grammarProvider = VoiceCommandGrammarProvider(
            commandRepository = commandRepository,
            installedAppResolver = fakeAppResolver,
            notificationPreferencesRepository = repoWithInvalidation,
        )

        // Empty inputs remain EMPTY (no leaked static notification phrases)
        val emptySnapshot = grammarProvider.buildFromData(emptyList(), emptyList())
        assertEquals(GrammarBuildStatus.EMPTY, emptySnapshot.status)

        // Enable WhatsApp in notification rules -> triggers invalidation & injects app query phrases
        repoWithInvalidation.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
            ),
        )
        assertTrue(invalidated)

        val snapshot = runBlocking { grammarProvider.refreshSnapshot(forceAppRefresh = true) }
        assertEquals(GrammarBuildStatus.READY, snapshot.status)
        assertTrue(snapshot.phrases.contains("read my latest notifications"))
        assertTrue(snapshot.phrases.contains("stop reading notifications"))
        assertTrue(snapshot.phrases.contains("read whatsapp notifications"))
        assertTrue(snapshot.phrases.contains("notifications from whatsapp"))
        assertFalse(snapshot.phrases.contains("read slack notifications"))
        assertTrue(snapshot.uniquePhraseCount <= VoiceCommandGrammarProvider.DEFAULT_MAX_UNIQUE_PHRASES)
        assertTrue(snapshot.grammarJsonBytes <= VoiceCommandGrammarProvider.DEFAULT_MAX_GRAMMAR_JSON_BYTES)
    }

    // -------------------------------------------------------------------------
    // 3. EXTRACTION, SANITIZATION & OS REDACTION
    // -------------------------------------------------------------------------

    @Test
    fun t05_extractor_ignoresSelfSummaryOngoing_sanitizesMessagingStyle_andRespectsOsRedaction() {
        var deviceLocked = false
        val extractor = NotificationPayloadExtractor(
            selfPackageName = "com.jarvis.assistant",
            appLabelLookup = { pkg ->
                when (pkg) {
                    "com.whatsapp" -> "WhatsApp"
                    else -> pkg
                }
            },
            isDeviceLockedProvider = { deviceLocked },
        )

        // 1. Self package ignored
        val selfNotif = Notification.Builder(context, "c").setContentTitle("Jarvis").setContentText("Running").build()
        val selfSbn = buildSbn("com.jarvis.assistant", 1, selfNotif, 1_000L)
        assertTrue(extractor.extract(selfSbn) is ExtractionResult.Ignored)

        // 2. Group summary ignored
        val summaryNotif = Notification.Builder(context, "c")
            .setContentTitle("Summary")
            .setGroupSummary(true)
            .build()
        assertTrue(extractor.extract(buildSbn("com.whatsapp", 2, summaryNotif, 2_000L)) is ExtractionResult.Ignored)

        // 3. Ongoing / foreground service ignored
        val ongoingNotif = Notification.Builder(context, "c")
            .setContentTitle("Call")
            .setOngoing(true)
            .build()
        assertTrue(extractor.extract(buildSbn("com.whatsapp", 3, ongoingNotif, 3_000L)) is ExtractionResult.Ignored)

        // 4. MessagingStyle with Spanned + control chars extracted & sanitized
        val msgBundle = Bundle().apply {
            putParcelable("sender_person", Person.Builder().setName("Alice\u0007").build())
            putCharSequence("text", SpannableString("Meet\u0000 at   5 PM!"))
            putLong("time", 4_000L)
        }
        val msgNotif = Notification.Builder(context, "c")
            .setContentTitle("WhatsApp")
            .setExtras(
                Bundle().apply {
                    putCharSequence(Notification.EXTRA_CONVERSATION_TITLE, "Family Chat")
                    putParcelableArray(Notification.EXTRA_MESSAGES, arrayOf(msgBundle))
                },
            )
            .build()
        val extracted = extractor.extract(buildSbn("com.whatsapp", 4, msgNotif, 4_000L)) as ExtractionResult.Extracted
        assertEquals("WhatsApp", extracted.snapshot.appLabel)
        assertEquals("Family Chat", extracted.snapshot.title)
        assertEquals("Alice", extracted.snapshot.senderName)
        assertEquals("Meet at 5 PM!", extracted.snapshot.body)
        assertEquals(ContentAvailability.AVAILABLE, extracted.snapshot.contentAvailability)

        // 5. VISIBILITY_PRIVATE + locked -> REDACTED (no raw text extracted)
        deviceLocked = true
        val privateNotif = Notification.Builder(context, "c")
            .setContentTitle("Secret Title")
            .setContentText("Secret OTP 123456")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        val redacted = extractor.extract(buildSbn("com.whatsapp", 5, privateNotif, 5_000L)) as ExtractionResult.Extracted
        assertEquals(ContentAvailability.REDACTED, redacted.snapshot.contentAvailability)
        assertNull(redacted.snapshot.title)
        assertNull(redacted.snapshot.body)
    }

    // -------------------------------------------------------------------------
    // 4. AES-256-GCM CRYPTO, ROOM MIGRATION_2_3, RETENTION & PURGE
    // -------------------------------------------------------------------------

    @Test
    fun t06_aesGcmCrypto_usesRandomIv_andFailsClosedOnTamperWrongAppOrDeletedKey() {
        val blob1 = contentCrypto.encrypt("com.whatsapp", "Hello Jarvis")!!
        val blob2 = contentCrypto.encrypt("com.whatsapp", "Hello Jarvis")!!
        assertFalse("Fresh random IV required per encryption", blob1.iv.contentEquals(blob2.iv))
        assertEquals("Hello Jarvis", contentCrypto.decrypt("com.whatsapp", blob1))
        assertEquals("Hello Jarvis", contentCrypto.decrypt("com.whatsapp", blob2))

        // Wrong app key -> fail closed (null)
        assertNull(contentCrypto.decrypt("com.Slack", blob1))

        // Tampered ciphertext -> GCM auth tag fails -> null
        val tampered = blob1.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        assertNull(contentCrypto.decrypt("com.whatsapp", EncryptedPayloadBlob(blob1.iv, tampered)))

        // Deleted key -> unrecoverable (null)
        contentCrypto.deleteKeyForApp("com.whatsapp")
        assertFalse(contentCrypto.hasKeyForApp("com.whatsapp"))
        assertNull(contentCrypto.decrypt("com.whatsapp", blob1))
    }

    @Test
    fun t07_roomMigration_v2ToV3_preservesExistingTablesAndCreatesNotificationHistory() = runBlocking {
        val dbFile = File(context.cacheDir, "migration_v2_to_v3_test_${System.nanoTime()}.db")
        if (dbFile.exists()) dbFile.delete()

        // Create authentic v2 SQLite database with commands, aliases, execution_logs
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `commands` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `intent_id` TEXT NOT NULL,
                `display_name` TEXT NOT NULL,
                `description` TEXT NOT NULL,
                `category` TEXT NOT NULL,
                `action_type` TEXT NOT NULL,
                `target_app_name` TEXT,
                `target_package_name` TEXT,
                `is_enabled` INTEGER NOT NULL,
                `is_built_in` INTEGER NOT NULL,
                `requires_confirmation` INTEGER NOT NULL,
                `created_at` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        rawDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_commands_intent_id` ON `commands` (`intent_id`)")
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_commands_category` ON `commands` (`category`)")
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_commands_is_enabled` ON `commands` (`is_enabled`)")
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `aliases` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `command_id` INTEGER NOT NULL,
                `original_phrase` TEXT NOT NULL,
                `normalized_phrase` TEXT NOT NULL,
                `created_at` INTEGER NOT NULL,
                FOREIGN KEY(`command_id`) REFERENCES `commands`(`id`) ON UPDATE CASCADE ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_aliases_command_id` ON `aliases` (`command_id`)")
        rawDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_aliases_normalized_phrase` ON `aliases` (`normalized_phrase`)")
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `execution_logs` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `command_id` INTEGER,
                `intent_id` TEXT NOT NULL,
                `display_name` TEXT NOT NULL,
                `action_type` TEXT NOT NULL,
                `original_input` TEXT NOT NULL,
                `execution_status` TEXT NOT NULL,
                `execution_source` TEXT NOT NULL,
                `error_explanation` TEXT,
                `timestamp` INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_execution_logs_timestamp` ON `execution_logs` (`timestamp`)")
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_execution_logs_execution_status` ON `execution_logs` (`execution_status`)")

        rawDb.execSQL(
            "INSERT INTO commands (id, intent_id, display_name, description, category, action_type, target_app_name, target_package_name, is_enabled, is_built_in, requires_confirmation, created_at, updated_at) " +
                "VALUES (1, 'CUSTOM_HOME', 'Return Home', 'Go Home', 'SYSTEM', 'RETURN_HOME', NULL, NULL, 1, 0, 0, 12345, 12345)",
        )
        rawDb.execSQL(
            "INSERT INTO aliases (command_id, original_phrase, normalized_phrase, created_at) VALUES (1, 'Go home', 'go home', 12345)",
        )
        rawDb.execSQL(
            "INSERT INTO execution_logs (command_id, intent_id, display_name, action_type, original_input, execution_status, execution_source, error_explanation, timestamp) " +
                "VALUES (1, 'CUSTOM_HOME', 'Return Home', 'RETURN_HOME', 'go home', 'SUCCESS', 'TEXT_TEST', NULL, 12345)",
        )
        rawDb.version = 2
        rawDb.close()

        val migratedDb = Room.databaseBuilder(context, JarvisDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .addMigrations(*JarvisDatabase.MIGRATIONS)
            .build()

        try {
            val commands = migratedDb.commandDao().observeCommands("", null).first()
            assertEquals(1, commands.size)
            assertEquals("CUSTOM_HOME", commands.first().command.intentId)
            assertEquals("go home", commands.first().aliases.first().normalizedPhrase)

            val execLogs = migratedDb.executionLogDao().observeAll().first()
            assertEquals(1, execLogs.size)
            assertEquals("CUSTOM_HOME", execLogs.first().intentId)

            val legacyTableStillPresent = migratedDb.openHelper.readableDatabase
                .query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='notification_history'")
                .use { it.moveToFirst() }
            assertFalse(legacyTableStillPresent)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun t08_historyRepository_enforcesMetadataOnlyDefault_purgePerApp_retentionCap_andIsolatedClearAll() = runBlocking {
        prefsRepository.updateGlobalSettings {
            it.copy(
                masterEnabled = true,
                historyEnabled = true,
                retentionOption = NotificationRetentionOption.DAYS_3,
            )
        }
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
                saveFullContent = false,
            ),
        )
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.Slack",
                appLabel = "Slack",
                processNotifications = true,
                saveFullContent = true,
            ),
        )

        // WhatsApp saveFullContent == false -> stores metadata ONLY, zero encrypted blobs
        notifHistoryRepository.saveSnapshot(
            snapshot = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", title = "Alice", body = "Secret", postTimeMs = fakeClockMs),
            saveEncryptedContent = false,
            nowMs = fakeClockMs,
        )
        val waRaw = notificationDatabase.notificationHistoryDao().getRecentForPackage("com.whatsapp")
        assertEquals(1, waRaw.size)
        assertFalse(waRaw.first().hasContent)
        assertNull(waRaw.first().encryptedTitle)
        assertNull(waRaw.first().encryptedBody)

        // Slack saveFullContent == true -> stores AES-256-GCM ciphertext, not plaintext
        notifHistoryRepository.saveSnapshot(
            snapshot = makeSnapshot(pkg = "com.Slack", appLabel = "Slack", title = "Deploy", body = "Build green", postTimeMs = fakeClockMs),
            saveEncryptedContent = true,
            nowMs = fakeClockMs,
        )
        val slackRaw = notificationDatabase.notificationHistoryDao().getRecentForPackage("com.Slack")
        assertEquals(1, slackRaw.size)
        assertTrue(slackRaw.first().hasContent)
        assertNotNull(slackRaw.first().encryptedBody)
        assertFalse(String(slackRaw.first().encryptedBody!!).contains("Build green"))

        val history = notifHistoryRepository.observeHistory().first()
        assertEquals(2, history.size)
        val slackItem = history.first { it.packageName == "com.Slack" }
        assertEquals("Build green", slackItem.body)

        // Purge encrypted content for Slack -> deletes key & clears blobs without wiping row or commands
        notifHistoryRepository.purgeContentForApp("com.Slack")
        assertFalse(contentCrypto.hasKeyForApp("com.Slack"))
        val slackAfterPurge = notificationDatabase.notificationHistoryDao().getRecentForPackage("com.Slack").first()
        assertFalse(slackAfterPurge.hasContent)
        assertNull(slackAfterPurge.encryptedBody)

        // Expired rows outside 3-day retention deleted on enforceRetentionAndCap
        val fourDaysAgo = fakeClockMs - (4L * 24L * 60L * 60L * 1_000L)
        notifHistoryRepository.saveSnapshot(
            snapshot = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "old_key", title = "Old", body = "Old", postTimeMs = fourDaysAgo),
            saveEncryptedContent = false,
            nowMs = fakeClockMs,
        )
        assertNull(notificationDatabase.notificationHistoryDao().getRecentForPackage("com.whatsapp").firstOrNull { it.notificationKey == "old_key" })

        // Clear all notification history MUST NOT delete Room commands/aliases
        val commandCountBefore = commandRepository.observeCommands().first().size
        notifHistoryRepository.clearAllHistory()
        assertEquals(0, notificationDatabase.notificationHistoryDao().observeCount().first())
        assertEquals(commandCountBefore, commandRepository.observeCommands().first().size)
    }

    // -------------------------------------------------------------------------
    // 5. LOCK SCREEN & QUIET HOURS PRIVACY POLICIES
    // -------------------------------------------------------------------------

    @Test
    fun t09_privacyPolicy_lockScreenFailClosed_andMidnightQuietHoursEvaluation() {
        val androidLockProvider = AndroidDeviceLockStateProvider(context)
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        shadowOf(km).setIsDeviceLocked(true)
        assertTrue(androidLockProvider.isDeviceLocked())
        shadowOf(km).setIsDeviceLocked(false)
        assertFalse(androidLockProvider.isDeviceLocked())

        // Midnight-crossing quiet hours: 22:00 – 07:00
        val quiet = QuietHoursConfig(enabled = true, startHour = 22, startMinute = 0, endHour = 7, endMinute = 0)
        assertTrue(QuietHoursEvaluator.isQuietHoursActiveAtLocalTime(quiet, 22, 0))
        assertTrue(QuietHoursEvaluator.isQuietHoursActiveAtLocalTime(quiet, 23, 59))
        assertTrue(QuietHoursEvaluator.isQuietHoursActiveAtLocalTime(quiet, 3, 30))
        assertTrue(QuietHoursEvaluator.isQuietHoursActiveAtLocalTime(quiet, 6, 59))
        assertFalse(QuietHoursEvaluator.isQuietHoursActiveAtLocalTime(quiet, 7, 0))
        assertFalse(QuietHoursEvaluator.isQuietHoursActiveAtLocalTime(quiet, 14, 0))
    }

    @Test
    fun t10_processingCoordinator_enforcesLockScreenPolicies_quietHours_initialSync_grouping_removal_andQueueCap() = runBlocking {
        prefsRepository.updateGlobalSettings {
            it.copy(
                masterEnabled = true,
                autoAnnounceEnabled = true,
                groupRapidEnabled = false,
                historyEnabled = true,
                lockScreenPolicy = LockScreenPrivacyPolicy.SILENCE,
            )
        }
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
                automaticAnnouncement = true,
                readContent = true,
                saveFullContent = true,
            ),
        )

        var bgActive = true
        val startedAt = fakeClockMs - 1_000L
        var queueCallbacks = 0
        val coordinator = NotificationProcessingCoordinator(
            accessChecker = fakeAccessChecker,
            preferencesRepository = prefsRepository,
            historyRepository = notifHistoryRepository,
            lockStateProvider = fakeLockProvider,
            isBackgroundAssistantActive = { bgActive },
            backgroundAssistantStartedAtMs = { startedAt },
            isSpokenResponsesEnabled = { true },
            onAnnouncementQueued = { queueCallbacks++ },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { fakeClockMs },
            timeZone = TimeZone.getTimeZone("UTC"),
            rapidGroupingWindowMs = 0L,
        )

        // 1. Initial sync NEVER queues automatic voice announcement
        coordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_init", postTimeMs = fakeClockMs, isInitialSync = true),
        )
        assertEquals(0, coordinator.pendingQueueSize())
        assertNull(coordinator.pollNextPlayableAnnouncement())

        // 2. Pre-start backlog before Background Assistant started NEVER auto-speaks
        coordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_old", postTimeMs = startedAt - 5_000L),
        )
        assertEquals(0, coordinator.pendingQueueSize())

        // 3. Background Assistant stopped -> saves history, NEVER auto-speaks
        bgActive = false
        coordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_stopped", postTimeMs = fakeClockMs),
        )
        assertEquals(0, coordinator.pendingQueueSize())
        bgActive = true

        // 4. Device locked + SILENCE -> suppressed
        fakeLockProvider.locked = true
        coordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_locked_silence", body = "Top secret", postTimeMs = fakeClockMs + 10L),
        )
        assertEquals(0, coordinator.pendingQueueSize())

        // 5. Device locked + APP_NAME_ONLY -> announces app label ONLY (never content even when readContent=true)
        prefsRepository.updateGlobalSettings { it.copy(lockScreenPolicy = LockScreenPrivacyPolicy.APP_NAME_ONLY) }
        coordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_locked_name", title = "Alice", body = "Private PIN 9999", postTimeMs = fakeClockMs + 20L),
        )
        val appOnlyAnnouncement = coordinator.pollNextPlayableAnnouncement()!!
        assertTrue(appOnlyAnnouncement.spokenText.contains("WhatsApp"))
        assertFalse(appOnlyAnnouncement.spokenText.contains("9999"))
        assertFalse(appOnlyAnnouncement.spokenText.contains("Alice"))

        // 6. Unlocked + readContent=true -> includes content
        fakeLockProvider.locked = false
        coordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_unlocked", title = "Alice", body = "Dinner at 8", postTimeMs = fakeClockMs + 30L),
        )
        val unlockedAnnouncement = coordinator.pollNextPlayableAnnouncement()!!
        assertTrue(unlockedAnnouncement.spokenText.contains("Dinner at 8"))

        // 7. Removal before playback evicts queued announcement & marks DB row removed
        coordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_remove", title = "Bob", body = "Ping", postTimeMs = fakeClockMs + 40L),
        )
        assertEquals(1, coordinator.pendingQueueSize())
        coordinator.onNotificationRemoved("k_remove")
        assertEquals(0, coordinator.pendingQueueSize())
        val removedDb = notificationDatabase.notificationHistoryDao().getRecentForPackage("com.whatsapp").first { it.notificationKey == "k_remove" }
        assertTrue(removedDb.wasRemoved)

        // 8. Bounded FIFO queue capped at MAX_PENDING_QUEUE_SIZE (10)
        for (i in 1..13) {
            coordinator.onNotificationReceived(
                makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "k_cap_$i", title = "T$i", body = "Body $i", postTimeMs = fakeClockMs + 100L + i),
            )
        }
        assertEquals(NotificationProcessingCoordinator.MAX_PENDING_QUEUE_SIZE, coordinator.pendingQueueSize())
    }

    @Test
    fun t11_processingCoordinator_rapidGrouping_andQuietHoursSuppression() = runBlocking {
        // Pick a UTC timestamp specifically at 23:30 UTC
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.MAY, 10, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        var nowUtc = cal.timeInMillis

        prefsRepository.updateGlobalSettings {
            it.copy(
                masterEnabled = true,
                autoAnnounceEnabled = true,
                groupRapidEnabled = true,
                historyEnabled = true,
                quietHours = QuietHoursConfig(enabled = true, startHour = 22, endHour = 7),
            )
        }
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
                automaticAnnouncement = true,
                readContent = true,
            ),
        )

        val groupedCoordinator = NotificationProcessingCoordinator(
            accessChecker = fakeAccessChecker,
            preferencesRepository = prefsRepository,
            historyRepository = notifHistoryRepository,
            lockStateProvider = fakeLockProvider,
            isBackgroundAssistantActive = { true },
            backgroundAssistantStartedAtMs = { nowUtc - 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { nowUtc },
            timeZone = TimeZone.getTimeZone("UTC"),
            rapidGroupingWindowMs = 60L,
        )

        // Rapid burst of 3 notifications in daytime -> collapses into 1 grouped announcement
        groupedCoordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "g1", body = "One", postTimeMs = nowUtc),
        )
        groupedCoordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "g2", body = "Two", postTimeMs = nowUtc + 10L),
        )
        groupedCoordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "g3", body = "Three", postTimeMs = nowUtc + 20L),
        )
        delay(150L)
        assertEquals(1, groupedCoordinator.pendingQueueSize())
        val grouped = groupedCoordinator.pollNextPlayableAnnouncement()!!
        assertEquals("You have 3 new notifications from WhatsApp, sir.", grouped.spokenText)

        // Quiet hours at 23:30 UTC suppresses automatic announcements
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 30)
        nowUtc = cal.timeInMillis
        groupedCoordinator.onNotificationReceived(
            makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "q1", body = "Night ping", postTimeMs = nowUtc),
        )
        delay(120L)
        assertEquals(0, groupedCoordinator.pendingQueueSize())
    }

    // -------------------------------------------------------------------------
    // 6. VOICE QUERIES, AUDIO PRIORITY ISOLATION & BACKGROUND ASSISTANT
    // -------------------------------------------------------------------------

    @Test
    fun t12_voiceCommandMatchers_andQueryHandler_enforceAllPrivacyRulesAndStopIsolation() = runBlocking {
        assertEquals(NotificationVoiceCommand.CountNotifications, NotificationCommandMatchers.match("How many new notifications do I have"))
        assertEquals(NotificationVoiceCommand.ReadLatestNotifications, NotificationCommandMatchers.match("Read my latest notifications"))
        assertEquals(NotificationVoiceCommand.StopNotificationReading, NotificationCommandMatchers.match("Stop reading notifications"))
        assertEquals(
            NotificationVoiceCommand.ReadAppNotifications("whatsapp"),
            NotificationCommandMatchers.match("Read WhatsApp notifications"),
        )
        assertEquals(
            NotificationVoiceCommand.ReadAppNotifications("slack"),
            NotificationCommandMatchers.match("Notifications from Slack"),
        )
        assertNull(NotificationCommandMatchers.match("Open Spotify"))

        var stopNotificationOnlyCalls = 0
        val queryHandler = NotificationVoiceQueryHandler(
            accessChecker = fakeAccessChecker,
            preferencesRepository = prefsRepository,
            historyRepository = notifHistoryRepository,
            installedAppResolver = fakeAppResolver,
            onStopNotificationSpeechOnly = { stopNotificationOnlyCalls++ },
            clockMs = { fakeClockMs },
        )

        // 1. Access denied -> explicit message
        fakeAccessChecker.granted = false
        assertEquals(
            NotificationAnnouncementFormatter.ACCESS_REQUIRED_RESPONSE,
            queryHandler.handle(NotificationVoiceCommand.CountNotifications),
        )
        fakeAccessChecker.granted = true

        // 2. Master off -> disabled message
        assertEquals(
            NotificationAnnouncementFormatter.FEATURE_DISABLED_RESPONSE,
            queryHandler.handle(NotificationVoiceCommand.ReadLatestNotifications),
        )

        // 3. Enable master + history + WhatsApp(readContent=false, saveFullContent=false) + Slack(read=true, save=true)
        prefsRepository.updateGlobalSettings { it.copy(masterEnabled = true, historyEnabled = true) }
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
                readContent = false,
                saveFullContent = false,
            ),
        )
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.Slack",
                appLabel = "Slack",
                processNotifications = true,
                readContent = true,
                saveFullContent = true,
            ),
        )
        notifHistoryRepository.saveSnapshot(
            snapshot = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "wa1", title = "Alice", body = "Hidden body", postTimeMs = fakeClockMs),
            saveEncryptedContent = false,
            nowMs = fakeClockMs,
        )
        notifHistoryRepository.saveSnapshot(
            snapshot = makeSnapshot(
                pkg = "com.Slack",
                appLabel = "Slack",
                key = "sl1",
                contentAvailability = ContentAvailability.REDACTED,
                title = null,
                body = null,
                postTimeMs = fakeClockMs + 50L,
            ),
            saveEncryptedContent = true,
            nowMs = fakeClockMs,
        )

        assertTrue(queryHandler.handle(NotificationVoiceCommand.CountNotifications).contains("2 saved notifications"))

        val waReply = queryHandler.handle(NotificationVoiceCommand.ReadAppNotifications("WhatsApp"))
        assertTrue(waReply.contains("metadata only because content reading is disabled"))
        assertFalse(waReply.contains("Hidden body"))

        val slackReply = queryHandler.handle(NotificationVoiceCommand.ReadAppNotifications("Slack"))
        assertTrue(slackReply.contains("redacted by Android"))

        // 4. Stop reading notifications invokes ONLY isolated stop callback
        val stopReply = queryHandler.handle(NotificationVoiceCommand.StopNotificationReading)
        assertEquals(NotificationAnnouncementFormatter.STOP_READING_RESPONSE, stopReply)
        assertEquals(1, stopNotificationOnlyCalls)
    }

    @Test
    fun t13_audioOutputCoordinator_stopNotificationPlaybackOnly_neverInterruptsCommandResponse() = runBlocking {
        val queue = VoiceResponseQueue()
        val fakeTts = NiFakeTtsAdapter(
            candidates = listOf(OfflineVoiceResolver.VoiceCandidate("en-us-local", "en", "US", false, emptySet())),
            autoCompleteSpeak = false,
        )
        val ttsEngine = AndroidTextToSpeechEngine(context, NiMemoryVoiceConfigStore(), fakeTts)
        val greetingManager = GreetingAudioManager(
            assetSource = NiFakeGreetingAssetSource(context),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val coordinator = JarvisAudioOutputCoordinator(greetingManager, ttsEngine, NiFakeAudioFocusController())
        assertTrue(coordinator.initializeTts())

        // Verify priority enum ordering: PREVIEW < NOTIFICATION_ANNOUNCEMENT < COMMAND_RESPONSE < GREETING
        assertTrue(PlaybackPriority.PREVIEW.level < PlaybackPriority.NOTIFICATION_ANNOUNCEMENT.level)
        assertTrue(PlaybackPriority.NOTIFICATION_ANNOUNCEMENT.level < PlaybackPriority.COMMAND_RESPONSE.level)
        assertTrue(PlaybackPriority.COMMAND_RESPONSE.level < PlaybackPriority.GREETING.level)

        // Start active COMMAND_RESPONSE
        val cmdDeferred = async(Dispatchers.IO) {
            coordinator.speakTextAndWait("Opening Spotify, sir.", priority = PlaybackPriority.COMMAND_RESPONSE)
        }
        awaitCondition { fakeTts.spokenTexts.contains("Opening Spotify, sir.") }

        // Calling stopNotificationPlaybackOnly MUST NOT stop COMMAND_RESPONSE
        coordinator.stopNotificationPlaybackOnly()
        assertFalse(fakeTts.stopCalled)
        fakeTts.triggerDone()
        assertTrue(cmdDeferred.await() is SpeechPlaybackResult.Completed)

        // Now start active NOTIFICATION_ANNOUNCEMENT -> stopNotificationPlaybackOnly stops it
        fakeTts.stopCalled = false
        val notifDeferred = async(Dispatchers.IO) {
            coordinator.speakTextAndWait("New notification from WhatsApp, sir.", priority = PlaybackPriority.NOTIFICATION_ANNOUNCEMENT)
        }
        awaitCondition { fakeTts.spokenTexts.contains("New notification from WhatsApp, sir.") }
        coordinator.stopNotificationPlaybackOnly()
        assertTrue(fakeTts.stopCalled)
        assertEquals(SpeechPlaybackResult.Cancelled, notifDeferred.await())
        assertEquals(0, queue.size())
    }

    @Test
    fun t14_backgroundAssistantCoordinator_queuesDuringConversation_speaksInStandby_andIsolatedStopPreservesAssistant() {
        val timeline = Collections.synchronizedList(mutableListOf<String>())
        val wakeSession = NiFakeWakeSession(timeline)
        val captureSession = NiFakeCaptureSession(timeline)
        val bgRepo = BackgroundAssistantRepository(NiMemoryBgStore())
        val ownership = BackgroundAudioOwnershipController(AudioOwnershipCoordinator())
        val execCoord = CommandExecutionCoordinator(commandRepository, NiFakeDeviceExecutor(), executionHistoryRepository)
        val bridge = SpeechCommandBridge(CommandInterpreter(commandRepository))

        val ttsAdapter = NiFakeTtsAdapter(
            candidates = listOf(OfflineVoiceResolver.VoiceCandidate("en-us-local", "en", "US", false, emptySet())),
            autoCompleteSpeak = true,
            timeline = timeline,
        )
        val ttsEngine = AndroidTextToSpeechEngine(context, NiMemoryVoiceConfigStore(), ttsAdapter)
        val greetingManager = GreetingAudioManager(
            assetSource = NiFakeGreetingAssetSource(context, createWavBytes()),
            playerFactory = { NiFakeMediaPlayer(timeline) },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val audioCoord = JarvisAudioOutputCoordinator(greetingManager, ttsEngine, NiFakeAudioFocusController())
        runBlocking { audioCoord.initializeTts() }

        prefsRepository.updateGlobalSettings {
            it.copy(masterEnabled = true, autoAnnounceEnabled = true, groupRapidEnabled = false, historyEnabled = true)
        }
        prefsRepository.setAppRule(
            AppNotificationRule(
                packageName = "com.whatsapp",
                appLabel = "WhatsApp",
                processNotifications = true,
                automaticAnnouncement = true,
                readContent = true,
                saveFullContent = true,
            ),
        )

        lateinit var bgCoordinator: BackgroundAssistantCoordinator
        val notifCoordinator = NotificationProcessingCoordinator(
            accessChecker = fakeAccessChecker,
            preferencesRepository = prefsRepository,
            historyRepository = notifHistoryRepository,
            lockStateProvider = fakeLockProvider,
            isBackgroundAssistantActive = { bgCoordinator.isRunning() },
            backgroundAssistantStartedAtMs = { bgCoordinator.startedAtMs() },
            isSpokenResponsesEnabled = { audioCoord.configuration.value.spokenResponsesEnabled },
            onAnnouncementQueued = { bgCoordinator.notifyNotificationQueued() },
            onStopNotificationSpeechOnly = { audioCoord.stopNotificationPlaybackOnly() },
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { fakeClockMs },
            rapidGroupingWindowMs = 0L,
        )
        val queryHandler = NotificationVoiceQueryHandler(
            accessChecker = fakeAccessChecker,
            preferencesRepository = prefsRepository,
            historyRepository = notifHistoryRepository,
            installedAppResolver = fakeAppResolver,
            onStopNotificationSpeechOnly = { notifCoordinator.stopNotificationReadingOnly() },
            clockMs = { fakeClockMs },
        )

        bgCoordinator = BackgroundAssistantCoordinator(
            wakeSession = wakeSession,
            commandCaptureSession = captureSession,
            ownershipController = ownership,
            speechCommandBridge = bridge,
            executionCoordinator = execCoord,
            microphonePermissionManager = NiFakeMicPerm(true),
            notificationPermissionChecker = NiFakeNotifPerm(true),
            repository = bgRepo,
            audioOutputCoordinator = audioCoord,
            ioDispatcher = Dispatchers.Unconfined,
            clockMs = { fakeClockMs },
            rearmCooldownMs = 0L,
            postTtsGuardMs = 0L,
            continuousConversationEnabled = true,
            notificationProcessingCoordinator = notifCoordinator,
            notificationVoiceQueryHandler = queryHandler,
        )

        try {
            bgCoordinator.start()
            awaitCondition { bgRepo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }

            // 1. In standby, notification pauses wake word -> speaks announcement -> returns to WAKE_WORD_STANDBY
            runBlocking {
                notifCoordinator.onNotificationReceived(
                    makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "standby_1", title = "Alice", body = "Hey there", postTimeMs = fakeClockMs + 50L),
                )
            }
            awaitCondition {
                ttsAdapter.spokenTexts.any { it.contains("Hey there") } &&
                    bgRepo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY &&
                    wakeSession.isListening
            }

            // Verify WAKE_STOP preceded TTS_START for the notification announcement, then WAKE_START followed
            val ttsStartIdx = timeline.indexOfFirst { it.startsWith("TTS_START:") && it.contains("Hey there") }
            assertTrue(ttsStartIdx > 0)
            assertTrue(timeline.subList(0, ttsStartIdx).contains("WAKE_STOP"))

            // 2. During active conversation, incoming notification MUST NOT interrupt; drains only after STAND_BY
            val turn1Gate = CompletableDeferred<Unit>()
            val turn2Gate = CompletableDeferred<Unit>()
            captureSession.queuedResults.add(
                turn1Gate to CommandCaptureResult.Captured("stop reading notifications", 500L, endpointDetected = true, timedOut = false),
            )
            captureSession.queuedResults.add(
                turn2Gate to CommandCaptureResult.Captured("stand by", 500L, endpointDetected = true, timedOut = false),
            )

            bgCoordinator.handleWakeCallback(0.95f)
            awaitCondition { bgRepo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND }

            // Receive another notification while listening in active conversation
            runBlocking {
                notifCoordinator.onNotificationReceived(
                    makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "during_conv", title = "Bob", body = "Later note", postTimeMs = fakeClockMs + 100L),
                )
            }
            assertFalse(ttsAdapter.spokenTexts.any { it.contains("Later note") })

            // Say "stop reading notifications" -> clears queue & responds WITHOUT stopping Background Assistant!
            turn1Gate.complete(Unit)
            awaitCondition {
                ttsAdapter.spokenTexts.contains(NotificationAnnouncementFormatter.STOP_READING_RESPONSE) &&
                    bgRepo.currentSnapshot().conversationState == ConversationState.LISTENING_FOR_COMMAND
            }
            assertTrue(bgCoordinator.isRunning())
            assertEquals(0, notifCoordinator.pendingQueueSize())

            // Say "stand by" -> cleanly exits to WAKE_WORD_STANDBY
            turn2Gate.complete(Unit)
            awaitCondition { bgRepo.currentSnapshot().conversationState == ConversationState.WAKE_WORD_STANDBY }
            assertTrue(bgCoordinator.isRunning())
        } finally {
            bgCoordinator.stop()
        }
    }

    // -------------------------------------------------------------------------
    // 7. COMPOSE UI TESTS — SETTINGS PANEL, DIALOGS & HISTORY SCREEN
    // -------------------------------------------------------------------------

    @Test
    fun t15_composeSettingsPanel_disclosureDialog_andPurgeStoredContentDialog() {
        runBlocking {
            prefsRepository.updateGlobalSettings { it.copy(masterEnabled = true, historyEnabled = true) }
            prefsRepository.setAppRule(
                AppNotificationRule(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    processNotifications = true,
                    saveFullContent = true,
                ),
            )
            notifHistoryRepository.saveSnapshot(
                snapshot = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "ui1", title = "Alice", body = "Encrypted UI test", postTimeMs = fakeClockMs),
                saveEncryptedContent = true,
                nowMs = fakeClockMs,
            )
        }

        var openedHistory = false
        composeTestRule.setContent {
            SettingsScreen(
                deviceActionExecutor = NiFakeDeviceExecutor(),
                notificationAccessChecker = fakeAccessChecker,
                notificationPreferencesRepository = prefsRepository,
                notificationHistoryRepository = notifHistoryRepository,
                installedAppResolver = fakeAppResolver,
                onOpenNotificationHistory = { openedHistory = true },
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_screen_list").performScrollToIndex(5)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_notification_intelligence_panel").assertIsDisplayed()

        // Clicking Grant/Open Notification Access opens explicit Disclosure Dialog
        composeTestRule.onNodeWithTag("settings_notif_grant_access_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasTestTag("notif_disclosure_accept_button"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("notif_disclosure_accept_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("notif_disclosure_cancel_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasTestTag("notif_disclosure_accept_button"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty()
        }

        // Wait until Room stored-content flow + IO app resolver emit ENCRYPTED DATA badge
        composeTestRule.onNodeWithTag("settings_notif_app_search").performScrollTo()
        composeTestRule.onNodeWithTag("settings_notif_app_search").performTextReplacement("WhatsApp")
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasText("ENCRYPTED DATA"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("notif_toggle_save_com.whatsapp").performScrollTo()
        composeTestRule.onNodeWithTag("notif_toggle_save_com.whatsapp").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasTestTag("notif_purge_confirm_button"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("notif_purge_confirm_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("notif_purge_confirm_button").performClick()

        val purgeDeadline = System.currentTimeMillis() + 5_000L
        while (runBlocking { notifHistoryRepository.hasStoredContentForApp("com.whatsapp") } && System.currentTimeMillis() < purgeDeadline) {
            composeTestRule.waitForIdle()
            Thread.sleep(20L)
        }
        assertFalse(runBlocking { notifHistoryRepository.hasStoredContentForApp("com.whatsapp") })
        assertFalse(prefsRepository.ruleFor("com.whatsapp").saveFullContent)

        // Open History button triggers navigation callback
        composeTestRule.onNodeWithTag("settings_notif_open_history_button").performScrollTo()
        composeTestRule.onNodeWithTag("settings_notif_open_history_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(openedHistory)
    }

    @Test
    fun t16_composeNotificationHistoryScreen_displaysDecryptedMetadataRedacted_filters_andClears() {
        var idDecrypted = 0L
        var idMetadata = 0L
        var idRedacted = 0L
        val nowMs = System.currentTimeMillis()
        runBlocking {
            prefsRepository.updateGlobalSettings { it.copy(masterEnabled = true, historyEnabled = true) }
            prefsRepository.setAppRule(
                AppNotificationRule(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    processNotifications = true,
                    saveFullContent = true,
                ),
            )
            prefsRepository.setAppRule(
                AppNotificationRule(
                    packageName = "com.Slack",
                    appLabel = "Slack",
                    processNotifications = true,
                    saveFullContent = false,
                ),
            )
            idDecrypted = (
                notifHistoryRepository.saveSnapshot(
                    snapshot = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "h1", title = "Alice", body = "See you at 7", postTimeMs = nowMs),
                    saveEncryptedContent = true,
                    nowMs = nowMs,
                ) as com.jarvis.assistant.notifications.data.SaveNotificationResult.Saved
                ).id
            idMetadata = (
                notifHistoryRepository.saveSnapshot(
                    snapshot = makeSnapshot(pkg = "com.Slack", appLabel = "Slack", key = "h2", title = "Channel", body = "Hidden", postTimeMs = nowMs + 10L),
                    saveEncryptedContent = false,
                    nowMs = nowMs,
                ) as com.jarvis.assistant.notifications.data.SaveNotificationResult.Saved
                ).id
            idRedacted = (
                notifHistoryRepository.saveSnapshot(
                    snapshot = makeSnapshot(
                        pkg = "com.whatsapp",
                        appLabel = "WhatsApp",
                        key = "h3",
                        contentAvailability = ContentAvailability.REDACTED,
                        title = null,
                        body = null,
                        postTimeMs = nowMs + 20L,
                    ),
                    saveEncryptedContent = true,
                    nowMs = nowMs,
                ) as com.jarvis.assistant.notifications.data.SaveNotificationResult.Saved
                ).id
        }

        composeTestRule.setContent {
            NotificationHistoryScreen(
                onBack = {},
                historyRepository = notifHistoryRepository,
                preferencesRepository = prefsRepository,
                accessChecker = fakeAccessChecker,
            )
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasTestTag("notif_history_card_$idDecrypted"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("notification_history_list")
            .performScrollToNode(hasTestTag("notif_history_card_$idDecrypted"))
        composeTestRule.onNodeWithTag("notif_history_card_$idDecrypted").assertIsDisplayed()
        composeTestRule.onNodeWithText("See you at 7").assertIsDisplayed()

        composeTestRule.onNodeWithTag("notification_history_list")
            .performScrollToNode(hasTestTag("notif_history_card_$idMetadata"))
        composeTestRule.onNodeWithTag("notif_history_card_$idMetadata").assertIsDisplayed()
        composeTestRule.onNodeWithText("Metadata only (full text not stored)").assertIsDisplayed()

        composeTestRule.onNodeWithTag("notification_history_list")
            .performScrollToNode(hasTestTag("notif_history_card_$idRedacted"))
        composeTestRule.onNodeWithTag("notif_history_card_$idRedacted").assertIsDisplayed()
        composeTestRule.onNodeWithText("Redacted by Android").assertIsDisplayed()

        // Search filter narrows list
        composeTestRule.onNodeWithTag("notification_history_list")
            .performScrollToNode(hasTestTag("notif_history_search_input"))
        composeTestRule.onNodeWithTag("notif_history_search_input").performTextReplacement("Slack")
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasTestTag("notif_history_card_$idDecrypted"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeTestRule.onNodeWithTag("notif_history_card_$idMetadata").assertIsDisplayed()
        composeTestRule.onNodeWithTag("notif_history_card_$idDecrypted").assertDoesNotExist()

        // Clear all history dialog wipes DB
        composeTestRule.onNodeWithTag("notification_history_list")
            .performScrollToNode(hasTestTag("notif_history_clear_all_button"))
        composeTestRule.onNodeWithTag("notif_history_clear_all_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasTestTag("notif_clear_all_confirm_button"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("notif_clear_all_confirm_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasTestTag("notif_history_empty_card"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("notif_history_empty_card").assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // 8. GAP-REPAIR REGRESSION TESTS (t17 - t22)
    // -------------------------------------------------------------------------

    @Test
    fun t17_accessStatusCheckUnavailable_andManifestServiceContract() {
        assertFalse(NotificationAccessStatus.CHECK_UNAVAILABLE.isAccessible)
        assertFalse(NotificationAccessStatus.DENIED.isAccessible)
        assertTrue(NotificationAccessStatus.GRANTED_DISCONNECTED.isAccessible)
        assertTrue(NotificationAccessStatus.GRANTED_CONNECTED.isAccessible)
        assertEquals("CHECK UNAVAILABLE", NotificationAccessStatus.CHECK_UNAVAILABLE.displayLabel)

        val pm = context.packageManager
        val component = ComponentName(context, JarvisNotificationListenerService::class.java)
        val serviceInfo = pm.getServiceInfo(component, PackageManager.GET_META_DATA)
        assertEquals(Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE, serviceInfo.permission)
        assertFalse(serviceInfo.exported)

        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(requested.contains(Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE))
        assertFalse(requested.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertFalse(requested.contains("android.permission.READ_SMS"))
        assertFalse(requested.contains("android.permission.READ_CALL_LOG"))
        assertFalse(requested.contains("android.permission.READ_CONTACTS"))
        assertFalse(requested.contains("android.permission.SYSTEM_ALERT_WINDOW"))
        assertFalse(requested.contains("android.permission.ACCESS_FINE_LOCATION"))
        assertFalse(requested.contains("android.permission.MEDIA_CONTENT_CONTROL"))
    }

    @Test
    fun t18_payloadExtractor_malformedExtras_bigText_textLines_truncation_andAppLabelOverride() {
        var lookupCalls = 0
        val extractor = NotificationPayloadExtractor(
            selfPackageName = context.packageName,
            appLabelLookup = {
                lookupCalls++
                "LookupLabel"
            },
            isDeviceLockedProvider = { false },
        )

        // Malformed extras types (int for EXTRA_TITLE, Parcelable garbage in EXTRA_MESSAGES) must never crash
        val malformedNotif = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        malformedNotif.extras.putInt(Notification.EXTRA_TITLE, 42)
        malformedNotif.extras.putInt(Notification.EXTRA_TEXT, 99)
        malformedNotif.extras.putParcelableArray(
            Notification.EXTRA_MESSAGES,
            arrayOf(Bundle().apply { putInt("text", 123); putInt("sender", 456) }),
        )
        val malformedRes = extractor.extract(
            sbn = buildSbn("com.whatsapp", 101, malformedNotif, fakeClockMs),
            appLabelOverride = "WhatsApp",
        )
        assertTrue(malformedRes is ExtractionResult.Extracted)
        val malformedSnap = (malformedRes as ExtractionResult.Extracted).snapshot
        assertEquals("WhatsApp", malformedSnap.appLabel)
        assertEquals(0, lookupCalls)
        assertEquals(ContentAvailability.UNAVAILABLE, malformedSnap.contentAvailability)

        // EXTRA_BIG_TEXT + oversized truncation
        val longText = "A".repeat(700)
        val bigTextNotif = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Big Alert")
            .setContentText("short")
            .build()
        bigTextNotif.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, longText)
        val bigRes = extractor.extract(
            sbn = buildSbn("com.whatsapp", 102, bigTextNotif, fakeClockMs + 10L),
            appLabelOverride = "WhatsApp",
        ) as ExtractionResult.Extracted
        assertEquals("Big Alert", bigRes.snapshot.title)
        assertNotNull(bigRes.snapshot.body)
        assertTrue(bigRes.snapshot.body!!.length <= 500)
        assertEquals(0, lookupCalls)

        // EXTRA_TEXT_LINES fallback when EXTRA_TEXT / EXTRA_BIG_TEXT absent
        val linesNotif = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Inbox")
            .build()
        linesNotif.extras.putCharSequenceArray(
            Notification.EXTRA_TEXT_LINES,
            arrayOf("First line", "Second line"),
        )
        val linesRes = extractor.extract(
            sbn = buildSbn("com.Slack", 103, linesNotif, fakeClockMs + 20L),
            appLabelOverride = "Slack",
        ) as ExtractionResult.Extracted
        assertTrue(linesRes.snapshot.body.orEmpty().contains("First line"))
        assertTrue(linesRes.snapshot.body.orEmpty().contains("Second line"))
    }

    @Test
    fun t19_historyRepository_lateDedup_distinctIdenticalText_500Cap_andCorruptedCiphertextPurge() {
        runBlocking {
            prefsRepository.updateGlobalSettings { it.copy(masterEnabled = true, historyEnabled = true) }
            prefsRepository.setAppRule(
                AppNotificationRule(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    processNotifications = true,
                    readContent = true,
                    saveFullContent = true,
                ),
            )

            // 1. Late duplicate (>60s) with identical key/postTimeMs/content MUST dedup
            val snap1 = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "dup_k", title = "Alice", body = "Hi", postTimeMs = fakeClockMs)
            val first = notifHistoryRepository.saveSnapshot(snap1, saveEncryptedContent = true, nowMs = fakeClockMs)
            assertTrue(first is com.jarvis.assistant.notifications.data.SaveNotificationResult.Saved)
            val lateDup = notifHistoryRepository.saveSnapshot(snap1, saveEncryptedContent = true, nowMs = fakeClockMs + 120_000L)
            assertEquals(com.jarvis.assistant.notifications.data.SaveNotificationResult.Duplicate, lateDup)

            // 2. Distinct message with identical text (different postTimeMs) MUST be saved as a separate row
            val snap2 = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "dup_k", title = "Alice", body = "Hi", postTimeMs = fakeClockMs + 5_000L)
            val distinct = notifHistoryRepository.saveSnapshot(snap2, saveEncryptedContent = true, nowMs = fakeClockMs + 5_000L)
            assertTrue(distinct is com.jarvis.assistant.notifications.data.SaveNotificationResult.Saved)

            // 3. Corrupted ciphertext fails closed (no plaintext fallback, UNAVAILABLE) and purges encrypted columns on voice read
            val savedId = (first as com.jarvis.assistant.notifications.data.SaveNotificationResult.Saved).id
            notificationDatabase.openHelper.writableDatabase.execSQL(
                "UPDATE notification_history SET encrypted_body = X'DEADBEEF' WHERE id = $savedId",
            )
            val observed = notifHistoryRepository.observeHistory().first().first { it.id == savedId }
            assertFalse(observed.hasStoredEncryptedContent)
            assertEquals(ContentAvailability.UNAVAILABLE, observed.contentAvailability)
            assertNull(observed.body)

            notifHistoryRepository.getRecentForVoiceQuery(packageName = "com.whatsapp", limit = 5, nowMs = fakeClockMs + 10_000L)
            val rawAfterPurge = notificationDatabase.notificationHistoryDao().findDuplicateByFingerprint(snap1.dedupFingerprint)
            assertNotNull(rawAfterPurge)
            assertFalse(rawAfterPurge!!.hasContent)
            assertNull(rawAfterPurge.encryptedBody)
            assertNull(rawAfterPurge.encryptedTitle)

            // 4. Max 500 rows cap enforcement
            notifHistoryRepository.clearAllHistory()
            val baseTime = fakeClockMs
            for (i in 0 until 515) {
                notifHistoryRepository.saveSnapshot(
                    snapshot = makeSnapshot(
                        pkg = "com.whatsapp",
                        appLabel = "WhatsApp",
                        key = "cap_$i",
                        title = "User",
                        body = "Msg $i",
                        postTimeMs = baseTime + i,
                    ),
                    saveEncryptedContent = false,
                    nowMs = baseTime + i,
                )
            }
            notifHistoryRepository.enforceRetentionAndCap(nowMs = baseTime + 600)
            assertEquals(500, notifHistoryRepository.countActiveWithinRetention(nowMs = baseTime + 600))
        }
    }

    @Test
    fun t20_coordinator_midQueuePolicyDowngrade_revokedAccessClearsQueue_andRemovalDuringGrouping() {
        runBlocking {
            prefsRepository.updateGlobalSettings {
                it.copy(
                    masterEnabled = true,
                    autoAnnounceEnabled = true,
                    groupRapidEnabled = true,
                    lockScreenPolicy = LockScreenPrivacyPolicy.ALLOW_CONTENT,
                )
            }
            prefsRepository.setAppRule(
                AppNotificationRule(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    processNotifications = true,
                    automaticAnnouncement = true,
                    readContent = true,
                    saveFullContent = false,
                ),
            )
            fakeLockProvider.locked = false
            fakeAccessChecker.granted = true
            fakeAccessChecker.connected = true

            val coordinator = NotificationProcessingCoordinator(
                accessChecker = fakeAccessChecker,
                preferencesRepository = prefsRepository,
                historyRepository = notifHistoryRepository,
                lockStateProvider = fakeLockProvider,
                isBackgroundAssistantActive = { true },
                backgroundAssistantStartedAtMs = { fakeClockMs - 1_000L },
                clockMs = { fakeClockMs },
                rapidGroupingWindowMs = 150L,
            )

            // 1. Mid-queue policy downgrade: queued with content while unlocked, then locked with APP_NAME_ONLY -> body stripped!
            val noGroupCoordinator = NotificationProcessingCoordinator(
                accessChecker = fakeAccessChecker,
                preferencesRepository = prefsRepository,
                historyRepository = notifHistoryRepository,
                lockStateProvider = fakeLockProvider,
                isBackgroundAssistantActive = { true },
                backgroundAssistantStartedAtMs = { fakeClockMs - 1_000L },
                clockMs = { fakeClockMs },
                rapidGroupingWindowMs = 0L,
            )
            noGroupCoordinator.onNotificationReceived(
                makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "priv_1", title = "Bank", body = "Secret OTP 9911", postTimeMs = fakeClockMs),
            )
            assertEquals(1, noGroupCoordinator.pendingQueueSize())
            fakeLockProvider.locked = true
            prefsRepository.updateGlobalSettings { it.copy(lockScreenPolicy = LockScreenPrivacyPolicy.APP_NAME_ONLY) }
            val downgraded = noGroupCoordinator.pollNextPlayableAnnouncement()
            assertNotNull(downgraded)
            assertFalse(downgraded!!.includesContent)
            assertFalse(downgraded.spokenText.contains("Secret OTP 9911"))
            assertTrue(downgraded.spokenText.contains("WhatsApp"))

            // 2. Revoked access clears queued announcement on poll
            fakeLockProvider.locked = false
            noGroupCoordinator.onNotificationReceived(
                makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "priv_2", title = "Bob", body = "Hello", postTimeMs = fakeClockMs + 50L),
            )
            assertEquals(1, noGroupCoordinator.pendingQueueSize())
            fakeAccessChecker.granted = false
            assertNull(noGroupCoordinator.pollNextPlayableAnnouncement())
            assertEquals(0, noGroupCoordinator.pendingQueueSize())

            // 3. Removal during rapid grouping window suppresses announcement
            fakeAccessChecker.granted = true
            coordinator.onNotificationReceived(
                makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "grp_1", title = "Bob", body = "Delete me", postTimeMs = fakeClockMs + 100L),
            )
            coordinator.onNotificationRemoved("grp_1")
            delay(250L)
            assertEquals(0, coordinator.pendingQueueSize())
            coordinator.clearPendingAnnouncements()
            noGroupCoordinator.clearPendingAnnouncements()
        }
    }

    @Test
    fun t21_composeHomeScreen_notificationIntelligenceCard_showsHonestMetrics() {
        runBlocking {
            prefsRepository.updateGlobalSettings {
                it.copy(
                    masterEnabled = true,
                    autoAnnounceEnabled = true,
                    historyEnabled = true,
                    lockScreenPolicy = LockScreenPrivacyPolicy.APP_NAME_ONLY,
                )
            }
            prefsRepository.setAppRule(
                AppNotificationRule(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    processNotifications = true,
                    saveFullContent = false,
                ),
            )
            notifHistoryRepository.saveSnapshot(
                snapshot = makeSnapshot(pkg = "com.whatsapp", appLabel = "WhatsApp", key = "home_1", title = "A", body = "B", postTimeMs = System.currentTimeMillis()),
                saveEncryptedContent = false,
                nowMs = System.currentTimeMillis(),
            )
        }

        val fakeSpeechEngine = object : SpeechRecognitionEngine {
            private val _state = MutableStateFlow(SpeechEngineSnapshot())
            override val snapshot: StateFlow<SpeechEngineSnapshot> = _state.asStateFlow()
            override fun refreshPermissionStatus() = MicrophonePermissionStatus.GRANTED
            override fun recordPermissionDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.DENIED
            override fun openAppPermissionSettings() = Unit
            override suspend fun loadModel(): Boolean = false
            override fun unloadModel() = Unit
            override fun startListening(): Boolean = false
            override fun stopListening() = Unit
            override fun cancelListening() = Unit
            override fun clearTranscript() = Unit
            override fun onAppBackgrounded() = Unit
        }

        var historyOpened = false
        composeTestRule.setContent {
            HomeScreen(
                onNavigate = {},
                commandRepository = commandRepository,
                foundationRepository = FoundationRepository(),
                executionHistoryRepository = executionHistoryRepository,
                deviceActionExecutor = NiFakeDeviceExecutor(),
                speechRecognitionEngine = fakeSpeechEngine,
                notificationAccessChecker = fakeAccessChecker,
                notificationPreferencesRepository = prefsRepository,
                notificationHistoryRepository = notifHistoryRepository,
                onOpenNotificationHistory = { historyOpened = true },
            )
        }
        composeTestRule.onNodeWithTag("home_screen_list")
            .performScrollToNode(hasTestTag("home_notification_intelligence_panel"))
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule
                .onAllNodes(hasText("1 apps • 1 saved"), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("home_notification_intelligence_panel").assertIsDisplayed()
        composeTestRule.onNodeWithText("GRANTED • LISTENER CONNECTED").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_notif_open_history_button").performClick()
        assertTrue(historyOpened)
    }

    @Test
    fun t22_zeroPrivatePayloadLogging_acrossExtractEncryptAndProcess() {
        ShadowLog.clear()
        val secretTitle = "PRIVATE_BANK_ALERT_ZXQ"
        val secretBody = "OTP_CODE_847291_NEVER_LOG"
        val extractor = NotificationPayloadExtractor(
            selfPackageName = context.packageName,
            appLabelLookup = { "WhatsApp" },
            isDeviceLockedProvider = { false },
        )
        val notif = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(secretTitle)
            .setContentText(secretBody)
            .build()
        val extracted = extractor.extract(
            sbn = buildSbn("com.whatsapp", 777, notif, fakeClockMs),
            appLabelOverride = "WhatsApp",
        ) as ExtractionResult.Extracted

        runBlocking {
            prefsRepository.updateGlobalSettings { it.copy(masterEnabled = true, historyEnabled = true, autoAnnounceEnabled = true) }
            prefsRepository.setAppRule(
                AppNotificationRule(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    processNotifications = true,
                    automaticAnnouncement = true,
                    readContent = true,
                    saveFullContent = true,
                ),
            )
            val coordinator = NotificationProcessingCoordinator(
                accessChecker = fakeAccessChecker,
                preferencesRepository = prefsRepository,
                historyRepository = notifHistoryRepository,
                lockStateProvider = fakeLockProvider,
                isBackgroundAssistantActive = { true },
                backgroundAssistantStartedAtMs = { fakeClockMs - 1_000L },
                clockMs = { fakeClockMs },
                rapidGroupingWindowMs = 0L,
            )
            coordinator.onNotificationReceived(extracted.snapshot)
            val polled = coordinator.pollNextPlayableAnnouncement()
            assertNotNull(polled)
            coordinator.clearPendingAnnouncements()
        }

        val logs = ShadowLog.getLogs()
        assertFalse(logs.any { it.msg.orEmpty().contains(secretTitle) })
        assertFalse(logs.any { it.msg.orEmpty().contains(secretBody) })
    }

    // -------------------------------------------------------------------------
    // HELPERS & TEST FAKES
    // -------------------------------------------------------------------------

    private fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Suppress("DEPRECATION")
    private fun buildSbn(
        packageName: String,
        id: Int,
        notification: Notification,
        postTimeMs: Long,
    ): StatusBarNotification = StatusBarNotification(
        packageName,
        packageName,
        id,
        null,
        1000,
        1000,
        0,
        notification,
        Process.myUserHandle(),
        postTimeMs,
    )

    private fun makeSnapshot(
        pkg: String,
        appLabel: String,
        key: String = "$pkg:${System.nanoTime()}",
        title: String? = "Title",
        body: String? = "Body",
        contentAvailability: ContentAvailability = ContentAvailability.AVAILABLE,
        postTimeMs: Long = fakeClockMs,
        isInitialSync: Boolean = false,
    ): NotificationPayloadSnapshot = NotificationPayloadSnapshot(
        packageName = pkg,
        appLabel = appLabel,
        notificationKey = key,
        postTimeMs = postTimeMs,
        category = Notification.CATEGORY_MESSAGE,
        isOngoing = false,
        isGroupSummary = false,
        contentAvailability = contentAvailability,
        title = title,
        body = body,
        isInitialSync = isInitialSync,
        dedupFingerprint = NotificationPayloadExtractor.computeDedupFingerprint(
            packageName = pkg,
            notificationKey = key,
            postTimeMs = postTimeMs,
            category = Notification.CATEGORY_MESSAGE,
            title = title,
            body = body,
            availability = contentAvailability,
        ),
    )

    private fun createWavBytes(
        sampleRate: Int = 16000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
        numSamples: Int = 1600,
    ): ByteArray {
        val dataSize = numSamples * channels * (bitsPerSample / 8)
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign.toShort())
        buffer.putShort(bitsPerSample.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        return buffer.array()
    }

    private class FakeNotifAccessChecker(
        var granted: Boolean = true,
        var connected: Boolean = true,
    ) : NotificationAccessChecker {
        private val _snapshot = MutableStateFlow(compute())
        override val snapshot: StateFlow<NotificationAccessSnapshot> = _snapshot.asStateFlow()

        override fun isNotificationAccessGranted(): Boolean = granted
        override fun isListenerConnected(): Boolean = granted && connected
        override fun refresh(): NotificationAccessSnapshot = compute().also { _snapshot.value = it }
        override fun setListenerConnected(connected: Boolean) {
            this.connected = connected
            refresh()
        }
        override fun openNotificationListenerSettings(): Boolean = true

        private fun compute(): NotificationAccessSnapshot {
            val status = when {
                !granted -> NotificationAccessStatus.DENIED
                connected -> NotificationAccessStatus.GRANTED_CONNECTED
                else -> NotificationAccessStatus.GRANTED_DISCONNECTED
            }
            return NotificationAccessSnapshot(granted, granted && connected, status)
        }
    }

    private class FakeLockStateProvider(var locked: Boolean) : DeviceLockStateProvider {
        override fun isDeviceLocked(): Boolean = locked
    }

    private class FakeInstalledAppResolver(
        private val apps: List<InstalledAppModel>,
    ) : InstalledAppResolver {
        override fun listLaunchableApps(): List<InstalledAppModel> = apps
        override fun resolve(targetPackageName: String?, targetAppName: String?): AppResolutionResult {
            val query = targetAppName ?: targetPackageName.orEmpty()
            val match = apps.firstOrNull {
                it.label.equals(query, ignoreCase = true) ||
                    it.normalizedLabel.equals(query, ignoreCase = true) ||
                    it.packageName.equals(query, ignoreCase = true)
            }
            return if (match != null) AppResolutionResult.Resolved(match) else AppResolutionResult.NotInstalled(query)
        }
    }

    private class NiFakeTtsAdapter(
        private val candidates: List<OfflineVoiceResolver.VoiceCandidate>,
        private val autoCompleteSpeak: Boolean,
        private val timeline: MutableList<String>? = null,
    ) : TtsPlatformAdapter {
        override val enginePackageName: String = "com.fake.local.tts"
        val spokenTexts = Collections.synchronizedList(mutableListOf<String>())
        var stopCalled = false
        private var onStart: ((String) -> Unit)? = null
        private var onDone: ((String) -> Unit)? = null
        private var onStop: ((String) -> Unit)? = null
        private var lastUtteranceId: String? = null

        override fun initialize(onInitStatus: (Int) -> Unit) = onInitStatus(TextToSpeech.SUCCESS)
        override fun getVoiceCandidates(): List<OfflineVoiceResolver.VoiceCandidate> = candidates
        override fun selectVoiceById(voiceId: String): Boolean = candidates.any { it.id == voiceId }
        override fun setSpeechRate(rate: Float) = Unit
        override fun setPitch(pitch: Float) = Unit
        override fun setAudioAttributes(attributes: AudioAttributes) = Unit
        override fun setListener(
            onStart: (String) -> Unit,
            onDone: (String) -> Unit,
            onError: (String, String) -> Unit,
            onStop: (String) -> Unit,
        ) {
            this.onStart = onStart
            this.onDone = onDone
            this.onStop = onStop
        }

        override fun speak(text: String, utteranceId: String, volume: Float): Int {
            spokenTexts.add(text)
            lastUtteranceId = utteranceId
            timeline?.add("TTS_START:$text")
            onStart?.invoke(utteranceId)
            if (autoCompleteSpeak) {
                timeline?.add("TTS_END:$text")
                onDone?.invoke(utteranceId)
            }
            return TextToSpeech.SUCCESS
        }

        fun triggerDone() {
            lastUtteranceId?.let { onDone?.invoke(it) }
        }

        override fun stop(): Int {
            stopCalled = true
            lastUtteranceId?.let { onStop?.invoke(it) }
            return TextToSpeech.SUCCESS
        }

        override fun shutdown() = Unit
    }

    private class NiMemoryVoiceConfigStore : VoiceConfigurationStore {
        private var cfg = VoiceConfiguration()
        override fun load(): VoiceConfiguration = cfg
        override fun save(config: VoiceConfiguration): VoiceConfiguration {
            cfg = config.validated()
            return cfg
        }
    }

    private class NiFakeAudioFocusController : AudioFocusController {
        override fun requestAssistantFocus(duckOtherMedia: Boolean): Boolean = true
        override fun abandonFocus() = Unit
    }

    private class NiFakeGreetingAssetSource(
        private val context: Context,
        private val bytes: ByteArray? = null,
    ) : GreetingAssetSource {
        override fun readAssetBytes(): ByteArray? = bytes
        override fun writePrivateCacheCopy(bytes: ByteArray): File {
            val file = File(context.cacheDir, "ni_greeting.wav")
            file.writeBytes(bytes)
            return file
        }
    }

    private class NiFakeMediaPlayer(
        private val timeline: MutableList<String>,
    ) : com.jarvis.assistant.speech.response.GreetingMediaPlayerHandle {
        override val durationMs: Long = 80L
        override fun prepare(file: File, audioAttributes: AudioAttributes, volume: Float) = Unit
        override fun start(onCompleted: () -> Unit, onError: (String) -> Unit) {
            timeline.add("GREETING_START")
            timeline.add("GREETING_END")
            onCompleted()
        }
        override fun stop() = Unit
        override fun release() = Unit
    }

    private class NiMemoryBgStore : BackgroundSettingsStore {
        private var s = BackgroundAssistantSettings()
        override fun load(): BackgroundAssistantSettings = s
        override fun save(settings: BackgroundAssistantSettings): BackgroundAssistantSettings {
            s = settings
            return settings
        }
    }

    private class NiFakeMicPerm(private val granted: Boolean) : MicrophonePermissionManager {
        override fun getStatus() = if (granted) MicrophonePermissionStatus.GRANTED else MicrophonePermissionStatus.DENIED
        override fun recordDenial(shouldShowRationale: Boolean) = MicrophonePermissionStatus.DENIED
        override fun openAppSettings() = Unit
    }

    private class NiFakeNotifPerm(private val granted: Boolean) : NotificationPermissionChecker {
        override fun isGranted(): Boolean = granted
        override fun requiresRuntimePermission(): Boolean = true
    }

    private class NiFakeWakeSession(
        private val timeline: MutableList<String>,
    ) : WakeSession {
        override var isModelLoaded: Boolean = true
        override var isListening: Boolean = false
        override fun isModelAssetPresent(): Boolean = true
        override suspend fun ensureModelLoaded(): WakeModelInitResult = WakeModelInitResult.Ready
        override fun startListening(onWakeDetected: (score: Float) -> Unit) {
            isListening = true
            timeline.add("WAKE_START")
        }
        override suspend fun stopAndWaitReleased() {
            isListening = false
            timeline.add("WAKE_STOP")
        }
        override fun release() {
            isListening = false
        }
    }

    private class NiFakeCaptureSession(
        private val timeline: MutableList<String>,
    ) : CommandCaptureSession {
        val queuedResults = ArrayDeque<Pair<CompletableDeferred<Unit>, CommandCaptureResult>>()
        override var isModelLoaded: Boolean = true
        override var isCapturing: Boolean = false
        override fun isModelAssetPresent(): Boolean = true
        override suspend fun ensureModelLoaded(): Result<Unit> = Result.success(Unit)
        override suspend fun captureSingleCommand(
            config: CommandCaptureConfig,
            onPartialTranscript: (String) -> Unit,
        ): CommandCaptureResult {
            val next = queuedResults.removeFirstOrNull()
                ?: return CommandCaptureResult.Empty(durationMs = 50L, reason = "empty")
            isCapturing = true
            timeline.add("VOSK_START")
            next.first.await()
            isCapturing = false
            timeline.add("VOSK_END")
            return next.second
        }
        override fun cancel() {
            isCapturing = false
        }
        override fun releaseResources() {
            cancel()
        }
    }

    private class NiFakeDeviceExecutor : DeviceActionExecutor {
        override fun getCapabilities() = ControlCapabilitiesSnapshot(
            accessibilityState = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED,
            apiLevel = 36,
        )
        override fun refreshCapabilities() = getCapabilities()
        override fun getAccessibilityState() = AccessibilityServiceState.SERVICE_ENABLED_AND_CONNECTED
        override fun resolveApp(targetPackageName: String?, targetAppName: String?): AppResolutionResult =
            AppResolutionResult.NotInstalled(targetAppName ?: targetPackageName.orEmpty())
        override fun launchApp(app: InstalledAppModel) =
            AppLaunchOutcome(ControlResultStatus.SUCCESS, "Opened ${app.label}")
        override fun executeGlobalAction(actionType: CommandActionType) =
            ControlResultStatus.SUCCESS to "Executed"
    }
}

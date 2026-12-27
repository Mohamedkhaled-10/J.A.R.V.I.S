# Changelog

All notable changes to **J.A.R.V.I.S** are documented in this file.

## [1.9.2] — Wake-to-Vosk Handoff Repair & Regression Verification (2026-12-27)

### Fixed
- **Notification Drain vs. Wake-to-Vosk Race (`BackgroundAssistantCoordinator`):** Cancelled any in-flight `notificationDrainJob` inside `handleWakeCallback()`, added `drainGeneration` and `sessionMutex` guards around standby/drain/wake state transitions, and aborted stale notification drains cleanly so a completed/preempted notification TTS never forces `WAKE_WORD_STANDBY` after `welcome_sir.wav` finishes.
- **Standby Return Blocked by `handlingWake` (`BackgroundAssistantCoordinator`):** Cleared `handlingWake` once conversation entry begins (`conversationActive = true`) and prior to `enterWakeStandby()` inside `returnToStandbyAfterCooldown()`, preventing false `STANDBY_SKIPPED_STALE` lockouts on timeout, `STAND_BY`, or single-turn completion.
- **Tokenized Audio Focus & Output Cleanup (`JarvisAudioOutputCoordinator`, `GreetingAudioManager`):** Protected `currentPriority` and `activePlaybackToken` under `playbackStateLock` so `stopNotificationPlaybackOnly()` and stale coroutine `finally` blocks never strip audio focus from an active greeting or command response; added `activeSettled` / `activeCompletion` guards and active coroutine checks in `GreetingAudioManager`.
- **Verified Microphone Release & Honest `LISTENING_FOR_COMMAND` (`WakeSession`, `InstrumentedOpenWakeWordDetector`, `CommandCaptureSession`):** Added `InstrumentedOpenWakeWordDetector.isAudioReleased` + retry interrupt in `stop()`, `WakeSession.stopAndVerifyReleased()`, reflected unexpected detector loop exits in `OpenWakeWordBackgroundWakeSession.isListening`, gated `LISTENING_FOR_COMMAND` behind `AudioRecord.RECORDSTATE_RECORDING` (`onListeningStarted`), wrapped all `VoskBackgroundCommandCaptureSession.captureSingleCommand()` setup steps in `try/finally` so cancellation during model load/delay never wedges `ALREADY_CAPTURING`, and surfaced typed `CommandCaptureErrorCategory` failures cleanly via `failAndStop()`.

### Added
- `CommandCaptureErrorCategory`, `HandoffDiagnosticEventType`, `HandoffDiagnosticEvent`, `BackgroundAssistantSnapshot.lastErrorCategory`, and `BackgroundAssistantRepository.diagnosticEvents` (bounded `64`-event ring buffer).
- `WakeToVoskHandoffRegressionTest` (**`23/23` passed**); full test suite now **`256/256` passing** across **18** suites.

### Changed & Preserved
- Bumped `versionCode` to `14` and `versionName` to `1.9.2` (`AppConstants.WAKE_WORD_TARGET_VERSION*`, `strings.xml` About title).
- Preserved exact 5 manifest permissions, `JarvisNotificationListenerService` (`exported="false"`), Room schemas/migrations (`jarvis_local.db` v4 & `jarvis_notifications.db` v1), backup XML exclusions, and byte-for-byte SHA-256 parity on all 17 protected assets (`176,239,208`-byte debug APK).

---

## [1.9.1] — Phase 10.1: Privacy Hardening, Backup Isolation & Notification Listener Manifest Audit (2026-12-27)

### Added
- Dedicated `NotificationDatabase` (`jarvis_notifications.db`, Room `version = 1`, `NotificationHistoryEntity`, `NotificationConverters`, zero destructive migration fallback) separating notification history from `jarvis_local.db`.
- Crash-safe, idempotent `NotificationHistoryDatabaseMigrator` that opens `jarvis_local.db` strictly `OPEN_READONLY`, copies rows with original primary key `id` via `OnConflictStrategy.IGNORE`, verifies row-by-row parity (IDs, fingerprints, metadata, exact ciphertext/IV blobs) plus decryptability where a package key exists, commits completion markers (`legacy_notification_db_migrated_v1`, `legacy_notification_table_removed_v1`) synchronously inside `jarvis_notification_intelligence_prefs`, never regenerates/invalidates `AndroidKeyStore` keys, and returns `Failed(canDropLegacyTable = false)` on any error.
- `Phase10PrivacyHardeningTest` (`7` test methods covering all 20 migration scenarios `m01`–`m20`, merged manifest `exported="false"` / exact permissions / backup XML references, and legacy + API 31+ / cross-platform XML exclusion parsing); full suite now **`233/233` passing** across **17** suites.

### Changed
- Upgraded `JarvisDatabase` (`jarvis_local.db`) to `version = 4`, removing `NotificationHistoryEntity` and `notificationHistoryDao()`, retaining `MIGRATION_1_2` and `MIGRATION_2_3`, and adding fail-closed `createMigration3To4(isLegacyNotificationCopyVerified, onLegacyTableDropped)` (default `MIGRATION_3_4` refuses to drop any populated `notification_history` table).
- Updated `NotificationHistoryDao` (`insertAllIgnore`, `getAllForMigration`), `NotificationHistoryRepository` (uses `NotificationDatabase`), `NotificationPreferencesStore` (exposed `PREFS_NAME = "jarvis_notification_intelligence_prefs"`), and `JarvisAppContainer` (runs `NotificationHistoryDatabaseMigrator.migrateIfNeeded(...)` before `JarvisDatabase.getInstance(...)`).
- Hardened `AndroidManifest.xml`: changed `JarvisNotificationListenerService` to `android:exported="false"` while preserving `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"` and its `NotificationListenerService` intent filter.
- Replaced template defaults in `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` with selective exclusions for only `jarvis_notifications.db`, `jarvis_notifications.db-wal`, `jarvis_notifications.db-shm`, `jarvis_notifications.db-journal`, and `jarvis_notification_intelligence_prefs.xml` across legacy Auto Backup (API ≤ 30), `<cloud-backup disableIfNoEncryptionCapabilities="true">`, `<device-transfer>`, and `<cross-platform-transfer platform="ios">`. Unrelated app data remains eligible for backup with `android:allowBackup="true"`.
- Bumped `versionCode` to `13` and `versionName` to `1.9.1` (`AppConstants.FOUNDATION_PHASE_LABEL = "PHASE 10.1 • HARDENED"`, `DATABASE_PHASE_LABEL = "ROOM SQLITE v4"`, updated `strings.xml` About copy).

### Preserved
- Exact 5 app `<uses-permission>` entries (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`), `JarvisAccessibilityService`, `JarvisBackgroundAssistantService`, narrow `<queries>`, all 4 separate SharedPreferences files, `AndroidKeyStoreContentCrypto` key aliases (`jarvis_notif_<sha256[0..23]>`), zero new third-party dependencies, and byte-for-byte SHA-256 parity on all 17 protected assets (`176,072,293`-byte debug APK).

---

## [1.9.0] — Phase 10: Notification Intelligence & Privacy-Aware Voice Announcements (2026-12-27)

### Added
- `com.jarvis.assistant.notifications` subsystem: `NotificationModels` (including `NotificationAccessStatus.CHECK_UNAVAILABLE`), `AndroidNotificationAccessManager` (with `AccessCheckResult` and `resolveActivity` settings-intent guard), `NotificationPreferencesStore` & `NotificationPreferencesRepository` (all global & per-app toggles default `false`, `enforceDependencies()`, self-package excluded), `NotificationPayloadExtractor` (read-only, OS-redaction compliant, `appLabelOverride`, malformed-extra guards), `AndroidKeyStoreContentCrypto` (AES-256-GCM, package-scoped aliases, randomized IV, fail-closed, zero plaintext fallback) + `AesGcmInMemoryContentCrypto` for JVM tests, `NotificationPrivacyPolicy` (fail-closed `KeyguardManager`, midnight-safe `QuietHoursEvaluator`), `NotificationHistoryEntity` / `NotificationHistoryDao` / `NotificationHistoryRepository` (Room v3 `MIGRATION_2_3`, metadata-only default, full-table fingerprint dedup, max 500 rows, retention purge, fail-closed corruption purge), `JarvisNotificationListenerService` (`connected` flag, bounded sequential IO dispatcher), `NotificationProcessingCoordinator` (rapid grouping with synchronized lock and removal suppression, mid-queue privacy re-evaluation, access-revocation queue clear, initial-sync silence), `NotificationAnnouncementFormatter`, `NotificationCommandMatchers`, and `NotificationVoiceQueryHandler`.
- Voice & Audio integration: priority-2 `PlaybackPriority.NOTIFICATION_ANNOUNCEMENT`, `stopNotificationPlaybackOnly()`, `BackgroundAssistantCoordinator` standby announcement drain and active-conversation deferral, and `VoiceCommandGrammarProvider` notification query injection (up to 25 allowed apps).
- UI: `NotificationIntelligenceSettingsPanel` (disclosure dialog, retention, lock-screen policy, quiet hours, per-app rules with off-main icon loading via `produceState`, encrypted-data purge confirmation), `NotificationHistoryScreen` / `NotificationHistoryViewModel` (decrypted, metadata-only, and OS-redacted displays, search/filter, clear-all confirmation), and honest `HomeScreen` Notification Intelligence card.
- `NotificationIntelligenceTest` (`22` tests covering access, preferences, grammar, extractor, malformed extras, AES-GCM crypto, Room v2→v3 migration, history dedup/cap/corruption purge, lock-screen/quiet hours, rapid grouping, mid-queue downgrade, voice commands, audio priority, background coordinator, Compose Settings/History/Home screens, and zero private payload logging); full suite now **`226/226` passing**.

### Fixed (Recovery Audit & Gap Repairs)
- Guarded `JarvisNotificationListenerService` callbacks with `@Volatile connected`, `masterEnabled`, self-package, and `rule.processNotifications` before extraction, passing `appLabelOverride` to avoid synchronous `PackageManager` calls.
- Switched `NotificationHistoryRepository` dedup to full-table `findDuplicateByFingerprint()` and fixed `toDomain()` to fail closed (`hasStoredEncryptedContent = false`, `UNAVAILABLE`, `null` text) on any partial or total decryption failure, purging corrupted columns in `getRecentForVoiceQuery()`.
- Synchronized `groupingBuffer`/`groupingJobs` under `groupingLock`, removed matching keys during rapid grouping on `onNotificationRemoved()`, added access-revocation clearing and playback-time content downgrade in `NotificationProcessingCoordinator`.
- Added `NotificationAccessStatus.CHECK_UNAVAILABLE` handling across `NotificationAccessManager`, `NotificationIntelligenceSettingsPanel`, and `HomeScreen`, plus off-main app icon loading and startup retention pruning in `HomeViewModel`.
- Fixed frozen-clock `LazyColumn` scroll deadlock in `NotificationIntelligenceTest` (`t15`/`t16`).

### Changed
- Bumped `versionCode` to `12` and `versionName` to `1.9.0` (`AppConstants.FOUNDATION_PHASE_LABEL = "PHASE 10 • NOTIFICATIONS"`).
- Upgraded `JarvisDatabase` to `version = 3` with non-destructive `MIGRATION_2_3`.
- Declared `JarvisNotificationListenerService` in `AndroidManifest.xml` protected by signature-level `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE`.

### Preserved
- Exact 5 app `<uses-permission>` entries (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`), zero new third-party dependencies, and byte-for-byte SHA-256 parity on all 17 protected assets (`jarvis.onnx`, `welcome_sir.wav`, 15 files in `assets/model-en-us/`).

---

## [1.8.0] — Phase 09: Intelligent Application Switching & Continuous Conversation Engine (2026-12-26)

### Added
- Service-owned `ConversationState` state machine (`SERVICE_STOPPED`, `WAKE_WORD_STANDBY`, `INITIAL_GREETING`, `CONVERSATION_ACTIVE`, `LISTENING_FOR_COMMAND`, `PROCESSING_COMMAND`, `SPEAKING_RESPONSE`, `RETURNING_TO_STANDBY`) and `ConversationTimeoutOption` (`30s`, `60s` default, `90s`, `120s`, `Never`) in `AssistantSessionState.kt` with SharedPreferences persistence in `BackgroundAssistantRepository`.
- Exact deterministic conversation matchers (`ConversationMatchers`) for `STAND_BY` (`"stand by"`, `"standby"`, `"go to standby"`, `"wait for wake word"` — zero fuzzy matching) and offline local time queries (`"what time is it"`, `"tell me the time"`, `"what is the time"`, `"current time"`).
- `WakeAcknowledgementProvider` & offline speech templates in `VoiceResponseTemplate` so `welcome_sir.wav` plays unmodified **once** per explicit user `start()` session, while subsequent wakes in the same session play non-repeating offline TTS acknowledgements.
- Granular honest `ControlResultStatus` outcomes (`LAUNCH_REQUEST_DISPATCHED`, `LAUNCH_BLOCKED_OR_UNAVAILABLE`, `APP_DISABLED`, `NO_LAUNCHABLE_ACTIVITY`, `INVALID_APP_NAME`, `LAUNCH_FAILED`) and `PendingAppLaunch` metadata with an immutable `OPEN <APP>` activity PendingIntent notification fallback (`JarvisNotificationFactory`) when Android 16 blocks background launches.
- UI **STAND BY** controls (`BackgroundAssistantHomePanel` & `VoiceResponseSettingsPanel`), inactivity timeout selector chips, `ActivityScreen` filter chips for new launch statuses, and `JarvisBackgroundAssistantService.ACTION_STAND_BY`.
- `Phase09AppSwitchingAndConversationTest` (`40` tests covering honest app switching, continuous conversation loop, exact `STAND_BY`, timeout behavior, first-wake-once greeting, audio ownership, and safety confirmation); full suite now **`204/204` passing**.

### Changed
- Bumped `versionCode` to `11` and `versionName` to `1.8.0` (`AppConstants.FOUNDATION_PHASE_LABEL = "PHASE 09 • CONVERSATION"`).
- Updated `AndroidApplicationLauncher`, `AndroidInstalledAppResolver`, `CommandExecutionCoordinator`, `BackgroundAssistantCoordinator`, `VoiceCommandGrammarProvider`, `JarvisServiceController`, `JarvisAppContainer`, `HomeViewModel`, `SettingsViewModel`, and `strings.xml`.

### Preserved
- Exact 5 manifest permissions (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`), zero `INTERNET` / `QUERY_ALL_PACKAGES` / `SYSTEM_ALERT_WINDOW`, protected `model-en-us` (15 files), `jarvis.onnx`, and `welcome_sir.wav` binaries unmodified.

---

## [1.7.1–1.7.2] — Phase 08 Refinement: Commands Stability & Command-Aware Vosk Recognition (2026-12-26)

### Added
- `VoiceCommandGrammarProvider`, `VoskRecognizerFactory`, and `VoskRecognizerSession` synchronization so Foreground Voice Test and Background Capture share a command-aware Vosk grammar, bounded N-best alternatives, compact grammar retry without silent truncation, and installed-app validation (`SpeechCommandBridge`).
- `VoiceCommandGrammarAndNBestTest` (`8` tests) and `Phase08StabilityAndValidationTest` (`6` tests).

### Fixed
- Eliminated Commands screen main-thread blocking and excessive recomposition by moving Room/PackageManager grammar construction to `Dispatchers.IO` with a 30s app-catalog cache, isolating `_voiceTestState`/`_wakeWordTestState` flows in `CommandsViewModel`, throttling high-frequency RMS UI snapshots, and guarding `VoskRecognizerSession` close/decode concurrency.
- Wired `InstalledAppResolver` into `SpeechCommandBridge` inside `JarvisAppContainer` and `CommandsViewModel` so misheard dynamic app phrases (e.g., `"Open weight app"`) check N-best alternatives against actually installed apps.

---

## [1.7.0] — Phase 08: Voice Response & Audio Experience (2026-12-26)

### Added
- Entire local-first `com.jarvis.assistant.speech.response` subsystem: `VoiceResponseState`, `VoiceConfiguration` (with `SharedPrefsVoiceConfigurationStore`), `VoiceResponseEvent`, `VoiceResponseTemplate`, `OfflineVoiceResolver`, `VoiceResponseQueue`, `GreetingAudioManager` (with pure-Kotlin `WavHeaderValidator` RIFF/WAVE PCM parser), `JarvisVoiceResponseEngine`, `AndroidTextToSpeechEngine`, and `JarvisAudioOutputCoordinator` (`USAGE_ASSISTANT` + `CONTENT_TYPE_SPEECH` + optional `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`).
- Original owner-provided greeting clip integrated byte-for-byte at `app/src/main/assets/audio/welcome_sir.wav` (`1,072,822` bytes, SHA-256 `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6`, RIFF/WAVE PCM 16-bit, `44,100 Hz`, stereo, `6,081 ms`, trailing `id3 ` chunk), copied unmodified from `public/assets/aistudio/welcome_sir_d6ed072c.wav`, with metadata documented in `app/src/main/assets/audio/README.md`.
- Seeded initial `BackgroundAssistantSnapshot.greetingStatusLabel` from actual `GreetingAudioManager.inspectAsset()` status (replacing static `"WELCOME_CLIP_MISSING"` default).
- Strict Wake → Release Wake Mic → Play `welcome_sir.wav` (wait completion, release player) → Vosk Single-Command Capture → Release Vosk Mic → Interpret/Execute or Request Confirmation → Speak Real `ControlResult` Template (wait `UtteranceProgressListener` completion) → Return to Standby integration inside `BackgroundAssistantCoordinator`, `AssistantServiceState` (`PLAYING_GREETING`, `VOICE_RESPONSE_ACTIVE`), `JarvisAppContainer`, and `JarvisBackgroundAssistantService`.
- Priority enforcement (`USER_STOP > EMERGENCY_SHUTDOWN > GREETING > COMMAND_RESPONSE > PREVIEW`) and exclusive Greeting-XOR-TTS output mutex.
- Settings **Voice & Audio** panel (`VoiceResponseSettingsPanel.kt`) with Greeting Audio status/guidance, offline English (US) voice selector, `Install Offline Voice Data` link, speech rate (`0.70..1.30`), pitch (`0.80..1.20`), assistant volume (`0.0..1.0`), respect system volume, duck other media, stop-on-shutdown toggles, privacy note, and dedicated **Voice Response Test Console** (5 buttons: Play Original Greeting, Test Offline TTS, Test Command Success Response, Test Error Response, Stop Playback + live status readout).
- `Greeting Clip` and `Voice Response` status rows inside `BackgroundAssistantHomePanel`.
- `VoiceResponseAudioTest` (`40` tests covering Greeting 1–10, Offline TTS 11–23, Pipeline 24–38, plus real bundled asset SHA-256/header/cache and ShadowMediaPlayer prepare verification); full suite now **`150/150` passing**.

### Changed
- Bumped `versionCode` to `8` and `versionName` to `1.7.0`.
- Added narrow `<intent><action android:name="android.intent.action.TTS_SERVICE" /></intent>` inside existing `<queries>` block in `AndroidManifest.xml` for API 30–37 local TTS visibility. **Zero new permissions added.**
- Updated `strings.xml`, `FoundationRepository`, `SettingsScreen`, `SettingsViewModel`, `SettingsUiState`, `JarvisNavHost`, `JarvisApp`, and `BackgroundAssistantHomePanel`.

### Preserved
- Custom `app/src/main/assets/wakeword/jarvis.onnx` untouched (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`).
- Exact 5 permissions (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`). Zero `INTERNET`, cloud TTS, voice cloning, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, `MEDIA_CONTENT_CONTROL`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `RECEIVE_BOOT_COMPLETED`, or Device Admin.
- Phase 09 remains deferred until explicitly authorized.

---

## [1.6.0] — Phase 07: Background Listening & Continuous Assistant Service (2026-12-26)

### Added
- Non-exported Android microphone Foreground Service (`JarvisBackgroundAssistantService`, `foregroundServiceType="microphone"`, `START_NOT_STICKY`, `onBind = null`, no boot receiver, immediate `ServiceCompat.startForeground`).
- Persistent low-priority ongoing notification (`channelId = "jarvis_assistant_service"`, title `"J.A.R.V.I.S ACTIVE"`) with `OPEN JARVIS`, `STOP ASSISTANT`, and single-use expiring `CONFIRM` / `CANCEL` actions (`FLAG_ONE_SHOT | FLAG_IMMUTABLE`) for `SHOW_POWER_MENU`.
- `BackgroundAssistantCoordinator`, `BackgroundAudioOwnershipController`, `OpenWakeWordBackgroundWakeSession`, and `VoskBackgroundCommandCaptureSession` reusing the shared `VoskSpeechModelManager`, `AndroidWakeWordModelManager`, `WakeWordDiagnosticTracker`, and corrected Phase 06 pipeline (`ALL_TIME_FRAMES`, `1280` fresh / `480` context / `1760` window, `int16 -> float32` no `/32768`, 76 real mel frames, 16 real embeddings, empty buffers, threshold `0.50f`, debounce `2000L`).
- `ExecutionSource.VOICE_BACKGROUND` (stored as `TEXT` in Room v2 `execution_logs`; zero schema migration).
- Controlled `PartialWakeLockController` (`PARTIAL_WAKE_LOCK` only, timed 10-minute cap, single instance), `BackgroundPowerManager`, and dynamic non-exported `ScreenStateMonitor` (`ACTION_SCREEN_OFF`, `ACTION_SCREEN_ON`, `ACTION_BATTERY_CHANGED`). Screen-off listening defaults to **`false`**.
- `ServiceLifecycleManager` enforcing visible-Activity-only start + `JarvisServiceController` handling `RECORD_AUDIO`, Android 13+ `POST_NOTIFICATIONS`, `ForegroundServiceStartNotAllowedException`, and `SecurityException`.
- Home **Background Assistant** panel with Start/Stop controls, live telemetry, `POST_NOTIFICATIONS` & `RECORD_AUDIO` rationale dialogs, and Settings **Background Assistant** section with screen-off toggle + battery warning, critical battery pause toggle, and Vivo Funtouch OS Background Operation Guide.
- `BackgroundAssistantTest` (`38` test methods covering all `46` Phase 07 scenarios); full suite now **`110/110` passing**.

### Changed
- Bumped `versionCode` to `7` and `versionName` to `1.6.0`.
- Updated `AndroidManifest.xml` to add ONLY `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, and `WAKE_LOCK` alongside `RECORD_AUDIO`.
- Updated `HomeScreen`, `SettingsScreen`, `FoundationRepository`, `strings.xml`, and `JarvisFoundationTest` to reflect real Phase 07 service status honestly.

### Preserved
- Custom `app/src/main/assets/wakeword/jarvis.onnx` untouched (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`), Room v2 database, CommandInterpreter, AndroidControlEngine, AccessibilityService, foreground Voice Test, and Wake Word Test.
- Spoken TTS responses (`"Welcome, Sir."`) remain deferred to **Phase 08**. Zero `INTERNET`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, `MEDIA_CONTENT_CONTROL`, or Device Admin permissions.

---

## [Unreleased — Phase 06 Target 1.5.0 / Build 6] Wake Word Pipeline Correction (Vivo V2507 Re-Test Pending) (2026-12-26)

> App version remains **`1.4.0` (`versionCode = 5`)** until physical-device validation (TESTS A–D) passes on the Vivo V2507 (Android 16, API 36).

### Fixed
- **False positive on silence (`ALL FRAMES`):** Removed synthetic `1.0f` mel buffer and `0.0f` embedding buffer initialization in `WakeWordPipelineProcessor`. Both buffers now start empty and progress through deterministic real-audio warm-up (`WARMING_UP_MEL` until `>= 76` real mel frames → `WARMING_UP_EMBEDDING` until `>= 16` real embeddings → `CLASSIFIER_READY`). Classifier inference and threshold checks are completely blocked during warm-up.
- **Low speech scores (`LEGACY 1-FRAME`):** Changed default `MelExtractionMode` to `ALL_TIME_FRAMES` (`"ALL FRAMES (REF)"`), preserving all 8 chronological mel time frames per `1760`-sample window (`480` preceding context + `1280` fresh PCM16 samples), `melValue / 10f + 2f`, signed `int16 -> float32` (`[-32768f, +32767f]`, no `/32768` division), and strictly **1 embedding per 1280-sample chunk**.
- **Requested vs active audio source mismatch:** `InstrumentedOpenWakeWordDetector` now queries Android's actual `record.audioSource` via `WakeWordAudioSourceOption.describeAndroidSource(...)`, and `WakeWordDiagnosticTracker.setSelectedAudioSource(...)` clears stale `audioSourceLabel` / `requestedSourceLabel` when switching sources.

### Added
- **Observation-Only Diagnostic Mode:** Toggle inside `WakeWordDiagnosticPanel` that suppresses wake detection callbacks, engine stop/handoff, and the green `"WELCOME, SIR."` banner while still recording real classifier scores, score distribution (`<0.05 / 0.05-0.15 / 0.15-0.25 / >=0.25 / >=0.35 / >=0.50`), active inference duration toward the 30s silence target, and stage errors.
- Expanded `WakeWordDiagnosticPanel` with warm-up stage/buffer progress (`mel X/76`, `emb Y/16`), PCM scale disclosure, requested vs actual OS audio source mismatch highlighting, and sequential device validation procedure (TESTS A–D).
- Expanded `WakeWordDiagnosticTest` to **20** deterministic unit/regression tests (**`72/72` total suite passing**).

### Preserved
- Custom `app/src/main/assets/wakeword/jarvis.onnx` untouched (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`), production threshold `0.50f`, debounce `2000L`, `RECORD_AUDIO`-only manifest, and all Phase 01–05 features. Phase 07 has NOT been started.

---

## [Unreleased — Phase 06 Target 1.5.0 / Build 6] Wake Word Model Injected (On-Device Validation Pending) (2026-12-26)

> App version remains **`1.4.0` (`versionCode = 5`)** until live Android `OrtSession` initialization and acoustic wake word detection are verified on a physical device (Vivo Y19s Pro).

### Added
- Reconstructed and bundled the real custom **Jarvis** wake word model at `app/src/main/assets/wakeword/jarvis.onnx` (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`) using strict Base64 decoding; deleted the temporary uploaded Base64 text file.
- Verified ONNX protobuf metadata (`ir_version = 7`, `pytorch 2.4.1`, opset `ai.onnx:13`, input `onnx::Flatten_0` `FLOAT [1, 16, 96]`, output `39` `FLOAT [1, 1]`, standard ops only) and static bytecode compatibility with `openwakeword-android:0.1.0`.
- Added `bundledJarvisModel_existsWithExpectedSizeAndSha256` to `WakeWordEngineTest` (`10` wake word tests, `52/52` total tests passing).
- Full foreground-only local wake word detection architecture (`com.jarvis.assistant.wakeword/`) backed by pinned `com.github.msnilsen:openwakeword-android:0.1.0` (JitPack, Apache-2.0) and `com.microsoft.onnxruntime:onnxruntime-android:1.17.1` (Maven Central, MIT).
- Centralized thread-safe `AudioOwnershipCoordinator` (`AudioOwner.NONE`, `VOSK_STT`, `WAKE_WORD`) integrated into both `VoskSpeechRecognitionEngine` and `WakeWordAudioController` so Vosk and openWakeWord never open `AudioRecord` simultaneously.
- `AndroidWakeWordModelManager` validating ONNX tensor metadata (`[1, 16, 96]` input -> `[1, 1]` output) via `OrtSession` without closing the global `OrtEnvironment` singleton.
- `OpenWakeWordDetectionEngine`, `AndroidOpenWakeWordDetectorFactory`, `WakeWordSessionCoordinator`, `WakeWordLifecycleController`, and `SharedPrefsWakeWordSettingsRepository` (no Room migration needed; threshold `0.20..0.95`, debounce `500..10000 ms`).
- Off-main-thread `stop()` dispatch on detection, Stop, Reset, and `ON_PAUSE`/`ON_STOP` backgrounding, releasing the microphone BEFORE emitting `WAKE_DETECTED` and visual greeting `"WELCOME, SIR."` (no TTS audio, no automatic command execution).
- `WakeWordTestCard` inside `CommandsScreen`, honest `HomeScreen` Wake Word Status panel, and `SettingsScreen` Wake Word Engine section (no fake background toggle).

### Changed
- Updated `app/src/main/assets/wakeword/README.md`, `THIRD_PARTY_NOTICES.md`, `WakeWordEngineTest.kt`, `CHANGELOG.md`, `README.md`, and `PHASE_REPORT.md` to document verified model bundling and remaining on-device checks.

### Preserved
- Zero new Android permissions (`RECORD_AUDIO` only — no `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, or Device Admin).
- All Phase 01–05 features, Room v2 database, 6 built-in commands / 26 aliases, CommandInterpreter, AndroidControlEngine, AccessibilityService, and Vosk speech recognition.
- Phase 07 has NOT been started.

---

## [1.4.0] — Phase 05: Offline Speech Recognition Engine (2026-12-25)

### Added
- Fully local, foreground-only English speech recognition subsystem (`speech/`) powered by **Vosk** (`com.alphacephei:vosk-android:0.3.75@aar`) and **JNA** (`net.java.dev.jna:jna:5.18.1@aar`) — zero cloud APIs, zero `SpeechRecognizer`, zero network streaming.
- Official bundled Vosk English model (`vosk-model-small-en-us-0.15`, `41,205,931` bytes zip / SHA-256 `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498`, `70,899,643` bytes uncompressed in `app/src/main/assets/model-en-us/` including generated `uuid`).
- Native `AndroidAudioCaptureController` (`AudioRecord`, 16 kHz, mono, PCM 16-bit, buffer strictly larger than platform min, `VOICE_RECOGNITION` with `MIC` fallback, single-session guard, dedicated background thread, 15s max duration cap, cancellable, exact RMS audio level with zero fake waveforms, silence/privacy-toggle warning).
- `VoskSpeechModelManager` (lazy extraction to app-private `filesDir`, UUID matching, integrity verification, mutex preventing duplicate simultaneous loads, single `Model` instance, explicit `unloadModel()`, `UnsatisfiedLinkError`/`OutOfMemoryError`/`IOException` handling).
- `VoskRecognizerSession` (wraps `org.vosk.Recognizer` with `setWords(true)`, multi-segment accumulation, exact verbatim transcript preservation, word-level acoustic confidence parsing).
- `VoskSpeechRecognitionEngine` enforcing all 9 lifecycle states (`NOT_INITIALIZED`, `LOADING_MODEL`, `READY`, `REQUESTING_PERMISSION`, `LISTENING`, `PROCESSING`, `RESULT_AVAILABLE`, `ERROR`, `UNLOADED`) and stopping immediately on cancel, timeout, or app backgrounding.
- `MicrophonePermissionManager` with mandatory pre-request rationale dialog (`RECORD_AUDIO`) and App Settings shortcut for permanent denial.
- `SpeechCommandBridge` routing exact final transcripts through the existing Phase 03 `CommandInterpreter` and Phase 04 `CommandExecutionCoordinator` (never auto-executes).
- Foreground `VoiceTestCard` in `CommandsScreen` alongside the preserved Text Command Tester, with model Load/Unload, real PCM RMS level bar, timer, live partial transcript, final transcript (Copy/Clear/Retry), and separate **Analyze Transcript** button.
- `ExecutionSource.VOICE_FOREGROUND_TEST` (stored as `TEXT` in Room v2 `execution_logs` — zero schema migration required, historical rows preserved).
- Verified `THIRD_PARTY_NOTICES.md` and `docs/licenses/APACHE-2.0.txt`.
- Comprehensive `SpeechEngineTest` (7 tests covering bundled model extraction, RMS honesty, JSON parsing, lifecycle, cancellation, backgrounding, and CommandInterpreter/Coordinator integration).

### Changed
- Bumped `versionCode` to `5` and `versionName` to `1.4.0`.
- Added ONLY `android.permission.RECORD_AUDIO` to `AndroidManifest.xml` (no `INTERNET`, `FOREGROUND_SERVICE_MICROPHONE`, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, `MEDIA_CONTENT_CONTROL`, or Device Admin).
- Updated Home dashboard with real Vosk engine status, mic permission, and explicit `BACKGROUND WAKE WORD: NOT CONFIGURED` notice.
- Updated `FoundationRepository` and `JarvisFoundationTest` for Phase 05.

### Preserved
- Foundation 1.0, Phase 02 Room database (`commands`, `aliases`, 6 built-in commands / 26 unique aliases), Phase 03 `CommandInterpreter`, Phase 04 `AndroidControlEngine` / `JarvisAccessibilityService` / `execution_logs`, all 4 screens, typography, theme, and adaptive navigation.

---

## [1.3.0] — Phase 04: Android Control Engine (2026-12-25)

### Added
- Native, local-first **Android Control Engine** (`device/control/`, `device/apps/`, `device/accessibility/`):
  - `ControlResultStatus` (13 typed statuses), `ExecutionSource`, `ControlResult`, `ExecutionLogRecord`, `ControlCapability`, `DeviceActionExecutor`, and `ActionConfirmationHandler`.
  - `AndroidControlEngine` combining app resolution/launching and Accessibility global actions (`RETURN_HOME` via `GLOBAL_ACTION_HOME`, `LOCK_SCREEN` via `GLOBAL_ACTION_LOCK_SCREEN` API 28+, `SHOW_POWER_MENU` via `GLOBAL_ACTION_POWER_DIALOG` API 21+ with mandatory confirmation `"Sir, do you want me to open the Android power menu?"`, `MEDIA_PLAY_PAUSE` via `GLOBAL_ACTION_MEDIA_PLAY_PAUSE` API 36+ returning `UNSUPPORTED_API` on API ≤ 35, and `CUSTOM` returning `UNSUPPORTED_ACTION`).
  - `CommandExecutionCoordinator` enforcing the 12-step validation, fresh Room reload, enabled/action check, confirmation gate, execution, and honest Room logging pipeline.
  - `InstalledAppResolver` (narrow `ACTION_MAIN` / `CATEGORY_LAUNCHER` queries — no `QUERY_ALL_PACKAGES`) with package, exact label, normalized label, and conservative token/prefix resolution plus ambiguous app detection.
  - `ApplicationLauncher` using `getLaunchIntentSenderForPackage()` on API 33+ and `getLaunchIntentForPackage()` on API < 33, reporting background/sender restrictions as `NEEDS_FOREGROUND_INTERACTION`.
- Privacy-hardened `JarvisAccessibilityService` (`@xml/jarvis_accessibility_service` with `canRetrieveWindowContent="false"`, `canPerformGestures="false"`, `canRequestFilterKeyEvents="false"`, `canRequestTouchExplorationMode="false"`, `canRequestEnhancedWebAccessibility="false"`, `isAccessibilityTool="false"`, strict no-op event handler), `AccessibilityControlBridge`, and `AndroidAccessibilityActionExecutor` (checking API 30+ `getSystemActions()` and real Boolean `performGlobalAction()` return values).
- Mandatory **Accessibility Disclosure & Consent Dialog** (`AccessibilityConsentDialog.kt`) with affirmative checkbox gating `Settings.ACTION_ACCESSIBILITY_SETTINGS`.
- Room database **v2** (`MIGRATION_1_2`, non-destructive) adding the `execution_logs` table (indexed by `timestamp` and `execution_status`), `ExecutionLogEntity`, `ExecutionLogDao`, and `ExecutionHistoryRepository`.
- Upgraded **Command Tester** (Analyze → preview → manual Execute/Cancel → Confirmation dialog → Ambiguous app picker → real execution result → Accessibility consent CTA), live **Home** readiness (`DEVICE CONTROL READY` only when connected) & activity count, live **Activity** history screen with status filters, and **Settings** Device Control panel with API breakdown and `ON_RESUME` refresh.
- Unit & database tests: `ControlEngineTest` (11 tests) and `ExecutionHistoryDatabaseTest` (2 tests including manual v1→v2 migration).

### Changed
- Bumped `versionCode` to `4` and `versionName` to `1.3.0`.
- Updated `AndroidManifest.xml` with narrow `<queries>` and `JarvisAccessibilityService` (`android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`).
- Updated `JarvisFoundationTest` for Phase 04 dependencies, execution gating, consent dialog, and merged manifest permission checks.

### Preserved
- Foundation 1.0, Phase 02 Room database (`commands`, `aliases`, 6 built-in commands / 26 unique aliases), Phase 03 `CommandInterpreter`, all 4 screens, dark Stark HUD theme, typography, adaptive navigation, zero `INTERNET` / `RECORD_AUDIO` / `QUERY_ALL_PACKAGES` / cloud / Firebase / Gemini dependencies.

---

## [1.2.0] — Phase 03: Command Intelligence Engine (2026-12-25)

### Added
- Pure Kotlin, local-first **Command Intelligence Engine** (`domain/interpreter/`):
  - `TextNormalizer` — deterministic English `Locale.ROOT` normalization handling casing, whitespace, apostrophe variations, harmless punctuation, optional leading `"Jarvis"` wake-word token, polite prefixes (`"please"`, `"could you"`, `"can you"`, `"would you"`), and trailing `"please"` while preserving meaningful words.
  - `AliasMatcher` — exact normalized matching and conservative Levenshtein fuzzy similarity with system-anchor conflict guards (`screen`/`lock` vs `power`/`shut`/`completely`).
  - `MatchRanker` — deterministic candidate deduplication, score ranking, and close-tie ambiguity detection.
  - `IntentResolver` — strict `LOCK_SCREEN` vs `SHOW_POWER_MENU` disambiguation, `"turn off the phone"` safety gate, unsupported close/turn-off rejection, and dynamic `OPEN_APP` fallback extraction (`NOT_RESOLVED`, never guesses packages or modifies DB).
  - `CommandInterpreter` — orchestrates Stages 1–4 against reactive Room snapshots or repository queries with safe error handling.
- Strongly typed result models (`domain/model/InterpretationModels.kt`): `ConfirmedMatch`, `Suggestion`, `Ambiguous`, `DynamicIntent`, `NoMatch`, `InvalidInput`.
- Local **Command Tester** card (`ui/commands/CommandTesterCard.kt`) embedded in `CommandsScreen` using the real production `CommandInterpreter`, labeled `"TEXT SIMULATION — MICROPHONE NOT ACTIVE"`, with custom text input, quick example chips, Analyze/Clear actions, and structured result panel.
- Comprehensive unit and Room integration test suite (`CommandInterpreterTest`).

### Changed
- Bumped `versionCode` to `3` and `versionName` to `1.2.0`.
- Wired `CommandInterpreter` through `JarvisAppContainer`, `JarvisApp`, `JarvisNavHost`, and `CommandsViewModel` with cached reactive full-command snapshots (zero redundant Room scans per keystroke).
- Updated `JarvisFoundationTest` to test the production Command Tester UI flow.

### Preserved
- Foundation 1.0, Phase 02 Room database (`6` built-in commands / `26` unique aliases), all 4 screens, dark Stark HUD theme, typography, adaptive navigation, honest `FOUNDATION MODE` / `VOICE ENGINE NOT CONFIGURED` indicators, honest empty `ActivityScreen`, and zero declared Android system permissions.

---

## [1.1.0] — Phase 02: Local Database & Command Management System (2026-12-25)

### Added
- Normalized local **AndroidX Room** SQLite database (`jarvis_local.db`, KSP-compiled) with zero destructive migration fallback.
- `CommandEntity` and `AliasEntity` (FK `CASCADE` + unique `normalized_phrase` index), `CommandDao`, `AliasDao`, `CommandConverters`, `SeedCommands` (6 built-in commands, 26 unique aliases), `CommandRepositoryImpl`, `ValidateCommandDraftUseCase`, `SaveCommandUseCase`, `JarvisAppContainer`.
- Full local **Commands** CRUD UI with live search, category filters, Add/Edit/Detail bottom sheets, built-in delete protection, and Home live registry summary.
- `CommandDatabaseTest` covering all 14 database requirements.

---

## [1.0.0] — Foundation 1.0 (2026-12-25)

### Added
- Native Kotlin + Jetpack Compose + Material 3 project structure, adaptive launcher icon, bundled local fonts (`Orbitron`, `Space Grotesk`, `JetBrains Mono`), dark Stark HUD theme, calm standby `HolographicCoreOrb`, four navigable screens, extensible `AssistantState` enum, read-only `Build` telemetry, and `JarvisFoundationTest`.

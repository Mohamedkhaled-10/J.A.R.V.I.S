# J.A.R.V.I.S — v1.9.2 Wake-to-Vosk Handoff Repair Report

**Task:** Critical Wake-to-Vosk Handoff Regression Repair & Verification  
**Version:** `1.9.2` (`versionCode = 14`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**Target Device:** vivo Y19s Pro / vivo V2507 (Android 16, API 36)  
**Status:** `FIX VERIFIED — AUTOMATED TESTS PASSED — DEVICE VALIDATION PENDING`

### Summary of Root Causes & Repairs
- **Stale Notification Drain Clobbering First Command Handoff:** `BackgroundAssistantCoordinator` now tracks `notificationDrainJob`, increments `drainGeneration` inside `handleWakeCallback()`, cancels any active notification drain immediately on wake, and serializes microphone handoff transitions via `sessionMutex`, preventing delayed `enterWakeStandby()` calls from resetting `LISTENING_FOR_COMMAND` back to `WAKE_WORD_STANDBY`.
- **Standby Return Lockout (`handlingWake`):** Cleared `handlingWake` upon entering active conversation (`conversationActive = true`) and inside `returnToStandbyAfterCooldown()` so `STAND_BY`, inactivity timeout, and cancellation transitions always re-enter `WAKE_WORD_STANDBY`.
- **Tokenized Audio Output & Greeting Safety:** `JarvisAudioOutputCoordinator` guards `currentPriority` / `activePlaybackToken` under `playbackStateLock` so `stopNotificationPlaybackOnly()` and preempted `finally` blocks never abandon an interrupting greeting or command focus; `GreetingAudioManager` enforces idempotent `activeSettled` completion and token-checked `playing` cleanup.
- **Verified Microphone Release, Honest `LISTENING_FOR_COMMAND` & Cancellation-Safe Vosk Capture:** `InstrumentedOpenWakeWordDetector.isAudioReleased` + `OpenWakeWordBackgroundWakeSession.stopAndVerifyReleased()` ensure the wake `AudioRecord` is released before greeting or Vosk acquisition; `LISTENING_FOR_COMMAND` fires only after `AudioRecord.RECORDSTATE_RECORDING`; `VoskBackgroundCommandCaptureSession` wraps all setup steps (`loadModel`, delay, grammar refresh, `AudioRecord` creation) in `try/finally` to prevent `ALREADY_CAPTURING` lockouts; and unrecoverable/handoff failures surface explicit typed `CommandCaptureErrorCategory` states + diagnostic events instead of masking failures as standby.

### Verification (2026-12-27)
- **`./gradlew :app:testDebugUnitTest --console=plain`:** **`256/256` passed** across **18** suites (`0` failures, `0` errors, `0` skipped), including `WakeToVoskHandoffRegressionTest` (`23/23`), `Phase09AppSwitchingAndConversationTest` (`40/40`), `VoiceResponseAudioTest` (`40/40`), `BackgroundAssistantTest` (`38/38`), `NotificationIntelligenceTest` (`22/22`), and `Phase10PrivacyHardeningTest` (`7/7`).
- **`./gradlew assembleDebug --console=plain`:** Succeeded (`app/build/outputs/apk/debug/app-debug.apk`, **`176,239,208` bytes**, `2026-12-27 20:30:07 UTC`).
- **Protected Assets (Disk vs APK SHA-256):** **`17/17` EXACT MATCH** (`wakeword/jarvis.onnx`, `audio/welcome_sir.wav`, and all `15/15` files under `assets/model-en-us/`).
- **Merged Manifest Audit:** `versionCode="14"`, `versionName="1.9.2"`, exact 5 app `<uses-permission>` entries, `JarvisNotificationListenerService` (`exported="false"`), `JarvisBackgroundAssistantService` (`exported="false"`, `microphone`), `backup_rules.xml` & `data_extraction_rules.xml` preserved.
- **Physical Device Validation:** Hardware validation on vivo Y19s Pro / V2507 (Android 16, API 36) cannot run inside this headless container and remains pending owner on-device testing.

---

# J.A.R.V.I.S — Phase 10.1 Privacy Hardening, Backup Isolation & Notification Listener Manifest Audit Report

**Phase:** Phase 10.1 — Privacy Hardening, Backup Isolation & Notification Listener Manifest Audit  
**Version:** `1.9.1` (`versionCode = 13`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**Target Device:** vivo Y19s Pro / vivo V2507 (Android 16, API 36)  
**Status:** `PHASE 10.1 COMPLETE — AUTOMATED VERIFICATION PASSED — DEVICE TESTING PENDING`

### Summary of Hardening Completed
- **Dedicated Notification Database & Crash-Safe Migration:** Isolated `notification_history` into `NotificationDatabase` (`jarvis_notifications.db`, Room `version = 1`) and upgraded `JarvisDatabase` (`jarvis_local.db`) to `version = 4` with fail-closed `createMigration3To4()`. `NotificationHistoryDatabaseMigrator` opens `jarvis_local.db` strictly `OPEN_READONLY`, copies rows verbatim via `OnConflictStrategy.IGNORE`, verifies row-by-row parity and decryptability where keys exist, and commits completion markers inside `jarvis_notification_intelligence_prefs` before allowing the legacy table drop.
- **Selective Backup & Transfer Isolation:** Kept `android:allowBackup="true"` so unrelated app data (`jarvis_local.db` commands/aliases/execution logs, voice/wake/background prefs) stays backed up. Excluded only `jarvis_notifications.db`, `-wal`, `-shm`, `-journal`, and `jarvis_notification_intelligence_prefs.xml` in `backup_rules.xml` (API ≤ 30) and `data_extraction_rules.xml` (`cloud-backup` with `disableIfNoEncryptionCapabilities="true"`, `device-transfer`, and `cross-platform-transfer platform="ios"`).
- **Manifest Hardening:** Set `JarvisNotificationListenerService` to `android:exported="false"` while keeping `android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"` and its `NotificationListenerService` intent filter.

### Verification (2026-12-27)
- **`./gradlew :app:testDebugUnitTest --console=plain`:** **`233/233` passed** across **17** suites (`0` failures, `0` errors, `0` skipped), including `NotificationIntelligenceTest` (`22/22`) and `Phase10PrivacyHardeningTest` (`7/7` covering `m01`–`m20`, manifest, and backup XML).
- **`./gradlew assembleDebug --console=plain`:** Succeeded (`app/build/outputs/apk/debug/app-debug.apk`, **`176,072,293` bytes**, timestamp `2026-12-27 11:37:58 UTC`).
- **Protected Assets (Disk vs APK SHA-256):** **`17/17` EXACT MATCH**.
- **Full Audit Report:** See `PHASE10_1_PRIVACY_HARDENING_REPORT.md` (Sections A–O).

---

# J.A.R.V.I.S — Phase 10 Notification Intelligence & Privacy-Aware Voice Announcements Report

**Phase:** Phase 10 — Notification Intelligence & Privacy-Aware Voice Announcements (Recovery, Completion & Verification)  
**Version:** `1.9.0` (`versionCode = 12`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**Target Device:** vivo Y19s Pro / vivo V2507 (Android 16, API 36)  
**Operating Mode:** Local First (zero cloud, zero Firebase, zero Gemini, zero `INTERNET`, zero `QUERY_ALL_PACKAGES`, zero new third-party dependencies)

### Architecture & Recovery Repairs Completed
- **System Integration & Access Status (`JarvisNotificationListenerService`, `NotificationAccessManager`, `NotificationModels`):** `JarvisNotificationListenerService` protected by signature-level `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE`, bounded sequential IO executor (`Dispatchers.IO.limitedParallelism(1)`), `@Volatile connected` guard, rule-first filtering before extraction, and `appLabelOverride` avoiding synchronous `PackageManager` lookups. `NotificationAccessStatus.CHECK_UNAVAILABLE` surfaced honestly on platform exceptions.
- **Privacy-Gated Extraction & Crypto (`NotificationPayloadExtractor`, `AndroidKeyStoreContentCrypto`):** Read-only extraction with `safeGetCharSequence` and per-element `EXTRA_MESSAGES` guards, OS redaction enforcement (`VISIBILITY_SECRET`, locked `VISIBILITY_PRIVATE`), truncation caps, and AndroidKeyStore AES-256-GCM package-scoped encryption (`setRandomizedEncryptionRequired(true)`, 128-bit GCM tag, zero plaintext fallback).
- **Room v3 History (`JarvisDatabase`, `NotificationHistoryEntity`, `NotificationHistoryDao`, `NotificationHistoryRepository`):** Non-destructive `MIGRATION_2_3`, metadata-only default, full-table `findDuplicateByFingerprint()` dedup (late duplicates suppressed; distinct identical-text messages preserved), configurable retention + 500-row cap, startup pruning in `HomeViewModel`, and fail-closed corruption handling (any partial/total field decryption failure returns `hasStoredEncryptedContent = false`, `UNAVAILABLE`, `null` text, and purges encrypted columns on voice read).
- **Processing, Privacy Policies & Audio Integration (`NotificationProcessingCoordinator`, `NotificationPrivacyPolicy`, `BackgroundAssistantCoordinator`, `JarvisAudioOutputCoordinator`):** Synchronized rapid grouping buffer with removal suppression, access-revocation queue clearing, playback-time lock-screen policy re-enforcement (strips queued body if policy tightens), midnight-safe quiet hours, priority-2 `NOTIFICATION_ANNOUNCEMENT` output, isolated `stopNotificationPlaybackOnly()`, and grammar integration (up to 25 allowed apps).
- **UI & Honesty:** `NotificationIntelligenceSettingsPanel` (disclosure dialog, purge confirmation, off-main icon loading), `NotificationHistoryScreen` (decrypted/metadata/redacted states, filters, clear-all), and honest `HomeScreen` Notification Intelligence card.
- **Known Security Hardening Follow-up:** `AndroidManifest.xml` retains `android:allowBackup="true"` with template default `backup_rules.xml`/`data_extraction_rules.xml`. Excluding notification DB/prefs from cloud backup is recommended as a follow-up hardening change because AndroidKeyStore keys are non-exportable.

### Verification (2026-12-27)
- **`./gradlew :app:testDebugUnitTest --console=plain`:** **`226/226` passed** across **16** suites (`0` failures, `0` errors, `0` skipped):
  - `NotificationIntelligenceTest`: `22/22` (`20.597s`) — includes `t01`–`t16` plus gap-repair tests `t17`–`t22`
  - `Phase09AppSwitchingAndConversationTest`: `40/40`
  - `VoiceResponseAudioTest`: `40/40`
  - `BackgroundAssistantTest`: `38/38`
  - `WakeWordDiagnosticTest`: `20/20`
  - `ControlEngineTest`: `11/11`
  - `WakeWordEngineTest`: `10/10`
  - `CommandInterpreterTest`: `9/9`
  - `CommandDatabaseTest`: `8/8`
  - `VoiceCommandGrammarAndNBestTest`: `8/8`
  - `SpeechEngineTest`: `7/7`
  - `Phase08StabilityAndValidationTest`: `6/6`
  - `JarvisFoundationTest`: `3/3`
  - `ExecutionHistoryDatabaseTest`: `2/2`
  - `ExampleRobolectricTest`: `1/1`
  - `ExampleUnitTest`: `1/1`
- **`./gradlew assembleDebug --console=plain`:** Succeeded (`app/build/outputs/apk/debug/app-debug.apk`, **`176,323,915` bytes**, timestamp `2026-12-27 11:23:24 UTC`).
- **Protected Assets (Disk vs APK SHA-256):** **`17/17` EXACT MATCH** (`assets/wakeword/jarvis.onnx` `415,224` bytes `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`, `assets/audio/welcome_sir.wav` `1,072,822` bytes `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6`, and all `15/15` files under `assets/model-en-us/`).
- **Merged Manifest Audit:** `versionCode="12"`, `versionName="1.9.0"`, `minSdkVersion="26"`, `targetSdkVersion="37"`, exact 5 app `<uses-permission>` entries (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`) + AndroidX internal `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. `JarvisNotificationListenerService` (`exported="true"`, `BIND_NOTIFICATION_LISTENER_SERVICE`) and `JarvisBackgroundAssistantService` (`exported="false"`, `microphone`). Zero prohibited permissions. Zero new third-party dependencies.

### Physical-Device Validation Status (Pending)
- Hardware validation on vivo Y19s Pro / vivo V2507 (Android 16, API 36) cannot run inside this headless container. See `PHASE10_COMPLETION_AUDIT.md` for full requirement-by-requirement matrix.

---

# J.A.R.V.I.S — Phase 09 Intelligent App Switching & Continuous Conversation Report

**Phase:** Phase 09 — Intelligent Application Switching & Continuous Conversation Engine (building on Phase 08 Refinement v1.7.1–v1.7.2)  
**Version:** `1.8.0` (`versionCode = 11`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**Target Device:** vivo V2507 (Android 16, API 36)  
**Operating Mode:** Local First (zero cloud, zero Firebase, zero Gemini, zero `INTERNET`, zero `QUERY_ALL_PACKAGES`)

### Architecture Implemented
- **Honest Application Switching (`AndroidInstalledAppResolver`, `AndroidApplicationLauncher`, `CommandExecutionCoordinator`, `JarvisNotificationFactory`):**
  - Strictly uses narrow `ACTION_MAIN` + `CATEGORY_LAUNCHER` package queries (zero `QUERY_ALL_PACKAGES`) and reports granular statuses: `LAUNCH_REQUEST_DISPATCHED`, `LAUNCH_BLOCKED_OR_UNAVAILABLE`, `APP_DISABLED`, `NO_LAUNCHABLE_ACTIVITY`, `INVALID_APP_NAME`, `AMBIGUOUS_APP`, `APP_NOT_INSTALLED`, `LAUNCH_FAILED`.
  - When Android 16 Background Activity Launch (BAL) restricts background `startActivity` from the service, `PendingAppLaunch` attaches an immutable `FLAG_IMMUTABLE` `OPEN <APP>` activity `PendingIntent` action to the persistent foreground notification.
- **Continuous Conversation Engine (`AssistantSessionState`, `ConversationMatchers`, `BackgroundAssistantCoordinator`, `WakeAcknowledgementProvider`):**
  - Dedicated `ConversationState` lifecycle (`SERVICE_STOPPED`, `WAKE_WORD_STANDBY`, `INITIAL_GREETING`, `CONVERSATION_ACTIVE`, `LISTENING_FOR_COMMAND`, `PROCESSING_COMMAND`, `SPEAKING_RESPONSE`, `RETURNING_TO_STANDBY`).
  - Owner-provided `welcome_sir.wav` plays unmodified **once** per explicit `start()` session; subsequent wakes play non-repeating offline TTS acknowledgements.
  - Multi-turn command capture executes repeated turns without requiring repeat wake word, handles local offline time queries, respects `SHOW_POWER_MENU` single-use confirmation gating, exits cleanly on exact normalized `STAND_BY` phrases (`ConversationMatchers.isStandByCommand`), and enforces cancellation-safe inactivity timeouts (`30s`, `60s` default, `90s`, `120s`, `Never`) reset only by meaningful recognized speech (never ambient noise).
- **Phase 08 Refinement Preserved (`VoiceCommandGrammarProvider`, `SpeechCommandBridge`, `CommandsViewModel`):**
  - Off-main `Dispatchers.IO` grammar builds, 30s installed-app cache, compact grammar fallback without truncation, N-best installed-app validation, synchronized `VoskRecognizerSession`, and isolated UI telemetry flows.

### Verification (2026-12-26)
- **`compile_applet`:** Succeeded.
- **`./gradlew :app:testDebugUnitTest --no-daemon`:** **`204/204` passed** (`0` failures, `0` errors, `0` skipped):
  - `Phase09AppSwitchingAndConversationTest`: `40/40` (`@Config(sdk = [36])`)
  - `VoiceResponseAudioTest`: `40/40`
  - `BackgroundAssistantTest`: `38/38`
  - `WakeWordDiagnosticTest`: `20/20`
  - `ControlEngineTest`: `11/11`
  - `WakeWordEngineTest`: `10/10`
  - `CommandInterpreterTest`: `9/9`
  - `CommandDatabaseTest`: `8/8`
  - `VoiceCommandGrammarAndNBestTest`: `8/8`
  - `SpeechEngineTest`: `7/7`
  - `Phase08StabilityAndValidationTest`: `6/6`
  - `JarvisFoundationTest`: `3/3`
  - `ExecutionHistoryDatabaseTest`: `2/2`
  - `ExampleRobolectricTest`: `1/1`
  - `ExampleUnitTest`: `1/1`
- **Debug APK & Protected Assets:** `app/build/outputs/apk/debug/app-debug.apk` (`175,816,085` bytes) packages all `15/15` Vosk model files (`am/final.mdl` `75370a01...`, `graph/Gr.fst` `023c8b7e...`, `graph/HCLr.fst` `5caafba3...`), `wakeword/jarvis.onnx` (`415,224` bytes, `c2734f18...`), and `audio/welcome_sir.wav` (`1,072,822` bytes, `d6ed072c...`) with exact SHA-256 parity.
- **Merged Manifest Audit:** `versionCode="11"`, `versionName="1.8.0"`, exact 5 declared permissions (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`) + AndroidX internal `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. `JarvisBackgroundAssistantService` is `exported="false"` with `foregroundServiceType="microphone"`. Zero prohibited permissions.

### Physical-Device Validation Status (Pending)
- Hardware validation on vivo V2507 (Android 16, API 36) cannot execute inside this headless build container and remains pending owner on-device testing.

---

# J.A.R.V.I.S — Phase 08 Voice Response & Audio Experience Report

**Phase:** Phase 08 — Voice Response & Audio Experience  
**Version:** `1.7.0` (`versionCode = 8`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**Target Device:** vivo V2507 (Android 16, API 36)  
**Operating Mode:** Local First (zero cloud TTS, zero voice cloning, zero Firebase/Gemini, zero `INTERNET`)

### Architecture Implemented (`com.jarvis.assistant.speech.response/`)
- **Greeting Audio (`GreetingAudioManager`, `WavHeaderValidator`):** Strictly reads only owner-provided `app/src/main/assets/audio/welcome_sir.wav`, validates RIFF/WAVE PCM headers without altering a single byte, copies to app-private `cacheDir`, prevents duplicate concurrent playback, guarantees `MediaPlayer` release on completion/error/cancel, and **never substitutes TTS** when missing (`WELCOME_CLIP_MISSING`).
  - **Current asset status:** **INSTALLED & VERIFIED** — copied byte-for-byte from `public/assets/aistudio/welcome_sir_d6ed072c.wav` (`1,072,822` bytes, SHA-256 `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6`, RIFF/WAVE PCM 16-bit, `44,100 Hz`, stereo, `6,081 ms`). Initial `BackgroundAssistantSnapshot.greetingStatusLabel` now reflects real asset status at startup instead of hardcoded `"WELCOME_CLIP_MISSING"`.
- **Local Offline TTS (`AndroidTextToSpeechEngine`, `OfflineVoiceResolver`):** Wraps native `android.speech.tts.TextToSpeech` with async init, `UtteranceProgressListener` completion/error tracking, and strict filtering accepting ONLY installed `en-US` voices where `isNetworkConnectionRequired == false` and `KEY_FEATURE_NOT_INSTALLED` is absent. Exposes `OFFLINE_VOICE_UNAVAILABLE` + button to open Android TTS voice data installation screen when unavailable.
- **Voice Configuration & Templates (`VoiceConfiguration`, `VoiceResponseTemplate`):** Speech rate `0.95f` (`0.70..1.30`), pitch `1.00f` (`0.80..1.20`), master volume `0.90f` (`0.0..1.0`), respect system volume, duck other media, stop on shutdown. Rate/pitch affect TTS ONLY — never `welcome_sir.wav`. Templates map strictly from real `ControlResult` outcomes.
- **Priority & Single-Output Coordination (`VoiceResponseQueue`, `JarvisAudioOutputCoordinator`):** Enforces `USER_STOP (5) > EMERGENCY_SHUTDOWN (4) > GREETING (3) > COMMAND_RESPONSE (2) > PREVIEW (1)`, exclusive greeting-XOR-TTS mutex, `AudioFocusRequest` (`USAGE_ASSISTANT`, `CONTENT_TYPE_SPEECH`, optional `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`), and immediate stop on Stop/Shutdown.
- **Background Service Pipeline (`BackgroundAssistantCoordinator`):** Strict sequence: Wake stops & releases mic → `PLAYING_GREETING` waits `welcome_sir.wav` completion (continues cleanly if `WELCOME_CLIP_MISSING`) → releases player → Vosk captures one command → releases Vosk mic → interprets/executes or requests confirmation → `VOICE_RESPONSE_ACTIVE` speaks real result template & waits completion → returns to wake standby. Never overlaps audio output with wake or Vosk mic ownership.
- **UI & Test Console (`VoiceResponseSettingsPanel`, `BackgroundAssistantHomePanel`):** Dedicated Settings **Voice & Audio** section and **Voice Response Test Console** with 5 required actions (`Play Original Greeting`, `Test Offline TTS`, `Test Command Success Response`, `Test Error Response`, `Stop Playback`) plus live state/voice/result/error readouts.

### Verification (2026-12-26)
- **`compile_applet`:** Succeeded.
- **`./gradlew :app:testDebugUnitTest --console=plain`:** **`150/150` passed** (`0` failures, `0` errors, `0` skipped):
  - `VoiceResponseAudioTest`: `40/40` (`2.331s`) — Greeting 1–10, Offline TTS 11–23, Pipeline 24–38, plus real bundled `welcome_sir.wav` SHA-256/header/cache & Robolectric ShadowMediaPlayer `prepare()` check
  - `BackgroundAssistantTest`: `38/38` (`3.327s`)
  - `WakeWordDiagnosticTest`: `20/20` (`0.193s`)
  - `ControlEngineTest`: `11/11` (`0.536s`)
  - `WakeWordEngineTest`: `10/10` (`0.037s`)
  - `CommandInterpreterTest`: `9/9` (`0.54s`)
  - `CommandDatabaseTest`: `8/8` (`0.405s`)
  - `SpeechEngineTest`: `7/7` (`1.044s`)
  - `JarvisFoundationTest`: `3/3` (`5.434s`)
  - `ExecutionHistoryDatabaseTest`: `2/2` (`0.121s`)
  - `ExampleRobolectricTest`: `1/1` (`6.842s`)
  - `ExampleUnitTest`: `1/1` (`0.001s`)
- **Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` (`176,286,676` bytes) — `assets/audio/welcome_sir.wav` exact match (`1,072,822` bytes, SHA-256 `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6`), `assets/wakeword/jarvis.onnx` exact match (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`), zero duplicate/temporary audio entries in APK (`['assets/audio/README.md', 'assets/audio/welcome_sir.wav']`).
- **Merged Manifest Audit:** `versionCode="8"`, `versionName="1.7.0"`, exact 5 permissions (`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`) + internal AndroidX `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. Narrow `<action android:name="android.intent.action.TTS_SERVICE" />` inside `<queries>`. `JarvisBackgroundAssistantService` is `exported="false"` with `foregroundServiceType="microphone"`. Zero prohibited permissions.

### Physical-Device Validation Checklist (Pending — Not Executed in Headless Container)
*Vivo V2507 (Android 16, API 36) hardware tests **TESTS A–J** must be executed manually by the project owner:*
- **TEST A:** Cold launch — verify `WELCOME_CLIP_MISSING` banner & offline TTS status without auto-starting mic or speech.
- **TEST B:** Missing greeting clip — wake with `"Jarvis"`; verify NO synthetic `"Welcome, sir."` is spoken and Vosk capture continues cleanly.
- **TEST C:** Original greeting clip — after copying owner's `welcome_sir.wav` into `app/src/main/assets/audio/welcome_sir.wav` and rebuilding, play via Test Console and confirm unmodified original audio.
- **TEST D:** Offline TTS test — verify installed offline `en-US` voice speaks preview & rate/pitch sliders affect TTS only (not greeting).
- **TEST E:** Airplane Mode — verify full Wake → Greeting → Vosk → Action → TTS cycle works with zero network.
- **TEST F:** Audio focus & ducking — play music, trigger voice response, verify transient ducking and clean resume.
- **TEST G:** Wake → Greeting → Vosk → Execute → TTS → Standby — verify zero overlap/echo self-trigger on `"go home"` and `"open spotify"`.
- **TEST H:** `SHOW_POWER_MENU` spoken confirmation — verify spoken question, `CONFIRM` / `CANCEL` notification buttons, expiry speech, and zero auto-execution.
- **TEST I:** Stop Playback / Stop Assistant — confirm immediate cancellation of greeting and TTS audio.
- **TEST J:** Error & offline voice missing states — test Accessibility disabled error speech and Android TTS voice data installation link.

### Known Limitations & Release Gate
- Original `welcome_sir.wav` is integrated byte-for-byte in the APK and verified via Robolectric `ShadowMediaPlayer.prepare()` (JVM shadow only — real Android `MediaPlayer` acoustic playback has **not** been executed in this headless container).
- Note: the uploaded clip contains `"Welcome back, sir. All systems for gaming will be prepared in a few minutes."` (`6.08 s`, stereo `44.1 kHz` PCM) unmodified as supplied by the owner.
- Vivo V2507 physical-device **TESTS A–J** remain **pending**. Waiting for explicit authorization before Phase 09.

---

# J.A.R.V.I.S — Phase 07 Background Listening & Continuous Assistant Service Report

**Phase:** Phase 07 — Background Listening & Continuous Assistant Service  
**Version:** `1.6.0` (`versionCode = 7`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**Target Device:** vivo V2507 (Android 16, API 36)  
**Operating Mode:** Local First (zero cloud, zero Firebase, zero Gemini, zero `INTERNET`, zero TTS)

### Architecture Implemented (`com.jarvis.assistant.background/`)
- **Service & Gatekeeper:** `JarvisBackgroundAssistantService` (`android:exported="false"`, `android:foregroundServiceType="microphone"`, `START_NOT_STICKY`, `onBind = null`, no boot receiver, immediate `ServiceCompat.startForeground`), `JarvisServiceController` (enforces visible Activity via `ServiceLifecycleManager`, `RECORD_AUDIO`, Android 13+ `POST_NOTIFICATIONS`, catches `ForegroundServiceStartNotAllowedException` & `SecurityException`).
- **Notifications:** `JarvisNotificationManager` (`channelId = "jarvis_assistant_service"`, `IMPORTANCE_LOW`), `JarvisNotificationFactory` (`NOTIFICATION_ID = 7001`, title `"J.A.R.V.I.S ACTIVE"`, `OPEN JARVIS`, `STOP ASSISTANT`, plus `FLAG_ONE_SHOT | FLAG_IMMUTABLE` `CONFIRM` / `CANCEL` actions with unique session/token request codes for `SHOW_POWER_MENU`).
- **Audio Handoff & Orchestration:** `BackgroundAudioOwnershipController` (6 explicit states on top of shared `AudioOwnershipCoordinator`), `OpenWakeWordBackgroundWakeSession` (reuses corrected Phase 06 `ALL_TIME_FRAMES` pipeline, `jarvis.onnx` untouched, threshold `0.50f`, debounce `2000L`), `VoskBackgroundCommandCaptureSession` (shares `VoskSpeechModelManager`, endpointing + 2.2s post-speech silence + 5s no-speech timeout + 10s max cap, zero saved raw audio), `BackgroundAssistantCoordinator` (strict wake→release→Vosk→interpret→auto-execute/confirm→cooldown→standby cycle with `ExecutionSource.VOICE_BACKGROUND`).
- **Power & Lifecycle:** `PartialWakeLockController` (single timed `PARTIAL_WAKE_LOCK`, 10m cap, never wakes display), `BackgroundPowerManager` (screen-off defaults `false`, battery warning, critical battery pause), `ScreenStateMonitor` (`RECEIVER_NOT_EXPORTED` dynamic receiver).
- **UI & Settings:** Modular `BackgroundAssistantHomePanel` (with `POST_NOTIFICATIONS` & `RECORD_AUDIO` rationale dialogs and live status rows) and `BackgroundAssistantSettingsPanel` (screen-off toggle, critical battery toggle, Vivo Funtouch OS guide, manual stop note).

### Verification (2026-12-26)
- **`compile_applet`:** Succeeded.
- **`./gradlew :app:testDebugUnitTest --console=plain`:** **`110/110` passed** (`0` failures, `0` errors, `0` skipped):
  - `BackgroundAssistantTest`: `38/38` (`9.833s`) — covers all 46 Phase 07 scenarios (service lifecycle, permissions, audio ownership, command pipeline, confirmation tokens, WakeLock & battery)
  - `WakeWordDiagnosticTest`: `20/20` (`0.195s`)
  - `WakeWordEngineTest`: `10/10` (`0.04s`)
  - `SpeechEngineTest`: `7/7` (`1.068s`)
  - `ControlEngineTest`: `11/11` (`0.62s`)
  - `CommandInterpreterTest`: `9/9` (`0.441s`)
  - `CommandDatabaseTest`: `8/8` (`0.391s`)
  - `ExecutionHistoryDatabaseTest`: `2/2` (`0.12s`)
  - `JarvisFoundationTest`: `3/3` (`5.369s`)
  - `ExampleRobolectricTest`: `1/1` (`0.03s`)
  - `ExampleUnitTest`: `1/1` (`0.0s`)
- **Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` (`174,518,196` bytes) — `assets/wakeword/jarvis.onnx` exact match (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`).
- **Merged Manifest Audit:** `versionCode="7"`, `versionName="1.6.0"`, ONLY `RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, and `WAKE_LOCK` (+ AndroidX internal `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`). `JarvisBackgroundAssistantService` is `exported="false"` with `foregroundServiceType="microphone"`. Zero `INTERNET`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, `MEDIA_CONTENT_CONTROL`, or Device Admin.

### Physical-Device Validation Checklist (Pending — Not Executed in Headless Container)
*Vivo V2507 (Android 16, API 36) hardware tests **TESTS A–K** must be executed manually by the project owner:*
- **TEST A:** Cold launch — verify service is `STOPPED`, zero auto-start, zero mic active.
- **TEST B:** Permission denials — deny `RECORD_AUDIO` and `POST_NOTIFICATIONS`; confirm graceful rationale + Settings link.
- **TEST C:** Foreground explicit start — confirm persistent notification `"J.A.R.V.I.S ACTIVE"` appears immediately.
- **TEST D:** Background standby — home/switch apps; verify wake detection continues while screen is on.
- **TEST E:** Wake → Vosk handoff — say `"Jarvis"` then `"go home"`; verify single-mic handoff, execution, `VOICE_BACKGROUND` Activity log, and return to standby.
- **TEST F:** Dynamic `OPEN_APP` — say `"Jarvis"` then `"open spotify"`; verify launch or honest `NEEDS_FOREGROUND_INTERACTION` notice on Android 16.
- **TEST G:** Safety & rejection — test empty speech, fuzzy `"open spotfy"`, and disabled commands; confirm zero unwanted execution.
- **TEST H:** `SHOW_POWER_MENU` confirmation — say `"Jarvis"` then `"open the power menu"`; verify notification `CONFIRM` / `CANCEL`, expiry, and zero replay.
- **TEST I:** Stop controls — test `STOP ASSISTANT` notification action, Home stop button, and Task Manager swipe-away; confirm zero restart.
- **TEST J:** Screen-off WakeLock — compare setting `OFF` vs `ON` with battery warning; verify battery drain and Vivo Funtouch OS behavior.
- **TEST K:** Critical battery pause & foreground Voice Test coexistence — verify mic exclusion and clean recovery.

### Known Limitations & Deferred Work
- Real acoustic reliability, background app-launch restrictions on Android 16, screen-off detection continuity, and all-day battery behavior on vivo V2507 have **not** been claimed or tested in this headless container.
- Spoken TTS (`"Welcome, Sir."`) belongs to **Phase 08** and is **NOT implemented**. Waiting for explicit authorization before Phase 08.

---

# J.A.R.V.I.S — Phase 06 Wake Word Pipeline Correction Report (Vivo V2507 Re-Test Pending)

**Phase:** Phase 06 — Wake Word Pipeline Correction (False Positive on Silence + Low Speech Scores)  
**App Version (Held):** `1.4.0` (`versionCode = 5`) — held until real physical-device TESTS A–D pass on Vivo V2507 (Android 16, API 36)  
**Target Version:** `1.5.0` (`versionCode = 6`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**Operating Mode:** Local First (Foreground-only openWakeWord ONNX pipeline, zero cloud/Firebase/Gemini/`INTERNET`)

### Root Causes Found
1. **False positive on silence (`ALL FRAMES`):** Both `openwakeword-android:0.1.0` and the initial diagnostic processor pre-filled `melBuffer` with `76` synthetic `1.0f` frames and `featureBuffer` with `16` synthetic `0.0f` vectors. Inspection of `jarvis.onnx` confirmed `Flatten -> Gemm -> LayerNorm -> Relu -> Gemm -> LayerNorm -> Relu -> Gemm -> Sigmoid -> '39'`. Constant/zero-padded temporal history caused LayerNorm to produce extreme activations and false `>= 0.50` outputs on complete silence. (Also confirms no extra sigmoid should be applied.)
2. **Low speech scores (`~0.0008` in `LEGACY 1-FRAME`):** `openwakeword-android:0.1.0`'s `computeMelSpectrogram()` iterated `0 until shape[0]` (`1` iteration) and read only the trailing `32` floats of `[1, 1, 8, 32]`, discarding **7 of 8 mel frames (`87.5%`)** per 80 ms chunk and distorting speech timing by `8x`.
3. **Requested vs active audio source mismatch:** `setDiagnosticAudioSource()` did not clear the prior session's `audioSourceLabel`, and the detector logged the requested enum label instead of querying Android's actual `record.audioSource`.

### Pipeline Fixes Implemented
- **Reference streaming alignment (`WakeWordPipelineProcessor`):** `16000 Hz`, `1280` fresh PCM16 samples/chunk, `480` preceding context samples (`1760`-sample mel window), circular buffer wrap-around safety, **all 8 mel frames** preserved in chronological order, `melValue / 10f + 2f`, strictly **1 embedding per 1280-sample chunk** over the last `76` real mel frames (`96`-dim output), and `16` consecutive real embeddings for the classifier.
- **PCM scale verified:** Signed `int16 -> float32` in **`[-32768f, +32767f]`** (NO division by `32768`). Display RMS/peak are computed separately and never passed to ONNX.
- **Deterministic real-audio warm-up (zero placeholders):** `melBuffer` and `featureBuffer` start EMPTY. Stages progress: `WARMING_UP_MEL` (`< 76` real mel frames; chunks 1–10) → `WARMING_UP_EMBEDDING` (`< 16` real embeddings; chunks 11–25) → `CLASSIFIER_READY` (first classifier call on chunk **26**). Threshold checks and callbacks are blocked during warm-up. All buffers reset at session start.
- **Actual OS audio source reporting:** Reads `record.audioSource` directly via `WakeWordAudioSourceOption.describeAndroidSource(...)` and clears stale `audioSourceLabel` / `requestedSourceLabel` on source change.
- **Observation-Only Mode:** New diagnostic toggle suppresses wake detection callbacks, auto-stop, and the green `"WELCOME, SIR."` banner (guarded in `WakeWordPipelineProcessor`, `InstrumentedOpenWakeWordDetector`, `OpenWakeWordDetectionEngine.handleRawDetection`, and `WakeWordTestCard`) while recording real scores, full distribution (`<0.05 / 0.05-0.15 / 0.15-0.25 / >=0.25 / >=0.35 / >=0.50`), active inference duration toward the 30s silence target, and stage errors.
- **Thresholds & model preserved:** `jarvis.onnx` untouched (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`), threshold `0.50f`, debounce `2000L`, `RECORD_AUDIO`-only manifest.

### Verification (2026-12-26)
- **`compile_applet`:** Succeeded.
- **`./gradlew :app:testDebugUnitTest --console=plain`:** **`72/72` passed** (`0` failures, `0` errors, `0` skipped) in `23s`:
  - `WakeWordDiagnosticTest`: `20/20` (`0.218s`)
  - `WakeWordEngineTest`: `10/10` (`0.035s`)
  - `SpeechEngineTest`: `7/7` (`1.139s`)
  - `JarvisFoundationTest`: `3/3` (`5.878s`)
  - `ControlEngineTest`: `11/11` (`0.665s`)
  - `ExecutionHistoryDatabaseTest`: `2/2` (`0.15s`)
  - `CommandInterpreterTest`: `9/9` (`0.806s`)
  - `CommandDatabaseTest`: `8/8` (`1.537s`)
  - `ExampleRobolectricTest`: `1/1` (`8.982s`)
  - `ExampleUnitTest`: `1/1` (`0.001s`)
- **Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` (`174,587,778` bytes) — `assets/wakeword/jarvis.onnx` exact match (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`), zero `.base64` files inside APK.
- **Merged Manifest:** ONLY `android.permission.RECORD_AUDIO` (+ internal AndroidX `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`).

### Remaining Physical-Device Validation (Owner Must Run on Vivo V2507)
*Real-device 30s silence and spoken `"Jarvis"` tests have NOT been run in this headless container.*
1. **TEST A (30s Silence):** `ALL FRAMES (REF)` + Observation-Only ON; stay silent until Active Inference Time ≥ 30s; verify max/avg score, distribution, and 0 detections.
2. **TEST B (Speech):** Reset, start, stay silent 5s after `CLASSIFIER_READY`, say `"Jarvis"` 5 times clearly with 2–3s gaps; record raw score spikes.
3. **TEST C (Audio Source Comparison):** Stop, switch `VOICE_RECOGNITION` ↔ `MIC`, verify Actual Active Source matches Requested Source, repeat A & B.
4. **TEST D (Ordinary Conversation):** Talk normally 30s without saying `"Jarvis"`; record false spikes `>= 0.50`.
5. Only turn Observation-Only OFF after silence passes with 0 false triggers. **Phase 07 has NOT been started.**

---

# J.A.R.V.I.S — Phase 06 Model Injection Report (On-Device Validation Pending)

**Phase:** Phase 06 — Wake Word Detection Engine (`jarvis.onnx` Injected & Integrity Verified)  
**App Version (Held):** `1.4.0` (`versionCode = 5`) — held until live Android `OrtSession` initialization & acoustic wake detection are verified on-device  
**Target Version:** `1.5.0` (`versionCode = 6`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**SDK Targets:** `minSdk = 26`, `targetSdk = 37`  
**Operating Mode:** Local First (Foreground-only openWakeWord architecture, zero cloud/Firebase/Gemini/internet dependencies)

---

## 1. Wake Word Architecture

```text
com.jarvis.assistant.speech.audio/
└── AudioOwnershipCoordinator.kt          # Exclusive hardware mic arbiter (NONE, VOSK_STT, WAKE_WORD)

com.jarvis.assistant.wakeword/
├── model/
│   ├── WakeWordState.kt                  # 11 explicit states incl. MODEL_FILE_MISSING, LISTENING_FOREGROUND, WAKE_DETECTED
│   ├── WakeWordDetectionEvent.kt         # WakeWordDetectionEvent + future WakeWordResponseHandler contract
│   ├── WakeWordConfiguration.kt          # Validated phrase/path/threshold (0.20..0.95)/debounce (500..10000 ms)/shapes
│   └── WakeWordResult.kt                 # WakeWordErrorCode, WakeWordValidationResult, WakeWordEngineSnapshot
├── repository/
│   └── WakeWordSettingsRepository.kt     # Local SharedPreferences persistence (no Room migration needed)
├── audio/
│   └── WakeWordAudioController.kt        # Permission check + exclusive AudioOwner.WAKE_WORD acquire/release
├── engine/
│   ├── WakeWordModelManager.kt           # Checks assets/wakeword/jarvis.onnx + validates [1,16,96]->[1,1] via OrtSession
│   ├── WakeWordDetectionEngine.kt        # Engine & testable WakeWordDetectorHandle interfaces
│   └── OpenWakeWordDetectionEngine.kt    # Real com.openwakeword.OpenWakeWord adapter with off-main-thread stop & debounce
└── session/
    ├── WakeWordSessionCoordinator.kt     # UI-independent session wrapper for future Phase 07 extensibility
    └── WakeWordLifecycleController.kt    # Stops listening immediately on ON_PAUSE / ON_STOP
```

---

## 2. Custom Model Integrity, ONNX Metadata & APK Verification

- **openWakeWord Android:** `com.github.msnilsen:openwakeword-android:0.1.0` (JitPack, **Apache License 2.0**).
- **ONNX Runtime Android:** `com.microsoft.onnxruntime:onnxruntime-android:1.17.1` (Maven Central, **MIT License**).
- **Custom Model Bundled:** `app/src/main/assets/wakeword/jarvis.onnx` (reconstructed via strict Base64 decoding; temporary Base64 text file deleted).
  - **Exact Byte Count:** `415,224` bytes (matches owner-supplied `415224`).
  - **SHA-256:** `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4` (exact match).
  - **ONNX Structure:** IR version `7`, producer `pytorch 2.4.1`, opset `ai.onnx:13`, graph `main_graph`, `10` initializers, standard ops only (`Add`, `Constant`, `Div`, `Flatten`, `Gemm`, `Mul`, `Pow`, `ReduceMean`, `Relu`, `Sigmoid`, `Sqrt`, `Sub`).
  - **Input Tensor:** `onnx::Flatten_0` — `FLOAT [1, 16, 96]` (matches `openwakeword-android:0.1.0` `runWakeWordModel` tensor shape `[1, 16, 96]` and dynamic `inputNames.first()` lookup).
  - **Output Tensor:** `39` — `FLOAT [1, 1]` (matches `openwakeword-android:0.1.0` scalar float extraction at buffer index `0`).
  - **License:** Personal and non-commercial use by default (`https://openwakeword.com/library/422`).
  - Built-in AAR classifiers (`alexa_v0.1.onnx`, `hey_jarvis_v0.1.onnx`, `hey_mycroft_v0.1.onnx`) are **never referenced or substituted**.
- **Built Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` (`174,296,084` bytes).
  - Verified `assets/wakeword/jarvis.onnx` inside APK: **`415,224` bytes** uncompressed (`382,422` compressed, deflate), SHA-256 **`C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`**.
  - Verified zero `.base64` files inside APK.
  - Includes multi-ABI `libonnxruntime.so` and `libonnxruntime4j_jni.so` (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`), plus `libvosk.so`, `libjnidispatch.so`, `assets/model-en-us/`, and `assets/openwakeword/` preprocessing models.

---

## 3. Runtime Initialization Status

- Static bytecode inspection of `com.openwakeword.OpenWakeWord` (`openwakeword-android:0.1.0`) confirms full compatibility with `jarvis.onnx`'s dynamic input name (`onnx::Flatten_0`), `[1, 16, 96]` float32 input buffer, and `[1, 1]` float32 output buffer.
- **Limitation in headless cloud container:** Python `onnx` / `onnxruntime` packages are not installed, and `onnxruntime-android:1.17.1` targets Android bionic ABIs (cannot run live `OrtSession` inside headless Linux x86_64 JVM/Robolectric tests). Live `OrtSession` loading and inference must be verified on a real Android device.

---

## 4. Merged Manifest Audit

Audited `app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`:
- `package="com.jarvis.assistant"`, `android:versionCode="5"`, `android:versionName="1.4.0"`.
- `<uses-permission>`: **ONLY** `android.permission.RECORD_AUDIO` (plus AndroidX internal `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`).
- Confirmed **absent**: `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, `MEDIA_CONTENT_CONTROL`, Device Admin, Notification Listener.

---

## 5. Build & Unit Test Verification

- **`compile_applet`:** Succeeded (`app-debug.apk` built cleanly).
- **`./gradlew :app:testDebugUnitTest --console=plain`:** **`52/52` passed** (`0` failures, `0` errors, `0` skipped) in `45s`:
  - `WakeWordEngineTest`: `10/10` (`0.158s`) — includes `bundledJarvisModel_existsWithExpectedSizeAndSha256` verifying exact asset size & SHA-256 (engine lifecycle tests use fake detector/model-manager adapters)
  - `SpeechEngineTest`: `7/7` (`1.201s`)
  - `JarvisFoundationTest`: `3/3` (`5.768s`)
  - `ControlEngineTest`: `11/11` (`0.794s`)
  - `ExecutionHistoryDatabaseTest`: `2/2` (`0.164s`)
  - `CommandInterpreterTest`: `9/9` (`0.72s`)
  - `CommandDatabaseTest`: `8/8` (`1.436s`)
  - `ExampleRobolectricTest`: `1/1` (`10.513s`)
  - `ExampleUnitTest`: `1/1` (`0.001s`)
- **Non-blocking warning:** `createComposeRule()` deprecation warning recommending `v2.createComposeRule`.

---

## 6. Remaining Physical-Device Tests & Known Limitations

- **On-device tests still required (Vivo Y19s Pro):**
  1. Tap **Commands → Wake Word Test (Foreground) → Load Model** to confirm live `OrtSession` creation for `melspectrogram.onnx`, `embedding_model.onnx`, and `jarvis.onnx`.
  2. Live microphone wake word detection accuracy, latency, and false-positive rate in quiet and noisy rooms.
  3. Exclusive microphone handoff from Wake Word → `CONTINUE TO VOICE TEST` (Vosk STT) and back.
  4. Runtime RAM usage / memory stability with both models loaded.
  5. Immediate stop & mic release on `ON_PAUSE` / `ON_STOP` backgrounding and lock screen.
- Foreground-only testing; background wake service, spoken `"WELCOME, SIR."` TTS audio, and automatic command execution are **not** enabled.
- Multi-ABI ONNX Runtime native libraries make the debug APK ~174 MB (release splits/AAB can strip unused ABIs in a future optimization step).
- **Phase 07 has NOT been started.** Waiting for real on-device validation and explicit user authorization.

---

# J.A.R.V.I.S — Phase 05 Report

**Phase:** Phase 05 — Offline Speech Recognition Engine  
**Version:** `1.4.0` (`versionCode = 5`)  
**Package / Application ID:** `com.jarvis.assistant`  
**Resource Namespace:** `com.example` (preserved)  
**SDK Targets:** `minSdk = 26`, `targetSdk = 37`  
**Operating Mode:** Local First (Foreground-only Vosk STT, zero cloud/Firebase/Gemini/internet dependencies)

---

## 1. Speech Recognition Architecture

```text
com.jarvis.assistant.speech/
├── model/
│   ├── SpeechEngineState.kt          # 9 states: NOT_INITIALIZED, LOADING_MODEL, READY, REQUESTING_PERMISSION, LISTENING, PROCESSING, RESULT_AVAILABLE, ERROR, UNLOADED
│   ├── SpeechRecognitionResult.kt    # Verbatim transcript, WordRecognitionResult, informational RecognitionConfidence
│   └── SpeechRecognitionError.kt     # Typed offline/audio/permission error codes
├── permissions/
│   └── MicrophonePermissionManager.kt # Runtime RECORD_AUDIO check, denial tracking, App Settings shortcut
├── audio/
│   ├── AudioCaptureConfiguration.kt  # 16 kHz, mono, PCM 16-bit, buffer > min, 15s max duration
│   ├── AudioRecordingState.kt        # RecordingState + real AudioCaptureSnapshot
│   ├── AudioCaptureResult.kt         # Sealed Completed / Cancelled / Failed
│   └── AudioCaptureController.kt     # Native AudioRecord, background thread, single-session guard, exact RMS level
├── engine/
│   ├── SpeechModelManager.kt         # Lazy atomic asset unpack to internal filesDir + UUID/integrity check + unload
│   ├── SpeechRecognizerSession.kt    # org.vosk.Recognizer wrapper, setWords(true), multi-segment JSON parsing
│   ├── SpeechRecognitionEngine.kt    # Engine interface + SpeechEngineSnapshot
│   └── VoskSpeechRecognitionEngine.kt # State machine enforcing foreground-only lifecycle & cleanup
└── integration/
    └── SpeechCommandBridge.kt        # Thin bridge to existing Phase 03 CommandInterpreter (zero duplicated logic)
```

Pipeline:
`AudioRecord (16 kHz mono PCM16)` → `VoskRecognizerSession` → `Exact Transcript` → `Analyze Transcript` → `SpeechCommandBridge` → `Phase 03 CommandInterpreter` → `Command Tester Preview` → manual `Execute` → `Phase 04 CommandExecutionCoordinator` → `Room execution_logs (VOICE_FOREGROUND_TEST)`.

Nothing is executed automatically from speech recognition or transcript analysis.

---

## 2. Dependencies, Model Origin & Verification

- **Vosk Android:** `com.alphacephei:vosk-android:0.3.75@aar` (Maven Central) — **Apache License 2.0**
  - Contains `libvosk.so` for `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`.
- **JNA:** `net.java.dev.jna:jna:5.18.1@aar` (Maven Central) — dual-licensed **LGPL-2.1-or-later OR Apache-2.0** (elected **Apache-2.0**).
  - Contains `libjnidispatch.so` for `arm64-v8a`, `armeabi-v7a`, `armeabi`, `mips`, `mips64`, `x86`, `x86_64`.
- **Official Speech Model:** `vosk-model-small-en-us-0.15`
  - **Source:** `https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip`
  - **License (from official catalog):** **Apache License 2.0**
  - **Archive Size:** `41,205,931` bytes (~39.3 MiB)
  - **Archive SHA-256:** `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498`
  - **Bundled Asset Location:** `app/src/main/assets/model-en-us/` (`70,899,643` bytes, ~68 MB uncompressed, 15 files including generated `uuid`: `f3c8cd31-a196-41d3-8b05-f179a7753f3c`)
  - **Verified Inside Built APK (`app/build/outputs/apk/debug/app-debug.apk`, 99 MB):** All 15 model files present under `assets/model-en-us/` plus `libvosk.so` and `libjnidispatch.so`.

Full license attributions are documented in `THIRD_PARTY_NOTICES.md` and `docs/licenses/APACHE-2.0.txt`.

---

## 3. Model Lifecycle & Memory Considerations (Vivo Y19s Pro)

- **Never loaded at startup:** `JarvisAppContainer` creates `VoskSpeechModelManager` lazily without touching native memory.
- **Explicit Load / Unload:** Users explicitly tap **Load Model** in Voice Test; **Unload Model** cancels any active recording, closes native `Recognizer`, and calls `Model.close()`.
- **App-Private Extraction:** First load streams `assets/model-en-us/` into `filesDir/vosk-model-en-us_tmp`, verifies all required files (`am/final.mdl`, `conf/mfcc.conf`, `conf/model.conf`, `graph/Gr.fst`, `graph/HCLr.fst`, `ivector/final.ie`, `uuid`), then moves atomically to `filesDir/vosk-model-en-us`. Subsequent loads skip extraction when the UUID matches and files validate.
- **Memory Budget:** The small English model uses ~68 MB uncompressed storage and roughly ~300 MB runtime RAM when loaded; `OutOfMemoryError`, `UnsatisfiedLinkError`, and `IOException` are caught and surfaced as typed `ERROR` states.

---

## 4. Audio Capture, Permission & Privacy Guarantees

- **Capture Config:** 16 kHz, mono, PCM 16-bit, buffer strictly larger than platform `getMinBufferSize()`, `VOICE_RECOGNITION` audio source with `MIC` fallback, dedicated daemon thread (`JarvisAudioCapture`), atomic single-session lock, capped at **15 seconds**.
- **Real Audio Level Only:** Exact PCM RMS amplitude calculation returns `0f` for silence; zero fake waveforms. Displays a warning if near-zero audio persists for > 2.5 seconds (e.g. muted hardware or privacy toggle).
- **Foreground-Only Lifecycle:** `ON_PAUSE`, `ON_STOP`, and composable `onDispose` immediately cancel active recording and close the recognizer session.
- **Runtime `RECORD_AUDIO` Flow:** Before the first request, displays rationale dialog with exact text `"JARVIS needs microphone access to recognize English voice commands locally on your device."` and 5 local-privacy points. Permanent denial offers an **Open App Settings** shortcut (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`).
- **No Raw Audio Stored:** PCM chunks are discarded immediately after passing to Vosk; only legitimate manually executed actions are written to `execution_logs` using `ExecutionSource.VOICE_FOREGROUND_TEST` (stored in the existing `TEXT` column — zero Room schema migration needed).

---

## 5. Merged Manifest & Permission Audit

Audited `app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`:
- `package="com.jarvis.assistant"`, `android:versionCode="5"`, `android:versionName="1.4.0"`.
- `<uses-permission>`: **ONLY** `android.permission.RECORD_AUDIO` (plus AndroidX Core's internal `com.jarvis.assistant.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`).
- `<queries>`: **ONLY** `ACTION_MAIN` / `CATEGORY_LAUNCHER`.
- `<service>`: `JarvisAccessibilityService` protected by `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`.
- Confirmed **absent**: `INTERNET`, `FOREGROUND_SERVICE_MICROPHONE`, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, `MEDIA_CONTENT_CONTROL`, Device Admin, Notification Listener, Firebase, Gemini API.

---

## 6. Build & Test Verification Results

- **Gradle Build (`compile_applet`):** Succeeded (`app-debug.apk` built, 99 MB, verified containing all 15 model files + `libvosk.so` + `libjnidispatch.so`).
- **Unit, Database, Migration, Speech, Integration & Compose UI Suite (`./gradlew :app:testDebugUnitTest --console=plain`):** **`42/42` passed** (`0` failures, `0` errors, `0` skipped) in `21s`:
  - `SpeechEngineTest`: `7/7` (`8.802s`)
  - `ControlEngineTest`: `11/11` (`0.783s`)
  - `ExecutionHistoryDatabaseTest`: `2/2` (`0.137s`)
  - `CommandInterpreterTest`: `9/9` (`0.771s`)
  - `CommandDatabaseTest`: `8/8` (`0.738s`)
  - `JarvisFoundationTest`: `3/3` (`5.602s`)
  - `ExampleRobolectricTest`: `1/1` (`0.04s`)
  - `ExampleUnitTest`: `1/1` (`0.001s`)
- **Non-blocking warning:** `createComposeRule()` deprecation warning recommending `v2.createComposeRule`.

---

## 7. Known Limitations

- **No Acoustic / Live Hardware / Emulator Verification:** This headless cloud environment has no Android emulator, ADB, microphone hardware, or Vivo Y19s Pro device. Acoustic accuracy against real spoken audio, `AudioRecord` hardware quirks, native `libvosk.so` load time/memory footprint, and on-device Accessibility actions were **not** executed here and must be tested manually on-device.
- **Foreground Push-to-Talk Only:** Wake word detection, background listening, `FOREGROUND_SERVICE_MICROPHONE`, and TTS are intentionally deferred to Phases 06 and 07.
- **No Automatic Execution:** Recognized voice transcripts always require manual **Analyze Transcript** and manual **Execute** (plus confirmation for `SHOW_POWER_MENU`).
- **APK Size:** Bundling `vosk-model-small-en-us-0.15` plus multi-ABI native libraries increases the debug APK size to ~99 MB.

---

## 8. Files Created & Modified

**Created:**
- `speech/model/SpeechEngineState.kt`, `SpeechRecognitionResult.kt`, `SpeechRecognitionError.kt`
- `speech/permissions/MicrophonePermissionManager.kt`
- `speech/audio/AudioCaptureConfiguration.kt`, `AudioRecordingState.kt`, `AudioCaptureResult.kt`, `AudioCaptureController.kt`
- `speech/engine/SpeechModelManager.kt`, `SpeechRecognizerSession.kt`, `SpeechRecognitionEngine.kt`, `VoskSpeechRecognitionEngine.kt`
- `speech/integration/SpeechCommandBridge.kt`
- `ui/commands/VoiceTestCard.kt`
- `app/src/main/assets/model-en-us/*` (15 files from official `vosk-model-small-en-us-0.15.zip` + generated `uuid`)
- `app/src/test/java/com/jarvis/assistant/SpeechEngineTest.kt`
- `THIRD_PARTY_NOTICES.md`, `docs/licenses/APACHE-2.0.txt`

**Modified:**
- `gradle/libs.versions.toml` (pinned `voskAndroid = "0.3.75"`, `jna = "5.18.1"`)
- `app/build.gradle.kts` (`versionCode = 5`, `versionName = "1.4.0"`, `@aar` deps)
- `app/src/main/AndroidManifest.xml` (added `android.permission.RECORD_AUDIO` only)
- `app/src/main/res/values/strings.xml`
- `core/common/AppConstants.kt`
- `device/control/ControlResult.kt` (added `ExecutionSource.VOICE_FOREGROUND_TEST`)
- `data/FoundationRepository.kt`
- `di/JarvisAppContainer.kt`
- `JarvisApp.kt`
- `navigation/JarvisNavHost.kt`
- `ui/commands/CommandsUiState.kt`, `CommandsViewModel.kt`, `CommandsScreen.kt`
- `ui/home/HomeUiState.kt`, `HomeViewModel.kt`, `HomeScreen.kt`
- `app/src/test/java/com/jarvis/assistant/JarvisFoundationTest.kt`
- `CHANGELOG.md`, `README.md`, `PHASE_REPORT.md`

---

## 9. Previous Phase Reports

Previous Phase 01–04 summaries and change histories are preserved in `CHANGELOG.md` and `README.md`.

## 10. Next Step

Phase 05 (`1.4.0`, `versionCode = 5`) is complete. **Waiting for explicit user authorization before starting Phase 06.**

# Changelog

All notable changes to **J.A.R.V.I.S** are documented in this file.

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

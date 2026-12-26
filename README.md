# J.A.R.V.I.S — Phase 08 (v1.7.0)

Native, local-first Android AI assistant control console built with **Kotlin**, **Jetpack Compose**, **Material 3**, **AndroidX Room**, **Vosk** offline speech recognition, **openWakeWord/ONNX Runtime**, an explicit user-started microphone Foreground Service, owner-provided greeting playback, and strictly offline English (US) Android TextToSpeech.

---

## Project Identity

- **Application Name:** `J.A.R.V.I.S`
- **Application ID / Package ID:** `com.jarvis.assistant`
- **Resource Namespace:** `com.example`
- **Primary Target Device:** vivo V2507 (Android 16, API 36) / Vivo Y19s Pro compatible
- **Operating Mode:** Local First — zero cloud services, zero Firebase, zero external APIs, zero `INTERNET` permission
- **Version:** `1.7.0` (`versionCode = 8`)

---

## Completed Phases

- **Foundation 1.0:** Dark Stark HUD theme, adaptive launcher icon, bundled local fonts (`Orbitron`, `Space Grotesk`, `JetBrains Mono`), 4 navigable screens, adaptive nav rail, calm standby `HolographicCoreOrb`.
- **Phase 02:** Normalized local Room SQLite database (`commands` + `aliases`), 6 seeded built-in commands (26 unique aliases), full local CRUD UI, and live Home registry stats.
- **Phase 03:** Deterministic offline **Command Intelligence Engine** (`CommandInterpreter`), strict `LOCK_SCREEN` vs `SHOW_POWER_MENU` disambiguation, conservative fuzzy suggestions, dynamic `OPEN_APP` intent extraction, and Text **Command Tester**.
- **Phase 04:** Native **Android Control Engine** with narrow `<queries>` app resolution/launching, privacy-hardened `JarvisAccessibilityService`, mandatory disclosure & consent dialog, non-destructive Room v2 `MIGRATION_1_2` (`execution_logs`), live Activity history, and Settings Device Control panel.
- **Phase 05:** Fully local, foreground-only English **Offline Speech Recognition Engine** powered by Vosk (`0.3.75@aar`) + JNA (`5.18.1@aar`) with bundled `vosk-model-small-en-us-0.15`, native `AudioRecord` 16 kHz mono PCM16 capture, runtime `RECORD_AUDIO` rationale flow, `VoiceTestCard`, and `SpeechCommandBridge`.
- **Phase 06:** **Wake Word Detection Engine** backed by `openwakeword-android:0.1.0` + `onnxruntime-android:1.17.1`, verified custom `app/src/main/assets/wakeword/jarvis.onnx` (`415,224` bytes, SHA-256 `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`), reference-aligned streaming `WakeWordPipelineProcessor`, actual OS audio source reporting, and Observation-Only diagnostics.
- **Phase 07 (`1.6.0`, Build `7`):** Explicit user-started non-exported **Background Assistant Foreground Service** (`JarvisBackgroundAssistantService`, `foregroundServiceType="microphone"`, `START_NOT_STICKY`, persistent notification `"J.A.R.V.I.S ACTIVE"`, single-use expiring `CONFIRM` / `CANCEL` for `SHOW_POWER_MENU`), strict exclusive wake-to-Vosk microphone handoff, one-shot background Vosk command capture, `ExecutionSource.VOICE_BACKGROUND`, opt-in timed `PARTIAL_WAKE_LOCK` screen-off support (default `false`), critical battery pause, and Vivo Funtouch OS guide.
- **Phase 08 (`1.7.0`, Build `8`):** **Voice Response & Audio Experience** (`com.jarvis.assistant.speech.response/`) with `GreetingAudioManager` playing the unmodified owner-provided `app/src/main/assets/audio/welcome_sir.wav` (`1,072,822` bytes, SHA-256 `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6`, 44.1 kHz stereo 16-bit PCM WAV, `6.08 s`), strictly offline English (US) Android `TextToSpeech` (`isNetworkConnectionRequired == false`), priority output coordinator with transient audio focus & ducking, full Wake → Greeting → Vosk → Execute → TTS → Standby pipeline, Settings **Voice & Audio** panel + **Voice Response Test Console**, narrow `TTS_SERVICE` manifest `<queries>` entry (zero new permissions), and **`150/150`** passing unit/Robolectric tests.

See `PHASE_REPORT.md`, `CHANGELOG.md`, `THIRD_PARTY_NOTICES.md`, and `app/src/main/assets/audio/README.md` for full architecture, licensing, and pending hardware validation details.

---

## Pending Physical Validation

- **Hardware Validation:** vivo V2507 (Android 16, API 36) **TESTS A–J** (including real `MediaPlayer` acoustic playback of `welcome_sir.wav`) remain pending owner execution.
- **Phase 09:** Deferred until explicitly authorized.

Zero `INTERNET`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `SYSTEM_ALERT_WINDOW`, `QUERY_ALL_PACKAGES`, `MEDIA_CONTENT_CONTROL`, or Device Admin permissions are declared.

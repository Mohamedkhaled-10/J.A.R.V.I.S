# Third-Party Notices

J.A.R.V.I.S (`com.jarvis.assistant`) bundles and depends on the following verified open-source software and speech model components for Phase 05 offline English speech recognition.

All licensing details below were inspected directly from official Maven Central POM metadata, upstream repositories, and the official Alpha Cephei model catalog on **2026-12-25**.

---

## 1. Vosk Android Library

- **Coordinates:** `com.alphacephei:vosk-android:0.3.75@aar`
- **Publisher:** Alpha Cephei Inc (`contact@alphacephei.com`)
- **Repository / Source:** `https://github.com/alphacep/vosk-api/`
- **Download Source:** Maven Central (`https://repo1.maven.org/maven2/com/alphacephei/vosk-android/0.3.75/`)
- **License (from POM):** **Apache License, Version 2.0** (`https://www.apache.org/licenses/LICENSE-2.0.txt`)
- **Native Components:** Bundled inside `vosk-android-0.3.75.aar` (`libvosk.so` compiled from Vosk API / Kaldi / OpenFST / OpenBLAS — upstream `vosk-api` `COPYING` is Apache License 2.0).

---

## 2. Java Native Access (JNA)

- **Coordinates:** `net.java.dev.jna:jna:5.18.1@aar`
- **Source:** `https://github.com/java-native-access/jna`
- **Download Source:** Maven Central (`https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.18.1/`)
- **License (from POM):** Dual-licensed under **LGPL-2.1-or-later** OR **Apache License, Version 2.0** ("You can freely decide which license you want to apply to the project.")
- **Elected License:** **Apache License, Version 2.0** (`https://www.apache.org/licenses/LICENSE-2.0.txt`)
- **Native Components:** Bundled inside `jna-5.18.1.aar` (`libjnidispatch.so` per Android ABI).

---

## 3. Official Vosk English US Speech Model

- **Identifier:** `vosk-model-small-en-us-0.15`
- **Origin / Official Archive:** `https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip`
- **Catalog Page:** `https://alphacephei.com/vosk/models`
- **Copyright (from bundled `README`):** `Copyright 2020 Alpha Cephei Inc`
- **License (from official catalog):** **Apache License, Version 2.0** (`https://www.apache.org/licenses/LICENSE-2.0.txt`)
- **Archive Size:** `41,205,931` bytes (~39.3 MiB)
- **Archive SHA-256:** `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498`
- **Uncompressed Bundled Asset Path:** `app/src/main/assets/model-en-us/` (`70,899,643` bytes, ~68 MB including generated `uuid` file for Vosk `StorageService` verification)
- **Bundled Model Benchmarks (per `README`):** `9.85` WER (LibriSpeech test-clean), `10.38` WER (TED-LIUM)

---

## 4. Phase 06 Wake Word Engine Dependencies & Bundled Custom Model

- **openWakeWord Android Wrapper:** `com.github.msnilsen:openwakeword-android:0.1.0` (JitPack `https://jitpack.io`)
  - **License (from POM):** **Apache License, Version 2.0** (`https://www.apache.org/licenses/LICENSE-2.0.txt`)
  - **Bundled Preprocessing Models Inside AAR:** `assets/openwakeword/melspectrogram.onnx` (`1,087,958` bytes) and `assets/openwakeword/embedding_model.onnx` (`1,326,578` bytes).
  - **Unused Built-In Classifiers Inside AAR (Never Referenced or Substituted):** `alexa_v0.1.onnx`, `hey_jarvis_v0.1.onnx`, `hey_mycroft_v0.1.onnx`.
- **ONNX Runtime Android:** `com.microsoft.onnxruntime:onnxruntime-android:1.17.1` (Maven Central)
  - **License (from POM):** **MIT License** (`https://opensource.org/licenses/MIT`)
- **Custom Jarvis Wake Word Model (Bundled at `app/src/main/assets/wakeword/jarvis.onnx`):**
  - **Original Filename:** `Jarvis_20260313_215039.onnx` (reconstructed byte-for-byte from owner-provided Base64 upload; temporary Base64 file deleted)
  - **Exact Size:** `415,224` bytes
  - **SHA-256:** `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`
  - **Library Source:** `https://openwakeword.com/library/422`
  - **License Restriction:** **Personal and non-commercial use by default** (per the openWakeWord library listing). Verify license terms before redistribution or commercial release.

---

## 5. Existing AndroidX / Kotlin / Bundled Font Components

- AndroidX Core, Activity Compose, Lifecycle, Navigation Compose, Room SQLite, Material 3, Jetpack Compose BOM, Kotlin Coroutines — **Apache License, Version 2.0**.
- Bundled local typography assets (`Orbitron`, `Space Grotesk`, `JetBrains Mono`) — Google Fonts / SIL Open Font License 1.1 (preserved from Foundation 1.0).
- **Phase 07 (`1.6.0`, Build `7`):** Adds **zero** new third-party libraries or external models; reuses existing AndroidX `ServiceCompat`, `NotificationCompat`, Vosk, openWakeWord, ONNX Runtime, and custom `jarvis.onnx`.
- **Phase 08 (`1.7.0`, Build `8`):** Adds **zero** new third-party libraries or external speech models; uses native Android SDK `android.speech.tts.TextToSpeech` (offline voices only), `android.media.MediaPlayer`, and `android.media.AudioManager`. Owner-provided greeting clip is bundled unmodified at `app/src/main/assets/audio/welcome_sir.wav` (`1,072,822` bytes, SHA-256 `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6`).

---

## Apache License, Version 2.0

A copy of the Apache License, Version 2.0 applies to Apache-licensed components above and is available at `https://www.apache.org/licenses/LICENSE-2.0.txt`.

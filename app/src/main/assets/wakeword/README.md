# Custom Wake Word Model Directory (`app/src/main/assets/wakeword/`)

The custom **Jarvis** wake word ONNX model (`jarvis.onnx`) is reconstructed byte-for-byte from the project owner's Base64 upload and bundled in this directory.

## Bundled Model Details

- **Filename:** `jarvis.onnx` (original downloaded filename: `Jarvis_20260313_215039.onnx`)
- **Source library page:** <https://openwakeword.com/library/422>
- **Exact byte count:** `415224` bytes
- **SHA-256:** `C2734F180D81832D8F217184706B64CE469A243F11BB5F49DF94FA82AB9DB3D4`
- **ONNX metadata:** IR version `7`, producer `pytorch 2.4.1`, opset `ai.onnx:13`
- **Input tensor:** `onnx::Flatten_0` — `FLOAT [1, 16, 96]`
- **Output tensor:** `39` — `FLOAT [1, 1]`
- **License note:** **Personal and non-commercial use by default** (verify library terms before any redistribution or commercial release).

Do **not** replace this file with a placeholder or any built-in openWakeWord classifier (`hey_jarvis_v0.1.onnx`, `alexa_v0.1.onnx`, or `hey_mycroft_v0.1.onnx`).

## Preprocessing Assets

Required openWakeWord preprocessing models (`melspectrogram.onnx` and `embedding_model.onnx`) are already provided inside the pinned `com.github.msnilsen:openwakeword-android:0.1.0` AAR dependency and do **not** need to be copied here.

## Current Status

- `jarvis.onnx` is bundled in the APK (`assets/wakeword/jarvis.onnx`, verified exact byte count and SHA-256).
- Static compatibility with `openwakeword-android:0.1.0` (`[1, 16, 96]` float32 input -> `[1, 1]` float32 output) is verified.
- Live Android `OrtSession` initialization and acoustic wake word detection still require verification on a physical device (Vivo Y19s Pro).
- App version remains `1.4.0` (Build `5`) pending on-device runtime and acoustic validation (Phase 06 target: `1.5.0`, Build `6`).

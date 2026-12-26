# Greeting Audio Asset (`welcome_sir.wav`)

The original owner-provided J.A.R.V.I.S greeting audio clip is now installed in this directory:

- **Asset Path:** `app/src/main/assets/audio/welcome_sir.wav`
- **Uploaded Source:** `public/assets/aistudio/welcome_sir_d6ed072c.wav`
- **Detected Format:** RIFF/WAVE, PCM (`audioFormat = 1`), 16-bit, 44,100 Hz, Stereo (`2` channels), trailing `id3 ` chunk (`34` bytes)
- **Exact Duration:** `6,081 ms` (`6.08 s`)
- **Exact Byte Size:** `1,072,822` bytes
- **SHA-256:** `D6ED072CFB0E98FE1FE12410AF24DAB8D39AA7EF158BFE14EEAA0ED90A20BEE6`

## Integrity Rules
- The file was copied byte-for-byte with zero re-encoding, compression, trimming, normalization, pitch shift, or speed change.
- `GreetingAudioManager` copies the original asset bytes into app-private cache only for Android `MediaPlayer` playback and never substitutes TTS for `"Welcome, sir."`.
- TTS speech rate and pitch controls do **not** apply to this clip.

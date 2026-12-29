# Cadence

Standalone, on-device Android ebook-to-audiobook app (`tech.thorley.cadence`) built with Kotlin and Jetpack Compose. Import **EPUB**, **HTML**, or **TXT** ebooks directly on your phone, split them into chapters with lossless text chunking, render audio via a pluggable generative TTS backend, play them back with chapter navigation and saved position, and export a single chaptered **M4B** audiobook.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/01-library-import.png" alt="Library and Import" width="220"/><br/><sub>Library &amp; Import</sub></td>
    <td align="center"><img src="docs/screenshots/02-chapters-estimate.png" alt="Chapters and Cost Estimate" width="220"/><br/><sub>Chapters &amp; Cost Estimate</sub></td>
    <td align="center"><img src="docs/screenshots/03-now-playing.png" alt="Now Playing" width="220"/><br/><sub>Now Playing</sub></td>
    <td align="center"><img src="docs/screenshots/04-settings-provider.png" alt="Provider Settings" width="220"/><br/><sub>Settings &amp; Voice Preview</sub></td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/05-fold7-unfolded.png" alt="Galaxy Z Fold7 Unfolded Two-Pane Layout" width="520"/><br/>
  <sub>Adaptive two-pane layout (Galaxy Z Fold7 unfolded)</sub>
</p>

## Features

- **On-device ebook ingestion:** Parses EPUB (spine/TOC + embedded cover art), HTML (including full WHATWG HTML5 entity decoding and spoken-safe `<sup>`/`<sub>` handling), and plain TXT into chapters with lossless chunking.
- **Pluggable TTS providers:**
  - **Google Gemini TTS** (`gemini-3.8-flash-lite-tts`, `gemini-3.8-flash-tts`, `gemini-2.5-flash-preview-tts`) via your own Google AI Studio API key.
  - **Gemini Flex (0.5×) mode:** Toggle **Batch / Flex (0.5×)** per book or as a default in Settings to send `"serviceTier": "flex"` on `models.generateContent` for half-price paid-tier synthesis (with a 15-minute read timeout); Standard mode omits `serviceTier`.
  - **Self-hosted LAN (OpenAI-compatible):** Point at a local Kokoro, Piper, or other OpenAI-compatible TTS server (`/v1/audio/speech`), with optional bearer token (stored encrypted) and live voice-list discovery from `/v1/audio/voices`. WAV responses are encoded to compact M4B chunks immediately.
  - **On-device open-weight Kokoro-82M:** Runs Kokoro-82M int8 multi-lang locally via sherpa-onnx (all voice phonemization/model inference on-device, 54 voices, zero cloud/API calls). Download the ~132 MB model once in Settings; after that rendering is fully offline. Includes safe archive extraction with pinned size + SHA-256 verification.
  - **Mock / Dry-Run backend:** Deterministic local tone synthesis so you can test the full import -> render -> play -> M4B export pipeline at zero API cost.
- **Voice preview with local cache:** Tap **Preview voice** beside the voice selector in Settings to audition a 1-sentence sample (always Standard mode for low latency); previews are cached locally by `(provider, model, voice)` so re-listening is free.
- **Resumable background rendering:** Powered by Android **WorkManager** so per-chapter or full-book renders survive app switches and resume cleanly chunk-by-chunk without re-paying for completed chunks.
- **Compact M4B chunk storage:** Each synthesized chunk is immediately encoded to a small AAC/M4B segment (no persistent WAVs); completed chapters are stream-copy remuxed into chapter M4Bs, and once all chapters finish the chapter M4Bs are stream-copy assembled into a single chaptered `book.m4b`. Legacy chapter WAVs migrate automatically. WorkManager resume/force semantics are preserved at the chunk level.
- **Chaptered M4B export:** Stream-copy assembly with embedded Nero chapter markers (`udta/chpl`), iTunes metadata + cover art (`udta/meta/ilst`), and `moov`-before-`mdat` faststart — no bundled `ffmpeg` binary required.
- **On-device playback:** Built on **AndroidX Media3 ExoPlayer** with chapter skipping, ±15s/30s seek, playback speed (`0.75×`–`2.0×`), and persisted per-book playback position. Playback runs in a `MediaSessionService` with a media notification, lock-screen controls, Bluetooth AVRCP play/pause/next/previous, audio focus handling, and an ExoPlayer local wake mode so background playback survives screen-off/Doze.
- **Adaptive foldable & phone UI:** Clean portrait phone layout plus a two-pane unfolded layout tuned for Samsung Galaxy Z Fold7.
- **Fail-closed API key storage:** API keys are stored in Android Keystore–backed `EncryptedSharedPreferences` and never fall back to plaintext preferences.

## Requirements

- **JDK 17**
- **Android SDK** (`compileSdk = 35`, `targetSdk = 35`, `minSdk = 26`, Build-Tools `35.0.0`)
- `adb` (Android Platform-Tools) for direct USB/wireless install

## Quick Start

### 1. Build the debug APK

```bash
./gradlew :app:assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`.

### 2. Install on an Android device

Recommended — install directly over USB or Wireless Debugging via `adb`:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> **Note on sideloading:** Installing an unsigned/debug APK directly from a file manager on newer Android / One UI builds can trigger an unverified-developer sideload prompt or delay. Installing via `adb install -r` bypasses that flow cleanly for local development builds.

### 3. Run unit tests

```bash
./gradlew :app:testDebugUnitTest
```

Runs the JVM test suite (EPUB/HTML/TXT parsers, chunker, cost estimator, `MockWebServer` tests for Gemini Standard vs Flex payloads and LAN `/v1/audio/speech` + voice discovery, voice preview caching, `BookRenderer` M4B chunk pipeline, legacy WAV migration, and `M4bChapterWriter` container verification).

### 4. Lint, build, and instrumented tests

```bash
./gradlew :app:lintDebug :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest   # requires a device/emulator
```

GitHub Actions (`/.github/workflows/ci.yml`) runs JVM unit tests, debug build + lint, and API 35 emulator instrumentation tests (including the real `MediaCodec`/`MediaMuxer` M4B pipeline) on pushes to `main`, pull requests, and manual dispatch.

### LAN TTS server example

For Kokoro-FastAPI (or any OpenAI-compatible server exposing `/v1/audio/speech` and `/v1/audio/voices`):

```text
Base URL: http://192.168.1.20:8880/v1
Model:    kokoro
Voice:    af_heart   (or Tap "Test & fetch voices" to load the server's list)
```

The LAN server must return WAV audio (`response_format=wav`). The app requests WAV chunks and encodes them to M4B internally.

## Phase 2 Roadmap

The `TtsProvider` registry is structured for additional backends without changing the ingestion, rendering, or playback pipeline:

- ~~**Self-hosted LAN OpenAI-compatible TTS**~~ — implemented (custom base URL, optional encrypted bearer token, live voice-list discovery)
- ~~**On-device open-weight TTS (Kokoro-82M)**~~ — implemented (offline sherpa-onnx runtime, 54 voices, in-app one-time model download, no cloud API calls)
- **Additional BYOK cloud TTS providers** (e.g. OpenAI TTS, xAI Grok TTS, or other user-supplied API-key backends)

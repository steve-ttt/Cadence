# Plan: Phase 2 self-hosted LAN TTS render pipeline

Goal: turn the "Self-hosted LAN (OpenAI-compatible)" card in Settings into a working provider that synthesizes audio chunks through a local Kokoro, Piper, or other OpenAI-compatible `/v1/audio/speech` server, using the existing resumable WorkManager + chunk-cache render pipeline. The provider still returns WAV bytes per chunk; the M4B storage plan (`docs/plans/m4b-chunk-storage.md`) handles immediate encoding so persistent WAVs are not kept.

## Existing seams

- `TtsProvider` defines `synthesize(text, model, voice, useFlex): ByteArray` and provider metadata (`models`, `voices`, `descriptor()`).
- `TtsProviderRegistry.default()` registers active providers and appends `Phase2Providers` descriptors; the LAN descriptor already exists with `comingSoon = true`.
- `SettingsStore` persists provider/model/voice/batch defaults and has a fail-closed encrypted `SecureKeyVault` for secrets.
- `AppViewModel.enqueueRender` -> `RenderBookWorker` -> `BookRenderer` chunks text, synthesizes missing chunk WAVs atomically, concatenates them per chapter, and resumes from cached chunks. LAN synthesis can plug in here with no pipeline rewrite.
- `SettingsScreen` renders active providers with model/voice controls and shows `comingSoon` cards separately.

## Design decisions

- **Protocol:** OpenAI-compatible `POST {baseUrl}/audio/speech` with JSON:
  ```json
  {"model": "...", "input": "chunk text", "voice": "...", "response_format": "wav"}
  ```
  Optional `Authorization: Bearer <token>`. Request WAV explicitly; validate the response is a readable RIFF/WAVE file before returning it.
- **Config:** user supplies base URL (e.g. `http://192.168.1.20:8880/v1` or host root, normalized), optional bearer token, model id, and voice id. Token stays in `EncryptedSharedPreferences` via `SecureKeyVault`; non-secret config goes in `SharedPreferences`.
- **Voice discovery:** the provider pulls a live list of voices from the configured server instead of hardcoding LAN voices. Use `GET {baseUrl}/audio/voices` as the primary OpenAI-compatible/Kokoro-FastAPI endpoint (also tolerate `GET /v1/audio/voices` and common response shapes: a JSON string array, `{ "voices": [...] }`, or objects with `id`/`name` fields). Some servers don't implement a voices endpoint (e.g. official OpenAI TTS has a fixed voice set); on 404/unsupported, fall back to a bundled default list plus a manual voice-id text field. Cache the last fetched list locally, expose a **Refresh voices** action, and keep the selected voice if it still exists or reset to the first available voice if not.
- **Cleartext LAN HTTP:** Android blocks cleartext by default. Allow HTTP only for explicit user-configured local URLs (documented tradeoff / network security config), while keeping HTTPS for all other traffic; validate and warn if a non-local `http://` URL is entered.
- **WAV contract:** all chunks for a book must share the same sample rate/channels/bits because `WavAudio.concatWavFiles` requires format consistency. Reject non-WAV or malformed responses with a clear `TtsException`; validate headers via `WavAudio.parseHeader` (and report actual format in errors).
- **Failure behavior:** map unreachable host/timeout/auth/404/bad-audio errors to actionable messages; transient network failures should retry per chunk with bounded backoff while preserving already-cached chunks. `useFlex` is ignored by this provider.

## Implementation steps

1. **Configuration + persistence**
   - Add `LanTtsConfig(baseUrl, token, model, voice, timeoutSeconds)` and store/load it in `SettingsStore`/`AppSettings`.
   - Store the optional token through the existing `SecureKeyVault` (no plaintext fallback); add save/clear methods analogous to the Gemini key.
   - Add URL normalization and validation helpers (trim trailing slash; append `/v1/audio/speech` or accept base already ending in `/v1`; reject blank/malformed URLs).

2. **`OpenAiCompatibleLanTtsProvider : TtsProvider`**
   - ID `lan-openai-compat`; constructor accepts config lambdas/provider and an injectable `OkHttpClient` (for `MockWebServer` tests).
   - Implement `synthesize` with a short-lived/configured OkHttp client: connect/read/write timeouts, JSON body, optional bearer header, `Accept: audio/wav`.
   - Handle HTTP errors (include parsed `error.message` when present, otherwise truncated body) and network exceptions as `TtsException`.
   - Validate returned bytes: non-empty, RIFF/WAVE header, PCM data size > 0; optionally normalize PCM payloads using existing `WavAudio.pcmToWav` if a server returns raw PCM with a declared format; fail clearly if a server returns MP3/unsupported format.
   - Implement `suspend fun fetchVoices(baseUrl, token): List<VoiceInfo>` that calls `GET {baseUrl}/audio/voices`, parses the common response shapes above, deduplicates and sorts voices, and returns a typed error so the UI can distinguish "server unreachable" from "voices endpoint unsupported". Cache fetched voices in the provider/settings and expose them through the registry/UI; keep sensible defaults and a manual voice-id entry as fallback.
   - Also fetch `/v1/models` opportunistically if available, but manual model entry must work.
   - Register the provider as active in `TtsProviderRegistry.default()` (remove the LAN entry from `Phase2Providers.comingSoon`; keep the other two Phase 2 placeholders).

3. **Settings UI**
   - When LAN provider is selected, show fields for Base URL, Model, optional Bearer token (password field), and Save controls.
   - Replace the static Voice chip row for LAN with a **server-populated voice selector**: load voices on selection/Save and provide a **Refresh voices** button (with loading/error states). Display fetched voices as chips/dropdown; if discovery is unsupported, show the bundled fallback list and a manual voice-id field. Show a status line like `12 voices from http://…` or the discovery error, without blocking rendering.
   - Add a **Test connection** action that pings the configured endpoint (or synthesizes a tiny sample) and reports status without blocking the UI; add a **Preview voice** path using the existing preview cache but keyed so LAN config changes invalidate/avoid stale samples.
   - Remove the "Coming soon" badge for LAN only; keep On-device Kokoro and BYOK cloud cards as coming soon.
   - Wire `AppViewModel` methods for saving LAN config and refreshing settings; keep `updateProvider` setting a default model/voice for LAN without overwriting user edits.

4. **Render pipeline integration**
   - `RenderBookWorker` already resolves `providerId` from `app.registry` and passes model/voice/useFlex to `BookRenderer`; ensure LAN config is read at render time so settings changes apply to new jobs.
   - Add bounded retry for transient LAN errors (for example 429/5xx/IOException) inside the provider or renderer; atomic chunk writes already mean a resumed job skips completed chunks. Ensure final failure reports the underlying cause to the UI.
   - Optionally add concurrency/throttling for LAN requests (start sequential; increase only if server supports it) and keep chapter WAV concatenation/streaming unchanged.
   - Make sure M4B encoding/playback/export work once LAN chunk WAVs are produced at whatever valid sample rate the LAN server emits (the AAC pipeline accepts the WAV format returned by the provider; sample-rate/channel consistency is enforced during concat/encode).

5. **Tests**
   - `MockWebServer` unit tests: request path `/v1/audio/speech`, JSON fields (`model`, `input`, `voice`, `response_format=wav`), Bearer header present only when token set, base URL normalization, successful WAV return, malformed/non-WAV body rejection, HTTP 401/404/500 error messages, missing base URL error.
   - Voice-discovery tests: `/v1/audio/voices` array and `{voices:[…]}` / object shapes, auth header forwarding, 404 fallback to defaults/manual entry, unreachable server error, refresh replaces stale list, selected voice preserved when still present.
   - End-to-end renderer test using `BookRenderer` + mock LAN server: multi-chunk chapter creates valid concatenated WAV; interrupted render resumes without re-requesting cached chunks; format mismatch surfaces a clear error.
   - Settings/persistence tests with fake vault: token is encrypted path only, blank token clears it, fail-closed vault prevents plaintext save.
   - Update `TtsAndPreviewTest.registryExposesActiveAndComingSoonProviders` expectations (LAN is now active, two coming-soon slots remain).
   - Instrumentation test: select LAN provider in Settings, fields are visible, voice refresh populates the selector, save/test status updates.

6. **Docs and CI**
   - Update README with LAN provider setup (example endpoints for Kokoro-FastAPI/Piper-compatible servers), WAV requirement, and cleartext HTTP warning.
   - CI already runs JVM unit tests and API 35 instrumentation tests; add any new tests to those jobs and verify the workflow stays green.

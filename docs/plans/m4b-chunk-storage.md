# Plan: Replace persistent WAV cache with chunk/chapter M4B storage

## Current state

There is no enforced 3 GB cache limit in code. `BookStorage` keeps a full uncompressed `chapter-NNN.wav` per rendered chapter indefinitely (`totalWavBytes()` only reports the sum, which is what shows as ~3070 MB in Settings). `BookRenderer` temporarily caches per-chunk WAVs for resumability, concatenates them into a chapter WAV, then deletes the WAV chunk cache. `AndroidM4bExporter` later re-encodes those chapter WAVs to AAC only when the user exports/shares an M4B.

WAV is roughly 2.9 MB/minute at 24 kHz mono 16-bit, so a few audiobooks fill gigabytes; AAC/M4B at 64 kbps is roughly 0.48 MB/minute (~6× smaller).

## Target pipeline

Storage per book:

```
books/<bookId>/
  audio/
    chapter-001.m4b       <- canonical per-chapter audio (AAC-LC, compact)
    chapter-002.m4b
    book.m4b              <- assembled full-book M4B with chpl chapter marks
  chunks/
    ch_001/
      chunk_000.m4b       <- per-chunk AAC segment for resume (small)
  book.json
  manifest.json
  progress.json
  cover.*
```

A temporary `chunk_*.wav` may exist only during the seconds between receiving TTS audio and encoding that chunk; it is deleted immediately after the chunk M4B is committed.

### Stage 1 — TTS chunk → chunk M4B (immediately)

1. `TtsProvider.synthesize()` still returns WAV bytes (provider contract unchanged; Gemini/Mock/LAN all return WAV). The LAN plan's WAV validation remains as-is.
2. As soon as a chunk WAV is received, encode its PCM to AAC-LC with `MediaCodec` and mux to an atomic per-chunk M4B/MP4 segment (`chunk_000.m4b`) at a configurable speech bitrate (start at 64 kbps, same as current exporter). Write to `.tmp` then atomically move; delete the WAV bytes/temp file immediately afterward.
3. Chunk cache now holds compact M4B segments instead of WAVs, preserving resume/force behaviour: a rerun validates the existing chunk M4B and only synthesizes missing/invalid chunks.

### Stage 2 — Chunk M4Bs → chapter M4B

1. Once all chunks in a chapter are rendered, combine the chunk AAC segments into `audio/chapter-NNN.m4b` using **stream copy** (MediaExtractor → MediaMuxer or equivalent MP4 remux), not raw byte concatenation and not re-encoding.
2. Normalize timestamps to one continuous timeline and handle AAC encoder priming/edit lists so chunk boundaries are gapless (trim priming samples or preserve edit lists; test with silence/word boundaries to avoid clicks).
3. Write metadata (title/author/book cover as appropriate), atomically move into place, update manifest with duration and `.m4b` file name, then delete the chapter's chunk segment directory.
4. Playback uses the chapter `.m4b` files directly with Media3 ExoPlayer (AAC-in-MP4 is natively supported); duration comes from manifest (stored from encoded sample count / container inspection) instead of `WavAudio.parseHeader`.

### Stage 3 — Chapter M4Bs → full-book M4B

1. When all chapters in the manifest are rendered (whether via Render All or the final single-chapter render), automatically assemble `audio/book.m4b` by stream-copying AAC samples from chapter M4Bs onto one continuous timeline and writing `udta/chpl` chapter markers + iTunes metadata + cover art using the existing `M4bChapterWriter`/faststart layout.
2. This replaces re-encoding in `AndroidM4bExporter`: export/share becomes a fast file copy/use of `book.m4b` rather than a full AAC re-encode. Keep assemble-on-demand fallback if the file was cleared.
3. Keep per-chapter M4Bs as the canonical playback source for the existing playlist/progress model; storage is still compact. If space is later prioritized over instant chapter playback, the assembled book M4B can be played as one item with chapter offsets and per-chapter files deleted—document this as a follow-up decision.
4. Respect existing `chpl` limit (255 chapters in `M4bChapterWriter`): define behavior for longer books (e.g., still produce MP4 with metadata or split/alternate chapter atom) rather than failing assembly unexpectedly.

## Code changes / seams

- **`audio/AacM4bEncoder`**: extract streaming MediaCodec + MediaMuxer encode logic from `AndroidM4bExporter` into a reusable component that accepts PCM/WAV stream and writes an M4B/MP4 file. Expose an interface/fake for JVM tests.
- **`audio/M4bConcatenator`** (Android): stream-copy remux of N M4B/MP4 inputs into one output with continuous PTS, optional chapter marks/metadata; used for chunk→chapter and chapter→book.
- **`render/BookRenderer`**: replace chunk WAV cache and `WavAudio.concatWavFiles` commit with chunk-M4B caching, chapter M4B assembly, and book M4B assembly trigger; keep chunk-level atomicity/resume and force semantics. Update chunk validation from `WavAudio.parseHeader` to a container/sample validation helper.
- **`data/BookStorage`**: add manifest schema/version and support `.m4b` chapter files; keep duration in manifest; rename audio helpers; update `rebuildManifest` to inspect M4B; replace `clearRenderedWavs`/`totalWavBytes` with rendered-audio clearing/size accounting (including book M4B + chunk segments).
- **`packaging/AndroidM4bExporter`**: reuse assembled `book.m4b` or remux chapter M4Bs; keep WAV→AAC path only for legacy migration.
- **Legacy migration**: on upgrade, migrate existing `chapter-*.wav` books in a WorkManager one-off migration (transcode each WAV to chapter M4B, verify, update manifest, delete WAV) or lazily on first play/export. Keep WAV fallback until conversion succeeds; show migration status. Existing `chapter-NNN.wav` files must not be deleted without a verified M4B replacement.
- **Settings UI**: replace "Cached chapter WAVs" with rendered audio / M4B storage showing chapter + book M4B + chunk-segment sizes and Clear action semantics (re-render required, exports unaffected); update copy explaining no persistent chapter WAVs.

## Testing / verification

- JVM unit tests: storage/manifest schema migration and audio size accounting; renderer state machine with a fake encoder (chunk resume, force, failure keeps chunk segments, cleanup after chapter/book assembly); existing M4B box writer tests.
- Android instrumented tests (CI API 35 emulator, real MediaCodec/AAC): chunk WAV → chunk M4B → chapter M4B → book M4B with duration/chapter markers verified; chunk boundaries gapless; legacy WAV migration; atomic failure cases.
- Long-book/space test: confirm rendered WAVs do not persist after chunks/chapters/books, and full-book assembly is stream-copy (no second lossy encode).
- Verify ExoPlayer plays chapter M4Bs on device including lock-screen/background session, and export/share produces the assembled M4B.

## Risks / notes

- AAC encoder availability/quirks vary by device; handle `MediaCodec` failures with actionable errors and keep chunk cache intact for retry.
- Per-chunk AAC encoding introduces priming delay at boundaries; stripping/handling priming and proper timestamps is required for seamless concatenation. If gapless handling proves unreliable, fallback option is to encode a whole chapter in one continuous encoder session while keeping ephemeral WAV chunks only for in-flight resume; keep this as a documented fallback rather than silently accepting clicks.
- Stream-copy remux keeps lossy quality identical to a single AAC encode; do not re-encode chapter M4Bs when assembling the book.
- Encoding adds CPU time inside the existing foreground render worker; chunk-level progress/atomic writes keep WorkManager resumability unchanged.

# Plan: Background media controls (notification, lock screen, Bluetooth)

## Root cause

The app currently has two disconnected players:

- `player/AudiobookPlaybackService.kt` is a valid `MediaSessionService` with its own `ExoPlayer` and `MediaSession`, and is declared in `AndroidManifest.xml`. Nothing in the app ever starts it, binds to it, or sends it media.
- `player/PlayerController.kt` creates a separate plain `ExoPlayer` owned by `AppViewModel`. The UI talks directly to this player. Because it is not attached to a `MediaSession` and does not run in the foreground service, Android has no session to surface in the notification shade / lock screen and no target for Bluetooth AVRCP play/pause/skip commands.

There is also no `MediaSession` metadata/artwork setup and no runtime `POST_NOTIFICATIONS` request for Android 13+.

This also explains the ~30-minute background pause: without a media foreground service (and without a playback wake lock), once the screen is off Android's app freezer / Doze can suspend or kill the UI-owned process even when Battery Saver is off. Battery Saver and per-app battery optimization / OEM sleeping-app restrictions are separate mechanisms on Samsung One UI.

## Target architecture

One player, owned by `AudiobookPlaybackService`; the UI and system controls both talk to it through its `MediaSession`.

```
Compose UI / AppViewModel
        |
  MediaController (Media3)  <-- Bluetooth / lock screen / notification
        |
  MediaSession (owned by AudiobookPlaybackService)
        |
  ExoPlayer (playlist of rendered chapter audio: WAV today, M4B after the storage plan)
```

## Implementation steps

1. **Make `AudiobookPlaybackService` the single playback owner**
   - Keep its `ExoPlayer` + `MediaSession` construction, and configure `MediaSession.Callback` if custom commands (for example ±15s/30s skip buttons) are desired in the notification.
   - Expose a `DefaultMediaNotificationProvider` with a proper small icon (`ic_notification`) and notification channel (`cadence_playback`, low importance). The provider will render Media3's standard prev / play-pause / next controls and the current chapter/book metadata.
   - Keep `setAudioAttributes(..., handleAudioFocus = true)` and `setHandleAudioBecomingNoisy(true)` on the service's player.
   - Ensure manifest has the existing `mediaPlayback` foreground service type and `FOREGROUND_SERVICE_MEDIA_PLAYBACK` permission (already present).
   - Fix the ~30-minute screen-off pause:
     - Because playback must run in a `mediaPlayback` foreground service (Media3 `MediaSessionService` does this automatically while playing), the process stays alive with the screen locked; this is the primary fix (battery optimization being off does not protect a non-foreground UI process from the app freezer/Doze).
     - Enable ExoPlayer's local wake mode (`C.WAKE_MODE_LOCAL` via `setWakeMode`/the Media3 1.5.1 builder API) so the CPU keeps decoding local chapter files with the screen off; verify it doesn't conflict with audio focus/noisy handling.
     - Keep the service alive when the task is swiped away (`onTaskRemoved`) and don't stop the session/foreground service during active playback.
     - Media playback foreground services are exempt from the short foreground-service timeout that applies to dataSync, so no timeout workaround is needed.
     - Add a long-duration verification test (at least 60 minutes with screen locked, Bluetooth connected, Battery Saver off), checking `adb shell dumpsys activity services` shows the service foreground and `dumpsys power` shows the wake lock held while playing.
     - Optional OEM guidance in Settings: link to the system battery optimization / "Never sleeping apps" screen (do not require the broad `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission). If OEM kill persists, the session should be resumable after process restart via persisted progress.

2. **Replace the direct ExoPlayer in `PlayerController` with a `MediaController` client**
   - Connect with `MediaController.Builder(context, SessionToken(context, ComponentName(context, AudiobookPlaybackService::class.java))).buildAsync()`.
   - Bridge `MediaController.Listener` (`onIsPlayingChanged`, `onMediaItemTransition`, `onPlaybackStateChanged`, `onPlayerError`, playback parameters) into the existing `StateFlow<PlayerUiState>`.
   - Route all UI actions through the controller: `setMediaItems`/`prepare`/`play` for `playBook`, `play`/`pause` for `togglePlayPause`, `seekTo`, `seekToNextMediaItem`/`seekToPreviousMediaItem`, `setPlaybackParameters`, and chapter selection.
   - Keep `playPreviewClip` on a separate private preview player (or explicitly pause the main session while previewing) so voice previews don't pollute the audiobook queue.
   - Handle async connection state: queue the first `playBook` request until the controller is connected, surface connection errors via `statusMessage`, and release only the `MediaController` (not the service/player) in `AppViewModel.onCleared()`.

3. **Add metadata and artwork**
   - Build `MediaItem` entries with `MediaMetadata` title = chapter title, album = book title, artist = author, and artwork URI/data from the book cover so the notification and lock screen show real artwork.
   - Keep `mediaId = "$bookId:$chapterIndex"` so state restoration and progress persistence can map back to the book/chapter.
   - Move playback-progress persistence into the service listener (using `CadenceApp.storage`) so pausing/advancing from Bluetooth or lock screen persists position even when the Activity/ViewModel is gone. Avoid double-writing from both controller and service.

4. **Notification permission and lifecycle**
   - Request `POST_NOTIFICATIONS` from `MainActivity` on Android 13+ (API 33+) when playback starts or on first launch with a short rationale; handle denial gracefully (playback and lock-screen session still work, notification shade entry may be hidden).
   - Confirm `MediaSessionService` automatically enters/exits foreground as playback starts/pauses and that `onTaskRemoved` behaviour does not kill active playback.
   - Keep sleep timer and speed controls working via the controller; if sleep timer must survive Activity destruction, move its coroutine into the service.

5. **System-control correctness**
   - Playlist items are chapters, so `seekToNext`/`seekToPrevious` from Bluetooth/headset map naturally to next/previous chapter.
   - Set `MediaSession` available commands explicitly if needed (`COMMAND_PLAY_PAUSE`, `COMMAND_SEEK_TO_NEXT`, `COMMAND_SEEK_TO_PREVIOUS`, `COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM`, speed) and verify `onPlay`/`onPause` callbacks from external controllers are accepted.
   - Optionally add custom `SessionCommand` + notification layout buttons for the existing -15s / +30s skip actions; standard play/pause and next/prev must work without custom layout.

6. **Verification**
   - Unit/instrumented tests: connect a `MediaController` to `AudiobookPlaybackService`, enqueue a rendered test audio file (WAV, and M4B after the storage plan), assert session metadata, play/pause command handling, and playlist transitions. Add a test for notification channel creation / media item metadata builder.
   - Manual device checks: `adb shell dumpsys media_session` shows one active session with correct state; lock screen shows play/pause/next/prev; Bluetooth headset play/pause toggles playback and saves progress; audio focus pauses for calls/other apps and resumes appropriately; notification appears on Android 13+ after permission grant.
   - Run the new CI workflow (unit + API 35 instrumentation job) to cover the session integration test.

## Risks / notes

- Media3 `MediaSessionService` needs a notification permission on Android 13+ for shade visibility; don't make playback depend on permission grant.
- `MediaController` connection is asynchronous; all callers should work if a command is issued before connection completes.
- Avoid two ExoPlayers playing at once; preview audio should pause or be separate by design.
- Exercise both compact phone and unfolded layouts after rewiring `NowPlayingScreen` actions.
- Doze/app-standby does not normally stop an active media foreground service, but OEM (Samsung) battery managers can still be aggressive; keep the wake-mode/FGS implementation correct and verify on the target Z Fold7.

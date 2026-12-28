package tech.thorley.cadence.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.data.PlaybackProgress
import tech.thorley.cadence.data.StoredBook
import java.io.File

data class PlayerUiState(
    val bookId: String? = null,
    val bookTitle: String = "",
    val author: String = "",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val totalChapters: Int = 0,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val sleepTimerMinutes: Int? = null,
    val isPreviewPlaying: Boolean = false
)

class PlayerController(
    context: Context,
    private val storage: BookStorage,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val player: ExoPlayer = ExoPlayer.Builder(appContext)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val previewPlayer: ExoPlayer = ExoPlayer.Builder(appContext).build()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var currentBook: StoredBook? = null
    private var renderedChapterIndices: List<Int> = emptyList()
    private var pollJob: Job? = null
    private var sleepJob: Job? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncState()
                if (!isPlaying) persistProgress()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                syncState()
                persistProgress()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                syncState()
                if (playbackState == Player.STATE_ENDED) persistProgress()
            }
        })

        previewPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPreviewPlaying = isPlaying)
            }
        })

        pollJob = scope.launch {
            var tick = 0
            while (isActive) {
                if (player.isPlaying) {
                    syncState()
                    tick++
                    if (tick % 5 == 0) persistProgress()
                }
                delay(500L)
            }
        }
    }

    fun playBook(book: StoredBook, startChapterIndex: Int? = null, startPositionMs: Long? = null) {
        stopPreview()
        val rendered = book.manifest.chapters.filter { it.rendered }
        if (rendered.isEmpty()) return

        currentBook = book
        renderedChapterIndices = rendered.map { it.index }

        val items = rendered.map { ch ->
            val file = storage.chapterAudioFile(book.id, ch.index)
            MediaItem.Builder()
                .setUri(Uri.fromFile(file))
                .setMediaId(book.id + ":" + ch.index)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(ch.title)
                        .setAlbumTitle(book.book.title)
                        .setArtist(book.book.author)
                        .build()
                )
                .build()
        }

        val targetChapter = startChapterIndex ?: book.progress.chapterIndex
        val playlistIdx = renderedChapterIndices.indexOf(targetChapter).takeIf { it >= 0 } ?: 0
        val posMs = startPositionMs ?: if (startChapterIndex == null) book.progress.positionMs else 0L

        player.setMediaItems(items, playlistIdx, posMs.coerceAtLeast(0L))
        player.playbackParameters = PlaybackParameters(book.progress.speed)
        player.prepare()
        player.play()
        syncState()
    }

    fun togglePlayPause() {
        if (player.isPlaying) {
            player.pause()
            persistProgress()
        } else {
            stopPreview()
            player.play()
        }
        syncState()
    }

    fun seekTo(positionMs: Long) {
        player.seekTo(positionMs.coerceAtLeast(0L))
        syncState()
        persistProgress()
    }

    fun skipBy(deltaMs: Long) {
        val next = (player.currentPosition + deltaMs).coerceIn(0L, player.duration.coerceAtLeast(0L))
        seekTo(next)
    }

    fun nextChapter() {
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            syncState()
            persistProgress()
        }
    }

    fun previousChapter() {
        if (player.currentPosition > 3000L) {
            seekTo(0L)
        } else if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
            syncState()
            persistProgress()
        }
    }

    fun selectChapter(chapterIndex: Int) {
        val idx = renderedChapterIndices.indexOf(chapterIndex)
        if (idx >= 0) {
            player.seekTo(idx, 0L)
            player.play()
            syncState()
            persistProgress()
        }
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        player.playbackParameters = PlaybackParameters(clamped)
        syncState()
        persistProgress()
    }

    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        _state.value = _state.value.copy(sleepTimerMinutes = minutes)
        if (minutes != null && minutes > 0) {
            sleepJob = scope.launch {
                delay(minutes * 60_000L)
                player.pause()
                persistProgress()
                _state.value = _state.value.copy(sleepTimerMinutes = null, isPlaying = false)
            }
        }
    }

    fun playPreviewClip(wavFile: File) {
        if (player.isPlaying) {
            player.pause()
            persistProgress()
        }
        previewPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(wavFile)))
        previewPlayer.prepare()
        previewPlayer.play()
    }

    fun stopPreview() {
        if (previewPlayer.isPlaying) {
            previewPlayer.stop()
        }
    }

    private fun syncState() {
        val book = currentBook ?: return
        val itemIdx = player.currentMediaItemIndex
        val chIdx = renderedChapterIndices.getOrElse(itemIdx) { 0 }
        val chTitle = book.book.chapters.getOrNull(chIdx)?.title.orEmpty()
        _state.value = _state.value.copy(
            bookId = book.id,
            bookTitle = book.book.title,
            author = book.book.author,
            chapterIndex = chIdx,
            chapterTitle = chTitle,
            totalChapters = book.book.chapters.size,
            isPlaying = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.coerceAtLeast(0L),
            speed = player.playbackParameters.speed
        )
    }

    private fun persistProgress() {
        val book = currentBook ?: return
        val itemIdx = player.currentMediaItemIndex
        val chIdx = renderedChapterIndices.getOrElse(itemIdx) { 0 }
        storage.saveProgress(
            book.id,
            PlaybackProgress(
                chapterIndex = chIdx,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                speed = player.playbackParameters.speed
            )
        )
    }

    fun release() {
        persistProgress()
        pollJob?.cancel()
        sleepJob?.cancel()
        player.release()
        previewPlayer.release()
    }
}

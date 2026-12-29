package tech.thorley.cadence.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.data.StoredBook
import java.io.File
import java.util.ArrayDeque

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
    private val previewPlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true
        )
        .build()

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var released = false
    private val pendingActions = ArrayDeque<(MediaController) -> Unit>()
    private var currentBook: StoredBook? = null
    private var renderedChapterIndices: List<Int> = emptyList()
    private var pollJob: Job? = null
    private var sleepJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncState()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            syncState()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            syncState()
        }
    }

    init {
        previewPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.value = _state.value.copy(isPreviewPlaying = isPlaying)
            }
        })

        val token = SessionToken(
            appContext,
            ComponentName(appContext, AudiobookPlaybackService::class.java)
        )
        val future = MediaController.Builder(appContext, token)
            .setApplicationLooper(android.os.Looper.getMainLooper())
            .buildAsync()
        future.addListener(
            {
                try {
                    val c = future.get()
                    if (released) {
                        c.release()
                        return@addListener
                    }
                    controller = c
                    c.addListener(playerListener)
                    while (pendingActions.isNotEmpty()) {
                        pendingActions.removeFirst().invoke(c)
                    }
                    syncState()
                } catch (e: Exception) {
                    // Session connection failure leaves the UI idle; error surfaces on the next play attempt.
                }
            },
            ContextCompat.getMainExecutor(appContext)
        )

        pollJob = scope.launch {
            while (isActive) {
                if (controller?.isPlaying == true) {
                    syncState()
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
        val coverFile = storage.coverFile(book.id)
        val playable = rendered.mapNotNull { ch ->
            val file = storage.playableChapterFile(book.id, ch.index)
            if (file == null) null else ch to file
        }
        if (playable.isEmpty()) return
        renderedChapterIndices = playable.map { it.first.index }

        val items = playable.map { (ch, file) ->
            val extras = Bundle().apply {
                putString(EXTRA_BOOK_ID, book.id)
                putInt(EXTRA_CHAPTER_INDEX, ch.index)
                putInt(EXTRA_TOTAL_CHAPTERS, book.book.chapters.size)
            }
            val metadata = MediaMetadata.Builder()
                .setTitle(ch.title)
                .setAlbumTitle(book.book.title)
                .setArtist(book.book.author)
                .setExtras(extras)
                .apply {
                    if (coverFile != null && coverFile.exists()) {
                        setArtworkUri(Uri.fromFile(coverFile))
                    }
                }
                .build()
            MediaItem.Builder()
                .setUri(Uri.fromFile(file))
                .setMediaId(book.id + ":" + ch.index)
                .setMediaMetadata(metadata)
                .build()
        }

        val targetChapter = startChapterIndex ?: book.progress.chapterIndex
        val playlistIdx = renderedChapterIndices.indexOf(targetChapter).takeIf { it >= 0 } ?: 0
        val posMs = startPositionMs ?: if (startChapterIndex == null) book.progress.positionMs else 0L

        _state.value = _state.value.copy(
            bookId = book.id,
            bookTitle = book.book.title,
            author = book.book.author,
            chapterIndex = targetChapter,
            chapterTitle = book.book.chapters.getOrNull(targetChapter)?.title.orEmpty(),
            totalChapters = book.book.chapters.size,
            positionMs = posMs.coerceAtLeast(0L),
            speed = book.progress.speed
        )
        withController { c ->
            c.setMediaItems(items, playlistIdx, posMs.coerceAtLeast(0L))
            c.playbackParameters = PlaybackParameters(book.progress.speed)
            c.prepare()
            c.play()
            syncState()
        }
    }

    fun togglePlayPause() {
        withController { c ->
            if (c.isPlaying) {
                c.pause()
            } else {
                stopPreview()
                c.play()
            }
            syncState()
        }
    }

    fun seekTo(positionMs: Long) {
        withController { c ->
            c.seekTo(positionMs.coerceAtLeast(0L))
            syncState()
        }
    }

    fun skipBy(deltaMs: Long) {
        withController { c ->
            val duration = c.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
            val next = (c.currentPosition + deltaMs).coerceIn(0L, duration)
            c.seekTo(next)
            syncState()
        }
    }

    fun nextChapter() {
        withController { c ->
            if (c.hasNextMediaItem()) {
                c.seekToNextMediaItem()
                syncState()
            }
        }
    }

    fun previousChapter() {
        withController { c ->
            if (c.currentPosition > 3000L) {
                c.seekTo(0L)
            } else if (c.hasPreviousMediaItem()) {
                c.seekToPreviousMediaItem()
            }
            syncState()
        }
    }

    fun selectChapter(chapterIndex: Int) {
        val idx = renderedChapterIndices.indexOf(chapterIndex)
        if (idx < 0) return
        withController { c ->
            c.seekTo(idx, 0L)
            c.play()
            syncState()
        }
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        withController { c ->
            c.playbackParameters = PlaybackParameters(clamped)
            syncState()
        }
    }

    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        _state.value = _state.value.copy(sleepTimerMinutes = minutes)
        if (minutes != null && minutes > 0) {
            sleepJob = scope.launch {
                delay(minutes * 60_000L)
                withController { c -> c.pause() }
                _state.value = _state.value.copy(sleepTimerMinutes = null, isPlaying = false)
            }
        }
    }

    fun stopAndClear() {
        stopPreview()
        sleepJob?.cancel()
        withController { c ->
            c.stop()
            c.clearMediaItems()
        }
        _state.value = PlayerUiState()
    }

    fun playPreviewClip(wavFile: File) {
        withController { c ->
            if (c.isPlaying) c.pause()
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

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null && c.isConnected) {
            action(c)
        } else {
            pendingActions.addLast(action)
        }
    }

    private fun syncState() {
        val c = controller ?: return
        val book = currentBook
        val item = c.currentMediaItem
        val mediaId = item?.mediaId
        val parsedBookId = mediaId?.substringBeforeLast(':', missingDelimiterValue = "")
        val parsedChapter = mediaId?.substringAfterLast(':', missingDelimiterValue = "")?.toIntOrNull()
        val metadata = item?.mediaMetadata
        val extras = metadata?.extras
        val bookId = extras?.getString(EXTRA_BOOK_ID)
            ?: parsedBookId?.takeIf { it.isNotBlank() }
            ?: book?.id
        val chapterIndex = if (extras?.containsKey(EXTRA_CHAPTER_INDEX) == true) {
            extras.getInt(EXTRA_CHAPTER_INDEX)
        } else {
            parsedChapter ?: book?.progress?.chapterIndex ?: 0
        }
        val bookTitle = book?.book?.title
            ?: metadata?.albumTitle?.toString()
            ?: _state.value.bookTitle
        val author = book?.book?.author
            ?: metadata?.artist?.toString()
            ?: _state.value.author
        val chapterTitle = book?.book?.chapters?.getOrNull(chapterIndex)?.title
            ?: metadata?.title?.toString()
            ?: _state.value.chapterTitle
        val duration = c.duration.takeIf { it > 0L } ?: 0L
        _state.value = _state.value.copy(
            bookId = bookId,
            bookTitle = bookTitle,
            author = author,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            totalChapters = book?.book?.chapters?.size
                ?: extras?.takeIf { it.containsKey(EXTRA_TOTAL_CHAPTERS) }?.getInt(EXTRA_TOTAL_CHAPTERS)
                ?: _state.value.totalChapters,
            isPlaying = c.isPlaying,
            positionMs = c.currentPosition.coerceAtLeast(0L),
            durationMs = duration,
            speed = c.playbackParameters.speed
        )
    }

    fun release() {
        released = true
        pollJob?.cancel()
        sleepJob?.cancel()
        controller?.release()
        controller = null
        pendingActions.clear()
        previewPlayer.release()
    }

    companion object {
        const val EXTRA_BOOK_ID = "cadence.bookId"
        const val EXTRA_CHAPTER_INDEX = "cadence.chapterIndex"
        const val EXTRA_TOTAL_CHAPTERS = "cadence.totalChapters"
    }
}

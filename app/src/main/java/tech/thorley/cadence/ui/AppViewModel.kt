package tech.thorley.cadence.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.thorley.cadence.CadenceApp
import tech.thorley.cadence.audio.LegacyAudioMigrator
import tech.thorley.cadence.data.AppSettings
import tech.thorley.cadence.data.StoredBook
import tech.thorley.cadence.ingest.EbookIngestor
import tech.thorley.cadence.packaging.AndroidM4bExporter
import tech.thorley.cadence.player.PlayerController
import tech.thorley.cadence.player.PlayerUiState
import tech.thorley.cadence.render.RenderBookWorker
import tech.thorley.cadence.tts.KokoroModelManager
import tech.thorley.cadence.tts.OnDeviceKokoroTtsProvider
import tech.thorley.cadence.tts.OpenAiCompatibleLanTtsProvider
import java.io.File

data class RenderStatus(
    val running: Boolean = false,
    val bookId: String? = null,
    val done: Int = 0,
    val total: Int = 0,
    val currentTitle: String = ""
)

data class AppUiState(
    val books: List<StoredBook> = emptyList(),
    val selectedBookId: String? = null,
    val settings: AppSettings = AppSettings(),
    val renderStatus: RenderStatus = RenderStatus(),
    val isPreviewLoading: Boolean = false,
    val isExporting: Boolean = false,
    val cachedAudioBytes: Long = 0L,
    val isLanLoading: Boolean = false,
    val kokoroModelReady: Boolean = false,
    val isKokoroDownloading: Boolean = false,
    val kokoroDownloadProgress: Int? = null,
    val statusMessage: String? = null
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as CadenceApp
    val storage = app.storage
    val registry = app.registry
    val playerController = PlayerController(application, app.storage, viewModelScope)

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()
    val playerState: StateFlow<PlayerUiState> = playerController.state
    private val legacyMigrationStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    init {
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshStateNow()
            maybeStartLegacyMigration()
        }
    }

    private suspend fun refreshStateNow() {
        val books = app.storage.listBooks()
        val settings = app.settings.load()
        val audioBytes = app.storage.totalAudioBytes()
        val currentSel = _uiState.value.selectedBookId
        val nextSel = if (currentSel != null && books.any { it.id == currentSel }) currentSel else books.firstOrNull()?.id
        _uiState.value = _uiState.value.copy(
            books = books,
            selectedBookId = nextSel,
            settings = settings,
            cachedAudioBytes = audioBytes,
            kokoroModelReady = KokoroModelManager.isInstalled(app)
        )
    }

    private fun maybeStartLegacyMigration() {
        if (!legacyMigrationStarted.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            val converted = runCatching {
                LegacyAudioMigrator.migrateAll(app.storage, app.audioCodec)
            }
            if (converted.isSuccess) {
                refreshStateNow()
            } else {
                legacyMigrationStarted.set(false)
            }
        }
    }

    fun selectBook(bookId: String) {
        _uiState.value = _uiState.value.copy(selectedBookId = bookId)
    }

    fun deleteBook(bookId: String) {
        val title = _uiState.value.books.firstOrNull { it.id == bookId }?.book?.title ?: bookId
        WorkManager.getInstance(app).cancelAllWorkByTag("render_$bookId")
        if (playerController.state.value.bookId == bookId) {
            playerController.stopAndClear()
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.storage.deleteBook(bookId) }
            refreshStateNow()
            val status = _uiState.value.renderStatus
            _uiState.value = _uiState.value.copy(
                renderStatus = if (status.bookId == bookId) RenderStatus() else status,
                statusMessage = "Removed \"$title\""
            )
        }
    }

    fun clearMessage() {
        _uiState.value = _uiState.value.copy(statusMessage = null)
    }

    fun importFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = app.contentResolver
                val name = queryFileName(uri) ?: "imported.epub"
                val book = resolver.openInputStream(uri)?.use { stream ->
                    EbookIngestor.loadBook(stream, name)
                } ?: error("Could not open selected file")
                val stored = app.storage.saveBook(book)
                refreshAll()
                _uiState.value = _uiState.value.copy(
                    selectedBookId = stored.id,
                    statusMessage = "Imported \"" + stored.book.title + "\" (" + stored.book.chapters.size + " chapters)"
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(statusMessage = "Import failed: " + (e.message ?: "unknown error"))
            }
        }
    }

    fun enqueueRender(bookId: String, chapterIndices: List<Int>? = null, force: Boolean = false, useFlex: Boolean = false) {
        val s = app.settings.load()
        val wm = WorkManager.getInstance(app)
        val req = RenderBookWorker.buildRequest(
            bookId = bookId,
            providerId = s.providerId,
            modelId = s.modelId,
            voiceId = s.voiceId,
            chapterIndices = chapterIndices,
            force = force,
            useFlex = useFlex
        )
        wm.enqueue(req)
        _uiState.value = _uiState.value.copy(
            renderStatus = RenderStatus(running = true, bookId = bookId, done = 0, total = chapterIndices?.size ?: 1, currentTitle = "Queued..."),
            statusMessage = "Rendering started via " + s.providerId
        )

        viewModelScope.launch {
            wm.getWorkInfoByIdFlow(req.id).collect { info ->
                if (info == null) return@collect
                when (info.state) {
                    WorkInfo.State.RUNNING -> {
                        val d = info.progress.getInt(RenderBookWorker.KEY_PROGRESS_DONE, 0)
                        val t = info.progress.getInt(RenderBookWorker.KEY_PROGRESS_TOTAL, 0)
                        val title = info.progress.getString(RenderBookWorker.KEY_PROGRESS_TITLE).orEmpty()
                        _uiState.value = _uiState.value.copy(
                            renderStatus = RenderStatus(true, bookId, d, t, title)
                        )
                        refreshAll()
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        _uiState.value = _uiState.value.copy(
                            renderStatus = RenderStatus(running = false),
                            statusMessage = "Rendering complete"
                        )
                        refreshAll()
                    }
                    WorkInfo.State.FAILED -> {
                        val err = info.outputData.getString(RenderBookWorker.KEY_ERROR) ?: "Render failed"
                        _uiState.value = _uiState.value.copy(
                            renderStatus = RenderStatus(running = false),
                            statusMessage = err
                        )
                        refreshAll()
                    }
                    WorkInfo.State.CANCELLED -> {
                        _uiState.value = _uiState.value.copy(renderStatus = RenderStatus(running = false))
                    }
                    else -> Unit
                }
            }
        }
    }

    fun playBook(bookId: String, chapterIndex: Int? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val stored = runCatching { app.storage.loadStoredBook(bookId) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                playerController.playBook(stored, startChapterIndex = chapterIndex)
            }
        }
    }

    fun previewVoice(providerId: String, modelId: String, voiceId: String) {
        viewModelScope.launch {
            val provider = app.registry.get(providerId) ?: return@launch
            _uiState.value = _uiState.value.copy(isPreviewLoading = true)
            try {
                val clip = withContext(Dispatchers.IO) {
                    app.previewCache.getOrSynthesize(provider, modelId, voiceId)
                }
                playerController.playPreviewClip(clip)
                _uiState.value = _uiState.value.copy(
                    isPreviewLoading = false,
                    statusMessage = "Playing preview: " + voiceId + " (" + provider.displayName + ")"
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isPreviewLoading = false,
                    statusMessage = "Preview failed: " + (e.message ?: "unknown error")
                )
            }
        }
    }

    fun exportM4bToUri(bookId: String, targetUri: Uri) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isExporting = true)
            try {
                val stored = withContext(Dispatchers.IO) { app.storage.loadStoredBook(bookId) }
                val tmp = File(
                    app.cacheDir,
                    "exports/" + tech.thorley.cadence.data.BookStorage.exportFileName(
                        stored.book.title,
                        stored.book.author
                    )
                )
                tmp.parentFile?.mkdirs()
                AndroidM4bExporter.exportBookToM4b(app.storage, bookId, tmp)
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(targetUri)?.use { out ->
                        tmp.inputStream().use { it.copyTo(out) }
                    } ?: error("Cannot write to destination")
                }
                _uiState.value = _uiState.value.copy(isExporting = false, statusMessage = "Exported M4B audiobook")
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isExporting = false,
                    statusMessage = "Export failed: " + (e.message ?: "unknown error")
                )
            }
        }
    }

    fun buildShareM4bIntent(bookId: String, onReady: (Intent) -> Unit) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isExporting = true)
            try {
                val stored = withContext(Dispatchers.IO) { app.storage.loadStoredBook(bookId) }
                val outFile = File(
                    app.cacheDir,
                    "exports/" + tech.thorley.cadence.data.BookStorage.exportFileName(
                        stored.book.title,
                        stored.book.author
                    )
                )
                outFile.parentFile?.mkdirs()
                AndroidM4bExporter.exportBookToM4b(app.storage, bookId, outFile)
                val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", outFile)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "audio/mp4"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                _uiState.value = _uiState.value.copy(isExporting = false)
                onReady(Intent.createChooser(intent, "Share M4B Audiobook"))
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isExporting = false,
                    statusMessage = "Share failed: " + (e.message ?: "unknown error")
                )
            }
        }
    }

    fun updateProvider(providerId: String) {
        app.settings.setProvider(providerId)
        if (providerId == OpenAiCompatibleLanTtsProvider.ID) {
            app.settings.setModel(app.settings.getLanModel())
            val voices = app.settings.getLanVoices().ifEmpty { OpenAiCompatibleLanTtsProvider.DEFAULT_VOICES }
            val currentVoice = app.settings.getLanVoice()
            if (voices.none { it.id == currentVoice }) {
                app.settings.setLanVoice(voices.first().id)
            }
            app.settings.setVoice(app.settings.getLanVoice())
        } else if (providerId == OnDeviceKokoroTtsProvider.ID) {
            val provider = app.registry.get(providerId)
            if (provider != null) {
                app.settings.setModel(provider.models.first().id)
                if (provider.voices.none { it.id == app.settings.load().voiceId }) {
                    app.settings.setVoice(OnDeviceKokoroTtsProvider.DEFAULT_VOICE)
                }
            }
        } else {
            val provider = app.registry.get(providerId)
            if (provider != null) {
                if (provider.models.isNotEmpty()) {
                    app.settings.setModel(provider.models.first().id)
                }
                if (provider.voices.isNotEmpty() && provider.voices.none { it.id == app.settings.load().voiceId }) {
                    app.settings.setVoice(provider.voices.first().id)
                }
            }
        }
        refreshAll()
    }

    fun updateModel(modelId: String) {
        app.settings.setModel(modelId)
        if (app.settings.load().providerId == OpenAiCompatibleLanTtsProvider.ID) {
            app.settings.setLanModel(modelId)
        }
        refreshAll()
    }

    fun updateVoice(voiceId: String) {
        app.settings.setVoice(voiceId)
        if (app.settings.load().providerId == OpenAiCompatibleLanTtsProvider.ID) {
            app.settings.setLanVoice(voiceId)
        }
        refreshAll()
    }

    fun downloadKokoroModel() {
        if (_uiState.value.isKokoroDownloading) return
        _uiState.value = _uiState.value.copy(
            isKokoroDownloading = true,
            kokoroDownloadProgress = 0,
            statusMessage = "Downloading Kokoro-82M model (~132 MB)..."
        )
        viewModelScope.launch(Dispatchers.IO) {
            try {
                KokoroModelManager.downloadAndInstall(app) { progress ->
                    _uiState.value = _uiState.value.copy(kokoroDownloadProgress = progress)
                }
                refreshStateNow()
                _uiState.value = _uiState.value.copy(
                    isKokoroDownloading = false,
                    kokoroDownloadProgress = null,
                    kokoroModelReady = true,
                    statusMessage = "Kokoro-82M installed and ready for offline TTS"
                )
            } catch (e: Exception) {
                refreshStateNow()
                _uiState.value = _uiState.value.copy(
                    isKokoroDownloading = false,
                    kokoroDownloadProgress = null,
                    statusMessage = "Kokoro download failed: " + (e.message ?: "unknown error")
                )
            }
        }
    }

    fun deleteKokoroModel() {
        if (_uiState.value.isKokoroDownloading) return
        viewModelScope.launch(Dispatchers.IO) {
            val deleted = runCatching { KokoroModelManager.delete(app) }.getOrDefault(false)
            refreshStateNow()
            _uiState.value = _uiState.value.copy(
                kokoroModelReady = false,
                statusMessage = if (deleted) "Kokoro-82M model removed" else "Could not remove Kokoro-82M model"
            )
        }
    }

    fun saveLanConfig(baseUrl: String, token: String?, model: String) {
        try {
            app.settings.setLanBaseUrl(baseUrl)
            app.settings.setLanModel(model)
            if (token != null) app.settings.setLanToken(token)
            if (app.settings.load().providerId == OpenAiCompatibleLanTtsProvider.ID) {
                app.settings.setModel(app.settings.getLanModel())
            }
            app.previewCache.clear()
            refreshAll()
            _uiState.value = _uiState.value.copy(statusMessage = "LAN TTS settings saved")
        } catch (e: Exception) {
            _uiState.value = _uiState.value.copy(
                statusMessage = e.message ?: "Could not save LAN settings"
            )
        }
    }

    fun refreshLanVoices(baseUrl: String, token: String?, model: String? = null) {
        viewModelScope.launch {
            try {
                app.settings.setLanBaseUrl(baseUrl)
                if (!model.isNullOrBlank()) app.settings.setLanModel(model)
                if (token != null) app.settings.setLanToken(token)
                if (app.settings.load().providerId == OpenAiCompatibleLanTtsProvider.ID) {
                    app.settings.setModel(app.settings.getLanModel())
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    statusMessage = e.message ?: "Could not save LAN settings"
                )
                return@launch
            }
            val provider = app.registry.get(OpenAiCompatibleLanTtsProvider.ID) as? OpenAiCompatibleLanTtsProvider
                ?: return@launch
            _uiState.value = _uiState.value.copy(isLanLoading = true)
            try {
                val voices = withContext(Dispatchers.IO) {
                    provider.fetchVoices(baseUrlOverride = baseUrl, tokenOverride = token)
                }
                app.settings.setLanVoices(voices)
                val current = app.settings.getLanVoice()
                if (voices.none { it.id == current }) {
                    val preferred = voices.firstOrNull { it.id == "af_heart" } ?: voices.first()
                    app.settings.setLanVoice(preferred.id)
                    if (app.settings.load().providerId == OpenAiCompatibleLanTtsProvider.ID) {
                        app.settings.setVoice(preferred.id)
                    }
                }
                refreshAll()
                _uiState.value = _uiState.value.copy(
                    isLanLoading = false,
                    statusMessage = "Fetched " + voices.size + " voices from LAN server"
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLanLoading = false,
                    statusMessage = "LAN voice fetch failed: " + (e.message ?: "unknown error")
                )
            }
        }
    }

    fun updateBatchDefault(batch: Boolean) {
        app.settings.setBatchDefault(batch)
        refreshAll()
    }

    fun saveGeminiApiKey(key: String) {
        try {
            app.settings.setGeminiApiKey(key)
            refreshAll()
            _uiState.value = _uiState.value.copy(
                statusMessage = if (key.isBlank()) "API key cleared" else "API key saved in EncryptedSharedPreferences"
            )
        } catch (e: Exception) {
            _uiState.value = _uiState.value.copy(
                statusMessage = e.message ?: "Secure key storage is unavailable"
            )
        }
    }

    fun clearCachedAudio() {
        viewModelScope.launch(Dispatchers.IO) {
            val count = app.storage.clearRenderedAudio()
            app.previewCache.clear()
            refreshAll()
            _uiState.value = _uiState.value.copy(statusMessage = "Cleared " + count + " rendered audio files")
        }
    }

    private fun queryFileName(uri: Uri): String? {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return uri.lastPathSegment
    }

    override fun onCleared() {
        playerController.release()
        super.onCleared()
    }
}

package tech.thorley.cadence.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

private enum class TopTab { LIBRARY, PLAYING, SETTINGS }

@Composable
fun AppRoot(
    viewModel: AppViewModel,
    widthSizeClass: WindowWidthSizeClass
) {
    val uiState by viewModel.uiState.collectAsState()
    val playerState by viewModel.playerState.collectAsState()
    val context = LocalContext.current

    var currentTab by remember { mutableStateOf(TopTab.LIBRARY) }
    var showingDetail by remember { mutableStateOf(false) }
    var pendingExportBookId by remember { mutableStateOf<String?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(playerState.isPlaying) {
        if (playerState.isPlaying &&
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importFromUri(uri)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/mp4")
    ) { uri ->
        val bookId = pendingExportBookId
        if (uri != null && bookId != null) {
            viewModel.exportM4bToUri(bookId, uri)
        }
        pendingExportBookId = null
    }

    fun launchExport(bookId: String, title: String, author: String) {
        pendingExportBookId = bookId
        exportLauncher.launch(tech.thorley.cadence.data.BookStorage.exportFileName(title, author))
    }

    val isExpanded = widthSizeClass != WindowWidthSizeClass.Compact
    val selectedBook = uiState.books.firstOrNull { it.id == uiState.selectedBookId }
    val playingBook = uiState.books.firstOrNull { it.id == playerState.bookId } ?: selectedBook
    val activeProvider = viewModel.registry.get(uiState.settings.providerId)
    val activeProviderName = activeProvider?.displayName ?: uiState.settings.providerId
    val activeVoiceLabel = activeProvider?.voices?.firstOrNull { it.id == uiState.settings.voiceId }?.displayName
        ?: uiState.settings.voiceId

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!isExpanded) {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentTab == TopTab.LIBRARY,
                        onClick = { currentTab = TopTab.LIBRARY; showingDetail = false },
                        icon = { Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = "Library") },
                        label = { Text("Library") }
                    )
                    NavigationBarItem(
                        selected = currentTab == TopTab.PLAYING,
                        onClick = { currentTab = TopTab.PLAYING; showingDetail = false },
                        icon = { Icon(Icons.Default.Headphones, contentDescription = "Now Playing") },
                        label = { Text("Playing") }
                    )
                    NavigationBarItem(
                        selected = currentTab == TopTab.SETTINGS,
                        onClick = { currentTab = TopTab.SETTINGS; showingDetail = false },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") }
                    )
                }
            }
        }
    ) { innerPadding ->
        if (isExpanded) {
            // Adaptive Z Fold7 unfolded layout: NavigationRail + two-pane (Chapters/Library left, Now Playing right)
            Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                NavigationRail {
                    NavigationRailItem(
                        selected = currentTab == TopTab.LIBRARY,
                        onClick = { currentTab = TopTab.LIBRARY },
                        icon = { Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = "Library") },
                        label = { Text("Library") }
                    )
                    NavigationRailItem(
                        selected = currentTab == TopTab.PLAYING,
                        onClick = { currentTab = TopTab.PLAYING },
                        icon = { Icon(Icons.Default.Headphones, contentDescription = "Playing") },
                        label = { Text("Playing") }
                    )
                    NavigationRailItem(
                        selected = currentTab == TopTab.SETTINGS,
                        onClick = { currentTab = TopTab.SETTINGS },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") }
                    )
                }
                VerticalDivider(modifier = Modifier.fillMaxHeight())
                if (currentTab == TopTab.SETTINGS) {
                    SettingsScreen(
                        settings = uiState.settings,
                        registry = viewModel.registry,
                        cachedAudioBytes = uiState.cachedAudioBytes,
                        isPreviewLoading = uiState.isPreviewLoading,
                        isPreviewPlaying = playerState.isPreviewPlaying,
                        isLanLoading = uiState.isLanLoading,
                        isKokoroModelReady = uiState.kokoroModelReady,
                        isKokoroDownloading = uiState.isKokoroDownloading,
                        kokoroDownloadProgress = uiState.kokoroDownloadProgress,
                        onSelectProvider = viewModel::updateProvider,
                        onSelectModel = viewModel::updateModel,
                        onSelectVoice = viewModel::updateVoice,
                        onPreviewVoice = viewModel::previewVoice,
                        onSaveApiKey = viewModel::saveGeminiApiKey,
                        onSaveLanConfig = { baseUrl, token, model -> viewModel.saveLanConfig(baseUrl, token, model) },
                        onRefreshLanVoices = { baseUrl, token, model -> viewModel.refreshLanVoices(baseUrl, token, model) },
                        onDownloadKokoroModel = viewModel::downloadKokoroModel,
                        onDeleteKokoroModel = viewModel::deleteKokoroModel,
                        onToggleBatchDefault = viewModel::updateBatchDefault,
                        onClearAudio = viewModel::clearCachedAudio
                    )
                } else {
                    // Left pane: Book Detail (or Library if no book selected or back pressed)
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        if (showingDetail && selectedBook != null) {
                            BookDetailScreen(
                                book = selectedBook,
                                coverFile = viewModel.storage.coverFile(selectedBook.id),
                                defaultBatch = uiState.settings.batchDefault,
                                providerId = uiState.settings.providerId,
                                providerName = activeProviderName,
                                selectedModelId = uiState.settings.modelId,
                                selectedVoiceLabel = activeVoiceLabel,
                                renderStatus = uiState.renderStatus,
                                isExporting = uiState.isExporting,
                                showBackButton = true,
                                onBack = { showingDetail = false },
                                onRenderAll = { useFlex -> viewModel.enqueueRender(selectedBook.id, useFlex = useFlex) },
                                onRenderChapter = { idx, force, useFlex -> viewModel.enqueueRender(selectedBook.id, listOf(idx), force, useFlex = useFlex) },
                                onPlayChapter = { idx -> viewModel.playBook(selectedBook.id, idx) },
                                onExportM4b = { launchExport(selectedBook.id, selectedBook.book.title, selectedBook.book.author) },
                                onDeleteBook = {
                                    viewModel.deleteBook(selectedBook.id)
                                    showingDetail = false
                                }
                            )
                        } else {
                            LibraryScreen(
                                books = uiState.books,
                                storage = viewModel.storage,
                                playerState = playerState,
                                onImportClick = { importLauncher.launch(arrayOf("application/epub+zip", "text/html", "text/plain", "*/*")) },
                                onBookClick = { id -> viewModel.selectBook(id); showingDetail = true },
                                onResumeClick = { id -> viewModel.playBook(id) },
                                onMiniPlayerClick = { currentTab = TopTab.PLAYING },
                                onTogglePlayPause = viewModel.playerController::togglePlayPause
                            )
                        }
                    }
                    VerticalDivider(modifier = Modifier.fillMaxHeight())
                    // Right pane: Now Playing
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        NowPlayingScreen(
                            playerState = playerState,
                            activeBook = playingBook,
                            coverFile = playingBook?.let { viewModel.storage.coverFile(it.id) },
                            onTogglePlayPause = viewModel.playerController::togglePlayPause,
                            onSeek = viewModel.playerController::seekTo,
                            onSkipBack = { viewModel.playerController.skipBy(-15_000L) },
                            onSkipForward = { viewModel.playerController.skipBy(30_000L) },
                            onPrevChapter = viewModel.playerController::previousChapter,
                            onNextChapter = viewModel.playerController::nextChapter,
                            onSelectChapter = viewModel.playerController::selectChapter,
                            onSetSpeed = viewModel.playerController::setSpeed,
                            onSetSleepTimer = viewModel.playerController::setSleepTimer,
                            onExportM4b = { playingBook?.let { launchExport(it.id, it.book.title, it.book.author) } },
                            onShareM4b = { playingBook?.let { viewModel.buildShareM4bIntent(it.id) { intent -> context.startActivity(intent) } } }
                        )
                    }
                }
            }
        } else {
            // Compact portrait phone layout
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                when {
                    currentTab == TopTab.LIBRARY && showingDetail && selectedBook != null -> {
                        BookDetailScreen(
                            book = selectedBook,
                            coverFile = viewModel.storage.coverFile(selectedBook.id),
                            defaultBatch = uiState.settings.batchDefault,
                            providerId = uiState.settings.providerId,
                            providerName = activeProviderName,
                            selectedModelId = uiState.settings.modelId,
                            selectedVoiceLabel = activeVoiceLabel,
                            renderStatus = uiState.renderStatus,
                            isExporting = uiState.isExporting,
                            showBackButton = true,
                            onBack = { showingDetail = false },
                            onRenderAll = { useFlex -> viewModel.enqueueRender(selectedBook.id, useFlex = useFlex) },
                            onRenderChapter = { idx, force, useFlex -> viewModel.enqueueRender(selectedBook.id, listOf(idx), force, useFlex = useFlex) },
                            onPlayChapter = { idx ->
                                viewModel.playBook(selectedBook.id, idx)
                                currentTab = TopTab.PLAYING
                            },
                            onExportM4b = { launchExport(selectedBook.id, selectedBook.book.title, selectedBook.book.author) },
                            onDeleteBook = {
                                viewModel.deleteBook(selectedBook.id)
                                showingDetail = false
                            }
                        )
                    }
                    currentTab == TopTab.LIBRARY -> {
                        LibraryScreen(
                            books = uiState.books,
                            storage = viewModel.storage,
                            playerState = playerState,
                            onImportClick = { importLauncher.launch(arrayOf("application/epub+zip", "text/html", "text/plain", "*/*")) },
                            onBookClick = { id -> viewModel.selectBook(id); showingDetail = true },
                            onResumeClick = { id ->
                                viewModel.playBook(id)
                                currentTab = TopTab.PLAYING
                            },
                            onMiniPlayerClick = { currentTab = TopTab.PLAYING },
                            onTogglePlayPause = viewModel.playerController::togglePlayPause
                        )
                    }
                    currentTab == TopTab.PLAYING -> {
                        NowPlayingScreen(
                            playerState = playerState,
                            activeBook = playingBook,
                            coverFile = playingBook?.let { viewModel.storage.coverFile(it.id) },
                            onTogglePlayPause = viewModel.playerController::togglePlayPause,
                            onSeek = viewModel.playerController::seekTo,
                            onSkipBack = { viewModel.playerController.skipBy(-15_000L) },
                            onSkipForward = { viewModel.playerController.skipBy(30_000L) },
                            onPrevChapter = viewModel.playerController::previousChapter,
                            onNextChapter = viewModel.playerController::nextChapter,
                            onSelectChapter = viewModel.playerController::selectChapter,
                            onSetSpeed = viewModel.playerController::setSpeed,
                            onSetSleepTimer = viewModel.playerController::setSleepTimer,
                            onExportM4b = { playingBook?.let { launchExport(it.id, it.book.title, it.book.author) } },
                            onShareM4b = { playingBook?.let { viewModel.buildShareM4bIntent(it.id) { intent -> context.startActivity(intent) } } }
                        )
                    }
                    currentTab == TopTab.SETTINGS -> {
                        SettingsScreen(
                            settings = uiState.settings,
                            registry = viewModel.registry,
                            cachedAudioBytes = uiState.cachedAudioBytes,
                            isPreviewLoading = uiState.isPreviewLoading,
                            isPreviewPlaying = playerState.isPreviewPlaying,
                            isLanLoading = uiState.isLanLoading,
                            isKokoroModelReady = uiState.kokoroModelReady,
                            isKokoroDownloading = uiState.isKokoroDownloading,
                            kokoroDownloadProgress = uiState.kokoroDownloadProgress,
                            onSelectProvider = viewModel::updateProvider,
                            onSelectModel = viewModel::updateModel,
                            onSelectVoice = viewModel::updateVoice,
                            onPreviewVoice = viewModel::previewVoice,
                            onSaveApiKey = viewModel::saveGeminiApiKey,
                            onSaveLanConfig = { baseUrl, token, model -> viewModel.saveLanConfig(baseUrl, token, model) },
                            onRefreshLanVoices = { baseUrl, token, model -> viewModel.refreshLanVoices(baseUrl, token, model) },
                            onDownloadKokoroModel = viewModel::downloadKokoroModel,
                            onDeleteKokoroModel = viewModel::deleteKokoroModel,
                            onToggleBatchDefault = viewModel::updateBatchDefault,
                            onClearAudio = viewModel::clearCachedAudio
                        )
                    }
                }
            }
        }
    }
}

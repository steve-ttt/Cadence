package tech.thorley.cadence.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tech.thorley.cadence.data.ChapterStatus
import tech.thorley.cadence.data.StoredBook
import tech.thorley.cadence.estimate.CostEstimator
import tech.thorley.cadence.tts.GeminiTtsProvider
import tech.thorley.cadence.ui.theme.OkGreen
import tech.thorley.cadence.ui.theme.OkGreenContainer
import java.io.File
import java.time.LocalDate

@Composable
fun BookDetailScreen(
    book: StoredBook,
    coverFile: File?,
    defaultBatch: Boolean,
    providerId: String,
    providerName: String,
    selectedModelId: String,
    selectedVoiceLabel: String,
    renderStatus: RenderStatus,
    isExporting: Boolean,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onRenderAll: (Boolean) -> Unit,
    onRenderChapter: (Int, Boolean, Boolean) -> Unit,
    onPlayChapter: (Int) -> Unit,
    onExportM4b: () -> Unit,
    onDeleteBook: () -> Unit
) {
    val isGemini = providerId == GeminiTtsProvider.ID
    var selectedModel by remember { mutableStateOf("gemini-3.8-flash-tts") }
    var batchMode by remember(defaultBatch) { mutableStateOf(defaultBatch) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    val effectiveBatch = if (isGemini) batchMode else false

    val est2026 = remember(book.id, batchMode) {
        CostEstimator.estimateText(book.manifest.totalChars, on = LocalDate.of(2026, 12, 28), batch = batchMode)
    }
    val est2027 = remember(book.id, batchMode) {
        CostEstimator.estimateText(book.manifest.totalChars, on = LocalDate.of(2027, 1, 1), batch = batchMode)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                if (showBackButton) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
                BookCoverThumbnail(coverFile = coverFile, title = book.book.title, modifier = Modifier.size(width = 48.dp, height = 68.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = book.book.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(
                            book.book.author.takeIf { it.isNotBlank() },
                            book.manifest.chapters.size.toString() + " chapters",
                            "~" + CostEstimator.formatDurationShort(est2026.durationSeconds)
                        ).joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { showDeleteDialog = true }) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove book")
                }
            }
        }

        // Cost Estimate (Gemini) or Selected Provider card
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    if (isGemini) {
                        Text("Gemini TTS Cost Estimate", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            val labels = listOf(
                                "gemini-3.8-flash-lite-tts" to "3.8 Lite",
                                "gemini-3.8-flash-tts" to "3.8 Flash",
                                "gemini-2.5-flash-preview-tts" to "2.5 Flash"
                            )
                            for ((id, label) in labels) {
                                FilterChip(
                                    selected = selectedModel == id,
                                    onClick = { selectedModel = id },
                                    label = { Text(label, maxLines = 1) }
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Batch / Flex (0.5×)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("Half-price asynchronous Gemini tier", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = batchMode, onCheckedChange = { batchMode = it })
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column {
                                Text("Through Dec 31, 2026", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = "$%.2f".format(est2026.costUsd[selectedModel] ?: 0.0),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("From Jan 1, 2027", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = "$%.2f".format(est2027.costUsd[selectedModel] ?: 0.0),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    } else {
                        Text("Selected TTS", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        SelectedTtsRow("Provider", providerName)
                        Spacer(Modifier.height(6.dp))
                        SelectedTtsRow("Model", selectedModelId.ifBlank { "default" })
                        Spacer(Modifier.height(6.dp))
                        SelectedTtsRow("Voice", selectedVoiceLabel.ifBlank { "default" })
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Estimated ~" + CostEstimator.formatDurationShort(est2026.durationSeconds) + " of audio, no Gemini cost estimate applies.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { onRenderAll(effectiveBatch) },
                            enabled = !renderStatus.running,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (renderStatus.running && renderStatus.bookId == book.id) "Rendering..." else "Render All")
                        }
                        OutlinedButton(
                            onClick = onExportM4b,
                            enabled = book.manifest.chapters.isNotEmpty() && book.manifest.renderedCount == book.manifest.chapters.size && !isExporting,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isExporting) "Exporting..." else "Export M4B")
                        }
                    }
                    if (renderStatus.running && renderStatus.bookId == book.id) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "Rendering (" + renderStatus.done + "/" + renderStatus.total + "): " + renderStatus.currentTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "Chapters (" + book.manifest.renderedCount + "/" + book.manifest.chapters.size + " rendered)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }

        items(book.manifest.chapters, key = { it.index }) { ch ->
            ChapterRow(
                chapter = ch,
                modelId = selectedModel,
                batchMode = effectiveBatch,
                showCost = isGemini,
                isRendering = renderStatus.running,
                onPlay = { onPlayChapter(ch.index) },
                onRender = { onRenderChapter(ch.index, ch.rendered, effectiveBatch) }
            )
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Remove book?") },
            text = { Text("Remove \"" + book.book.title + "\" and its rendered audio from this device?") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    onDeleteBook()
                }) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SelectedTtsRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ChapterRow(
    chapter: ChapterStatus,
    modelId: String,
    batchMode: Boolean,
    showCost: Boolean,
    isRendering: Boolean,
    onPlay: () -> Unit,
    onRender: () -> Unit
) {
    val chEst = remember(chapter.chars, batchMode) {
        CostEstimator.estimateText(chapter.chars, batch = batchMode)
    }
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = (chapter.index + 1).toString() + ". " + chapter.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (chapter.rendered) {
                        Surface(color = OkGreenContainer, shape = RoundedCornerShape(6.dp)) {
                            Text(
                                text = "Rendered • " + CostEstimator.formatDuration(chapter.durationSeconds),
                                style = MaterialTheme.typography.labelSmall,
                                color = OkGreen,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    } else {
                        Text(
                            text = if (showCost) {
                                "~" + CostEstimator.formatDuration(chEst.durationSeconds) + " • $%.2f".format(chEst.costUsd[modelId] ?: 0.0)
                            } else {
                                "~" + CostEstimator.formatDuration(chEst.durationSeconds)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (chapter.rendered) {
                IconButton(onClick = onPlay) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Play chapter", tint = MaterialTheme.colorScheme.primary)
                }
            }
            IconButton(onClick = onRender, enabled = !isRendering) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = if (chapter.rendered) "Re-render chapter" else "Render chapter"
                )
            }
        }
    }
}

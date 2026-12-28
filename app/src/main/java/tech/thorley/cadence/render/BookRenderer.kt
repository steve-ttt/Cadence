package tech.thorley.cadence.render

import tech.thorley.cadence.chunk.TextChunker
import tech.thorley.cadence.data.BookManifest
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.tts.TtsProvider
import tech.thorley.cadence.tts.WavAudio
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

class BookRenderer(private val storage: BookStorage) {
    suspend fun render(
        bookId: String,
        provider: TtsProvider,
        model: String,
        voice: String,
        chapterIndices: List<Int>? = null,
        force: Boolean = false,
        maxChunkChars: Int = TextChunker.DEFAULT_MAX_CHARS,
        useFlex: Boolean = false,
        onProgress: (completed: Int, total: Int, chapterTitle: String) -> Unit = { _, _, _ -> }
    ): BookManifest {
        val stored = storage.loadStoredBook(bookId)
        val book = stored.book
        val previous = storage.loadManifest(bookId)
        val selected = chapterIndices ?: book.chapters.indices.toList()
        for (idx in selected) {
            require(idx in book.chapters.indices) { "Chapter index $idx out of range" }
        }

        val fresh = mutableSetOf<Int>()
        var latestManifest = previous ?: stored.manifest

        selected.forEachIndexed { step, idx ->
            val ch = book.chapters[idx]
            onProgress(step, selected.size, ch.title)
            val audioFile = storage.chapterAudioFile(bookId, idx)
            val chunkDir = File(storage.bookDir(bookId), String.format(Locale.US, "chunks/ch_%03d", ch.index))
            if (audioFile.exists() && audioFile.length() > 44 && !force) {
                chunkDir.deleteRecursively()
                return@forEachIndexed
            }
            if (force && chunkDir.exists()) {
                check(chunkDir.deleteRecursively()) { "Could not clear chunk cache: " + chunkDir }
            }
            check(chunkDir.isDirectory || chunkDir.mkdirs()) { "Could not create chunk cache: " + chunkDir }
            val chunks = TextChunker.chunkText(ch.text, maxChunkChars).filter { it.isNotBlank() }
            val chunkFiles = chunks.mapIndexed { chunkIndex, chunk ->
                val chunkFile = File(chunkDir, String.format(Locale.US, "chunk_%03d.wav", chunkIndex))
                if (!isValidChunk(chunkFile)) {
                    val bytes = provider.synthesize(chunk, model, voice, useFlex = useFlex)
                    val tmp = File(chunkDir, "${chunkFile.name}.tmp")
                    try {
                        tmp.writeBytes(bytes)
                        Files.move(tmp.toPath(), chunkFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (e: Throwable) {
                        tmp.delete()
                        throw e
                    }
                }
                chunkFile
            }
            WavAudio.concatWavFiles(chunkFiles, audioFile)
            chunkDir.deleteRecursively()
            fresh.add(idx)
            latestManifest = storage.rebuildManifest(
                bookId = bookId,
                book = book,
                previous = latestManifest,
                freshIndices = fresh,
                providerId = provider.id,
                modelId = model,
                voiceId = voice
            )
        }

        onProgress(selected.size, selected.size, "Done")
        return storage.rebuildManifest(
            bookId = bookId,
            book = book,
            previous = latestManifest,
            freshIndices = fresh,
            providerId = provider.id,
            modelId = model,
            voiceId = voice
        )
    }

    private fun isValidChunk(file: File): Boolean {
        if (!file.isFile || file.length() <= 44L) return false
        return runCatching { WavAudio.parseHeader(file).dataSize > 0L }.getOrDefault(false)
    }
}

package tech.thorley.cadence.render

import tech.thorley.cadence.chunk.TextChunker
import tech.thorley.cadence.data.BookManifest
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.tts.TtsProvider
import tech.thorley.cadence.tts.WavAudio
import java.io.File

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
            if (audioFile.exists() && audioFile.length() > 44 && !force) {
                return@forEachIndexed
            }
            val chunks = TextChunker.chunkText(ch.text, maxChunkChars).filter { it.isNotBlank() }
            val pieces = chunks.map { chunk -> provider.synthesize(chunk, model, voice, useFlex = useFlex) }
            val wav = WavAudio.concatWavs(pieces)
            val tmp = File(audioFile.parentFile, "${audioFile.name}.part")
            tmp.writeBytes(wav)
            if (!tmp.renameTo(audioFile)) {
                audioFile.writeBytes(wav)
                tmp.delete()
            }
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
}

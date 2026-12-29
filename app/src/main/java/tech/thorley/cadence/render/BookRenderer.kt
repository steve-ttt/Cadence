package tech.thorley.cadence.render

import tech.thorley.cadence.audio.AndroidM4bCodec
import tech.thorley.cadence.audio.AudioCodec
import tech.thorley.cadence.audio.M4bAssembler
import tech.thorley.cadence.chunk.TextChunker
import tech.thorley.cadence.data.BookManifest
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.packaging.ChapterMark
import tech.thorley.cadence.packaging.M4bMetadata
import tech.thorley.cadence.tts.TtsProvider
import tech.thorley.cadence.tts.WavAudio
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.math.roundToLong

class BookRenderer(
    private val storage: BookStorage,
    private val codec: AudioCodec = AndroidM4bCodec()
) {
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
        val durations = mutableMapOf<Int, Double>()
        var latestManifest = previous ?: stored.manifest
        val bookDir = storage.bookDir(bookId)

        selected.forEachIndexed { step, idx ->
            val ch = book.chapters[idx]
            onProgress(step, selected.size, ch.title)
            val audioFile = storage.chapterAudioFile(bookId, idx)
            val chunkDir = File(bookDir, String.format(Locale.US, "chunks/ch_%03d", ch.index))
            val existingValid = audioFile.isFile && audioFile.length() > 0L && codec.inspect(audioFile) != null
            if (existingValid && !force) {
                chunkDir.deleteRecursively()
                return@forEachIndexed
            }
            if (force && chunkDir.exists()) {
                check(chunkDir.deleteRecursively()) { "Could not clear chunk cache: " + chunkDir }
            }
            check(chunkDir.isDirectory || chunkDir.mkdirs()) { "Could not create chunk cache: " + chunkDir }

            val chunks = TextChunker.chunkText(ch.text, maxChunkChars).filter { it.isNotBlank() }
            val chunkTexts = chunks.ifEmpty { listOf("") }
            val chunkFiles = chunkTexts.mapIndexed { chunkIndex, chunk ->
                val chunkFile = File(chunkDir, String.format(Locale.US, "chunk_%03d.m4b", chunkIndex))
                if (!isValidChunk(chunkFile)) {
                    val wavBytes = if (chunk.isEmpty()) {
                        WavAudio.pcmToWav(ByteArray(4_800)) // 0.25s silence for an empty chapter
                    } else {
                        provider.synthesize(chunk, model, voice, useFlex = useFlex)
                    }
                    val tmp = File(chunkDir, "${chunkFile.name}.tmp")
                    try {
                        codec.encodeWavToM4b(wavBytes, tmp)
                        Files.move(
                            tmp.toPath(),
                            chunkFile.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING
                        )
                    } catch (e: Throwable) {
                        if (tmp.isFile) tmp.delete()
                        throw e
                    }
                }
                chunkFile
            }

            val chapterTempDir = chunkDir
            val remuxTmp = File(chapterTempDir, "chapter.mp4")
            val chapterOutTmp = File(audioFile.parentFile, "${audioFile.name}.tmp")
            if (chapterOutTmp.isDirectory) {
                throw IllegalStateException("Could not create chapter M4B: $chapterOutTmp is a directory")
            }
            val info = try {
                val remuxedInfo = codec.remuxM4bs(
                    inputs = chunkFiles,
                    outputFile = remuxTmp
                )
                val durMs = (remuxedInfo.durationSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
                val chapterMeta = M4bMetadata(
                    title = ch.title,
                    author = book.author,
                    album = book.title
                )
                val finalInfo = codec.remuxM4bs(
                    inputs = listOf(remuxTmp),
                    outputFile = chapterOutTmp,
                    chapters = listOf(ChapterMark(ch.title, 0L, durMs)),
                    metadata = chapterMeta
                )
                Files.move(
                    chapterOutTmp.toPath(),
                    audioFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                finalInfo
            } catch (e: Throwable) {
                // Keep chunk M4B segments for resume; never delete the chunk cache on failure.
                if (remuxTmp.isFile) remuxTmp.delete()
                if (chapterOutTmp.isFile) chapterOutTmp.delete()
                throw e
            }
            chunkDir.deleteRecursively()
            fresh.add(idx)
            durations[idx] = info.durationSeconds
            latestManifest = storage.rebuildManifest(
                bookId = bookId,
                book = book,
                previous = latestManifest,
                freshIndices = fresh,
                providerId = provider.id,
                modelId = model,
                voiceId = voice,
                durations = durations
            )
        }

        val finalManifest = storage.rebuildManifest(
            bookId = bookId,
            book = book,
            previous = latestManifest,
            freshIndices = fresh,
            providerId = provider.id,
            modelId = model,
            voiceId = voice,
            durations = durations
        )
        if (finalManifest.renderedCount == finalManifest.chapters.size && finalManifest.chapters.isNotEmpty()) {
            val bookFile = storage.bookAudioFile(bookId)
            val needsAssembly = fresh.isNotEmpty() || !bookFile.exists() || bookFile.length() <= 0L
            if (needsAssembly) {
                M4bAssembler.assembleBook(storage, bookId, codec, force = true)
            }
        }

        onProgress(selected.size, selected.size, "Done")
        return finalManifest
    }

    private fun isValidChunk(file: File): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        return codec.inspect(file) != null
    }
}

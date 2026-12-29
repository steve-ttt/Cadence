package tech.thorley.cadence.audio

import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.packaging.ChapterMark
import tech.thorley.cadence.packaging.M4bChapterWriter
import tech.thorley.cadence.packaging.M4bMetadata
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToLong

object M4bAssembler {
    fun assembleBook(
        storage: BookStorage,
        bookId: String,
        codec: AudioCodec = AndroidM4bCodec(),
        force: Boolean = false
    ): File {
        val stored = storage.loadStoredBook(bookId)
        val manifest = stored.manifest
        require(manifest.chapters.isNotEmpty()) { "Book has no chapters to assemble." }
        require(manifest.renderedCount == manifest.chapters.size) {
            "All chapters must be rendered before assembling M4B (" +
                manifest.renderedCount + "/" + manifest.chapters.size + " rendered)."
        }
        val target = storage.bookAudioFile(bookId)
        if (target.exists() && target.length() > 0L && !force) return target

        val chapterFiles = manifest.chapters.map { storage.chapterAudioFile(bookId, it.index) }
        val marks = mutableListOf<ChapterMark>()
        var cursorMs = 0L
        for (ch in manifest.chapters) {
            val durMs = (ch.durationSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
            marks.add(ChapterMark(ch.title, cursorMs, cursorMs + durMs))
            cursorMs += durMs
        }
        val cover = storage.coverFile(bookId)
        val metadata = M4bMetadata(
            title = stored.book.title,
            author = stored.book.author,
            album = stored.book.title,
            coverBytes = cover?.readBytes(),
            coverMimeType = manifest.coverMimeType
        )
        val tmp = File(target.parentFile, "${target.name}.tmp")
        if (tmp.isDirectory) throw IllegalStateException("Cannot write M4B temp file: $tmp")
        tmp.delete()
        try {
            codec.remuxM4bs(chapterFiles, tmp, marks, metadata)
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            return target
        } catch (e: Throwable) {
            if (tmp.isFile) tmp.delete()
            throw e
        }
    }

    fun chapterMarkLimitWarning(chapterCount: Int): String? =
        if (chapterCount > M4bChapterWriter.MAX_CHPL_CHAPTERS) {
            "Book has $chapterCount chapters; M4B chapter markers support ${M4bChapterWriter.MAX_CHPL_CHAPTERS}, so chapter markers are omitted."
        } else {
            null
        }
}

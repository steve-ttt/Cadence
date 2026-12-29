package tech.thorley.cadence.packaging

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tech.thorley.cadence.audio.AndroidM4bCodec
import tech.thorley.cadence.audio.AudioCodec
import tech.thorley.cadence.audio.M4bAssembler
import tech.thorley.cadence.data.BookManifest
import tech.thorley.cadence.data.BookStorage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object AndroidM4bExporter {
    fun requireAllChaptersRendered(manifest: BookManifest) {
        require(manifest.chapters.isNotEmpty()) { "Book has no chapters to export." }
        require(manifest.renderedCount == manifest.chapters.size) {
            "All chapters must be rendered before exporting M4B (" +
                manifest.renderedCount + "/" + manifest.chapters.size + " rendered)."
        }
    }

    suspend fun exportBookToM4b(
        storage: BookStorage,
        bookId: String,
        outputFile: File,
        bitrate: Int = 64_000,
        codec: AudioCodec = AndroidM4bCodec(bitrate)
    ): File = withContext(Dispatchers.IO) {
        val stored = storage.loadStoredBook(bookId)
        requireAllChaptersRendered(stored.manifest)

        val assembled = M4bAssembler.assembleBook(storage, bookId, codec)
        outputFile.absoluteFile.parentFile?.mkdirs()
        if (outputFile.canonicalPath == assembled.canonicalPath) return@withContext outputFile
        val tmp = File(outputFile.absoluteFile.parentFile, "${outputFile.name}.tmp")
        if (tmp.isDirectory) throw IllegalStateException("Cannot write export temp file: $tmp")
        try {
            assembled.inputStream().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            Files.move(
                tmp.toPath(),
                outputFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            outputFile
        } catch (e: Throwable) {
            if (tmp.isFile) tmp.delete()
            throw e
        }
    }
}

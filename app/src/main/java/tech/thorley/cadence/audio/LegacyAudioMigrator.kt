package tech.thorley.cadence.audio

import tech.thorley.cadence.data.BookStorage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One-way migration of legacy persistent chapter WAVs into compact chapter M4Bs. */
object LegacyAudioMigrator {
    fun migrateAll(storage: BookStorage, codec: AudioCodec = AndroidM4bCodec()): Int {
        var converted = 0
        for (bookDir in storage.bookDirs()) {
            val bookId = bookDir.name
            try {
                val wavs = bookDir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith("chapter-") && it.name.endsWith(".wav") }
                    .orEmpty()
                if (wavs.isEmpty()) continue
                val durations = mutableMapOf<Int, Double>()
                for (wav in wavs) {
                    val index = wav.name.removePrefix("chapter-").removeSuffix(".wav").toIntOrNull()?.minus(1)
                        ?.takeIf { it >= 0 } ?: continue
                    val target = storage.chapterAudioFile(bookId, index)
                    if (!target.exists() || target.length() <= 0L) {
                        val tmp = File(target.parentFile, "${target.name}.migrate.tmp")
                        try {
                            val info = codec.encodeWavToM4b(wav.readBytes(), tmp)
                            require(info.durationSeconds > 0.0) { "Empty audio after migrating ${wav.name}" }
                            Files.move(
                                tmp.toPath(),
                                target.toPath(),
                                StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING
                            )
                            durations[index] = info.durationSeconds
                            converted++
                        } catch (e: Throwable) {
                            if (tmp.isFile) tmp.delete()
                            throw e
                        }
                    } else {
                        codec.inspect(target)?.let { durations[index] = it.durationSeconds }
                    }
                    if (target.exists() && target.length() > 0L) {
                        wav.delete()
                    }
                }
                runCatching {
                    val stored = storage.loadStoredBook(bookId)
                    val manifest = storage.rebuildManifest(
                        bookId = bookId,
                        book = stored.book,
                        coverMime = stored.manifest.coverMimeType,
                        previous = stored.manifest,
                        durations = durations
                    )
                    if (manifest.chapters.isNotEmpty() && manifest.renderedCount == manifest.chapters.size) {
                        M4bAssembler.assembleBook(storage, bookId, codec)
                    }
                }
            } catch (e: Throwable) {
                // Leave this book's legacy WAVs in place so playback/export can still fall back.
            }
        }
        return converted
    }
}

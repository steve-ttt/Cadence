package tech.thorley.cadence

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tech.thorley.cadence.audio.LegacyAudioMigrator
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.ingest.Book
import tech.thorley.cadence.ingest.Chapter
import tech.thorley.cadence.packaging.AndroidM4bExporter
import tech.thorley.cadence.render.BookRenderer
import tech.thorley.cadence.tts.MockTtsProvider
import tech.thorley.cadence.tts.WavAudio
import java.io.File

class M4bPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rendersChaptersAndAssemblesWholeBookM4b() = runBlocking {
        val storage = BookStorage(tempFolder.newFolder("books"))
        val codec = TestAudioCodec()
        val stored = storage.saveBook(
            Book(
                title = "Book",
                author = "Author",
                chapters = listOf(
                    Chapter(0, "Ch 1", "First chapter."),
                    Chapter(1, "Ch 2", "Second chapter.")
                )
            )
        )
        val manifest = BookRenderer(storage, codec).render(stored.id, MockTtsProvider(), "mock-v1", "Kore")
        assertEquals(2, manifest.renderedCount)
        assertTrue(storage.chapterAudioFile(stored.id, 0).name.endsWith(".m4b"))
        assertFalse(storage.chapterAudioFile(stored.id, 0).name.endsWith(".wav"))
        assertTrue(storage.bookAudioFile(stored.id).isFile)
        assertTrue(storage.totalAudioBytes() > 0L)

        val export = tempFolder.newFile("export.m4b")
        AndroidM4bExporter.exportBookToM4b(storage, stored.id, export, codec = codec)
        assertTrue(export.isFile)
        assertEquals(storage.bookAudioFile(stored.id).length(), export.length())

        val deleted = storage.clearRenderedAudio()
        assertTrue(deleted >= 3)
        assertEquals(0L, storage.totalAudioBytes())
    }

    @Test
    fun deletingBookRemovesItsStorageDirectory() {
        val storage = BookStorage(tempFolder.newFolder("books"))
        val stored = storage.saveBook(Book("To Remove", "Author", listOf(Chapter(0, "Ch 1", "Hello"))))
        assertTrue(storage.bookDir(stored.id).exists())
        storage.deleteBook(stored.id)
        assertEquals(false, storage.bookDir(stored.id).exists())
    }

    @Test
    fun exportFileNameIncludesSanitizedTitleAndAuthor() {
        assertEquals("accelerando-charles-stross.m4b", BookStorage.exportFileName("Accelerando", "Charles Stross"))
        assertEquals("book-title.m4b", BookStorage.exportFileName("Book Title", ""))
        assertEquals("audiobook.m4b", BookStorage.exportFileName("!!!", ""))
    }

    @Test
    fun migratesLegacyChapterWavsToM4bAndRemovesWavs() {
        val storage = BookStorage(tempFolder.newFolder("books"))
        val codec = TestAudioCodec()
        val stored = storage.saveBook(
            Book("Legacy", "Author", listOf(Chapter(0, "Ch 1", "Hello")))
        )
        val wav = WavAudio.pcmToWav(ByteArray(4800) { (it % 80).toByte() })
        File(storage.bookDir(stored.id), "chapter-001.wav").writeBytes(wav)

        val converted = LegacyAudioMigrator.migrateAll(storage, codec)
        assertEquals(1, converted)
        val legacy = File(storage.bookDir(stored.id), "chapter-001.wav")
        assertFalse(legacy.exists())
        val m4b = storage.chapterAudioFile(stored.id, 0)
        assertTrue(m4b.isFile)
        val reloaded = storage.loadStoredBook(stored.id)
        assertTrue(reloaded.manifest.chapters[0].rendered)
        assertEquals(0.1, reloaded.manifest.chapters[0].durationSeconds, 0.001)
        assertTrue(storage.bookAudioFile(stored.id).isFile)
    }
}

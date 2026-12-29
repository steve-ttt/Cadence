package tech.thorley.cadence

import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.ingest.Book
import tech.thorley.cadence.ingest.Chapter
import tech.thorley.cadence.render.BookRenderer
import tech.thorley.cadence.tts.MockTtsProvider
import tech.thorley.cadence.tts.TtsProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookRendererTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun renderIsResumableAndRespectsForceFlag() = runBlocking {
        val storage = BookStorage(tempFolder.newFolder("books"))
        val book = Book(
            title = "Test Book",
            author = "Author",
            chapters = listOf(
                Chapter(0, "Chapter 1", "First chapter text for testing."),
                Chapter(1, "Chapter 2", "Second chapter text for testing."),
                Chapter(2, "Chapter 3", "Third chapter text for testing.")
            )
        )
        val stored = storage.saveBook(book)
        val mock = MockTtsProvider()
        var synthCalls = 0
        val countingProvider = object : TtsProvider by mock {
            override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray {
                synthCalls++
                return mock.synthesize(text, model, voice)
            }
        }

        val renderer = BookRenderer(storage, TestAudioCodec())
        // Render only chapter 0 first
        val m1 = renderer.render(stored.id, countingProvider, model = "mock-v1", voice = "Kore", chapterIndices = listOf(0))
        assertEquals(1, synthCalls)
        assertEquals(1, m1.renderedCount)

        // Render all chapters without force -> chapter 0 skipped, chapters 1 and 2 rendered
        val m2 = renderer.render(stored.id, countingProvider, model = "mock-v1", voice = "Kore")
        assertEquals(3, synthCalls)
        assertEquals(3, m2.renderedCount)
        assertTrue(m2.chapters.all { it.rendered && it.durationSeconds > 0.0 })

        // Re-render all without force -> 0 new calls
        renderer.render(stored.id, countingProvider, model = "mock-v1", voice = "Kore", force = false)
        assertEquals(3, synthCalls)

        // Force re-render chapter 1 -> +1 call
        renderer.render(stored.id, countingProvider, model = "mock-v1", voice = "Puck", chapterIndices = listOf(1), force = true)
        assertEquals(4, synthCalls)
    }
}

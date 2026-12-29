package tech.thorley.cadence

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tech.thorley.cadence.audio.AndroidM4bCodec
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.ingest.Book
import tech.thorley.cadence.ingest.Chapter
import tech.thorley.cadence.packaging.M4bChapterWriter
import tech.thorley.cadence.render.BookRenderer
import tech.thorley.cadence.tts.MockTtsProvider
import tech.thorley.cadence.tts.WavAudio
import java.io.File

@RunWith(AndroidJUnit4::class)
class AndroidM4bPipelineTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun encodesRendersAndAssemblesRealM4bUsingMediaCodec() = runBlocking {
        val codec = AndroidM4bCodec()
        val dir = File(context.cacheDir, "m4b_pipeline_test_${System.nanoTime()}")
        dir.mkdirs()
        try {
            val wav = WavAudio.pcmToWav(ByteArray(24_000) { i -> ((i % 80) - 40).toByte() })
            val chunkA = File(dir, "a.m4b")
            val chunkB = File(dir, "b.m4b")
            val infoA = codec.encodeWavToM4b(wav, chunkA)
            val infoB = codec.encodeWavToM4b(wav, chunkB)
            assertTrue(infoA.durationSeconds > 0.4)
            assertTrue(chunkA.length() > 0L)
            assertNotNull(codec.inspect(chunkA))
            assertEquals(infoA.sampleRate, infoB.sampleRate)

            val chapter = File(dir, "chapter.m4b")
            val chapterInfo = codec.remuxM4bs(
                listOf(chunkA, chunkB),
                chapter,
                chapters = listOf(tech.thorley.cadence.packaging.ChapterMark("Chapter", 0L, 1000L)),
                metadata = tech.thorley.cadence.packaging.M4bMetadata("Test Book", "Author")
            )
            assertTrue(chapterInfo.durationSeconds > infoA.durationSeconds)
            val boxes = M4bChapterWriter.listTopLevelBoxes(chapter).map { it.type }
            assertEquals("ftyp", boxes.first())
            assertTrue(boxes.indexOf("moov") in 1 until boxes.indexOf("mdat"))

            // Full renderer pipeline with two chapters and automatic book M4B assembly.
            val storage = BookStorage(File(dir, "books"))
            val stored = storage.saveBook(
                Book(
                    title = "Test Book",
                    author = "Author",
                    chapters = listOf(
                        Chapter(0, "One", "First chapter text."),
                        Chapter(1, "Two", "Second chapter text.")
                    )
                )
            )
            val manifest = BookRenderer(storage, codec).render(stored.id, MockTtsProvider(), "mock-v1", "Kore")
            assertEquals(2, manifest.renderedCount)
            assertTrue(manifest.chapters.all { it.rendered && it.durationSeconds > 0.0 })
            assertTrue(storage.chapterAudioFile(stored.id, 0).isFile)
            assertTrue(storage.chapterAudioFile(stored.id, 1).isFile)
            assertTrue(storage.bookAudioFile(stored.id).isFile)
            assertNotNull(codec.inspect(storage.bookAudioFile(stored.id)))
            assertFalse(storage.bookDir(stored.id).listFiles().orEmpty().any { it.name.endsWith(".wav") })
        } finally {
            dir.deleteRecursively()
        }
    }
}

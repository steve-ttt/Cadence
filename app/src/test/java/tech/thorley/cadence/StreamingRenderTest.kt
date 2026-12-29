package tech.thorley.cadence

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.ingest.Book
import tech.thorley.cadence.ingest.Chapter
import tech.thorley.cadence.render.BookRenderer
import tech.thorley.cadence.tts.MockTtsProvider
import tech.thorley.cadence.tts.TtsException
import tech.thorley.cadence.tts.TtsProvider
import tech.thorley.cadence.tts.WavAudio
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class StreamingRenderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun chunk(id: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
        out.write(data)
        if (data.size % 2 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun withExtraChunks(wav: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(wav, 0, 12)
        out.write(chunk("JUNK", byteArrayOf(1, 2, 3)))
        out.write(wav, 12, 24)
        out.write(chunk("LIST", "INFO".toByteArray()))
        out.write(chunk("fact", ByteArray(4)))
        out.write(wav, 36, wav.size - 36)
        out.write(chunk("LIST", "trailing".toByteArray()))
        val bytes = out.toByteArray()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, bytes.size - 8)
        return bytes
    }

    private fun file(name: String, bytes: ByteArray): File =
        File(tempFolder.root, name).apply { writeBytes(bytes) }

    @Test
    fun streamingConcatMatchesInMemoryConcatWithExtraChunks() {
        val first = withExtraChunks(WavAudio.pcmToWav(ByteArray(150_000) { (it % 127).toByte() }, 22_050, 2, 16))
        val second = withExtraChunks(WavAudio.pcmToWav(ByteArray(1000) { (it % 31).toByte() }, 22_050, 2, 16))
        val inputs = listOf(file("a.wav", first), file("b.wav", second))
        val output = file("chapter.wav", byteArrayOf(9))

        WavAudio.concatWavFiles(inputs, output)

        val expected = WavAudio.concatWavs(listOf(first, second))
        val actual = output.readBytes()
        assertArrayEquals(expected, actual)
        val header = ByteBuffer.wrap(actual).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(actual, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(actual, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(actual, 36, 4, Charsets.US_ASCII))
        assertEquals(36 + 151_000, header.getInt(4))
        assertEquals(151_000, header.getInt(40))
        assertEquals(44L + 151_000, output.length())
        assertEquals(151_000.0 / (22_050 * 4), WavAudio.durationSeconds(output), 0.000001)
        assertFalse(File(tempFolder.root, "chapter.wav.tmp").exists())
    }

    @Test
    fun streamingConcatRejectsMismatchedFormatsAndPreservesOutput() {
        val a = file("a.wav", WavAudio.pcmToWav(ByteArray(100)))
        val output = file("chapter.wav", byteArrayOf(1, 2, 3))
        val mismatches = listOf(
            WavAudio.pcmToWav(ByteArray(100), sampleRate = 16_000),
            WavAudio.pcmToWav(ByteArray(100), channels = 2),
            WavAudio.pcmToWav(ByteArray(100), bitsPerSample = 8),
            "not a wav file".toByteArray()
        )
        for (bad in mismatches) {
            val b = file("b.wav", bad)
            assertThrows(IllegalArgumentException::class.java) {
                WavAudio.concatWavFiles(listOf(a, b), output)
            }
            assertArrayEquals(byteArrayOf(1, 2, 3), output.readBytes())
            assertFalse(File(tempFolder.root, "chapter.wav.tmp").exists())
        }
    }

    private class Fixture(val storage: BookStorage, val id: String) {
        val codec = TestAudioCodec()
        val mock = MockTtsProvider()
        val calls = mutableListOf<String>()
        var failAt: String? = null
        var voiceMarker = 1
        val cache = File(storage.bookDir(id), "chunks/ch_007")
        val finalFile = storage.chapterAudioFile(id, 7)
        fun wav(text: String) = WavAudio.pcmToWav(ByteArray(200) { (text[0].code + voiceMarker).toByte() })
        val provider = object : TtsProvider by mock {
            override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray {
                calls.add(text)
                if (text == failAt) throw TtsException("interrupted")
                return wav(text)
            }
        }
    }

    private val parts = listOf("a".repeat(10), "b".repeat(10), "c".repeat(10))

    private fun fixture(): Fixture {
        val storage = BookStorage(tempFolder.newFolder("books"))
        val chapters = (0..7).map { Chapter(it, "Chapter $it", if (it == 7) parts.joinToString("") else "") }
        val stored = storage.saveBook(Book("Long Chapter", "Author", chapters))
        return Fixture(storage, stored.id)
    }

    private fun renderLong(f: Fixture, force: Boolean = false) = runBlocking {
        BookRenderer(f.storage, f.codec).render(f.id, f.provider, "mock-v1", "Kore", chapterIndices = listOf(7), force = force, maxChunkChars = 10)
    }

    private fun expectedChapterPayload(f: Fixture): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(f.wav(it)) }
        return out.toByteArray()
    }

    @Test
    fun resumesOnlyMissingChunksAndCleansCacheAfterCommit() {
        val f = fixture()
        f.failAt = parts[2]
        assertThrows(TtsException::class.java) { renderLong(f) }
        assertEquals(parts, f.calls)
        assertFalse(f.finalFile.exists())
        for (i in 0..1) {
            assertArrayEquals(f.wav(parts[i]), TestAudioCodec.payload(File(f.cache, "chunk_%03d.m4b".format(i))))
        }
        assertFalse(File(f.cache, "chunk_002.m4b").exists())

        f.calls.clear()
        f.failAt = null
        val manifest = renderLong(f)
        assertEquals(listOf(parts[2]), f.calls)
        assertArrayEquals(expectedChapterPayload(f), TestAudioCodec.payload(f.finalFile))
        assertTrue(f.finalFile.name.endsWith(".m4b"))
        assertEquals(600.0 / 48_000, manifest.chapters[7].durationSeconds, 0.000001)
        assertFalse(f.cache.exists())
        assertFalse(f.finalFile.parentFile.listFiles().orEmpty().any { it.name.endsWith(".wav") })
    }

    @Test
    fun forceRerendersCachedChunks() {
        val f = fixture()
        f.failAt = parts[2]
        assertThrows(TtsException::class.java) { renderLong(f) }
        f.failAt = null
        f.calls.clear()
        f.voiceMarker = 2

        renderLong(f, force = true)

        assertEquals(parts, f.calls)
        assertArrayEquals(expectedChapterPayload(f), TestAudioCodec.payload(f.finalFile))
        assertFalse(f.cache.exists())
    }

    @Test
    fun invalidCachedChunksAreRegeneratedAndCommitFailureKeepsCache() {
        val f = fixture()
        f.failAt = parts[2]
        assertThrows(TtsException::class.java) { renderLong(f) }
        File(f.cache, "chunk_000.m4b").writeBytes(ByteArray(60))
        f.failAt = null
        f.calls.clear()

        // Block the temporary output file to make writing the final chapter fail.
        val blocked = File(f.finalFile.parentFile, f.finalFile.name + ".tmp")
        blocked.mkdirs()
        File(blocked, "blocker").writeText("x")
        assertThrows(Exception::class.java) { renderLong(f) }
        assertEquals(listOf(parts[0], parts[2]), f.calls)
        for (i in 0..2) assertTrue(File(f.cache, "chunk_%03d.m4b".format(i)).exists())
        assertFalse(f.finalFile.exists())

        blocked.deleteRecursively()
        f.calls.clear()
        renderLong(f)
        assertTrue(f.calls.isEmpty())
        assertTrue(f.finalFile.isFile)
        assertFalse(f.cache.exists())
    }
}

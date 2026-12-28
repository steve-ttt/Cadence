package tech.thorley.cadence

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tech.thorley.cadence.data.BookManifest
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.data.ChapterStatus
import tech.thorley.cadence.data.FailClosedKeyVault
import tech.thorley.cadence.data.PlaybackProgress
import tech.thorley.cadence.ingest.Book
import tech.thorley.cadence.ingest.Chapter
import tech.thorley.cadence.ingest.EbookIngestor
import tech.thorley.cadence.ingest.HtmlBlockParser
import tech.thorley.cadence.packaging.AndroidM4bExporter
import tech.thorley.cadence.packaging.ChapterMark
import tech.thorley.cadence.packaging.M4bChapterWriter
import tech.thorley.cadence.packaging.M4bMetadata
import tech.thorley.cadence.tts.WavAudio
import java.io.File

class QaPhase1FixesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fixture(name: String): File {
        val candidates = listOf(
            File("../fixtures/$name"),
            File("../../fixtures/$name"),
            File("/workspace/ebook-audiobook/fixtures/$name")
        )
        return candidates.first { it.exists() }
    }

    @Test
    fun wavParseHeaderFileReadsFullThreeSecondPcmLength() {
        val wavFile = tempFolder.newFile("three_sec.wav")
        val gen = ProcessBuilder(
            "ffmpeg", "-v", "error", "-y",
            "-f", "lavfi", "-i", "sine=frequency=440:duration=3:sample_rate=24000",
            "-ac", "1", "-c:a", "pcm_s16le",
            wavFile.absolutePath
        ).redirectErrorStream(true).start()
        assertEquals(0, gen.waitFor())

        val info = WavAudio.parseHeader(wavFile)
        assertEquals(24_000, info.sampleRate)
        assertEquals(1, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals("3s 24kHz 16-bit mono WAV must have 144,000 PCM bytes", 144_000L, info.dataSize)
        assertEquals(3.0, info.durationSeconds, 0.001)

        var totalRead = 0L
        val buf = ByteArray(8192)
        WavAudio.openPcmStream(wavFile).use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                totalRead += n
            }
        }
        assertEquals(144_000L, totalRead)
    }

    @Test
    fun htmlEntityDecodingIsCompleteAndCaseSensitive() {
        val raw = "Fe&ograve;rag, raison d'&ecirc;tre, Alb&igrave;, &Mu;-commerce, caf&eacute;, &Egrave;ze, &egrave;ze, na&iuml;ve, pi&ntilde;ata, &Aring;ngstr&ouml;m, &szlig;."
        val expected = "Fe\u00F2rag, raison d'\u00EAtre, Alb\u00EC, \u039C-commerce, caf\u00E9, \u00C8ze, \u00E8ze, na\u00EFve, pi\u00F1ata, \u00C5ngstr\u00F6m, \u00DF."
        assertEquals(expected, HtmlBlockParser.decodeEntities(raw))

        val book = EbookIngestor.loadBook(fixture("accelerando.html"))
        val allText = book.chapters.joinToString("\n\n") { it.text }
        assertTrue(allText.contains("For Fe\u00F2rag, with love"))
        assertTrue(allText.contains("raison d'\u00EAtre"))
        assertTrue(allText.contains("\u039C-commerce"))
        assertTrue(allText.contains("Alb\u00EC"))
        assertFalse(allText.contains("&ograve;"))
        assertFalse(allText.contains("&ecirc;"))
        assertFalse(allText.contains("&igrave;"))
        assertFalse(allText.contains("&Mu;"))
    }

    @Test
    fun m4bWriterTruncatesLongUtf8TitleOnCodepointBoundary() {
        val baseMp4 = tempFolder.newFile("base_utf8.mp4")
        val outM4b = tempFolder.newFile("out_utf8.m4b")
        val gen = ProcessBuilder(
            "ffmpeg", "-y", "-v", "error",
            "-f", "lavfi", "-i", "sine=frequency=220:duration=2",
            "-c:a", "aac", "-b:a", "64k",
            baseMp4.absolutePath
        ).redirectErrorStream(true).start()
        assertEquals(0, gen.waitFor())

        val longTitle = "\u00E9".repeat(140)
        val truncated = M4bChapterWriter.truncateUtf8(longTitle, 255)
        assertTrue(truncated.toByteArray(Charsets.UTF_8).size <= 255)
        assertEquals(127, truncated.length)

        M4bChapterWriter.write(
            baseMp4,
            outM4b,
            listOf(ChapterMark(longTitle, 0L, 2000L)),
            M4bMetadata("UTF8 Test")
        )
        val probe = ProcessBuilder(
            "ffprobe", "-v", "error", "-show_chapters", "-of", "json", outM4b.absolutePath
        ).redirectErrorStream(true).start()
        val out = probe.inputStream.bufferedReader().readText()
        assertEquals(0, probe.waitFor())
        val title = JSONObject(out).getJSONArray("chapters").getJSONObject(0).getJSONObject("tags").getString("title")
        assertFalse("Truncated UTF-8 title must not contain U+FFFD replacement char", title.contains('\uFFFD'))
        assertEquals(truncated, title)
    }

    @Test(expected = IllegalArgumentException::class)
    fun m4bWriterRejectsMoreThan255Chapters() {
        val baseMp4 = tempFolder.newFile("base_256.mp4")
        val outM4b = tempFolder.newFile("out_256.m4b")
        val gen = ProcessBuilder(
            "ffmpeg", "-y", "-v", "error",
            "-f", "lavfi", "-i", "sine=frequency=220:duration=2",
            "-c:a", "aac", "-b:a", "64k",
            baseMp4.absolutePath
        ).redirectErrorStream(true).start()
        assertEquals(0, gen.waitFor())

        val tooMany = (0 until 256).map { i -> ChapterMark("Ch " + (i + 1), i * 10L, (i + 1) * 10L) }
        M4bChapterWriter.write(baseMp4, outM4b, tooMany, M4bMetadata("Too Many"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun exporterRejectsPartiallyRenderedBook() {
        val partial = BookManifest(
            id = "partial",
            title = "Partial",
            author = "Author",
            hasCover = false,
            coverMimeType = null,
            chapters = listOf(
                ChapterStatus(0, "Ch 1", 100, true, "chapter-001.wav", 2.0),
                ChapterStatus(1, "Ch 2", 100, false, "chapter-002.wav", 0.0)
            )
        )
        AndroidM4bExporter.requireAllChaptersRendered(partial)
    }

    @Test
    fun bookStorageClampsSpeedToUiRange() {
        val storage = BookStorage(tempFolder.newFolder("books"))
        val stored = storage.saveBook(Book("Speed", "Auth", listOf(Chapter(0, "Ch 1", "Hello"))))

        storage.saveProgress(stored.id, PlaybackProgress(0, 0L, 0.25f))
        assertEquals(0.75f, storage.loadProgress(stored.id).speed, 0.001f)

        storage.saveProgress(stored.id, PlaybackProgress(0, 0L, 3.0f))
        assertEquals(2.0f, storage.loadProgress(stored.id).speed, 0.001f)
    }

    @Test(expected = IllegalStateException::class)
    fun failClosedKeyVaultRefusesToStoreKeyInPlaintext() {
        val vault = FailClosedKeyVault("Keystore unavailable")
        assertFalse(vault.isAvailable)
        assertEquals("", vault.getApiKey())
        vault.setApiKey("AIza-secret")
    }
}

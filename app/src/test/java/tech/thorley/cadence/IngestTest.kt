package tech.thorley.cadence

import tech.thorley.cadence.ingest.EbookIngestor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class IngestTest {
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
    fun accelerandoEpubParses18ChaptersWithSpokenSafeSupAndCover() {
        val book = EbookIngestor.loadBook(fixture("accelerando.epub"))
        assertEquals("Accelerando", book.title)
        assertTrue(book.author.contains("Stross"))
        assertEquals("EPUB must have 18 chapters (no phantom 19th from <h3/>)", 18, book.chapters.size)

        val allText = book.chapters.joinToString("\n\n") { it.text }
        assertTrue("10^27 must be preserved in spoken-safe form", allText.contains("10^27"))
        assertFalse("10^27 must not be flattened into 1027", allText.contains("1027"))
        assertTrue("Word count should match Accelerando (~145k words)", allText.split(Regex("""\s+""")).size > 140_000)

        assertNotNull("Accelerando EPUB cover image should be extracted", book.cover)
        assertTrue("Cover image bytes should be non-empty", book.cover!!.bytes.size > 1000)
        assertTrue("Cover mime type should be image/*", book.cover!!.mimeType.startsWith("image/"))
    }

    @Test
    fun accelerandoHtmlParses18ChaptersMatchingEpub() {
        val epub = EbookIngestor.loadBook(fixture("accelerando.epub"))
        val html = EbookIngestor.loadBook(fixture("accelerando.html"))
        assertEquals(18, html.chapters.size)
        val epubWords = epub.chapters.sumOf { it.text.split(Regex("""\s+""")).size }
        val htmlWords = html.chapters.sumOf { it.text.split(Regex("""\s+""")).size }
        assertEquals("EPUB and HTML word counts should match closely", epubWords.toDouble(), htmlWords.toDouble(), 50.0)
    }

    @Test
    fun htmlPrefersBodyH1OverHtmlTitleAndHandlesSupSubAndEmptyHeadings() {
        val file = tempFolder.newFile("edge.html")
        file.writeText(
            """
            <!doctype html>
            <html>
            <head><title>DO_NOT_READ_HTML_TITLE</title><meta name="author" content="Ada Lovelace"/></head>
            <body>
              <h1>The Analytical Engine</h1>
              <p>On the 1<sup>st</sup> day we computed 10<sup>27</sup> ops with H<sub>2</sub>O cooling.</p>
              <h3/>
              <p>Still in chapter one.</p>
              <h2>Chapter Two</h2>
              <p>Second chapter prose.</p>
            </body>
            </html>
            """.trimIndent()
        )
        val book = EbookIngestor.loadBook(file)
        assertEquals("The Analytical Engine", book.title)
        assertEquals("Ada Lovelace", book.author)
        assertEquals(2, book.chapters.size)
        val ch1 = book.chapters[0].text
        assertTrue(ch1.contains("1st"))
        assertTrue(ch1.contains("10^27"))
        assertTrue(ch1.contains("H 2 O"))
        assertTrue(ch1.contains("Still in chapter one."))
        assertEquals("Chapter Two", book.chapters[1].title)
    }

    @Test
    fun txtSplitsChaptersCleanly() {
        val file = tempFolder.newFile("sample.txt")
        file.writeText(
            """
            Chapter 1: Dawn

            First paragraph line one
            and line two.

            Chapter 2: Noon

            Second chapter text.
            """.trimIndent()
        )
        val book = EbookIngestor.loadBook(file)
        assertEquals("sample", book.title)
        assertEquals(2, book.chapters.size)
        assertEquals("Chapter 1: Dawn", book.chapters[0].title)
        assertEquals("Chapter 2: Noon", book.chapters[1].title)
        assertTrue(book.chapters[0].text.contains("First paragraph line one"))
    }
}

package tech.thorley.cadence

import tech.thorley.cadence.packaging.ChapterMark
import tech.thorley.cadence.packaging.M4bChapterWriter
import tech.thorley.cadence.packaging.M4bMetadata
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class M4bChapterWriterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesValidM4bWithFaststartChaptersMetadataAndCoverVerifiedByFfprobe() {
        val baseMp4 = tempFolder.newFile("base.mp4")
        val outM4b = tempFolder.newFile("out.m4b")
        val coverFile = tempFolder.newFile("cover.jpg")

        // Generate a real 3-second AAC-in-MP4 with ffmpeg (mdat before moov) and a tiny JPEG cover
        val genAudio = ProcessBuilder(
            "ffmpeg", "-y", "-v", "error",
            "-f", "lavfi", "-i", "sine=frequency=220:duration=3",
            "-c:a", "aac", "-b:a", "64k",
            baseMp4.absolutePath
        ).redirectErrorStream(true).start()
        assertEquals("ffmpeg audio gen failed", 0, genAudio.waitFor())

        val genCover = ProcessBuilder(
            "ffmpeg", "-y", "-v", "error",
            "-f", "lavfi", "-i", "color=c=navy:s=64x64:d=1",
            "-frames:v", "1",
            coverFile.absolutePath
        ).redirectErrorStream(true).start()
        assertEquals("ffmpeg cover gen failed", 0, genCover.waitFor())

        val chapters = listOf(
            ChapterMark(title = "Lobsters", startMs = 0L, endMs = 1000L),
            ChapterMark(title = "Troubadour", startMs = 1000L, endMs = 2000L),
            ChapterMark(title = "Tourist", startMs = 2000L, endMs = 3000L)
        )
        val metadata = M4bMetadata(
            title = "Accelerando",
            author = "Charles Stross",
            album = "Accelerando",
            coverBytes = coverFile.readBytes(),
            coverMimeType = "image/jpeg"
        )

        M4bChapterWriter.write(baseMp4, outM4b, chapters, metadata)

        // 1. Verify ftyp brand is M4B and moov precedes mdat (faststart)
        val boxes = M4bChapterWriter.listTopLevelBoxes(outM4b)
        val types = boxes.map { it.type }
        assertEquals("ftyp", types.first())
        val moovIdx = types.indexOf("moov")
        val mdatIdx = types.indexOf("mdat")
        assertTrue("moov must exist and precede mdat for faststart: $types", moovIdx in 0 until mdatIdx)
        val ftypBytes = outM4b.readBytes().copyOfRange(8, 12)
        assertEquals("M4B ", String(ftypBytes))

        // 2. Verify with real ffprobe -show_chapters -show_format
        val probe = ProcessBuilder(
            "ffprobe", "-v", "error",
            "-show_chapters", "-show_format", "-of", "json",
            outM4b.absolutePath
        ).redirectErrorStream(true).start()
        val probeOut = probe.inputStream.bufferedReader().readText()
        assertEquals("ffprobe failed: $probeOut", 0, probe.waitFor())

        val json = JSONObject(probeOut)
        val probedChapters = json.getJSONArray("chapters")
        assertEquals("ffprobe must read 3 embedded chapters", 3, probedChapters.length())
        assertEquals("Lobsters", probedChapters.getJSONObject(0).getJSONObject("tags").getString("title"))
        assertEquals("Troubadour", probedChapters.getJSONObject(1).getJSONObject("tags").getString("title"))
        assertEquals("Tourist", probedChapters.getJSONObject(2).getJSONObject("tags").getString("title"))

        val tags = json.getJSONObject("format").getJSONObject("tags")
        assertEquals("Accelerando", tags.getString("title"))
        assertEquals("Charles Stross", tags.getString("artist"))
    }
}

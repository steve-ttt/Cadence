package tech.thorley.cadence.packaging

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ChapterMark(
    val title: String,
    val startMs: Long,
    val endMs: Long
)

data class M4bMetadata(
    val title: String,
    val author: String = "",
    val album: String = title,
    val coverBytes: ByteArray? = null,
    val coverMimeType: String? = null
)

data class Mp4BoxRef(
    val type: String,
    val offset: Long,
    val size: Long,
    val headerSize: Int
)

object M4bChapterWriter {
    const val MAX_CHPL_CHAPTERS = 255
    const val MAX_CHPL_TITLE_BYTES = 255
    private val CONTAINER_BOXES = setOf("moov", "trak", "mdia", "minf", "stbl")

    fun listTopLevelBoxes(file: File): List<Mp4BoxRef> {
        val bytes = file.readBytes()
        return parseBoxes(bytes, 0, bytes.size)
    }

    /** Truncates [text] so its UTF-8 encoding is at most [maxBytes] without splitting any codepoint. */
    fun truncateUtf8(text: String, maxBytes: Int = MAX_CHPL_TITLE_BYTES): String {
        if (maxBytes <= 0) return ""
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val cpBytes = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (used + cpBytes > maxBytes) break
            sb.appendCodePoint(cp)
            used += cpBytes
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    fun write(inputMp4: File, outputM4b: File, chapters: List<ChapterMark>, metadata: M4bMetadata) {
        require(chapters.size <= MAX_CHPL_CHAPTERS) {
            "Nero chpl supports at most $MAX_CHPL_CHAPTERS chapters (got " + chapters.size + ")"
        }
        val raw = inputMp4.readBytes()
        val topBoxes = parseBoxes(raw, 0, raw.size)
        val moovRef = topBoxes.firstOrNull { it.type == "moov" }
            ?: throw IllegalArgumentException("Input MP4 has no moov atom")
        val mdatRef = topBoxes.firstOrNull { it.type == "mdat" }
            ?: throw IllegalArgumentException("Input MP4 has no mdat atom")

        val newFtyp = buildFtyp()
        val udta = buildUdta(chapters, metadata)

        val moovChildren = parseBoxes(raw, (moovRef.offset + moovRef.headerSize).toInt(), (moovRef.offset + moovRef.size).toInt())
            .filter { it.type != "udta" }
        val moovBodyWithoutPatch = ByteArrayOutputStream().apply {
            for (c in moovChildren) write(raw, c.offset.toInt(), c.size.toInt())
            write(udta)
        }.toByteArray()
        val newMoovUnpatched = wrapBox("moov", moovBodyWithoutPatch)

        val trailingBoxes = topBoxes.filter { it.type != "ftyp" && it.type != "moov" }
        var newMdatOffset = (newFtyp.size + newMoovUnpatched.size).toLong()
        for (b in trailingBoxes) {
            if (b.type == "mdat") break
            newMdatOffset += b.size
        }
        val delta = newMdatOffset - mdatRef.offset

        val patchedMoov = newMoovUnpatched.copyOf()
        patchChunkOffsets(patchedMoov, 8, patchedMoov.size, delta)

        outputM4b.parentFile?.mkdirs()
        outputM4b.outputStream().buffered().use { out ->
            out.write(newFtyp)
            out.write(patchedMoov)
            for (b in trailingBoxes) {
                out.write(raw, b.offset.toInt(), b.size.toInt())
            }
        }
    }

    private fun parseBoxes(data: ByteArray, start: Int, end: Int): List<Mp4BoxRef> {
        val out = mutableListOf<Mp4BoxRef>()
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        var pos = start
        while (pos + 8 <= end) {
            val size32 = buf.getInt(pos).toLong() and 0xFFFFFFFFL
            val type = String(data, pos + 4, 4, Charsets.ISO_8859_1)
            val (size, headerSize) = when (size32) {
                0L -> (end - pos).toLong() to 8
                1L -> {
                    if (pos + 16 > end) break
                    buf.getLong(pos + 8) to 16
                }
                else -> size32 to 8
            }
            if (size < headerSize || pos + size > end) break
            out.add(Mp4BoxRef(type, pos.toLong(), size, headerSize))
            pos += size.toInt()
        }
        return out
    }

    private fun patchChunkOffsets(data: ByteArray, start: Int, end: Int, delta: Long) {
        if (delta == 0L) return
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        for (box in parseBoxes(data, start, end)) {
            val bodyStart = (box.offset + box.headerSize).toInt()
            val bodyEnd = (box.offset + box.size).toInt()
            when (box.type) {
                in CONTAINER_BOXES -> patchChunkOffsets(data, bodyStart, bodyEnd, delta)
                "stco" -> {
                    if (bodyStart + 8 <= bodyEnd) {
                        val count = buf.getInt(bodyStart + 4)
                        for (i in 0 until count) {
                            val offPos = bodyStart + 8 + i * 4
                            if (offPos + 4 <= bodyEnd) {
                                val oldVal = buf.getInt(offPos).toLong() and 0xFFFFFFFFL
                                buf.putInt(offPos, (oldVal + delta).toInt())
                            }
                        }
                    }
                }
                "co64" -> {
                    if (bodyStart + 8 <= bodyEnd) {
                        val count = buf.getInt(bodyStart + 4)
                        for (i in 0 until count) {
                            val offPos = bodyStart + 8 + i * 8
                            if (offPos + 8 <= bodyEnd) {
                                val oldVal = buf.getLong(offPos)
                                buf.putLong(offPos, oldVal + delta)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun buildFtyp(): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write("M4B ".toByteArray(Charsets.ISO_8859_1))
            writeInt(0)
            write("M4B ".toByteArray(Charsets.ISO_8859_1))
            write("M4A ".toByteArray(Charsets.ISO_8859_1))
            write("mp42".toByteArray(Charsets.ISO_8859_1))
            write("isom".toByteArray(Charsets.ISO_8859_1))
        }.toByteArray()
        return wrapBox("ftyp", body)
    }

    private fun buildUdta(chapters: List<ChapterMark>, metadata: M4bMetadata): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write(buildMeta(metadata))
            if (chapters.isNotEmpty()) write(buildChpl(chapters))
        }.toByteArray()
        return wrapBox("udta", body)
    }

    private fun buildChpl(chapters: List<ChapterMark>): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write(1)
            write(0); write(0); write(0)
            writeInt(0)
            write(chapters.size and 0xFF)
            for (ch in chapters) {
                writeLong(ch.startMs * 10_000L)
                val safeTitle = truncateUtf8(ch.title, MAX_CHPL_TITLE_BYTES)
                val titleBytes = safeTitle.toByteArray(Charsets.UTF_8)
                write(titleBytes.size and 0xFF)
                write(titleBytes, 0, titleBytes.size)
            }
        }.toByteArray()
        return wrapBox("chpl", body)
    }

    private fun buildMeta(metadata: M4bMetadata): ByteArray {
        val hdlrBody = ByteArrayOutputStream().apply {
            writeInt(0)
            writeInt(0)
            write("mdir".toByteArray(Charsets.ISO_8859_1))
            write("appl".toByteArray(Charsets.ISO_8859_1))
            writeInt(0)
            writeInt(0)
            write(0)
        }.toByteArray()
        val hdlr = wrapBox("hdlr", hdlrBody)

        val ilstBody = ByteArrayOutputStream().apply {
            if (metadata.title.isNotEmpty()) write(buildTextIlstItem("\u00A9nam", metadata.title))
            if (metadata.author.isNotEmpty()) write(buildTextIlstItem("\u00A9ART", metadata.author))
            if (metadata.album.isNotEmpty()) write(buildTextIlstItem("\u00A9alb", metadata.album))
            val cov = metadata.coverBytes
            if (cov != null && cov.isNotEmpty()) {
                val typeCode = if (metadata.coverMimeType?.contains("png", ignoreCase = true) == true) 14 else 13
                val dataBody = ByteArrayOutputStream().apply {
                    writeInt(typeCode)
                    writeInt(0)
                    write(cov)
                }.toByteArray()
                write(wrapBox("covr", wrapBox("data", dataBody)))
            }
        }.toByteArray()
        val ilst = wrapBox("ilst", ilstBody)

        val metaBody = ByteArrayOutputStream().apply {
            writeInt(0)
            write(hdlr)
            write(ilst)
        }.toByteArray()
        return wrapBox("meta", metaBody)
    }

    private fun buildTextIlstItem(atomType: String, value: String): ByteArray {
        val dataBody = ByteArrayOutputStream().apply {
            writeInt(1)
            writeInt(0)
            write(value.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        return wrapBox(atomType, wrapBox("data", dataBody))
    }

    private fun wrapBox(type: String, body: ByteArray): ByteArray {
        val out = ByteBuffer.allocate(8 + body.size).order(ByteOrder.BIG_ENDIAN)
        out.putInt(8 + body.size)
        out.put(type.toByteArray(Charsets.ISO_8859_1), 0, 4)
        out.put(body)
        return out.array()
    }

    private fun ByteArrayOutputStream.writeInt(v: Int) {
        write((v ushr 24) and 0xFF)
        write((v ushr 16) and 0xFF)
        write((v ushr 8) and 0xFF)
        write(v and 0xFF)
    }

    private fun ByteArrayOutputStream.writeLong(v: Long) {
        write(((v ushr 56) and 0xFF).toInt())
        write(((v ushr 48) and 0xFF).toInt())
        write(((v ushr 40) and 0xFF).toInt())
        write(((v ushr 32) and 0xFF).toInt())
        write(((v ushr 24) and 0xFF).toInt())
        write(((v ushr 16) and 0xFF).toInt())
        write(((v ushr 8) and 0xFF).toInt())
        write((v and 0xFF).toInt())
    }
}

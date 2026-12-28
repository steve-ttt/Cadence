package tech.thorley.cadence.tts

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object WavAudio {
    const val SAMPLE_RATE = 24_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    fun pcmToWav(
        pcm: ByteArray,
        sampleRate: Int = SAMPLE_RATE,
        channels: Int = CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcm.size
        val out = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(36 + dataSize)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.putShort(1)
        out.putShort(channels.toShort())
        out.putInt(sampleRate)
        out.putInt(byteRate)
        out.putShort(blockAlign.toShort())
        out.putShort(bitsPerSample.toShort())
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(dataSize)
        out.put(pcm)
        return out.array()
    }

    data class WavInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long
    ) {
        val durationSeconds: Double
            get() {
                val bytesPerSec = sampleRate.toLong() * channels * (bitsPerSample / 8)
                return if (bytesPerSec <= 0L) 0.0 else dataSize.toDouble() / bytesPerSec.toDouble()
            }
    }

    fun parseHeader(wav: ByteArray): WavInfo {
        require(wav.size >= 44) { "WAV too short: " + wav.size + " bytes" }
        require(String(wav, 0, 4, Charsets.US_ASCII) == "RIFF") { "Not a RIFF WAV" }
        require(String(wav, 8, 4, Charsets.US_ASCII) == "WAVE") { "Not a WAVE file" }
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var sampleRate = SAMPLE_RATE
        var channels = CHANNELS
        var bitsPerSample = BITS_PER_SAMPLE
        var dataOffset = 44L
        var dataSize = (wav.size - 44).toLong()
        while (pos + 8 <= wav.size) {
            val id = String(wav, pos, 4, Charsets.US_ASCII)
            val size = buf.getInt(pos + 4).toLong() and 0xFFFFFFFFL
            if (id == "fmt " && pos + 24 <= wav.size) {
                channels = buf.getShort(pos + 10).toInt() and 0xFFFF
                sampleRate = buf.getInt(pos + 12)
                bitsPerSample = buf.getShort(pos + 22).toInt() and 0xFFFF
            } else if (id == "data") {
                dataOffset = (pos + 8).toLong()
                dataSize = minOf(size, (wav.size - (pos + 8)).toLong()).coerceAtLeast(0L)
                break
            }
            val step = 8L + size + (size and 1L)
            if (step <= 0L || pos + step > wav.size) break
            pos += step.toInt()
        }
        return WavInfo(sampleRate, channels, bitsPerSample, dataOffset, dataSize)
    }

    /**
     * Parses a WAV file header by walking RIFF chunks directly on disk, supporting arbitrary
     * metadata chunks (e.g. LIST/INFO) before the data chunk and returning the true PCM byte length.
     */
    fun parseHeader(file: File): WavInfo {
        val fileLen = file.length()
        require(file.exists() && fileLen >= 44L) { "WAV file too short or missing: " + file.name }
        RandomAccessFile(file, "r").use { raf ->
            val riff = ByteArray(12)
            raf.readFully(riff)
            require(String(riff, 0, 4, Charsets.US_ASCII) == "RIFF") { "Not a RIFF WAV" }
            require(String(riff, 8, 4, Charsets.US_ASCII) == "WAVE") { "Not a WAVE file" }

            var pos = 12L
            var sampleRate = SAMPLE_RATE
            var channels = CHANNELS
            var bitsPerSample = BITS_PER_SAMPLE
            var dataOffset = -1L
            var dataSize = 0L
            val chunkHdr = ByteArray(8)
            val hdrBuf = ByteBuffer.wrap(chunkHdr).order(ByteOrder.LITTLE_ENDIAN)

            while (pos + 8L <= fileLen) {
                raf.seek(pos)
                raf.readFully(chunkHdr)
                val id = String(chunkHdr, 0, 4, Charsets.US_ASCII)
                val size = hdrBuf.getInt(4).toLong() and 0xFFFFFFFFL
                if (id == "fmt " && size >= 16L && pos + 8L + 16L <= fileLen) {
                    val fmt = ByteArray(16)
                    raf.readFully(fmt)
                    val fb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    channels = fb.getShort(2).toInt() and 0xFFFF
                    sampleRate = fb.getInt(4)
                    bitsPerSample = fb.getShort(14).toInt() and 0xFFFF
                } else if (id == "data") {
                    dataOffset = pos + 8L
                    val available = (fileLen - dataOffset).coerceAtLeast(0L)
                    dataSize = if (size > 0L) minOf(size, available) else available
                    break
                }
                val nextPos = pos + 8L + size + (size and 1L)
                if (nextPos <= pos) break
                pos = nextPos
            }
            require(dataOffset >= 0L) { "WAV file has no data chunk: " + file.name }
            return WavInfo(sampleRate, channels, bitsPerSample, dataOffset, dataSize)
        }
    }

    /** Opens a bounded InputStream over only the raw PCM bytes of the WAV file. */
    fun openPcmStream(file: File): InputStream {
        val info = parseHeader(file)
        val fis = FileInputStream(file)
        var skipped = 0L
        while (skipped < info.dataOffset) {
            val s = fis.skip(info.dataOffset - skipped)
            if (s <= 0L) break
            skipped += s
        }
        return BoundedInputStream(fis, info.dataSize)
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n > 0) remaining -= n
            return n
        }

        override fun close() {
            delegate.close()
        }
    }

    fun durationSeconds(wav: ByteArray): Double = parseHeader(wav).durationSeconds

    fun durationSeconds(file: File): Double {
        if (!file.exists() || file.length() < 44L) return 0.0
        return runCatching { parseHeader(file).durationSeconds }.getOrDefault(0.0)
    }

    fun concatWavs(wavs: List<ByteArray>): ByteArray {
        if (wavs.isEmpty()) return pcmToWav(ByteArray(0))
        if (wavs.size == 1) return wavs[0]
        val first = parseHeader(wavs[0])
        val pcmOut = ByteArrayOutputStream()
        for (w in wavs) {
            val info = parseHeader(w)
            pcmOut.write(w, info.dataOffset.toInt(), info.dataSize.toInt())
        }
        return pcmToWav(pcmOut.toByteArray(), first.sampleRate, first.channels, first.bitsPerSample)
    }

    fun concatWavFiles(inputs: List<File>, output: File) {
        val tmp = File(output.absoluteFile.parentFile, "${output.name}.tmp")
        try {
            val infos = inputs.map { parseHeader(it) }
            val first = infos.firstOrNull()
            if (first != null) {
                for (info in infos) {
                    require(info.sampleRate == first.sampleRate &&
                        info.channels == first.channels &&
                        info.bitsPerSample == first.bitsPerSample) {
                        "Inconsistent WAV formats"
                    }
                }
            }
            val maxData = 0xFFFFFFFFL - 36L
            require(infos.sumOf { it.dataSize } <= maxData) { "WAV output exceeds 4 GiB limit" }

            var total = 0L
            FileOutputStream(tmp).use { out ->
                out.write(if (first == null) pcmToWav(ByteArray(0))
                    else pcmToWav(ByteArray(0), first.sampleRate, first.channels, first.bitsPerSample))
                val buffer = ByteArray(65536)
                inputs.forEachIndexed { i, input ->
                    RandomAccessFile(input, "r").use { raf ->
                        raf.seek(infos[i].dataOffset)
                        var remaining = infos[i].dataSize
                        while (remaining > 0L) {
                            val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (n < 0) throw EOFException("Unexpected end of WAV file: " + input.name)
                            total += n
                            require(total <= maxData) { "WAV output exceeds 4 GiB limit" }
                            out.write(buffer, 0, n)
                            remaining -= n
                        }
                    }
                }
            }
            RandomAccessFile(tmp, "rw").use { raf ->
                raf.seek(4)
                raf.writeInt(Integer.reverseBytes((36L + total).toInt()))
                raf.seek(40)
                raf.writeInt(Integer.reverseBytes(total.toInt()))
            }
            Files.move(tmp.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }
}

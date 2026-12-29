package tech.thorley.cadence

import tech.thorley.cadence.audio.AudioCodec
import tech.thorley.cadence.audio.AudioInfo
import tech.thorley.cadence.packaging.ChapterMark
import tech.thorley.cadence.packaging.M4bMetadata
import tech.thorley.cadence.tts.WavAudio
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * JVM test implementation of AudioCodec. It stores a small deterministic container with the
 * same stream-copy semantics as the Android MediaCodec/MediaMuxer implementation.
 */
class TestAudioCodec : AudioCodec {
    override fun encodeWavToM4b(wavBytes: ByteArray, outputFile: File): AudioInfo {
        val wav = WavAudio.parseHeader(wavBytes)
        val info = AudioInfo(wav.durationSeconds, wav.sampleRate, wav.channels)
        writeContainer(outputFile, info, wavBytes)
        return info
    }

    override fun remuxM4bs(
        inputs: List<File>,
        outputFile: File,
        chapters: List<ChapterMark>,
        metadata: M4bMetadata?
    ): AudioInfo {
        require(inputs.isNotEmpty()) { "No inputs" }
        val infos = inputs.map { inspect(it) ?: throw IllegalArgumentException("Invalid input: ${it.name}") }
        val first = infos.first()
        require(infos.all { it.sampleRate == first.sampleRate && it.channels == first.channels }) {
            "Inconsistent formats"
        }
        val total = AudioInfo(infos.sumOf { it.durationSeconds }, first.sampleRate, first.channels)
        // Re-wrap each input's raw payload bytes so tests can inspect the resulting stream.
        val rawPayload = ByteArrayOutputStream()
        inputs.forEach { input ->
            val bytes = input.readBytes()
            rawPayload.write(bytes, HEADER_SIZE, bytes.size - HEADER_SIZE)
        }
        writeContainer(outputFile, total, rawPayload.toByteArray())
        return total
    }

    override fun inspect(file: File): AudioInfo? {
        if (!file.isFile || file.length() < HEADER_SIZE) return null
        val bytes = file.readBytes()
        if (String(bytes, 0, 6, Charsets.US_ASCII) != "FAKEM4") return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(8)
        val sr = buf.int
        val ch = buf.int
        val dur = buf.double
        val payloadSize = buf.int
        if (sr <= 0 || ch <= 0 || dur <= 0.0 || payloadSize <= 0) return null
        if (payloadSize > bytes.size - HEADER_SIZE) return null
        return AudioInfo(dur, sr, ch)
    }

    companion object {
        private const val HEADER_SIZE = 8 + 4 + 4 + 8 + 4

        fun payload(file: File): ByteArray {
            val bytes = file.readBytes()
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(HEADER_SIZE - 4)
            val size = buf.int
            return bytes.copyOfRange(HEADER_SIZE, HEADER_SIZE + size)
        }

        private fun writeContainer(file: File, info: AudioInfo, payload: ByteArray) {
            file.absoluteFile.parentFile?.mkdirs()
            val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.put("FAKEM4B\u0000".toByteArray(Charsets.US_ASCII))
            buf.putInt(info.sampleRate)
            buf.putInt(info.channels)
            buf.putDouble(info.durationSeconds)
            buf.putInt(payload.size)
            buf.put(payload)
            file.writeBytes(buf.array())
        }
    }
}

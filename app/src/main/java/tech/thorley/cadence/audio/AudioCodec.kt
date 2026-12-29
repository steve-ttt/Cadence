package tech.thorley.cadence.audio

import tech.thorley.cadence.packaging.ChapterMark
import tech.thorley.cadence.packaging.M4bMetadata
import tech.thorley.cadence.tts.WavAudio
import java.io.File

data class AudioInfo(
    val durationSeconds: Double,
    val sampleRate: Int,
    val channels: Int
)

/**
 * Platform audio pipeline used by rendering:
 *  - TTS chunk WAV -> compact AAC/M4B chunk segment
 *  - chunk M4B segments -> chapter M4B (stream-copy remux + optional metadata/chapters)
 *  - chapter M4Bs -> full-book M4B (stream-copy remux + optional metadata/chapters)
 */
interface AudioCodec {
    fun encodeWavToM4b(wavBytes: ByteArray, outputFile: File): AudioInfo

    fun encodeWavFileToM4b(wavFile: File, outputFile: File): AudioInfo =
        encodeWavToM4b(wavFile.readBytes(), outputFile)

    fun remuxM4bs(
        inputs: List<File>,
        outputFile: File,
        chapters: List<ChapterMark> = emptyList(),
        metadata: M4bMetadata? = null
    ): AudioInfo

    fun inspect(file: File): AudioInfo?
}

object AudioFileInspector {
    fun durationSeconds(file: File): Double {
        if (!file.isFile || file.length() <= 0L) return 0.0
        AndroidM4bCodec().inspect(file)?.let { return it.durationSeconds }
        return runCatching { WavAudio.parseHeader(file).durationSeconds }.getOrDefault(0.0)
    }
}

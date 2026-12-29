package tech.thorley.cadence.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import tech.thorley.cadence.packaging.ChapterMark
import tech.thorley.cadence.packaging.M4bChapterWriter
import tech.thorley.cadence.packaging.M4bMetadata
import tech.thorley.cadence.tts.WavAudio
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToLong

class AndroidM4bCodec(private val bitrate: Int = 64_000) : AudioCodec {
    override fun encodeWavToM4b(wavBytes: ByteArray, outputFile: File): AudioInfo {
        val info = WavAudio.parseHeader(wavBytes)
        validateWav(info)
        val dataOffset = info.dataOffset.toInt()
        val dataSize = info.dataSize.toInt()
        java.io.ByteArrayInputStream(wavBytes, dataOffset, dataSize).use { stream ->
            encodePcmStreamToMp4(stream, info, outputFile)
        }
        return AudioInfo(info.durationSeconds, info.sampleRate, info.channels)
    }

    override fun encodeWavFileToM4b(wavFile: File, outputFile: File): AudioInfo {
        val info = WavAudio.parseHeader(wavFile)
        validateWav(info)
        WavAudio.openPcmStream(wavFile).use { stream ->
            encodePcmStreamToMp4(stream, info, outputFile)
        }
        return AudioInfo(info.durationSeconds, info.sampleRate, info.channels)
    }

    private fun validateWav(info: WavAudio.WavInfo) {
        require(info.bitsPerSample == 16) {
            "Only 16-bit PCM WAV can be encoded (got ${info.bitsPerSample}-bit)"
        }
        require(info.sampleRate > 0 && info.channels > 0) { "Invalid WAV format" }
        require(info.dataSize > 0L) { "WAV contains no audio data" }
    }

    override fun remuxM4bs(
        inputs: List<File>,
        outputFile: File,
        chapters: List<ChapterMark>,
        metadata: M4bMetadata?
    ): AudioInfo {
        require(inputs.isNotEmpty()) { "No M4B inputs to combine" }
        outputFile.absoluteFile.parentFile?.mkdirs()
        val single = inputs.singleOrNull()
        if (single != null) {
            val info = inspect(single) ?: throw IllegalArgumentException("Invalid input M4B: ${single.name}")
            if (metadata == null && chapters.isEmpty()) {
                if (single.canonicalPath != outputFile.canonicalPath) {
                    Files.copy(single.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                return info
            }
            val safeChapters = if (chapters.size <= M4bChapterWriter.MAX_CHPL_CHAPTERS) chapters else emptyList()
            M4bChapterWriter.write(
                single,
                outputFile,
                safeChapters,
                metadata ?: M4bMetadata(title = outputFile.nameWithoutExtension)
            )
            return info
        }
        val tempMp4 = File(outputFile.absoluteFile.parentFile, ".remux_${System.nanoTime()}.mp4")
        try {
            val info = remuxToMp4(inputs, tempMp4)
            if (metadata != null || chapters.isNotEmpty()) {
                val safeChapters = if (chapters.size <= M4bChapterWriter.MAX_CHPL_CHAPTERS) chapters else emptyList()
                M4bChapterWriter.write(
                    tempMp4,
                    outputFile,
                    safeChapters,
                    metadata ?: M4bMetadata(title = outputFile.nameWithoutExtension)
                )
            } else {
                Files.move(
                    tempMp4.toPath(),
                    outputFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            return info
        } catch (e: Throwable) {
            tempMp4.delete()
            throw e
        } finally {
            if (tempMp4.exists()) tempMp4.delete()
        }
    }

    override fun inspect(file: File): AudioInfo? {
        if (!file.isFile || file.length() <= 64L) return null
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("audio/")) continue
                val sampleRate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, 0)
                val channels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, 0)
                if (sampleRate <= 0 || channels <= 0) return null
                var durationUs = format.longOr(MediaFormat.KEY_DURATION, -1L)
                if (durationUs <= 0L) {
                    extractor.selectTrack(i)
                    var maxSampleTime = 0L
                    val buffer = ByteBuffer.allocate(256 * 1024)
                    while (true) {
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        maxSampleTime = maxOf(maxSampleTime, extractor.sampleTime)
                        extractor.advance()
                    }
                    durationUs = maxSampleTime
                }
                if (durationUs <= 0L) return null
                return AudioInfo(durationUs / 1_000_000.0, sampleRate, channels)
            }
            null
        } catch (e: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun encodePcmStreamToMp4(stream: java.io.InputStream, info: WavAudio.WavInfo, outputFile: File) {
        outputFile.absoluteFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()
        val sampleRate = info.sampleRate
        val channels = info.channels
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()
        var totalSamplesFed = 0L
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            fun drain(endOfStream: Boolean) {
                var emptyPolls = 0
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                            emptyPolls++
                            if (emptyPolls >= MAX_EOS_EMPTY_POLLS) {
                                throw IllegalStateException("AAC encoder timed out waiting for end-of-stream")
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            emptyPolls = 0
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            emptyPolls = 0
                            val encoded = codec.getOutputBuffer(outIdx)
                            if (encoded != null &&
                                (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                bufferInfo.size > 0 && muxerStarted
                            ) {
                                encoded.position(bufferInfo.offset)
                                encoded.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                        }
                    }
                }
            }

            val frameBytes = 2 * channels
            val readBuf = ByteArray(16_384)
            var pending = ByteArray(0)
            var pendingOffset = 0
            var eof = false
            while (true) {
                if (pendingOffset >= pending.size && !eof) {
                    val n = stream.read(readBuf)
                    if (n < 0) {
                        eof = true
                    } else if (n > 0) {
                        val aligned = (n / frameBytes) * frameBytes
                        pending = readBuf.copyOf(aligned)
                        pendingOffset = 0
                    }
                }
                if (pendingOffset >= pending.size) {
                    if (eof) break
                    continue
                }
                val inIdx = codec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)!!
                    inBuf.clear()
                    val remaining = pending.size - pendingOffset
                    val maxBytes = minOf(inBuf.remaining(), remaining)
                    val chunk = (maxBytes / frameBytes) * frameBytes
                    if (chunk > 0) {
                        inBuf.put(pending, pendingOffset, chunk)
                        val ptsUs = (totalSamplesFed * 1_000_000L) / sampleRate
                        codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                        totalSamplesFed += chunk / frameBytes
                        pendingOffset += chunk
                    }
                }
                drain(false)
            }

            var eosQueued = false
            for (attempt in 0 until MAX_EOS_EMPTY_POLLS) {
                val inIdx = codec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val ptsUs = (totalSamplesFed * 1_000_000L) / sampleRate
                    codec.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    eosQueued = true
                    break
                }
                drain(false)
            }
            if (!eosQueued) {
                throw IllegalStateException("AAC encoder input buffer timed out before EOS")
            }
            drain(true)
        } catch (e: Throwable) {
            outputFile.delete()
            throw e
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private data class InputTrack(
        val extractor: MediaExtractor,
        val trackIndex: Int,
        val format: MediaFormat,
        val sampleRate: Int,
        val channels: Int,
        val durationUs: Long
    )

    private fun remuxToMp4(inputs: List<File>, outputMp4: File): AudioInfo {
        if (outputMp4.exists()) outputMp4.delete()
        val tracks = mutableListOf<InputTrack>()
        val muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        try {
            for (input in inputs) {
                val ex = MediaExtractor()
                ex.setDataSource(input.absolutePath)
                var found: InputTrack? = null
                for (i in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (!mime.startsWith("audio/")) continue
                    val sr = fmt.intOr(MediaFormat.KEY_SAMPLE_RATE, 0)
                    val ch = fmt.intOr(MediaFormat.KEY_CHANNEL_COUNT, 0)
                    var dur = fmt.longOr(MediaFormat.KEY_DURATION, -1L)
                    if (dur <= 0L) {
                        ex.selectTrack(i)
                        var maxTime = 0L
                        val buf = ByteBuffer.allocate(256 * 1024)
                        while (true) {
                            val size = ex.readSampleData(buf, 0)
                            if (size < 0) break
                            maxTime = maxOf(maxTime, ex.sampleTime)
                            ex.advance()
                        }
                        ex.unselectTrack(i)
                        dur = maxTime
                    }
                    if (dur <= 0L) throw IllegalArgumentException("Input M4B has no duration: ${input.name}")
                    found = InputTrack(ex, i, fmt, sr, ch, dur)
                    break
                }
                if (found == null) {
                    ex.release()
                    throw IllegalArgumentException("No audio track in ${input.name}")
                }
                tracks.add(found)
            }
            val first = tracks.first()
            for (t in tracks) {
                require(t.sampleRate == first.sampleRate && t.channels == first.channels) {
                    "Inconsistent audio formats while combining M4B files"
                }
            }
            val outTrack = muxer.addTrack(first.format)
            muxer.start()
            muxerStarted = true
            val buffer = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var ptsOffsetUs = 0L
            var totalDurationUs = 0L
            for (t in tracks) {
                t.extractor.selectTrack(t.trackIndex)
                var lastPtsUs = -1L
                val frameUs = (1024L * 1_000_000L) / t.sampleRate
                while (true) {
                    buffer.clear()
                    val size = t.extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val sampleTime = t.extractor.sampleTime
                    val ptsUs = (ptsOffsetUs + sampleTime).coerceAtLeast(lastPtsUs + 1L)
                    lastPtsUs = ptsUs
                    val flags = if ((t.extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    info.set(0, size, ptsUs, flags)
                    buffer.position(0)
                    buffer.limit(size)
                    muxer.writeSampleData(outTrack, buffer, info)
                    t.extractor.advance()
                }
                // Use the extractor duration when available; ensure monotonic timeline for the next segment.
                val segmentUs = maxOf(t.durationUs, if (lastPtsUs >= 0L) lastPtsUs - ptsOffsetUs + frameUs else 0L)
                ptsOffsetUs += segmentUs
                totalDurationUs += segmentUs
            }
            val durationSec = totalDurationUs / 1_000_000.0
            return AudioInfo(durationSec, first.sampleRate, first.channels)
        } catch (e: Throwable) {
            outputMp4.delete()
            throw e
        } finally {
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
            tracks.forEach { runCatching { it.extractor.release() } }
        }
    }

    private fun MediaFormat.intOr(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default

    private fun MediaFormat.longOr(key: String, default: Long): Long =
        if (containsKey(key)) getLong(key) else default

    companion object {
        private const val MAX_EOS_EMPTY_POLLS = 500
    }
}

package tech.thorley.cadence.packaging

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tech.thorley.cadence.data.BookManifest
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.tts.WavAudio
import java.io.File
import kotlin.math.roundToLong

object AndroidM4bExporter {
    private const val MAX_EOS_EMPTY_POLLS = 500

    fun requireAllChaptersRendered(manifest: BookManifest) {
        require(manifest.chapters.isNotEmpty()) { "Book has no chapters to export." }
        require(manifest.renderedCount == manifest.chapters.size) {
            "All chapters must be rendered before exporting M4B (" +
                manifest.renderedCount + "/" + manifest.chapters.size + " rendered)."
        }
    }

    suspend fun exportBookToM4b(
        storage: BookStorage,
        bookId: String,
        outputFile: File,
        bitrate: Int = 64_000
    ): File = withContext(Dispatchers.IO) {
        val stored = storage.loadStoredBook(bookId)
        requireAllChaptersRendered(stored.manifest)

        val chapterFiles = stored.manifest.chapters.map { ch ->
            ch to storage.chapterAudioFile(bookId, ch.index)
        }
        val firstInfo = WavAudio.parseHeader(chapterFiles.first().second)
        val sampleRate = firstInfo.sampleRate
        val channels = firstInfo.channels

        val tempMp4 = File(outputFile.parentFile ?: stored.dir, ".tmp_mux_" + System.currentTimeMillis() + ".mp4")
        val marks = mutableListOf<ChapterMark>()
        var cursorMs = 0L

        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            val muxer = MediaMuxer(tempMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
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
                                if (encoded != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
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

                val readBuf = ByteArray(8192)
                for ((ch, wavFile) in chapterFiles) {
                    val info = WavAudio.parseHeader(wavFile)
                    val durMs = (info.durationSeconds * 1000.0).roundToLong()
                    marks.add(ChapterMark(ch.title, cursorMs, cursorMs + durMs))
                    cursorMs += durMs

                    WavAudio.openPcmStream(wavFile).use { pcmStream ->
                        while (true) {
                            val n = pcmStream.read(readBuf)
                            if (n <= 0) break
                            var offset = 0
                            while (offset < n) {
                                val inIdx = codec.dequeueInputBuffer(10_000L)
                                if (inIdx >= 0) {
                                    val inBuf = codec.getInputBuffer(inIdx)!!
                                    inBuf.clear()
                                    val chunk = minOf(inBuf.remaining(), n - offset)
                                    inBuf.put(readBuf, offset, chunk)
                                    val ptsUs = (totalSamplesFed * 1_000_000L) / sampleRate
                                    codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                                    totalSamplesFed += chunk / (2 * channels)
                                    offset += chunk
                                }
                                drain(false)
                            }
                        }
                    }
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
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
                if (muxerStarted) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }

            val covFile = storage.coverFile(bookId)
            val meta = M4bMetadata(
                title = stored.book.title,
                author = stored.book.author,
                album = stored.book.title,
                coverBytes = covFile?.readBytes(),
                coverMimeType = stored.manifest.coverMimeType
            )
            M4bChapterWriter.write(tempMp4, outputFile, marks, meta)
            outputFile
        } finally {
            tempMp4.delete()
        }
    }
}

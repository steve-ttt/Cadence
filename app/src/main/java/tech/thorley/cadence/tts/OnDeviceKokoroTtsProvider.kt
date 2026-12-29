package tech.thorley.cadence.tts

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OnDeviceKokoroTtsProvider(
    private val context: Context? = null
) : TtsProvider {
    override val id: String = ID
    override val displayName: String = "On-device open-weight (Kokoro-82M)"

    override val models: List<ModelInfo> = listOf(
        ModelInfo(
            id = KokoroModelManager.MODEL_ID,
            displayName = "Kokoro-82M int8 (multi-lang v1.0)",
            subtitle = "Offline on-device neural TTS with 54 voices"
        )
    )

    override val voices: List<VoiceInfo> = SPEAKER_NAMES.mapIndexed { sid, name ->
        VoiceInfo(id = name, displayName = "$name (sid $sid)", tone = speakerDescription(name))
    }

    private val engineMutex = Mutex()
    private var engine: OfflineTts? = null
    private var enginesDir: File? = null

    override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray =
        withContext(Dispatchers.IO) {
            val ctx = context
                ?: throw TtsException("On-device Kokoro TTS is not available in this context.")
            val dir = KokoroModelManager.modelDir(ctx)
            if (!KokoroModelManager.isInstalled(dir)) {
                throw TtsException("Kokoro-82M model is not installed. Open Settings and download it to use on-device TTS.")
            }
            val sid = sidForVoice(voice)
                ?: throw TtsException("Unknown Kokoro voice '$voice'. Select a voice from the on-device list in Settings.")
            val segments = splitForKokoro(text)
            if (segments.isEmpty()) {
                return@withContext WavAudio.pcmToWav(ByteArray(4_800), sampleRate = 24_000, channels = 1)
            }
            engineMutex.withLock {
                val tts = ensureEngine(dir)
                val sampleRate = tts.sampleRate().takeIf { it > 0 } ?: 24_000
                val pcm = ByteArrayOutputStream()
                for (segment in segments) {
                    val audio = try {
                        tts.generate(segment, sid = sid, speed = 1.0f)
                    } catch (e: Throwable) {
                        throw TtsException("Kokoro synthesis failed: " + (e.message ?: "native error"), e)
                    }
                    val samples = audio.samples
                    if (samples.isEmpty()) continue
                    val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (f in samples) {
                        val clamped = f.coerceIn(-1f, 1f)
                        buf.putShort((clamped * 32767f).toInt().toShort())
                    }
                    pcm.write(buf.array())
                }
                if (pcm.size() == 0) {
                    throw TtsException("Kokoro returned no audio for this text")
                }
                WavAudio.pcmToWav(pcm.toByteArray(), sampleRate = sampleRate, channels = 1)
            }
        }

    override fun descriptor(): ProviderDescriptor = ProviderDescriptor(
        id = id,
        displayName = displayName,
        subtitle = "Offline neural TTS running locally on-device with zero API cost",
        comingSoon = false,
        requiresApiKey = false,
        models = models,
        voices = voices
    )

    private fun ensureEngine(dir: File): OfflineTts {
        val existing = engine
        if (existing != null && enginesDir == dir) return existing
        existing?.release()
        engine = null
        val espeakDir = File(dir, "espeak-ng-data")
        val dictDir = File(dir, "dict")
        val lexicons = listOf(
            File(dir, "lexicon-us-en.txt"),
            File(dir, "lexicon-gb-en.txt"),
            File(dir, "lexicon-zh.txt")
        ).filter { it.isFile && it.length() > 0L }.joinToString(",") { it.absolutePath }
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = File(dir, KokoroModelManager.MODEL_FILE_NAME).absolutePath,
                    voices = File(dir, "voices.bin").absolutePath,
                    tokens = File(dir, "tokens.txt").absolutePath,
                    dataDir = espeakDir.absolutePath,
                    lexicon = lexicons,
                    lang = "",
                    dictDir = dictDir.absolutePath
                ),
                numThreads = 2,
                debug = false
            ),
            maxNumSentences = 1
        )
        val tts = try {
            OfflineTts(config = config)
        } catch (e: Throwable) {
            throw TtsException("Failed to load Kokoro-82M model: " + (e.message ?: "native load error"), e)
        }
        if (tts.numSpeakers() <= 0) {
            tts.release()
            throw TtsException("Kokoro-82M model loaded but reported no speakers")
        }
        engine = tts
        enginesDir = dir
        return tts
    }

    companion object {
        const val ID = "local-kokoro-82m"
        const val DEFAULT_VOICE = "af_heart"

        val SPEAKER_NAMES: List<String> = listOf(
            "af_alloy", "af_aoede", "af_bella", "af_heart", "af_jessica", "af_kore",
            "af_nicole", "af_nova", "af_river", "af_sarah", "af_sky", "am_adam",
            "am_echo", "am_eric", "am_fenrir", "am_liam", "am_michael", "am_onyx",
            "am_puck", "am_santa", "bf_alice", "bf_emma", "bf_isabella", "bf_lily",
            "bm_daniel", "bm_fable", "bm_george", "bm_lewis", "ef_dora", "em_alex",
            "ff_siwis", "hf_alpha", "hf_beta", "hm_omega", "hm_psi", "if_sara",
            "im_nicola", "jf_alpha", "jf_gongitsune", "jf_nezumi", "jf_tebukuro", "jm_kumo",
            "pf_dora", "pm_alex", "pm_santa", "zf_xiaobei", "zf_xiaoni", "zf_xiaoxiao",
            "zf_xiaoyi", "zm_yunjian", "zm_yunxi", "zm_yunxia", "zm_yunyang", "em_santa"
        )

        fun sidForVoice(voiceId: String): Int? {
            val trimmed = voiceId.trim()
            val byId = SPEAKER_NAMES.indexOf(trimmed)
            if (byId >= 0) return byId
            // Also accept a numeric sid string.
            return trimmed.toIntOrNull()?.takeIf { it in SPEAKER_NAMES.indices }
        }

        fun speakerDescription(name: String): String = when {
            name.startsWith("af_") -> "American English female"
            name.startsWith("am_") -> "American English male"
            name.startsWith("bf_") -> "British English female"
            name.startsWith("bm_") -> "British English male"
            name.startsWith("ef_") -> "Spanish female"
            name.startsWith("em_") -> "Spanish male"
            name.startsWith("ff_") -> "French female"
            name.startsWith("hf_") -> "Hindi female"
            name.startsWith("hm_") -> "Hindi male"
            name.startsWith("if_") -> "Italian female"
            name.startsWith("im_") -> "Italian male"
            name.startsWith("jf_") -> "Japanese female"
            name.startsWith("jm_") -> "Japanese male"
            name.startsWith("pf_") -> "Portuguese female"
            name.startsWith("pm_") -> "Portuguese male"
            name.startsWith("zf_") -> "Chinese female"
            name.startsWith("zm_") -> "Chinese male"
            else -> ""
        }

        /** Splits long chapter chunks into sentence-sized pieces for Kokoro inference. */
        fun splitForKokoro(text: String, maxChars: Int = 300): List<String> {
            val normalized = text.replace(Regex("""\s+"""), " ").trim()
            if (normalized.isEmpty()) return emptyList()
            val sentences = mutableListOf<String>()
            val current = StringBuilder()
            for (ch in normalized) {
                current.append(ch)
                if (ch == '.' || ch == '!' || ch == '?' || ch == ';' || ch == ':' ||
                    ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '：'
                ) {
                    val s = current.toString().trim()
                    if (s.isNotEmpty()) sentences.add(s)
                    current.clear()
                }
            }
            if (current.isNotBlank()) sentences.add(current.toString().trim())
            if (sentences.isEmpty()) return listOf(normalized.take(maxChars))

            val out = mutableListOf<String>()
            val buf = StringBuilder()
            fun flush() {
                val s = buf.toString().trim()
                if (s.isNotEmpty()) out.add(s)
                buf.clear()
            }
            for (sentence in sentences) {
                if (sentence.length > maxChars) {
                    flush()
                    var start = 0
                    while (start < sentence.length) {
                        var end = minOf(start + maxChars, sentence.length)
                        if (end < sentence.length) {
                            val space = sentence.lastIndexOf(' ', end)
                            if (space > start) end = space
                        }
                        val piece = sentence.substring(start, end).trim()
                        if (piece.isNotEmpty()) out.add(piece)
                        start = if (end == start) start + maxChars else end
                    }
                } else if (buf.length + sentence.length + 1 > maxChars) {
                    flush()
                    buf.append(sentence)
                } else {
                    if (buf.isNotEmpty()) buf.append(' ')
                    buf.append(sentence)
                }
            }
            flush()
            return out.ifEmpty { listOf(normalized.take(maxChars)) }
        }
    }
}

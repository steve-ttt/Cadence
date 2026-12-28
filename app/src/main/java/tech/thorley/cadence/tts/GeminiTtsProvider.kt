package tech.thorley.cadence.tts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

class GeminiTtsProvider(
    private val apiKeyProvider: () -> String,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val client: OkHttpClient = defaultClient()
) : TtsProvider {

    override val id: String = ID
    override val displayName: String = "Google Gemini TTS"

    override val models: List<ModelInfo> = listOf(
        ModelInfo("gemini-3.8-flash-lite-tts", "Gemini 3.8 Flash-Lite TTS", "Lowest cost (~$0.55/hr in 2026)"),
        ModelInfo("gemini-3.8-flash-tts", "Gemini 3.8 Flash TTS", "Balanced quality (~$0.82/hr in 2026)"),
        ModelInfo("gemini-2.5-flash-preview-tts", "Gemini 2.5 Flash Preview TTS", "Stable pricing (~$0.91/hr)")
    )

    override val voices: List<VoiceInfo> = listOf(
        VoiceInfo("Kore", "Kore", "Firm"),
        VoiceInfo("Puck", "Puck", "Upbeat"),
        VoiceInfo("Charon", "Charon", "Informative"),
        VoiceInfo("Aoede", "Aoede", "Breezy"),
        VoiceInfo("Fenrir", "Fenrir", "Excitable"),
        VoiceInfo("Leda", "Leda", "Youthful"),
        VoiceInfo("Orus", "Orus", "Firm"),
        VoiceInfo("Zephyr", "Zephyr", "Bright")
    )

    override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            throw TtsException("Google AI Studio API key is not set. Add it in Settings or switch to Mock mode.")
        }
        val effectiveModel = model.ifBlank { DEFAULT_MODEL }
        val effectiveVoice = voice.ifBlank { DEFAULT_VOICE }

        val payload = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
                )
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", effectiveVoice)
                            )
                        )
                    )
            )

        if (useFlex) payload.put("serviceTier", "flex")

        val url = baseUrl.trimEnd('/') + "/" + effectiveModel + ":generateContent"
        val request = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val response = try {
            (if (useFlex) client.newBuilder().readTimeout(15, TimeUnit.MINUTES).build() else client).newCall(request).execute()
        } catch (e: Exception) {
            throw TtsException("Gemini TTS network error: " + e.message, e)
        }

        val body = response.use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = extractErrorMessage(raw).ifEmpty { raw.take(300) }
                throw TtsException("Gemini TTS HTTP " + resp.code + ": " + msg)
            }
            raw
        }

        val json = try {
            JSONObject(body)
        } catch (e: Exception) {
            throw TtsException("Gemini TTS returned non-JSON response", e)
        }

        if (json.has("error")) {
            val err = json.optJSONObject("error")?.optString("message").orEmpty()
            throw TtsException("Gemini TTS error: $err")
        }

        val candidates = json.optJSONArray("candidates")
            ?: throw TtsException("Gemini TTS response contained no candidates")
        val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw TtsException("Gemini TTS response contained no parts")

        var inline: JSONObject? = null
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
            if (inline != null) break
        }
        if (inline == null) {
            throw TtsException("Gemini TTS response contained no audio inlineData")
        }

        val b64 = inline.optString("data")
        if (b64.isEmpty()) throw TtsException("Gemini TTS audio payload was empty")
        val audio = Base64.getDecoder().decode(b64)
        if (audio.size >= 4 && String(audio, 0, 4, Charsets.US_ASCII) == "RIFF") {
            return@withContext audio
        }
        val mime = inline.optString("mimeType").ifEmpty { inline.optString("mime_type") }
        val rate = RATE_REGEX.find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: WavAudio.SAMPLE_RATE
        val channels = CHANNELS_REGEX.find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: WavAudio.CHANNELS
        WavAudio.pcmToWav(audio, sampleRate = rate, channels = channels)
    }

    override fun descriptor(): ProviderDescriptor = ProviderDescriptor(
        id = id,
        displayName = displayName,
        subtitle = "Primary cloud TTS via Google AI Studio API key",
        comingSoon = false,
        requiresApiKey = true,
        models = models,
        voices = voices
    )

    private fun extractErrorMessage(raw: String): String = runCatching {
        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
    }.getOrDefault("")

    companion object {
        const val ID = "gemini-tts"
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        const val DEFAULT_MODEL = "gemini-3.8-flash-tts"
        const val DEFAULT_VOICE = "Kore"
        private val RATE_REGEX = Regex("""rate=(\d+)""")
        private val CHANNELS_REGEX = Regex("""channels=(\d+)""")

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}

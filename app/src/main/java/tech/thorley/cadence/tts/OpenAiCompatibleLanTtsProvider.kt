package tech.thorley.cadence.tts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class LanTtsConfig(
    val baseUrl: String = "",
    val token: String = "",
    val model: String = "kokoro",
    val voice: String = "af_heart"
)

class OpenAiCompatibleLanTtsProvider(
    private val configProvider: () -> LanTtsConfig,
    private val cachedVoicesProvider: () -> List<VoiceInfo> = { emptyList() },
    private val client: OkHttpClient = defaultClient()
) : TtsProvider {
    override val id: String = ID
    override val displayName: String = "Self-hosted LAN (OpenAI-compatible)"

    override val models: List<ModelInfo>
        get() {
            val model = configProvider().model.ifBlank { DEFAULT_MODEL }
            return listOf(ModelInfo(model, model, "Model id sent to the LAN TTS server"))
        }

    override val voices: List<VoiceInfo>
        get() = cachedVoicesProvider().ifEmpty { DEFAULT_VOICES }

    override val previewSampleText: String
        get() = "The quick brown fox reads chapter one with clear, natural pacing."

    override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray = withContext(Dispatchers.IO) {
        val config = configProvider()
        val baseUrl = normalizeBaseUrl(config.baseUrl)
        if (baseUrl.isBlank()) {
            throw TtsException("LAN TTS server URL is not set. Add your server base URL in Settings.")
        }
        val endpoint = audioSpeechUrl(config.baseUrl)
        val effectiveModel = model.ifBlank { config.model.ifBlank { DEFAULT_MODEL } }
        val effectiveVoice = voice.ifBlank { config.voice.ifBlank { DEFAULT_VOICE } }

        val payload = JSONObject()
            .put("model", effectiveModel)
            .put("input", text)
            .put("voice", effectiveVoice)
            .put("response_format", "wav")
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .header("Accept", "audio/wav")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        val token = config.token.trim()
        if (token.isNotEmpty()) requestBuilder.header("Authorization", "Bearer $token")

        val response = try {
            client.newCall(requestBuilder.build()).execute()
        } catch (e: Exception) {
            throw TtsException("LAN TTS network error (${config.baseUrl}): " + (e.message ?: "unreachable"), e)
        }

        val contentType: String
        val bytes = response.use { resp ->
            contentType = resp.header("Content-Type").orEmpty()
            val body = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) {
                val raw = body.toString(Charsets.UTF_8)
                val msg = extractErrorMessage(raw).ifEmpty { raw.take(300) }
                val hint = when (resp.code) {
                    401, 403 -> " Check the bearer token in Settings."
                    404 -> " Check the base URL and model id."
                    else -> ""
                }
                throw TtsException("LAN TTS HTTP ${resp.code}: $msg$hint")
            }
            body
        }
        if (bytes.isEmpty()) throw TtsException("LAN TTS server returned empty audio")
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") {
            throw TtsException(
                "LAN TTS server returned non-WAV audio" +
                    (if (contentType.isNotEmpty()) " ($contentType)" else "") +
                    ". Configure the server to return WAV audio (response_format=wav)."
            )
        }
        val info = try {
            WavAudio.parseHeader(bytes)
        } catch (e: Exception) {
            throw TtsException("LAN TTS server returned malformed WAV audio: " + (e.message ?: "invalid header"), e)
        }
        if (info.dataSize <= 0L) throw TtsException("LAN TTS server returned empty WAV audio")
        bytes
    }

    suspend fun fetchVoices(baseUrlOverride: String? = null, tokenOverride: String? = null): List<VoiceInfo> =
        withContext(Dispatchers.IO) {
            val config = configProvider()
            val rawBase = baseUrlOverride?.takeIf { it.isNotBlank() } ?: config.baseUrl
            if (normalizeBaseUrl(rawBase).isBlank()) {
                throw TtsException("Enter the LAN server base URL before fetching voices.")
            }
            val token = (tokenOverride?.takeIf { it.isNotBlank() } ?: config.token).trim()
            val candidates = listOf(voicesUrl(rawBase, legacyQuery = true), voicesUrl(rawBase, legacyQuery = false))
            var lastError: String? = null
            for (url in candidates) {
                val requestBuilder = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .get()
                if (token.isNotEmpty()) requestBuilder.header("Authorization", "Bearer $token")
                val response = try {
                    client.newCall(requestBuilder.build()).execute()
                } catch (e: Exception) {
                    throw TtsException("Could not reach LAN server at $rawBase: " + (e.message ?: "network error"), e)
                }
                response.use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (resp.code == 404 && url != candidates.last()) {
                        lastError = "HTTP 404"
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        val msg = extractErrorMessage(body).ifEmpty { body.take(300) }
                        throw TtsException("LAN voice list HTTP ${resp.code}: $msg")
                    }
                    val voices = parseVoices(body)
                    if (voices.isEmpty()) throw TtsException("LAN server returned an empty voice list")
                    return@withContext voices
                }
            }
            throw TtsException("LAN server did not expose a voice list (${lastError ?: "HTTP 404"}). Enter a voice id manually.")
        }

    override fun descriptor(): ProviderDescriptor = ProviderDescriptor(
        id = id,
        displayName = displayName,
        subtitle = "Point at a local Kokoro, Piper, or OpenAI-compatible TTS server on your LAN",
        comingSoon = false,
        requiresApiKey = false,
        models = models,
        voices = voices
    )

    companion object {
        const val ID = "lan-openai-compat"
        const val DEFAULT_MODEL = "kokoro"
        const val DEFAULT_VOICE = "af_heart"

        val DEFAULT_VOICES: List<VoiceInfo> = listOf(
            VoiceInfo("af_heart", "af_heart", "American Female (default)"),
            VoiceInfo("af_bella", "af_bella", "American Female"),
            VoiceInfo("af_nicole", "af_nicole", "American Female"),
            VoiceInfo("am_puck", "am_puck", "American Male"),
            VoiceInfo("am_michael", "am_michael", "American Male"),
            VoiceInfo("bm_george", "bm_george", "British Male")
        )

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun normalizeBaseUrl(raw: String): String {
            var base = raw.trim().trimEnd('/')
            if (base.isEmpty()) return ""
            if (base.endsWith("/audio/speech")) base = base.removeSuffix("/audio/speech")
            if (base.endsWith("/audio/voices")) base = base.removeSuffix("/audio/voices")
            when {
                base.endsWith("/v1") -> Unit
                base.contains("/v1/") -> base = base.substringBefore("/v1/") + "/v1"
                else -> base = "$base/v1"
            }
            return base.trimEnd('/')
        }

        fun audioSpeechUrl(raw: String): String = normalizeBaseUrl(raw) + "/audio/speech"

        private fun voicesUrl(raw: String, legacyQuery: Boolean): String =
            normalizeBaseUrl(raw) + "/audio/voices" + if (legacyQuery) "?legacy=false" else ""

        fun parseVoices(body: String): List<VoiceInfo> {
            val root = runCatching { JSONObject(body) }.getOrNull()
            val array: JSONArray = when {
                root != null -> root.optJSONArray("voices") ?: root.optJSONArray("data") ?: JSONArray()
                else -> runCatching { JSONArray(body) }.getOrDefault(JSONArray())
            }
            val out = linkedMapOf<String, VoiceInfo>()
            for (i in 0 until array.length()) {
                when (val item = array.opt(i)) {
                    is String -> if (item.isNotBlank()) out.putIfAbsent(item, VoiceInfo(item, item))
                    is JSONObject -> {
                        val id = item.optString("id").ifBlank { item.optString("name") }.trim()
                        if (id.isNotEmpty()) {
                            val name = item.optString("name").ifBlank { id }.trim()
                            val tone = buildList {
                                item.optString("target_quality").takeIf { it.isNotBlank() && it != "null" }?.let {
                                    add("Quality $it")
                                }
                                item.optString("overall_grade").takeIf { it.isNotBlank() && it != "null" }?.let {
                                    add("Grade $it")
                                }
                            }.joinToString(" • ")
                            out.putIfAbsent(id, VoiceInfo(id, name, tone))
                        }
                    }
                }
            }
            return out.values.toList()
        }

        private fun extractErrorMessage(raw: String): String = runCatching {
            val json = JSONObject(raw)
            json.optJSONObject("error")?.optString("message").orEmpty()
                .ifEmpty { json.optString("detail").orEmpty() }
        }.getOrDefault("")
    }
}

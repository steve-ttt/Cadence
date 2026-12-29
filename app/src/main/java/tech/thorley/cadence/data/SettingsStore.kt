package tech.thorley.cadence.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import tech.thorley.cadence.tts.KokoroModelManager
import tech.thorley.cadence.tts.LanTtsConfig
import tech.thorley.cadence.tts.OnDeviceKokoroTtsProvider
import tech.thorley.cadence.tts.OpenAiCompatibleLanTtsProvider
import tech.thorley.cadence.tts.VoiceInfo

interface SecureKeyVault {
    val isAvailable: Boolean
    fun getApiKey(): String
    fun setApiKey(key: String)
    fun getLanToken(): String = ""
    fun setLanToken(token: String) {
        throw IllegalStateException("LAN token storage is not implemented by this vault")
    }
}

class FailClosedKeyVault(private val reason: String) : SecureKeyVault {
    override val isAvailable: Boolean = false
    override fun getApiKey(): String = ""
    override fun setApiKey(key: String) {
        throw IllegalStateException("Secure key storage unavailable (" + reason + "); refusing to save API key in plaintext.")
    }
    override fun setLanToken(token: String) {
        throw IllegalStateException("Secure key storage unavailable (" + reason + "); refusing to save token in plaintext.")
    }
}

private class EncryptedPrefsKeyVault(private val prefs: SharedPreferences) : SecureKeyVault {
    override val isAvailable: Boolean = true
    override fun getApiKey(): String = prefs.getString(KEY_GEMINI_API, "").orEmpty()
    override fun setApiKey(key: String) {
        prefs.edit().putString(KEY_GEMINI_API, key.trim()).apply()
    }

    override fun getLanToken(): String = prefs.getString(KEY_LAN_TOKEN, "").orEmpty()
    override fun setLanToken(token: String) {
        prefs.edit().putString(KEY_LAN_TOKEN, token.trim()).apply()
    }

    companion object {
        private const val KEY_GEMINI_API = "gemini_api_key"
        private const val KEY_LAN_TOKEN = "lan_api_token"
    }
}

data class AppSettings(
    val providerId: String = OnDeviceKokoroTtsProvider.ID,
    val modelId: String = KokoroModelManager.MODEL_ID,
    val voiceId: String = OnDeviceKokoroTtsProvider.DEFAULT_VOICE,
    val batchDefault: Boolean = false,
    val hasApiKey: Boolean = false,
    val isSecureStorageAvailable: Boolean = true,
    val lanBaseUrl: String = "",
    val lanModelId: String = OpenAiCompatibleLanTtsProvider.DEFAULT_MODEL,
    val lanVoiceId: String = OpenAiCompatibleLanTtsProvider.DEFAULT_VOICE,
    val lanVoices: List<VoiceInfo> = emptyList(),
    val hasLanToken: Boolean = false
)

class SettingsStore(
    context: Context,
    vaultOverride: SecureKeyVault? = null
) {
    private val appContext = context.applicationContext

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences("cadence_settings", Context.MODE_PRIVATE)

    private val keyVault: SecureKeyVault by lazy {
        vaultOverride ?: try {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val enc = EncryptedSharedPreferences.create(
                appContext,
                "cadence_secure_keys",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            EncryptedPrefsKeyVault(enc)
        } catch (e: Exception) {
            FailClosedKeyVault(e.message ?: e::class.java.simpleName)
        }
    }

    val isSecureStorageAvailable: Boolean get() = keyVault.isAvailable

    fun load(): AppSettings {
        var providerId = prefs.getString(KEY_PROVIDER, DEFAULT_PROVIDER_ID) ?: DEFAULT_PROVIDER_ID
        var modelId = prefs.getString(KEY_MODEL, DEFAULT_MODEL_ID) ?: DEFAULT_MODEL_ID
        var voiceId = prefs.getString(KEY_VOICE, DEFAULT_VOICE_ID) ?: DEFAULT_VOICE_ID
        if (providerId.isBlank() || providerId == LEGACY_MOCK_PROVIDER_ID) {
            providerId = DEFAULT_PROVIDER_ID
            modelId = DEFAULT_MODEL_ID
            voiceId = DEFAULT_VOICE_ID
            prefs.edit()
                .putString(KEY_PROVIDER, providerId)
                .putString(KEY_MODEL, modelId)
                .putString(KEY_VOICE, voiceId)
                .apply()
        }
        return AppSettings(
            providerId = providerId,
            modelId = modelId,
            voiceId = voiceId,
            batchDefault = prefs.getBoolean(KEY_BATCH, false),
            hasApiKey = getGeminiApiKey().isNotBlank(),
            isSecureStorageAvailable = keyVault.isAvailable,
            lanBaseUrl = prefs.getString(KEY_LAN_BASE_URL, "").orEmpty(),
            lanModelId = prefs.getString(KEY_LAN_MODEL, OpenAiCompatibleLanTtsProvider.DEFAULT_MODEL)
                ?: OpenAiCompatibleLanTtsProvider.DEFAULT_MODEL,
            lanVoiceId = prefs.getString(KEY_LAN_VOICE, OpenAiCompatibleLanTtsProvider.DEFAULT_VOICE)
                ?: OpenAiCompatibleLanTtsProvider.DEFAULT_VOICE,
            lanVoices = loadLanVoices(),
            hasLanToken = getLanToken().isNotBlank()
        )
    }

    fun lanConfig(model: String = getLanModel(), voice: String = getLanVoice()): LanTtsConfig =
        LanTtsConfig(
            baseUrl = getLanBaseUrl(),
            token = getLanToken(),
            model = model,
            voice = voice
        )

    fun getLanBaseUrl(): String = prefs.getString(KEY_LAN_BASE_URL, "").orEmpty()

    fun setLanBaseUrl(url: String) {
        prefs.edit().putString(KEY_LAN_BASE_URL, url.trim()).apply()
    }

    fun getLanModel(): String =
        prefs.getString(KEY_LAN_MODEL, OpenAiCompatibleLanTtsProvider.DEFAULT_MODEL)
            ?: OpenAiCompatibleLanTtsProvider.DEFAULT_MODEL

    fun setLanModel(model: String) {
        prefs.edit().putString(KEY_LAN_MODEL, model.trim().ifEmpty { OpenAiCompatibleLanTtsProvider.DEFAULT_MODEL }).apply()
    }

    fun getLanVoice(): String =
        prefs.getString(KEY_LAN_VOICE, OpenAiCompatibleLanTtsProvider.DEFAULT_VOICE)
            ?: OpenAiCompatibleLanTtsProvider.DEFAULT_VOICE

    fun setLanVoice(voice: String) {
        prefs.edit().putString(KEY_LAN_VOICE, voice.trim().ifEmpty { OpenAiCompatibleLanTtsProvider.DEFAULT_VOICE }).apply()
    }

    fun getLanToken(): String = keyVault.getLanToken()

    fun setLanToken(token: String) {
        keyVault.setLanToken(token)
    }

    fun getLanVoices(): List<VoiceInfo> = loadLanVoices()

    fun setLanVoices(voices: List<VoiceInfo>) {
        val arr = JSONArray()
        voices.forEach { v ->
            arr.put(
                JSONObject()
                    .put("id", v.id)
                    .put("displayName", v.displayName)
                    .put("tone", v.tone)
            )
        }
        prefs.edit().putString(KEY_LAN_VOICES, arr.toString()).apply()
    }

    private fun loadLanVoices(): List<VoiceInfo> {
        val raw = prefs.getString(KEY_LAN_VOICES, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                VoiceInfo(
                    id = o.getString("id"),
                    displayName = o.optString("displayName").ifBlank { o.getString("id") },
                    tone = o.optString("tone")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun setProvider(providerId: String) {
        prefs.edit().putString(KEY_PROVIDER, providerId).apply()
    }

    fun setModel(modelId: String) {
        prefs.edit().putString(KEY_MODEL, modelId).apply()
    }

    fun setVoice(voiceId: String) {
        prefs.edit().putString(KEY_VOICE, voiceId).apply()
    }

    fun setBatchDefault(batch: Boolean) {
        prefs.edit().putBoolean(KEY_BATCH, batch).apply()
    }

    fun getGeminiApiKey(): String = keyVault.getApiKey()

    fun setGeminiApiKey(key: String) {
        keyVault.setApiKey(key)
    }

    companion object {
        private const val KEY_PROVIDER = "provider_id"
        private const val KEY_MODEL = "model_id"
        private const val KEY_VOICE = "voice_id"
        private const val KEY_BATCH = "batch_default"
        private const val KEY_LAN_BASE_URL = "lan_base_url"
        private const val KEY_LAN_MODEL = "lan_model"
        private const val KEY_LAN_VOICE = "lan_voice"
        private const val KEY_LAN_VOICES = "lan_voices"
        private const val LEGACY_MOCK_PROVIDER_ID = "mock"
        private const val DEFAULT_PROVIDER_ID = OnDeviceKokoroTtsProvider.ID
        private const val DEFAULT_MODEL_ID = KokoroModelManager.MODEL_ID
        private const val DEFAULT_VOICE_ID = OnDeviceKokoroTtsProvider.DEFAULT_VOICE
    }
}

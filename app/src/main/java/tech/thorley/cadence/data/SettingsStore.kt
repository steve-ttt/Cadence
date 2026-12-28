package tech.thorley.cadence.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import tech.thorley.cadence.tts.GeminiTtsProvider
import tech.thorley.cadence.tts.MockTtsProvider

interface SecureKeyVault {
    val isAvailable: Boolean
    fun getApiKey(): String
    fun setApiKey(key: String)
}

class FailClosedKeyVault(private val reason: String) : SecureKeyVault {
    override val isAvailable: Boolean = false
    override fun getApiKey(): String = ""
    override fun setApiKey(key: String) {
        throw IllegalStateException("Secure key storage unavailable (" + reason + "); refusing to save API key in plaintext.")
    }
}

private class EncryptedPrefsKeyVault(private val prefs: SharedPreferences) : SecureKeyVault {
    override val isAvailable: Boolean = true
    override fun getApiKey(): String = prefs.getString(KEY_GEMINI_API, "").orEmpty()
    override fun setApiKey(key: String) {
        prefs.edit().putString(KEY_GEMINI_API, key.trim()).apply()
    }

    companion object {
        private const val KEY_GEMINI_API = "gemini_api_key"
    }
}

data class AppSettings(
    val providerId: String = MockTtsProvider.ID,
    val modelId: String = GeminiTtsProvider.DEFAULT_MODEL,
    val voiceId: String = GeminiTtsProvider.DEFAULT_VOICE,
    val batchDefault: Boolean = false,
    val hasApiKey: Boolean = false,
    val isSecureStorageAvailable: Boolean = true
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

    fun load(): AppSettings = AppSettings(
        providerId = prefs.getString(KEY_PROVIDER, MockTtsProvider.ID) ?: MockTtsProvider.ID,
        modelId = prefs.getString(KEY_MODEL, GeminiTtsProvider.DEFAULT_MODEL) ?: GeminiTtsProvider.DEFAULT_MODEL,
        voiceId = prefs.getString(KEY_VOICE, GeminiTtsProvider.DEFAULT_VOICE) ?: GeminiTtsProvider.DEFAULT_VOICE,
        batchDefault = prefs.getBoolean(KEY_BATCH, false),
        hasApiKey = getGeminiApiKey().isNotBlank(),
        isSecureStorageAvailable = keyVault.isAvailable
    )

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
    }
}

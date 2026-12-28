package tech.thorley.cadence

import android.app.Application
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.data.SettingsStore
import tech.thorley.cadence.tts.TtsProviderRegistry
import tech.thorley.cadence.tts.VoicePreviewCache
import java.io.File

class CadenceApp : Application() {
    lateinit var storage: BookStorage
        private set
    lateinit var settings: SettingsStore
        private set
    lateinit var registry: TtsProviderRegistry
        private set
    lateinit var previewCache: VoicePreviewCache
        private set

    override fun onCreate() {
        super.onCreate()
        storage = BookStorage(File(filesDir, "books"))
        settings = SettingsStore(this)
        registry = TtsProviderRegistry.default(apiKeyProvider = { settings.getGeminiApiKey() })
        previewCache = VoicePreviewCache(File(cacheDir, "voice_previews"))
    }
}

package tech.thorley.cadence

import android.app.Application
import tech.thorley.cadence.audio.AndroidM4bCodec
import tech.thorley.cadence.audio.AudioCodec
import tech.thorley.cadence.audio.AudioFileInspector
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.data.SettingsStore
import tech.thorley.cadence.tts.OnDeviceKokoroTtsProvider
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
    lateinit var audioCodec: AudioCodec
        private set

    override fun onCreate() {
        super.onCreate()
        audioCodec = AndroidM4bCodec()
        storage = BookStorage(
            File(filesDir, "books"),
            durationInspector = { AudioFileInspector.durationSeconds(it) }
        )
        settings = SettingsStore(this)
        registry = TtsProviderRegistry.default(
            apiKeyProvider = { settings.getGeminiApiKey() },
            lanConfigProvider = { settings.lanConfig() },
            lanVoicesProvider = { settings.getLanVoices() },
            onDeviceProvider = OnDeviceKokoroTtsProvider(this)
        )
        previewCache = VoicePreviewCache(File(cacheDir, "voice_previews"))
    }
}

package tech.thorley.cadence.tts

class TtsException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class ModelInfo(
    val id: String,
    val displayName: String,
    val subtitle: String = ""
)

data class VoiceInfo(
    val id: String,
    val displayName: String,
    val tone: String = ""
)

data class ProviderDescriptor(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val comingSoon: Boolean = false,
    val requiresApiKey: Boolean = false,
    val models: List<ModelInfo> = emptyList(),
    val voices: List<VoiceInfo> = emptyList()
)

interface TtsProvider {
    val id: String
    val displayName: String
    val models: List<ModelInfo>
    val voices: List<VoiceInfo>
    val previewSampleText: String
        get() = "The quick brown fox reads chapter one with clear, natural pacing."

    suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean = false): ByteArray

    fun descriptor(): ProviderDescriptor
}

class TtsProviderRegistry(
    private val providers: LinkedHashMap<String, TtsProvider>,
    private val comingSoon: List<ProviderDescriptor>
) {
    fun get(id: String): TtsProvider? = providers[id]

    fun activeProviders(): List<TtsProvider> = providers.values.toList()

    fun descriptors(): List<ProviderDescriptor> =
        providers.values.map { it.descriptor() } + comingSoon

    companion object {
        fun default(
            apiKeyProvider: () -> String,
            lanConfigProvider: () -> LanTtsConfig = { LanTtsConfig() },
            lanVoicesProvider: () -> List<VoiceInfo> = { emptyList() },
            onDeviceProvider: TtsProvider = OnDeviceKokoroTtsProvider()
        ): TtsProviderRegistry {
            val map = linkedMapOf<String, TtsProvider>(
                GeminiTtsProvider.ID to GeminiTtsProvider(apiKeyProvider = apiKeyProvider),
                OpenAiCompatibleLanTtsProvider.ID to OpenAiCompatibleLanTtsProvider(
                    configProvider = lanConfigProvider,
                    cachedVoicesProvider = lanVoicesProvider
                ),
                onDeviceProvider.id to onDeviceProvider,
                MockTtsProvider.ID to MockTtsProvider()
            )
            return TtsProviderRegistry(map, Phase2Providers.descriptors)
        }
    }
}

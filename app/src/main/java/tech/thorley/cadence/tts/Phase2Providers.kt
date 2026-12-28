package tech.thorley.cadence.tts

object Phase2Providers {
    val descriptors: List<ProviderDescriptor> = listOf(
        ProviderDescriptor(
            id = "lan-openai-compat",
            displayName = "Self-hosted LAN (OpenAI-compatible)",
            subtitle = "Point at a local Kokoro, Piper, or OpenAI-compatible TTS server on your LAN",
            comingSoon = true,
            requiresApiKey = false
        ),
        ProviderDescriptor(
            id = "local-kokoro-82m",
            displayName = "On-device open-weight (Kokoro-82M)",
            subtitle = "Offline neural TTS running locally on-device with zero API cost",
            comingSoon = true,
            requiresApiKey = false
        ),
        ProviderDescriptor(
            id = "byok-cloud-plugins",
            displayName = "Third-party cloud providers (BYOK)",
            subtitle = "Pluggable Phase 2 adapters for additional bring-your-own-key cloud TTS APIs",
            comingSoon = true,
            requiresApiKey = true
        )
    )
}

package tech.thorley.cadence.tts

object Phase2Providers {
    val descriptors: List<ProviderDescriptor> = listOf(
        ProviderDescriptor(
            id = "byok-cloud-plugins",
            displayName = "Third-party cloud providers (BYOK)",
            subtitle = "Pluggable Phase 2 adapters for additional bring-your-own-key cloud TTS APIs",
            comingSoon = true,
            requiresApiKey = true
        )
    )
}

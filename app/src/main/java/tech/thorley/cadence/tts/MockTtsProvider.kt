package tech.thorley.cadence.tts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

class MockTtsProvider : TtsProvider {
    override val id: String = ID
    override val displayName: String = "Mock / Dry-Run"
    override val models: List<ModelInfo> = listOf(
        ModelInfo("mock-v1", "Deterministic Tone (Zero Cost)", "Generates valid 24 kHz WAV locally")
    )
    override val voices: List<VoiceInfo> = listOf(
        VoiceInfo("Kore", "Kore", "Firm (220 Hz)"),
        VoiceInfo("Puck", "Puck", "Upbeat (264 Hz)"),
        VoiceInfo("Charon", "Charon", "Informative (196 Hz)"),
        VoiceInfo("Aoede", "Aoede", "Breezy (294 Hz)"),
        VoiceInfo("Fenrir", "Fenrir", "Excitable (240 Hz)")
    )

    private val voiceFrequencies = mapOf(
        "Kore" to 220,
        "Puck" to 264,
        "Charon" to 196,
        "Aoede" to 294,
        "Fenrir" to 240
    )

    override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray {
        val seconds = max(text.length / 15.0, 0.25)
        val totalSamples = (seconds * WavAudio.SAMPLE_RATE).roundToInt()
        val freq = voiceFrequencies[voice] ?: (200 + (voice.hashCode().and(0x7F)))
        val pcm = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalSamples) {
            val env = when {
                i < 480 -> i / 480.0
                i > totalSamples - 480 -> (totalSamples - i) / 480.0
                else -> 1.0
            }.coerceIn(0.0, 1.0)
            val sample = (1400.0 * env * sin(2.0 * PI * freq * i / WavAudio.SAMPLE_RATE)).toInt().toShort()
            pcm.putShort(sample)
        }
        return WavAudio.pcmToWav(pcm.array())
    }

    override fun descriptor(): ProviderDescriptor = ProviderDescriptor(
        id = id,
        displayName = displayName,
        subtitle = "Zero-cost deterministic WAV synthesis for testing",
        comingSoon = false,
        requiresApiKey = false,
        models = models,
        voices = voices
    )

    companion object {
        const val ID = "mock"
    }
}

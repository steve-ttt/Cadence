package tech.thorley.cadence

import tech.thorley.cadence.tts.GeminiTtsProvider
import tech.thorley.cadence.tts.MockTtsProvider
import tech.thorley.cadence.tts.TtsException
import tech.thorley.cadence.tts.TtsProviderRegistry
import tech.thorley.cadence.tts.VoicePreviewCache
import tech.thorley.cadence.tts.WavAudio
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class TtsAndPreviewTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun mockProviderProducesValidWavWithDistinctVoicesAndCacheHit() = runBlocking {
        val mock = MockTtsProvider()
        val wavKore = mock.synthesize("Hello world.", model = "mock-v1", voice = "Kore")
        val wavPuck = mock.synthesize("Hello world.", model = "mock-v1", voice = "Puck")

        assertEquals("RIFF", String(wavKore.copyOfRange(0, 4)))
        assertEquals("WAVE", String(wavKore.copyOfRange(8, 12)))
        assertTrue(WavAudio.durationSeconds(wavKore) > 0.2)
        assertFalse("Different voices must produce distinct audio tones", wavKore.contentEquals(wavPuck))

        // Voice preview cache test
        var calls = 0
        val countingProvider = object : tech.thorley.cadence.tts.TtsProvider by mock {
            override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray {
                calls++
                return mock.synthesize(text, model, voice)
            }
        }
        val cache = VoicePreviewCache(tempFolder.newFolder("previews"))
        val first = cache.getOrSynthesize(countingProvider, "mock-v1", "Kore")
        val second = cache.getOrSynthesize(countingProvider, "mock-v1", "Kore")
        assertEquals("Second preview call must hit disk cache", 1, calls)
        assertArrayEquals(first.readBytes(), second.readBytes())
    }

    @Test
    fun geminiProviderCallsEndpointWithHeaderAndWrapsPcmToWav() = runBlocking {
        val server = MockWebServer()
        val pcm = ByteArray(4800) { i -> (i % 120).toByte() } // 0.1s of 24kHz 16-bit mono
        val b64 = Base64.getEncoder().encodeToString(pcm)
        val responseJson = """
            {
              "candidates": [{
                "content": {
                  "parts": [{
                    "inlineData": {
                      "mimeType": "audio/L16;codec=pcm;rate=24000",
                      "data": "$b64"
                    }
                  }]
                }
              }]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))
        server.start()
        try {
            val baseUrl = server.url("/v1beta/models/").toString().trimEnd('/')
            val provider = GeminiTtsProvider(apiKeyProvider = { "test-secret-key" }, baseUrl = baseUrl)
            val wav = provider.synthesize("Testing Gemini TTS.", model = "gemini-3.8-flash-tts", voice = "Kore")

            val recorded = server.takeRequest()
            assertEquals("/v1beta/models/gemini-3.8-flash-tts:generateContent", recorded.path)
            assertEquals("test-secret-key", recorded.getHeader("x-goog-api-key"))
            val bodyStr = recorded.body.readUtf8()
            assertTrue(bodyStr.contains("Testing Gemini TTS."))
            assertTrue(bodyStr.contains("Kore"))
            assertTrue(bodyStr.contains("AUDIO"))

            assertEquals("RIFF", String(wav.copyOfRange(0, 4)))
            assertEquals(44 + pcm.size, wav.size)
            assertEquals(0.1, WavAudio.durationSeconds(wav), 0.005)
        } finally {
            server.shutdown()
        }
    }

    @Test(expected = TtsException::class)
    fun geminiProviderRejectsMissingApiKey(): Unit = runBlocking {
        val provider = GeminiTtsProvider(apiKeyProvider = { "" })
        provider.synthesize("Hello", model = "gemini-3.8-flash-tts", voice = "Kore")
    }

    @Test
    fun registryExposesActiveAndComingSoonProviders() {
        val registry = TtsProviderRegistry.default(apiKeyProvider = { "" })
        val all = registry.descriptors()
        assertTrue(all.any { it.id == "gemini-tts" && !it.comingSoon })
        assertTrue(all.any { it.id == "mock" && !it.comingSoon })
        assertTrue(all.any { it.id == "lan-openai-compat" && !it.comingSoon })
        assertTrue(all.any { it.id == "local-kokoro-82m" && !it.comingSoon })
        assertTrue(all.count { it.comingSoon } >= 1)
    }
    private fun geminiFlexRequest(useFlex: Boolean?) = runBlocking {
        val server = MockWebServer()
        val wav = WavAudio.pcmToWav(ByteArray(4800) { i -> (i % 120).toByte() })
        val b64 = Base64.getEncoder().encodeToString(wav)
        val responseJson = """
            {"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/wav","data":"$b64"}}]}}]}
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(responseJson))
        server.start()
        try {
            val provider = GeminiTtsProvider(
                apiKeyProvider = { "test-secret-key" },
                baseUrl = server.url("/v1beta/models/").toString().trimEnd('/')
            )
            val result = if (useFlex == null) {
                provider.synthesize("Testing Gemini TTS.", model = "gemini-3.8-flash-tts", voice = "Kore")
            } else {
                provider.synthesize("Testing Gemini TTS.", model = "gemini-3.8-flash-tts", voice = "Kore", useFlex = useFlex)
            }
            val body = org.json.JSONObject(server.takeRequest().body.readUtf8())
            if (useFlex == true) {
                assertEquals("flex", body.getString("serviceTier"))
            } else {
                assertFalse(body.has("serviceTier"))
                assertFalse(body.has("service_tier"))
            }
            assertArrayEquals(wav, result)
            assertEquals("RIFF", String(result.copyOfRange(0, 4)))
            assertEquals("WAVE", String(result.copyOfRange(8, 12)))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun geminiStandardModeOmitsServiceTier() {
        geminiFlexRequest(false)
        geminiFlexRequest(null)
    }

    @Test
    fun geminiFlexModeSendsServiceTierAndReturnsWav() {
        geminiFlexRequest(true)
    }

    @Test
    fun bookRendererForwardsFlexModeToProvider() = runBlocking {
        val storage = tech.thorley.cadence.data.BookStorage(tempFolder.newFolder("books"))
        val stored = storage.saveBook(
            tech.thorley.cadence.ingest.Book(
                title = "Test Book",
                author = "Author",
                chapters = listOf(
                    tech.thorley.cadence.ingest.Chapter(0, "Chapter 1", "First chapter text."),
                    tech.thorley.cadence.ingest.Chapter(1, "Chapter 2", "Second chapter text.")
                )
            )
        )
        val mock = MockTtsProvider()
        val modes = mutableListOf<Boolean>()
        val recording = object : tech.thorley.cadence.tts.TtsProvider by mock {
            override suspend fun synthesize(text: String, model: String, voice: String, useFlex: Boolean): ByteArray {
                modes.add(useFlex)
                return mock.synthesize(text, model, voice, useFlex)
            }
        }
        val renderer = tech.thorley.cadence.render.BookRenderer(storage, TestAudioCodec())
        renderer.render(stored.id, recording, model = "mock-v1", voice = "Kore", chapterIndices = listOf(0), useFlex = true)
        renderer.render(stored.id, recording, model = "mock-v1", voice = "Kore", chapterIndices = listOf(1))
        assertEquals(listOf(true, false), modes)
    }

}

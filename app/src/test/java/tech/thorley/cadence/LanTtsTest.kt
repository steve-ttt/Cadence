package tech.thorley.cadence

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tech.thorley.cadence.data.BookStorage
import tech.thorley.cadence.ingest.Book
import tech.thorley.cadence.ingest.Chapter
import tech.thorley.cadence.render.BookRenderer
import tech.thorley.cadence.tts.LanTtsConfig
import tech.thorley.cadence.tts.MockTtsProvider
import tech.thorley.cadence.tts.OpenAiCompatibleLanTtsProvider
import tech.thorley.cadence.tts.TtsException
import tech.thorley.cadence.tts.WavAudio

class LanTtsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun wavBytes(): ByteArray = WavAudio.pcmToWav(ByteArray(4800) { (it % 50).toByte() })

    @Test
    fun synthesizePostsOpenAiSpeechRequestAndReturnsWav() = runBlocking {
        val server = MockWebServer()
        val wav = wavBytes()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/wav").setBody(okio.Buffer().write(wav)))
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            val provider = OpenAiCompatibleLanTtsProvider(
                configProvider = {
                    LanTtsConfig(baseUrl = baseUrl, token = "secret-token", model = "kokoro", voice = "af_heart")
                }
            )
            val result = provider.synthesize("Hello from LAN", "kokoro", "af_heart")
            assertTrue(result.contentEquals(wav))
            val req = server.takeRequest()
            assertEquals("/v1/audio/speech", req.path)
            assertEquals("Bearer secret-token", req.getHeader("Authorization"))
            assertTrue(req.getHeader("Accept")!!.contains("audio/wav"))
            val body = JSONObject(req.body.readUtf8())
            assertEquals("kokoro", body.getString("model"))
            assertEquals("Hello from LAN", body.getString("input"))
            assertEquals("af_heart", body.getString("voice"))
            assertEquals("wav", body.getString("response_format"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun normalizesHostRootBaseUrlAndOmitsAuthorizationWhenNoToken() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(wavBytes())))
        server.start()
        try {
            val root = server.url("/").toString().trimEnd('/')
            val provider = OpenAiCompatibleLanTtsProvider(
                configProvider = { LanTtsConfig(baseUrl = root, token = "", model = "kokoro", voice = "af_heart") }
            )
            provider.synthesize("Hi", "", "")
            val req = server.takeRequest()
            assertEquals("/v1/audio/speech", req.path)
            assertEquals(null, req.getHeader("Authorization"))
            assertEquals("http://example:8880/v1", OpenAiCompatibleLanTtsProvider.normalizeBaseUrl("http://example:8880"))
            assertEquals("http://example:8880/v1", OpenAiCompatibleLanTtsProvider.normalizeBaseUrl("http://example:8880/v1/"))
            assertEquals("http://example:8880/v1/audio/speech", OpenAiCompatibleLanTtsProvider.audioSpeechUrl("http://example:8880"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsMissingUrlHttpErrorsAndNonWavAudio() = runBlocking {
        val missing = OpenAiCompatibleLanTtsProvider(configProvider = { LanTtsConfig() })
        try {
            missing.synthesize("Hello", "kokoro", "af_heart")
            fail("Expected TtsException")
        } catch (e: TtsException) {
            assertTrue(e.message!!.contains("URL is not set"))
        }

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad token"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "audio/mpeg").setBody("ID3not-wav"))
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        server.start()
        try {
            val provider = OpenAiCompatibleLanTtsProvider(
                configProvider = { LanTtsConfig(baseUrl = server.url("/v1").toString(), token = "tok", model = "kokoro", voice = "af_heart") }
            )
            try {
                provider.synthesize("Hello", "kokoro", "af_heart")
                fail("Expected 401")
            } catch (e: TtsException) {
                assertTrue(e.message!!.contains("HTTP 401"))
                assertTrue(e.message!!.contains("bad token"))
                assertTrue(e.message!!.contains("bearer token"))
            }
            try {
                provider.synthesize("Hello", "kokoro", "af_heart")
                fail("Expected non-WAV rejection")
            } catch (e: TtsException) {
                assertTrue(e.message!!.contains("non-WAV"))
            }
            try {
                provider.synthesize("Hello", "kokoro", "af_heart")
                fail("Expected empty rejection")
            } catch (e: TtsException) {
                assertTrue(e.message!!.contains("empty"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchesVoicesFromKokoroEndpointAndParsesShapes() = runBlocking {
        val server = MockWebServer()
        val response = """
            {"voices":[
              {"id":"af_alloy","name":"af_alloy","target_quality":"B","overall_grade":"C"},
              {"id":"af_heart","name":"af_heart"}
            ],"default_voice":"af_heart"}
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(response))
        server.start()
        try {
            val provider = OpenAiCompatibleLanTtsProvider(
                configProvider = { LanTtsConfig(baseUrl = server.url("/v1").toString(), token = "tok", model = "kokoro", voice = "af_heart") }
            )
            val voices = provider.fetchVoices()
            assertEquals(listOf("af_alloy", "af_heart"), voices.map { it.id })
            assertTrue(voices[0].tone.contains("Quality B"))
            assertTrue(voices[0].tone.contains("Grade C"))
            val req = server.takeRequest()
            assertEquals("/v1/audio/voices?legacy=false", req.path)
            assertEquals("Bearer tok", req.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }

        assertEquals(
            listOf("a", "b"),
            OpenAiCompatibleLanTtsProvider.parseVoices("""["a","b"]""").map { it.id }
        )
        assertEquals(
            listOf("x", "y"),
            OpenAiCompatibleLanTtsProvider.parseVoices("""{"voices":["x",{"name":"y"}]}""").map { it.id }
        )
    }

    @Test
    fun voiceFetchFallsBackWithoutLegacyQueryAndHandles404() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"voices":["af_heart","am_puck"]}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()
        try {
            val provider = OpenAiCompatibleLanTtsProvider(
                configProvider = { LanTtsConfig(baseUrl = server.url("/v1").toString(), model = "kokoro", voice = "af_heart") }
            )
            val voices = provider.fetchVoices()
            assertEquals(listOf("af_heart", "am_puck"), voices.map { it.id })
            assertEquals("/v1/audio/voices?legacy=false", server.takeRequest().path)
            assertEquals("/v1/audio/voices", server.takeRequest().path)
            try {
                provider.fetchVoices()
                fail("Expected 404 error")
            } catch (e: TtsException) {
                assertTrue(e.message!!.contains("404"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rendererUsesLanProviderForAllChunks() = runBlocking {
        val server = MockWebServer()
        val wav = wavBytes()
        repeat(2) {
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(wav)))
        }
        server.start()
        try {
            val storage = BookStorage(tempFolder.newFolder("books"))
            val stored = storage.saveBook(
                Book(
                    title = "LAN Book",
                    author = "Author",
                    chapters = listOf(
                        Chapter(0, "One", "First chapter."),
                        Chapter(1, "Two", "Second chapter.")
                    )
                )
            )
            var config = LanTtsConfig(
                baseUrl = server.url("/v1").toString(),
                token = "",
                model = "kokoro",
                voice = "af_heart"
            )
            val provider = OpenAiCompatibleLanTtsProvider(configProvider = { config })
            val manifest = BookRenderer(storage, TestAudioCodec()).render(
                stored.id, provider, "kokoro", "af_heart"
            )
            assertEquals(2, manifest.renderedCount)
            assertTrue(manifest.chapters.all { it.rendered && it.durationSeconds > 0.0 })
            assertNotNull(server.takeRequest().body.readUtf8())
            assertNotNull(server.takeRequest().body.readUtf8())
            assertTrue(storage.bookAudioFile(stored.id).isFile)
            assertFalse(storage.bookDir(stored.id).listFiles().orEmpty().any { it.name.endsWith(".wav") })
        } finally {
            server.shutdown()
        }
    }
}

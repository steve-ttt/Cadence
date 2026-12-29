package tech.thorley.cadence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import tech.thorley.cadence.tts.KokoroModelManager
import tech.thorley.cadence.tts.OnDeviceKokoroTtsProvider
import tech.thorley.cadence.tts.WavAudio

/**
 * Opt-in end-to-end test: downloads the real Kokoro-82M int8 model pack and synthesizes
 * speech locally. Run with:
 *   ./gradlew :app:connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.runKokoroModelTest=true \
 *     -Pandroid.testInstrumentationRunnerArguments.class=tech.thorley.cadence.OnDeviceKokoroInstrumentedTest
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceKokoroInstrumentedTest {
    @Test
    fun downloadsInstallsAndSynthesizesLocally() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Set runKokoroModelTest=true to download the 132 MB model and run this test",
            args.getString("runKokoroModelTest") == "true"
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        KokoroModelManager.delete(context)
        KokoroModelManager.downloadAndInstall(context)
        assertTrue(KokoroModelManager.isInstalled(context))

        val provider = OnDeviceKokoroTtsProvider(context)
        val wav = provider.synthesize(
            "Hello from on-device Kokoro. This audio was synthesized locally.",
            provider.models.first().id,
            "af_heart"
        )
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 12, Charsets.US_ASCII))
        val duration = WavAudio.durationSeconds(wav)
        assertTrue("Expected synthesized audio > 0.5s, got $duration", duration > 0.5)
    }
}

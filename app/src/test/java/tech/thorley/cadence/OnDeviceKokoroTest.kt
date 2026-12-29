package tech.thorley.cadence

import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tech.thorley.cadence.tts.KokoroModelManager
import tech.thorley.cadence.tts.OnDeviceKokoroTtsProvider
import tech.thorley.cadence.tts.TtsException
import java.io.File
import java.io.FileOutputStream

class OnDeviceKokoroTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exposesFiftyFourOfflineVoicesAndSpeakerMapping() {
        val provider = OnDeviceKokoroTtsProvider()
        assertEquals("local-kokoro-82m", provider.id)
        assertEquals(54, provider.voices.size)
        assertEquals(3, OnDeviceKokoroTtsProvider.sidForVoice("af_heart"))
        assertEquals(53, OnDeviceKokoroTtsProvider.sidForVoice("em_santa"))
        assertEquals(18, OnDeviceKokoroTtsProvider.sidForVoice("am_puck"))
        assertEquals(0, OnDeviceKokoroTtsProvider.sidForVoice("af_alloy"))
        assertEquals(null, OnDeviceKokoroTtsProvider.sidForVoice("not_a_voice"))
        assertEquals(42, OnDeviceKokoroTtsProvider.sidForVoice("42"))
        val desc = provider.descriptor()
        assertFalse(desc.comingSoon)
        assertFalse(desc.requiresApiKey)
        assertEquals(1, desc.models.size)
        assertEquals(54, desc.voices.size)
    }

    @Test
    fun synthesisFailsWithActionableMessageWhenModelMissing() = runBlocking {
        val provider = OnDeviceKokoroTtsProvider()
        try {
            provider.synthesize("Hello", provider.models.first().id, "af_heart")
            fail("Expected TtsException")
        } catch (e: TtsException) {
            assertTrue(e.message!!.contains("Kokoro", ignoreCase = true))
        }
    }

    @Test
    fun splitsLongTextIntoSentenceSizedKokoroSegments() {
        val text = "First sentence. " + "Second sentence is here! ".repeat(30) + "最后一句。"
        val segments = OnDeviceKokoroTtsProvider.splitForKokoro(text, maxChars = 80)
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it.length <= 80 })
        assertEquals(text.replace(Regex("""\s+"""), " ").trim(), segments.joinToString(" "))
        assertEquals(listOf("Hello world."), OnDeviceKokoroTtsProvider.splitForKokoro("  Hello   world.  "))
        assertTrue(OnDeviceKokoroTtsProvider.splitForKokoro("   ").isEmpty())
        val longNoPunct = "word ".repeat(100).trim()
        val wrapped = OnDeviceKokoroTtsProvider.splitForKokoro(longNoPunct, maxChars = 50)
        assertTrue(wrapped.all { it.length <= 50 })
    }

    @Test
    fun downloadClientUsesGithubCertificatePins() {
        assertTrue(KokoroModelManager.PINNED_HOSTS.contains("github.com"))
        assertTrue(KokoroModelManager.PINNED_HOSTS.contains("release-assets.githubusercontent.com"))
        assertTrue(KokoroModelManager.PINNED_HOSTS.contains("objects.githubusercontent.com"))
        assertTrue(KokoroModelManager.TLS_PINS.all { it.startsWith("sha256/") })
        KokoroModelManager.certificatePinner() // must build without throwing
    }

    @Test
    fun modelInstallCheckRequiresAllFiles() {
        val dir = tempFolder.newFolder("model")
        assertFalse(KokoroModelManager.isInstalled(dir))
        val required = listOf(
            KokoroModelManager.MODEL_FILE_NAME,
            "voices.bin",
            "tokens.txt",
            "lexicon-us-en.txt",
            "lexicon-gb-en.txt",
            "lexicon-zh.txt",
            "espeak-ng-data/phondata"
        )
        required.forEach { rel ->
            val f = File(dir, rel)
            f.parentFile?.mkdirs()
            f.writeBytes(byteArrayOf(1, 2, 3))
        }
        assertTrue(KokoroModelManager.isInstalled(dir))
        File(dir, "lexicon-zh.txt").delete()
        assertFalse(KokoroModelManager.isInstalled(dir))
    }

    @Test
    fun extractsModelTarBz2StrippingTopDirectory() {
        val archive = tempFolder.newFile("model.tar.bz2")
        val entries = mapOf(
            "kokoro-pack/model.int8.onnx" to "MODEL".toByteArray(),
            "kokoro-pack/voices.bin" to "VOICES".toByteArray(),
            "kokoro-pack/tokens.txt" to "TOKENS".toByteArray(),
            "kokoro-pack/lexicon-us-en.txt" to "LEX".toByteArray(),
            "kokoro-pack/lexicon-gb-en.txt" to "LEX".toByteArray(),
            "kokoro-pack/lexicon-zh.txt" to "LEX".toByteArray(),
            "kokoro-pack/espeak-ng-data/phondata" to "PHON".toByteArray()
        )
        writeTarBz2(archive, entries)
        val dest = tempFolder.newFolder("dest")
        KokoroModelManager.extractArchive(archive, dest)
        assertTrue(KokoroModelManager.isInstalled(dest))
        assertEquals("MODEL", File(dest, "model.int8.onnx").readText())
        assertEquals("PHON", File(dest, "espeak-ng-data/phondata").readText())
        assertFalse(File(dest, "kokoro-pack").exists())
    }

    @Test
    fun rejectsPathTraversalInModelArchive() {
        val archive = tempFolder.newFile("evil.tar.bz2")
        writeTarBz2(archive, mapOf("../escaped.txt" to "BAD".toByteArray(), "top/ok.txt" to "OK".toByteArray()))
        val dest = tempFolder.newFolder("evil-dest")
        try {
            KokoroModelManager.extractArchive(archive, dest)
            fail("Expected rejection of unsafe archive entry")
        } catch (e: Exception) {
            assertTrue(e.message!!.contains("Unsafe", ignoreCase = true) || e is java.io.IOException)
        }
        assertFalse(File(tempFolder.root, "escaped.txt").exists())
    }

    private fun writeTarBz2(target: File, files: Map<String, ByteArray>) {
        FileOutputStream(target).use { fos ->
            BZip2CompressorOutputStream(fos).use { bz ->
                TarArchiveOutputStream(bz).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    for ((name, bytes) in files) {
                        val entry = TarArchiveEntry(name)
                        entry.size = bytes.size.toLong()
                        tar.putArchiveEntry(entry)
                        tar.write(bytes)
                        tar.closeArchiveEntry()
                    }
                    tar.finish()
                }
            }
        }
    }
}

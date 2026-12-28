package tech.thorley.cadence.tts

import java.io.File
import java.security.MessageDigest

class VoicePreviewCache(private val cacheDir: File) {
    init {
        cacheDir.mkdirs()
    }

    fun cacheFile(providerId: String, modelId: String, voiceId: String): File {
        val raw = "$providerId|$modelId|$voiceId"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        val safeVoice = voiceId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(cacheDir, "preview_${providerId}_${safeVoice}_$hash.wav")
    }

    suspend fun getOrSynthesize(provider: TtsProvider, model: String, voice: String): File {
        val file = cacheFile(provider.id, model, voice)
        if (file.exists() && file.length() > 44) return file
        val wav = provider.synthesize(provider.previewSampleText, model, voice)
        val tmp = File(cacheDir, "${file.name}.part")
        tmp.writeBytes(wav)
        if (!tmp.renameTo(file)) {
            file.writeBytes(wav)
            tmp.delete()
        }
        return file
    }

    fun clear() {
        cacheDir.listFiles()?.forEach { it.delete() }
    }
}

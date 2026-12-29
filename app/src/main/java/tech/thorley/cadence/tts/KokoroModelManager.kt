package tech.thorley.cadence.tts

import android.content.Context
import okhttp3.CertificatePinner
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object KokoroModelManager {
    const val MODEL_ID = "kokoro-int8-multi-lang-v1_0"
    const val DOWNLOAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
    const val EXPECTED_ARCHIVE_SIZE = 132_371_493L
    const val EXPECTED_ARCHIVE_SHA256 = "986f8279096a8feeba7debbb229c9d878cb52caed46ad53279b2a0557bf121d7"
    const val MODEL_FILE_NAME = "model.int8.onnx"

    // Let's Encrypt root CA SPKI pins used by GitHub's TLS chain. Pinning the long-lived root
    // keys keeps downloads secure while surviving GitHub's frequent leaf/intermediate rotations;
    // the downloaded archive is additionally verified against EXPECTED_ARCHIVE_SHA256.
    internal const val ISRG_ROOT_X1_PIN = "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M="
    internal const val ISRG_ROOT_X2_PIN = "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI="
    internal val PINNED_HOSTS = listOf(
        "github.com",
        "release-assets.githubusercontent.com",
        "objects.githubusercontent.com"
    )
    internal val TLS_PINS = listOf(ISRG_ROOT_X1_PIN, ISRG_ROOT_X2_PIN)

    fun certificatePinner(): CertificatePinner = CertificatePinner.Builder().apply {
        for (host in PINNED_HOSTS) add(host, *TLS_PINS.toTypedArray())
    }.build()

    private val REQUIRED_FILES = listOf(
        MODEL_FILE_NAME,
        "voices.bin",
        "tokens.txt",
        "lexicon-us-en.txt",
        "lexicon-gb-en.txt",
        "lexicon-zh.txt",
        "espeak-ng-data/phondata"
    )

    fun modelDir(context: Context): File = File(context.filesDir, "kokoro/model")

    fun isInstalled(context: Context): Boolean = isInstalled(modelDir(context))

    fun isInstalled(dir: File): Boolean =
        REQUIRED_FILES.all { rel ->
            val f = File(dir, rel)
            f.isFile && f.length() > 0L
        }

    fun delete(context: Context): Boolean {
        val root = File(context.filesDir, "kokoro")
        return root.deleteRecursively() || !root.exists()
    }

    /**
     * Downloads the pinned Kokoro-82M int8 model archive, verifies its size/SHA-256, extracts it
     * safely into app-private storage (stripping the archive's top-level folder), and atomically
     * switches it into place.
     */
    suspend fun downloadAndInstall(
        context: Context,
        onProgress: (Int?) -> Unit = {}
    ): File {
        val client = OkHttpClient.Builder()
            .certificatePinner(certificatePinner())
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .build()
        val request = Request.Builder().url(DOWNLOAD_URL).get().build()
        val response = try {
            client.newCall(request).execute()
        } catch (e: Exception) {
            throw TtsException("Could not download Kokoro model: " + (e.message ?: "network error"), e)
        }
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw TtsException("Kokoro model download failed: HTTP ${resp.code}")
            }
            val body = resp.body ?: throw TtsException("Kokoro model download returned an empty response")
            val total = body.contentLength().takeIf { it > 0L } ?: EXPECTED_ARCHIVE_SIZE
            val root = File(context.filesDir, "kokoro")
            if (!root.isDirectory && !root.mkdirs()) {
                throw TtsException("Could not create Kokoro model directory: $root")
            }
            val archive = File(root, "download.tar.bz2.part")
            archive.delete()
            var downloaded = 0L
            var lastPercent = -1
            try {
                body.byteStream().use { input ->
                    FileOutputStream(archive).use { output ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            val pct = ((downloaded * 100) / total.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                if (downloaded != EXPECTED_ARCHIVE_SIZE) {
                    throw TtsException("Kokoro model download was incomplete ($downloaded of $EXPECTED_ARCHIVE_SIZE bytes)")
                }
                val digest = sha256(archive)
                if (!digest.equals(EXPECTED_ARCHIVE_SHA256, ignoreCase = true)) {
                    throw TtsException("Kokoro model archive failed integrity check (SHA-256 mismatch)")
                }
                onProgress(null)
                val staging = File(root, "staging")
                if (staging.exists()) staging.deleteRecursively()
                if (!staging.mkdirs()) throw TtsException("Could not create Kokoro staging directory")
                extractArchive(archive, staging)
                if (!isInstalled(staging)) {
                    throw TtsException("Kokoro model archive did not contain all required files")
                }
                val target = modelDir(context)
                if (target.exists()) target.deleteRecursively()
                target.parentFile?.mkdirs()
                if (!staging.renameTo(target)) {
                    copyDirectory(staging, target)
                    staging.deleteRecursively()
                }
                if (!isInstalled(target)) throw TtsException("Kokoro model installation failed")
                onProgress(100)
                return target
            } catch (e: Throwable) {
                if (e is TtsException) throw e
                throw TtsException("Could not install Kokoro model: " + (e.message ?: "unknown error"), e)
            } finally {
                archive.delete()
            }
        }
    }

    /** Extracts a .tar.bz2 model archive into [destination], stripping the top-level directory. */
    fun extractArchive(archive: File, destination: File) {
        val destRoot = destination.canonicalFile
        destRoot.mkdirs()
        BufferedInputStream(archive.inputStream()).use { bis ->
            BZip2CompressorInputStream(bis, true).use { bz ->
                TarArchiveInputStream(bz).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        val rawName = entry.name.replace('\\', '/')
                        if (rawName.startsWith("/")) {
                            throw IOException("Unsafe archive entry: ${entry.name}")
                        }
                        val parts = rawName.split('/').filter { it.isNotEmpty() }
                        if (parts.isEmpty()) continue
                        if (parts.any { it == ".." || it == "." }) {
                            throw IOException("Unsafe archive entry: ${entry.name}")
                        }
                        // Strip the archive's single top-level directory.
                        val relParts = if (parts.size > 1) parts.drop(1) else continue
                        val target = File(destRoot, relParts.joinToString(File.separator))
                        if (!target.canonicalFile.startsWith(destRoot)) {
                            throw IOException("Unsafe archive entry path: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            target.mkdirs()
                            continue
                        }
                        if (!entry.isFile) continue // ignore symlinks / special entries
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            val buf = ByteArray(128 * 1024)
                            while (true) {
                                val n = tar.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun copyDirectory(source: File, target: File) {
        source.walkTopDown().forEach { src ->
            val rel = src.relativeTo(source)
            val dst = File(target, rel.path)
            if (src.isDirectory) dst.mkdirs()
            else if (src.isFile) {
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
            }
        }
    }
}

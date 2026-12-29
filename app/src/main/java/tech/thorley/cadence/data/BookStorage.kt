package tech.thorley.cadence.data

import tech.thorley.cadence.ingest.Book
import tech.thorley.cadence.ingest.Chapter
import tech.thorley.cadence.ingest.CoverImage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ChapterStatus(
    val index: Int,
    val title: String,
    val chars: Int,
    val rendered: Boolean,
    val audioFileName: String,
    val durationSeconds: Double,
    val provider: String? = null,
    val voice: String? = null
)

data class BookManifest(
    val id: String,
    val title: String,
    val author: String,
    val hasCover: Boolean,
    val coverMimeType: String?,
    val chapters: List<ChapterStatus>,
    val provider: String? = null,
    val model: String? = null,
    val voice: String? = null
) {
    val renderedCount: Int get() = chapters.count { it.rendered }
    val totalChars: Int get() = chapters.sumOf { it.chars }
    val renderedDurationSeconds: Double get() = chapters.filter { it.rendered }.sumOf { it.durationSeconds }
}

data class PlaybackProgress(
    val chapterIndex: Int = 0,
    val positionMs: Long = 0L,
    val speed: Float = 1.0f
)

data class StoredBook(
    val id: String,
    val dir: File,
    val book: Book,
    val manifest: BookManifest,
    val progress: PlaybackProgress
)

class BookStorage(
    private val booksRoot: File,
    private val durationInspector: (File) -> Double = { 0.0 }
) {
    init {
        booksRoot.mkdirs()
    }

    fun bookDir(bookId: String): File = File(booksRoot, bookId)

    fun bookDirs(): List<File> =
        booksRoot.listFiles()?.filter { it.isDirectory && File(it, "book.json").exists() }.orEmpty()

    fun chapterAudioFile(bookId: String, chapterIndex: Int): File =
        File(bookDir(bookId), audioName(chapterIndex))

    fun playableChapterFile(bookId: String, chapterIndex: Int): File? {
        val m4b = chapterAudioFile(bookId, chapterIndex)
        if (m4b.isFile && m4b.length() > 0L) return m4b
        val legacy = File(bookDir(bookId), legacyAudioName(chapterIndex))
        if (legacy.isFile && legacy.length() > 0L) return legacy
        return null
    }

    fun bookAudioFile(bookId: String): File =
        File(bookDir(bookId), BOOK_AUDIO_NAME)

    fun coverFile(bookId: String): File? {
        val dir = bookDir(bookId)
        return listOf("cover.jpg", "cover.png", "cover.webp")
            .map { File(dir, it) }
            .firstOrNull { it.exists() }
    }

    fun saveBook(book: Book, id: String = slugify(book.title)): StoredBook {
        var bookId = id
        if (bookDir(bookId).exists()) {
            bookId = "${id}_${UUID.randomUUID().toString().take(6)}"
        }
        val dir = bookDir(bookId)
        dir.mkdirs()

        var coverMime: String? = null
        book.cover?.let { cov ->
            val ext = when {
                cov.mimeType.contains("png", ignoreCase = true) -> "png"
                cov.mimeType.contains("webp", ignoreCase = true) -> "webp"
                else -> "jpg"
            }
            File(dir, "cover.$ext").writeBytes(cov.bytes)
            coverMime = cov.mimeType
        }

        val bookJson = JSONObject()
            .put("id", bookId)
            .put("title", book.title)
            .put("author", book.author)
            .put("source", book.source)
            .put("coverMimeType", coverMime ?: JSONObject.NULL)
            .put(
                "chapters",
                JSONArray().apply {
                    book.chapters.forEach { ch ->
                        put(
                            JSONObject()
                                .put("index", ch.index)
                                .put("title", ch.title)
                                .put("text", ch.text)
                        )
                    }
                }
            )
        writeAtomic(File(dir, "book.json"), bookJson.toString())

        val manifest = rebuildManifest(bookId, book, coverMime)
        val progress = PlaybackProgress()
        saveProgress(bookId, progress)
        return StoredBook(bookId, dir, book, manifest, progress)
    }

    fun listBooks(): List<StoredBook> {
        val dirs = booksRoot.listFiles()?.filter { it.isDirectory && File(it, "book.json").exists() }
            ?: return emptyList()
        return dirs.sortedByDescending { it.lastModified() }.mapNotNull { dir ->
            runCatching { loadStoredBook(dir.name) }.getOrNull()
        }
    }

    fun loadStoredBook(bookId: String): StoredBook {
        val dir = bookDir(bookId)
        val bookFile = File(dir, "book.json")
        require(bookFile.exists()) { "Book not found: $bookId" }
        val json = JSONObject(bookFile.readText())
        val coverMime = json.optString("coverMimeType").takeIf { it.isNotEmpty() && it != "null" }
        val covFile = coverFile(bookId)
        val cover = if (covFile != null && coverMime != null) CoverImage(covFile.readBytes(), coverMime) else null
        val chaptersArr = json.getJSONArray("chapters")
        val chapters = List(chaptersArr.length()) { i ->
            val c = chaptersArr.getJSONObject(i)
            Chapter(c.getInt("index"), c.getString("title"), c.getString("text"))
        }
        val book = Book(
            title = json.getString("title"),
            author = json.optString("author", ""),
            chapters = chapters,
            source = json.optString("source", ""),
            cover = cover
        )
        val manifest = loadManifest(bookId) ?: rebuildManifest(bookId, book, coverMime)
        val progress = loadProgress(bookId)
        return StoredBook(bookId, dir, book, manifest, progress)
    }

    fun loadManifest(bookId: String): BookManifest? {
        val f = File(bookDir(bookId), "manifest.json")
        if (!f.exists()) return null
        val j = JSONObject(f.readText())
        val arr = j.getJSONArray("chapters")
        val chapters = List(arr.length()) { i ->
            val c = arr.getJSONObject(i)
            ChapterStatus(
                index = c.getInt("index"),
                title = c.getString("title"),
                chars = c.getInt("chars"),
                rendered = c.getBoolean("rendered"),
                audioFileName = c.getString("audioFileName"),
                durationSeconds = c.optDouble("durationSeconds", 0.0),
                provider = c.optString("provider").takeIf { it.isNotEmpty() && it != "null" },
                voice = c.optString("voice").takeIf { it.isNotEmpty() && it != "null" }
            )
        }
        return BookManifest(
            id = j.getString("id"),
            title = j.getString("title"),
            author = j.optString("author", ""),
            hasCover = j.optBoolean("hasCover", false),
            coverMimeType = j.optString("coverMimeType").takeIf { it.isNotEmpty() && it != "null" },
            chapters = chapters,
            provider = j.optString("provider").takeIf { it.isNotEmpty() && it != "null" },
            model = j.optString("model").takeIf { it.isNotEmpty() && it != "null" },
            voice = j.optString("voice").takeIf { it.isNotEmpty() && it != "null" }
        )
    }

    fun saveManifest(bookId: String, manifest: BookManifest) {
        val j = JSONObject()
            .put("id", manifest.id)
            .put("title", manifest.title)
            .put("author", manifest.author)
            .put("hasCover", manifest.hasCover)
            .put("coverMimeType", manifest.coverMimeType ?: JSONObject.NULL)
            .put("provider", manifest.provider ?: JSONObject.NULL)
            .put("model", manifest.model ?: JSONObject.NULL)
            .put("voice", manifest.voice ?: JSONObject.NULL)
            .put(
                "chapters",
                JSONArray().apply {
                    manifest.chapters.forEach { c ->
                        put(
                            JSONObject()
                                .put("index", c.index)
                                .put("title", c.title)
                                .put("chars", c.chars)
                                .put("rendered", c.rendered)
                                .put("audioFileName", c.audioFileName)
                                .put("durationSeconds", c.durationSeconds)
                                .put("provider", c.provider ?: JSONObject.NULL)
                                .put("voice", c.voice ?: JSONObject.NULL)
                        )
                    }
                }
            )
        writeAtomic(File(bookDir(bookId), "manifest.json"), j.toString())
    }

    fun rebuildManifest(
        bookId: String,
        book: Book,
        coverMime: String? = null,
        previous: BookManifest? = null,
        freshIndices: Set<Int> = emptySet(),
        providerId: String? = null,
        modelId: String? = null,
        voiceId: String? = null,
        durations: Map<Int, Double> = emptyMap()
    ): BookManifest {
        val prevMap = previous?.chapters?.associateBy { it.index }.orEmpty()
        val chapters = book.chapters.map { ch ->
            val audioFile = chapterAudioFile(bookId, ch.index)
            val rendered = audioFile.exists() && audioFile.length() > 0L
            val dur = when {
                !rendered -> 0.0
                durations.containsKey(ch.index) -> durations.getValue(ch.index)
                ch.index in freshIndices -> durationInspector(audioFile)
                else -> prevMap[ch.index]?.takeIf { it.rendered && it.durationSeconds > 0.0 }?.durationSeconds
                    ?: durationInspector(audioFile)
            }
            val prov = when {
                !rendered -> null
                ch.index in freshIndices -> providerId
                else -> prevMap[ch.index]?.provider
            }
            val v = when {
                !rendered -> null
                ch.index in freshIndices -> voiceId
                else -> prevMap[ch.index]?.voice
            }
            ChapterStatus(
                index = ch.index,
                title = ch.title,
                chars = ch.text.length,
                rendered = rendered,
                audioFileName = audioName(ch.index),
                durationSeconds = dur,
                provider = prov,
                voice = v
            )
        }
        val manifest = BookManifest(
            id = bookId,
            title = book.title,
            author = book.author,
            hasCover = coverFile(bookId) != null,
            coverMimeType = coverMime ?: previous?.coverMimeType,
            chapters = chapters,
            provider = providerId ?: previous?.provider,
            model = modelId ?: previous?.model,
            voice = voiceId ?: previous?.voice
        )
        saveManifest(bookId, manifest)
        return manifest
    }

    fun loadProgress(bookId: String): PlaybackProgress {
        val f = File(bookDir(bookId), "progress.json")
        if (!f.exists()) return PlaybackProgress()
        return runCatching {
            val j = JSONObject(f.readText())
            PlaybackProgress(
                chapterIndex = j.optInt("chapterIndex", 0).coerceAtLeast(0),
                positionMs = j.optLong("positionMs", 0L).coerceAtLeast(0L),
                speed = j.optDouble("speed", 1.0).toFloat().coerceIn(0.75f, 2.0f)
            )
        }.getOrDefault(PlaybackProgress())
    }

    fun saveProgress(bookId: String, progress: PlaybackProgress) {
        val dir = bookDir(bookId)
        if (!dir.exists()) return
        val j = JSONObject()
            .put("chapterIndex", progress.chapterIndex.coerceAtLeast(0))
            .put("positionMs", progress.positionMs.coerceAtLeast(0L))
            .put("speed", progress.speed.coerceIn(0.75f, 2.0f).toDouble())
        writeAtomic(File(dir, "progress.json"), j.toString())
    }

    fun clearRenderedAudio(bookId: String? = null): Int {
        var deleted = 0
        val targets = if (bookId != null) listOf(bookDir(bookId)) else booksRoot.listFiles()?.toList().orEmpty()
        for (dir in targets) {
            if (!dir.isDirectory) continue
            dir.listFiles()?.filter {
                it.isFile && ((it.name.startsWith("chapter-") && (it.name.endsWith(".m4b") || it.name.endsWith(".wav"))) ||
                    it.name == BOOK_AUDIO_NAME)
            }?.forEach {
                if (it.delete()) deleted++
            }
            val chunkRoot = File(dir, "chunks")
            if (chunkRoot.exists()) {
                val chunks = chunkRoot.walkTopDown().filter { it.isFile }.toList()
                deleted += chunks.count { it.delete() }
                chunkRoot.deleteRecursively()
            }
            if (File(dir, "book.json").exists()) {
                runCatching {
                    val stored = loadStoredBook(dir.name)
                    rebuildManifest(dir.name, stored.book, stored.manifest.coverMimeType, previous = stored.manifest)
                }
            }
        }
        return deleted
    }

    fun totalAudioBytes(): Long {
        var total = 0L
        booksRoot.listFiles()?.forEach { dir ->
            if (dir.isDirectory) {
                dir.walkTopDown().filter { it.isFile && (it.name.endsWith(".m4b") || it.name.endsWith(".wav")) }
                    .forEach { total += it.length() }
            }
        }
        return total
    }

    fun deleteBook(bookId: String) {
        bookDir(bookId).deleteRecursively()
    }

    private fun writeAtomic(file: File, content: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(file)) {
            file.writeText(content)
            tmp.delete()
        }
    }

    companion object {
        const val BOOK_AUDIO_NAME = "book.m4b"

        fun audioName(index: Int): String = "chapter-%03d.m4b".format(index + 1)

        fun legacyAudioName(index: Int): String = "chapter-%03d.wav".format(index + 1)

        /** User-facing M4B filename: title-author.m4b (sanitized, lowercase, bounded length). */
        fun exportFileName(title: String, author: String): String {
            fun clean(value: String, max: Int): String = value.lowercase()
                .replace(Regex("""[^a-z0-9]+"""), "-")
                .trim('-')
                .take(max)
                .trim('-')
            val parts = listOf(clean(title, 60), clean(author, 40)).filter { it.isNotEmpty() }
            val base = parts.joinToString("-").ifEmpty { "audiobook" }
            return "$base.m4b"
        }

        fun slugify(title: String): String {
            val base = title.lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(40)
            return base.ifEmpty { "book" }
        }
    }
}

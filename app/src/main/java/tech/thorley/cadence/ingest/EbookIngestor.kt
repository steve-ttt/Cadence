package tech.thorley.cadence.ingest

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

object EbookIngestor {
    private val TXT_HEADING = Regex(
        """^(chapter|part|book)\s+(\d+|[ivxlcdm]+)\s*(?:$|[:.\-\u2013\u2014]\s*\S.*$)""",
        RegexOption.IGNORE_CASE
    )
    private val ENCODING_REGEX = Regex("""encoding=["']([\w-]+)""")
    private val CHARSET_REGEX = Regex("""charset=["']?([\w-]+)""", RegexOption.IGNORE_CASE)
    private val SPACE_SPLIT = Regex("""\s+""")

    fun loadBook(file: File): Book {
        val ext = file.extension.lowercase()
        return loadBook(file.readBytes(), file.name, file.absolutePath, ext)
    }

    fun loadBook(input: InputStream, fileName: String): Book {
        val bytes = input.readBytes()
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return loadBook(bytes, fileName, fileName, ext)
    }

    fun loadBook(
        bytes: ByteArray,
        fileName: String,
        source: String = fileName,
        ext: String = fileName.substringAfterLast('.', "").lowercase()
    ): Book {
        val stem = fileName.substringBeforeLast('.')
        return when (ext) {
            "epub" -> loadEpub(bytes, stem, source)
            "html", "htm", "xhtml" -> loadHtml(bytes, stem, source)
            "txt", "text", "md" -> loadTxt(bytes, stem, source)
            else -> throw IllegalArgumentException("Unsupported ebook type: .$ext (use .epub, .html, or .txt)")
        }
    }

    fun decodeBytes(data: ByteArray): String {
        if (data.size >= 3 && data[0] == 0xEF.toByte() && data[1] == 0xBB.toByte() && data[2] == 0xBF.toByte()) {
            return String(data, 3, data.size - 3, StandardCharsets.UTF_8)
        }
        val head200 = String(data, 0, minOf(data.size, 200), StandardCharsets.ISO_8859_1)
        val head2000 = String(data, 0, minOf(data.size, 2000), StandardCharsets.ISO_8859_1)
        val declared = ENCODING_REGEX.find(head200)?.groupValues?.get(1)
            ?: CHARSET_REGEX.find(head2000)?.groupValues?.get(1)
        val candidates = buildList {
            if (declared != null) add(declared)
            add("UTF-8")
            add("windows-1252")
            add("ISO-8859-1")
        }
        for (enc in candidates) {
            try {
                val cs = Charset.forName(enc)
                return cs.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString()
            } catch (_: Exception) {
                continue
            }
        }
        return String(data, StandardCharsets.ISO_8859_1)
    }

    private data class Section(
        var title: String? = null,
        var tocTitle: String? = null,
        val parts: MutableList<String> = mutableListOf()
    )

    private fun sectionsFromBlocks(blocks: List<HtmlBlock>, splitAnchors: Map<String, String> = emptyMap()): MutableList<Section> {
        val sections = mutableListOf<Section>()
        var cur = Section()

        fun close() {
            if (cur.parts.isNotEmpty() || cur.title != null) sections.add(cur)
        }

        for (b in blocks) {
            val toc = b.anchors.firstNotNullOfOrNull { splitAnchors[it] }
            if (b.kind == "heading" || toc != null) {
                if (cur.parts.isNotEmpty() || cur.title != null) {
                    close()
                    cur = Section()
                }
                if (b.kind == "heading") cur.title = b.text.replace('\n', ' ')
                if (toc != null) cur.tocTitle = toc
            }
            cur.parts.add(b.text)
        }
        close()
        return sections
    }

    private fun toChapters(sections: List<Section>, fallbackTitle: String): List<Chapter> {
        val chapters = mutableListOf<Chapter>()
        for (s in sections) {
            val text = s.parts.joinToString("\n\n").trim()
            if (text.isEmpty()) continue
            val title = s.tocTitle ?: s.title ?: fallbackTitle
            chapters.add(Chapter(chapters.size, title, text))
        }
        return chapters
    }

    fun loadHtml(bytes: ByteArray, stem: String, source: String = ""): Book {
        val parsed = HtmlBlockParser.parse(decodeBytes(bytes))
        val sections = sectionsFromBlocks(parsed.blocks)
        val name = parsed.h1.ifEmpty { parsed.title.ifEmpty { stem } }
        if (sections.isNotEmpty() && sections[0].title == null && sections.size > 1) {
            sections[0].title = name
        }
        return Book(name, parsed.author, toChapters(sections, name), source)
    }

    fun loadTxt(bytes: ByteArray, stem: String, source: String = ""): Book {
        val raw = decodeBytes(bytes).replace("\r\n", "\n").replace("\r", "\n")
        val sections = mutableListOf(Section())
        val para = mutableListOf<String>()

        fun flush() {
            if (para.isNotEmpty()) {
                val text = HtmlBlockParser.clean(para.joinToString("\n"))
                if (text.isNotEmpty()) sections.last().parts.add(text)
                para.clear()
            }
        }

        for (line in raw.split('\n')) {
            val s = line.trim()
            if (s.isNotEmpty() && TXT_HEADING.matches(s) && s.length <= 80) {
                flush()
                sections.add(Section(title = s, parts = mutableListOf(s)))
            } else if (s.isEmpty()) {
                flush()
            } else {
                para.add(s)
            }
        }
        flush()
        if (sections.isNotEmpty() && sections[0].parts.isEmpty() && sections[0].title == null) {
            sections.removeAt(0)
        }
        return Book(stem, "", toChapters(sections, stem), source)
    }

    private data class ManifestItem(val href: String, val type: String, val props: String)
    private data class TocEntry(val file: String, val frag: String, val title: String)

    fun loadEpub(bytes: ByteArray, stem: String, source: String = ""): Book {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) entries[normPath(entry.name)] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val containerBytes = entries["META-INF/container.xml"]
            ?: throw IllegalArgumentException("Invalid EPUB: missing META-INF/container.xml")
        val container = parseXml(containerBytes)
        val rootfile = findAll(container, "rootfile").firstOrNull()
            ?: throw IllegalArgumentException("Invalid EPUB: missing rootfile")
        val opfPath = normPath(unquote(rootfile.getAttribute("full-path")))
        val opfDir = parentDir(opfPath)
        val opfBytes = entries[opfPath]
            ?: throw IllegalArgumentException("Invalid EPUB: missing OPF at $opfPath")
        val opf = parseXml(opfBytes)

        val title = findAll(opf, "title").firstOrNull()?.textContent?.trim().orEmpty().ifEmpty { stem }
        val author = findAll(opf, "creator").firstOrNull()?.textContent?.trim().orEmpty()

        val manifest = LinkedHashMap<String, ManifestItem>()
        for (item in findAll(opf, "item")) {
            val id = item.getAttribute("id")
            manifest[id] = ManifestItem(
                href = unquote(item.getAttribute("href")),
                type = item.getAttribute("media-type"),
                props = item.getAttribute("properties") ?: ""
            )
        }

        val toc = tocEpub(entries, opf, opfDir, manifest)
        val tocByFile = LinkedHashMap<String, MutableList<Pair<String, String>>>()
        for (t in toc) tocByFile.getOrPut(t.file) { mutableListOf() }.add(t.frag to t.title)

        val cover = epubCover(entries, opf, opfDir, manifest)
        val sections = mutableListOf<Section>()
        for (ref in findAll(opf, "itemref")) {
            val linear = ref.getAttribute("linear").ifEmpty { "yes" }
            if (linear.equals("no", ignoreCase = true)) continue
            val item = manifest[ref.getAttribute("idref")] ?: continue
            if (!item.type.contains("html", ignoreCase = true)) continue
            val file = joinPath(opfDir, item.href)
            val fileBytes = entries[file] ?: continue
            val parsed = HtmlBlockParser.parse(decodeBytes(fileBytes))
            val fileToc = tocByFile[file].orEmpty()
            val anchors = LinkedHashMap<String, String>()
            for ((frag, t) in fileToc) if (frag.isNotEmpty()) anchors[frag] = t
            val secs = sectionsFromBlocks(parsed.blocks, anchors)
            val fileLevel = fileToc.firstOrNull { it.first.isEmpty() }?.second
            if (secs.isNotEmpty() && fileLevel != null && secs[0].tocTitle == null) {
                secs[0].tocTitle = fileLevel
            }
            sections.addAll(secs)
        }

        return Book(title, author, toChapters(sections, title), source, cover)
    }

    private fun tocEpub(
        entries: Map<String, ByteArray>,
        opf: Element,
        opfDir: String,
        manifest: Map<String, ManifestItem>
    ): List<TocEntry> {
        val spine = findAll(opf, "spine").firstOrNull()
        val tocId = spine?.getAttribute("toc")?.takeIf { it.isNotEmpty() }
        var ncxHref: String? = null
        var navHref: String? = null
        for ((id, item) in manifest) {
            if (id == tocId || item.type == "application/x-dtbncx+xml") ncxHref = item.href
            if ("nav" in item.props.split(SPACE_SPLIT)) {
                navHref = item.href
                break
            }
        }
        if (navHref != null) {
            val navPath = joinPath(opfDir, navHref)
            val navBytes = entries[navPath]
            if (navBytes != null) {
                val root = runCatching { parseXml(navBytes) }.getOrNull()
                if (root != null) {
                    val navs = findAll(root, "nav").filter { n ->
                        val epubType = n.getAttributeNS("http://www.idpf.org/2007/ops", "type")
                            .ifEmpty { n.getAttribute("epub:type") }
                            .ifEmpty { n.getAttribute("type") }
                        "toc" in epubType.split(SPACE_SPLIT)
                    }
                    val scope = navs.firstOrNull() ?: root
                    val base = parentDir(navPath)
                    val out = mutableListOf<TocEntry>()
                    for (a in findAll(scope, "a")) {
                        val href = a.getAttribute("href").takeIf { it.isNotEmpty() } ?: continue
                        val decoded = unquote(href)
                        val file = decoded.substringBefore('#')
                        val frag = decoded.substringAfter('#', "")
                        val title = HtmlBlockParser.clean(a.textContent ?: "").replace('\n', ' ')
                        val resolved = if (file.isNotEmpty()) joinPath(base, file) else navPath
                        out.add(TocEntry(resolved, frag, title))
                    }
                    if (out.isNotEmpty()) return out
                }
            }
        }
        if (ncxHref != null) {
            val ncxPath = joinPath(opfDir, ncxHref)
            val ncxBytes = entries[ncxPath] ?: return emptyList()
            val root = runCatching { parseXml(ncxBytes) }.getOrNull() ?: return emptyList()
            val base = parentDir(ncxPath)
            val points = mutableListOf<Pair<Int, TocEntry>>()
            findAll(root, "navpoint").forEachIndexed { i, np ->
                val label = findAll(np, "text").firstOrNull()
                val content = findAll(np, "content").firstOrNull() ?: return@forEachIndexed
                val src = unquote(content.getAttribute("src"))
                val file = src.substringBefore('#')
                val frag = src.substringAfter('#', "")
                val order = np.getAttribute("playOrder").toIntOrNull() ?: (1_000_000 + i)
                val title = if (label != null) HtmlBlockParser.clean(label.textContent ?: "").replace('\n', ' ') else ""
                points.add(order to TocEntry(joinPath(base, file), frag, title))
            }
            return points.sortedBy { it.first }.map { it.second }
        }
        return emptyList()
    }

    private fun epubCover(
        entries: Map<String, ByteArray>,
        opf: Element,
        opfDir: String,
        manifest: Map<String, ManifestItem>
    ): CoverImage? {
        var coverId: String? = null
        for (meta in findAll(opf, "meta")) {
            if (meta.getAttribute("name") == "cover") coverId = meta.getAttribute("content")
        }
        val item = (coverId?.let { manifest[it] })
            ?: manifest.values.firstOrNull { "cover-image" in it.props.split(SPACE_SPLIT) }
            ?: return null
        if (!item.type.startsWith("image/")) return null
        val path = joinPath(opfDir, item.href)
        val bytes = entries[path] ?: return null
        return CoverImage(bytes, item.type)
    }

    private fun parseXml(bytes: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
    }

    private fun findAll(root: Element, localNameLower: String): List<Element> {
        val out = mutableListOf<Element>()
        fun walk(el: Element) {
            val ln = (el.localName ?: el.tagName.substringAfter(':')).lowercase()
            if (ln == localNameLower) out.add(el)
            var child = el.firstChild
            while (child != null) {
                if (child is Element) walk(child)
                child = child.nextSibling
            }
        }
        walk(root)
        return out
    }

    private fun unquote(s: String): String = runCatching {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(s)

    private fun parentDir(path: String): String {
        val idx = path.lastIndexOf('/')
        return if (idx == -1) "" else path.substring(0, idx)
    }

    private fun joinPath(base: String, rel: String): String =
        normPath(if (base.isEmpty()) rel else "$base/$rel")

    private fun normPath(path: String): String {
        val parts = ArrayDeque<String>()
        for (p in path.replace('\\', '/').split('/')) {
            when (p) {
                "", "." -> continue
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(p)
            }
        }
        return parts.joinToString("/")
    }
}

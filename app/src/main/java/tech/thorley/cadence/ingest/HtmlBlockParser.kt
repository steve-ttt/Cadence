package tech.thorley.cadence.ingest

data class HtmlBlock(
    val kind: String,
    val text: String,
    val anchors: MutableList<String>
)

data class ParsedHtml(
    val blocks: List<HtmlBlock>,
    val title: String,
    val author: String,
    val h1: String
)

object HtmlBlockParser {
    private val HEADINGS = setOf("h1", "h2", "h3")
    private val BLOCKS = setOf(
        "p", "div", "li", "blockquote", "tr", "dt", "dd", "pre", "section", "article", "hr",
        "h4", "h5", "h6", "table", "ul", "ol", "dl", "figure", "figcaption", "header", "footer"
    )
    private val SKIP = setOf("script", "style", "head", "noscript", "svg", "template")
    private val ORDINAL_REGEX = Regex("^(st|nd|rd|th)$", RegexOption.IGNORE_CASE)
    private val WS_REGEX = Regex("[ \t\u000C\u000B]+")
    private val ATTR_REGEX = Regex("""([a-zA-Z_:][\w:.-]*)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?""")
    private val ENTITY_REGEX = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]+);")

    private val NAMED_ENTITIES: Map<String, String> by lazy {
        val map = HashMap<String, String>(2500)
        val stream = HtmlBlockParser::class.java.getResourceAsStream("/html5_entities.tsv")
        if (stream != null) {
            stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val key = line.substring(0, tab)
                    val cps = line.substring(tab + 1).split(',')
                    val sb = StringBuilder(cps.size)
                    for (hex in cps) {
                        val cp = hex.toIntOrNull(16)
                        if (cp != null && Character.isValidCodePoint(cp)) {
                            sb.appendCodePoint(cp)
                        }
                    }
                    map[key] = sb.toString()
                }
            }
        }
        map
    }

    fun clean(text: String): String {
        val norm = text.replace('\u00A0', ' ').replace("\r", "")
        return norm.split('\n')
            .map { WS_REGEX.replace(it, " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    fun decodeEntities(input: String): String {
        if (!input.contains('&')) return input
        return ENTITY_REGEX.replace(input) { m ->
            val token = m.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) -> {
                    val cp = token.substring(2).toIntOrNull(16)
                    if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
                }
                token.startsWith("#") -> {
                    val cp = token.substring(1).toIntOrNull(10)
                    if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
                }
                else -> NAMED_ENTITIES[token] ?: m.value
            }
        }
    }

    fun parse(html: String): ParsedHtml {
        val state = ParserState()
        var i = 0
        val n = html.length
        while (i < n) {
            val lt = html.indexOf('<', i)
            if (lt == -1) {
                state.handleData(decodeEntities(html.substring(i)))
                break
            }
            if (lt > i) {
                state.handleData(decodeEntities(html.substring(i, lt)))
            }
            if (html.startsWith("<!--", lt)) {
                val end = html.indexOf("-->", lt + 4)
                i = if (end == -1) n else end + 3
                continue
            }
            if (html.startsWith("<![CDATA[", lt)) {
                val end = html.indexOf("]]>", lt + 9)
                if (end == -1) {
                    state.handleData(html.substring(lt + 9))
                    break
                } else {
                    state.handleData(html.substring(lt + 9, end))
                    i = end + 3
                    continue
                }
            }
            if (lt + 1 < n && (html[lt + 1] == '!' || html[lt + 1] == '?')) {
                val gt = html.indexOf('>', lt + 2)
                i = if (gt == -1) n else gt + 1
                continue
            }
            val gt = findTagEnd(html, lt + 1)
            if (gt == -1) {
                state.handleData(decodeEntities(html.substring(lt)))
                break
            }
            val rawTag = html.substring(lt + 1, gt).trim()
            if (rawTag.isNotEmpty()) {
                if (rawTag.startsWith("/")) {
                    val name = rawTag.substring(1).trim().takeWhile { !it.isWhitespace() && it != '/' }.lowercase()
                    if (name.isNotEmpty()) state.handleEndTag(name)
                } else {
                    val selfClosing = rawTag.endsWith("/")
                    val content = if (selfClosing) rawTag.dropLast(1).trimEnd() else rawTag
                    val spaceIdx = content.indexOfFirst { it.isWhitespace() }
                    val name = (if (spaceIdx == -1) content else content.substring(0, spaceIdx)).lowercase()
                    val attrStr = if (spaceIdx == -1) "" else content.substring(spaceIdx + 1)
                    val attrs = parseAttrs(attrStr)
                    if (name.isNotEmpty()) {
                        if (selfClosing) state.handleStartEndTag(name, attrs)
                        else state.handleStartTag(name, attrs)
                    }
                }
            }
            i = gt + 1
        }
        state.close()
        if (state.anchors.isNotEmpty() && state.blocks.isNotEmpty()) {
            state.blocks.last().anchors.addAll(state.anchors)
        }
        return ParsedHtml(
            blocks = state.blocks,
            title = clean(state.title.toString()),
            author = state.author,
            h1 = clean(state.h1.toString())
        )
    }

    private fun findTagEnd(html: String, start: Int): Int {
        var inSingle = false
        var inDouble = false
        var idx = start
        while (idx < html.length) {
            val c = html[idx]
            when {
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                c == '>' && !inSingle && !inDouble -> return idx
            }
            idx++
        }
        return -1
    }

    private fun parseAttrs(attrStr: String): Map<String, String> {
        if (attrStr.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (m in ATTR_REGEX.findAll(attrStr)) {
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
            map[key] = decodeEntities(value)
        }
        return map
    }

    private class ParserState {
        val blocks = mutableListOf<HtmlBlock>()
        val buf = StringBuilder()
        var anchors = mutableListOf<String>()
        var skip = 0
        var inHeading = false
        val title = StringBuilder()
        var inTitle = false
        var author = ""
        val h1 = StringBuilder()
        var h1Done = false
        var inH1 = false
        var script: String? = null
        val scriptBuf = StringBuilder()
        var scriptSep = false

        private fun flush(kind: String = "text") {
            val text = clean(buf.toString())
            buf.setLength(0)
            if (text.isNotEmpty()) {
                blocks.add(HtmlBlock(kind, text, anchors))
                anchors = mutableListOf()
            }
        }

        private fun separateAfterScript(nextText: String) {
            if (scriptSep) {
                if (nextText.isNotEmpty() && nextText[0].isLetterOrDigit()) {
                    buf.append(' ')
                }
                scriptSep = false
            }
        }

        private fun endScript() {
            val kind = script
            script = null
            val inner = clean(scriptBuf.toString()).replace('\n', ' ')
            scriptBuf.setLength(0)
            if (inner.isEmpty()) return
            val prevLast = if (buf.isNotEmpty()) buf[buf.length - 1] else null
            when {
                kind == "sup" && ORDINAL_REGEX.matches(inner) -> buf.append(inner)
                kind == "sup" && inner.all { it.isDigit() } && prevLast?.isDigit() == true -> buf.append('^').append(inner)
                else -> {
                    if (prevLast?.isLetterOrDigit() == true) buf.append(' ')
                    buf.append(inner)
                    scriptSep = true
                }
            }
        }

        fun handleStartTag(tag: String, attrs: Map<String, String>) {
            if (tag == "title") inTitle = true
            if (tag == "meta" && attrs["name"]?.lowercase() == "author" && !attrs["content"].isNullOrBlank()) {
                author = attrs["content"]!!.trim()
            }
            if ((tag == "sup" || tag == "sub") && skip == 0) {
                separateAfterScript(tag)
                script = tag
                scriptBuf.setLength(0)
                return
            }
            if (tag in SKIP) {
                skip++
                return
            }
            if (skip > 0) return
            attrs["id"]?.takeIf { it.isNotEmpty() }?.let { anchors.add(it) }
            attrs["name"]?.takeIf { it.isNotEmpty() }?.let { anchors.add(it) }
            separateAfterScript(tag)
            if (tag == "h1") inH1 = true
            when {
                tag in HEADINGS -> {
                    flush(if (inHeading) "heading" else "text")
                    inHeading = true
                }
                tag == "br" -> buf.append('\n')
                tag in BLOCKS -> flush(if (inHeading) "heading" else "text")
            }
        }

        fun handleStartEndTag(tag: String, attrs: Map<String, String>) {
            handleStartTag(tag, attrs)
            when {
                tag in SKIP -> skip = (skip - 1).coerceAtLeast(0)
                tag in HEADINGS || tag == "sup" || tag == "sub" -> handleEndTag(tag)
            }
        }

        fun handleEndTag(tag: String) {
            if (tag == "title") inTitle = false
            if (tag in SKIP) {
                skip = (skip - 1).coerceAtLeast(0)
                return
            }
            if (skip > 0) return
            if ((tag == "sup" || tag == "sub") && script == tag) {
                endScript()
                return
            }
            if (tag == "h1") {
                inH1 = false
                if (h1.toString().isNotBlank()) h1Done = true
            }
            when {
                tag in HEADINGS && inHeading -> {
                    flush("heading")
                    inHeading = false
                }
                tag in BLOCKS -> flush(if (inHeading) "heading" else "text")
            }
        }

        fun handleData(data: String) {
            if (inTitle) title.append(data)
            if (skip > 0) return
            if (script != null) {
                scriptBuf.append(data)
                return
            }
            separateAfterScript(data)
            if (inH1 && !h1Done) h1.append(data)
            buf.append(data)
        }

        fun close() {
            flush(if (inHeading) "heading" else "text")
        }
    }
}

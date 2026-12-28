package tech.thorley.cadence.chunk

object TextChunker {
    const val DEFAULT_MAX_CHARS = 4000

    private val SENTENCE_END = Regex("""[.!?\u2026]["\u201d\u2019')\]]*(\s+)""")
    private val WORD_BEFORE_DOT = Regex("""([\w.]+)$""")
    private val ABBREV = setOf(
        "a.m", "p.m", "mr", "mrs", "ms", "dr", "st", "prof", "sr", "jr",
        "e.g", "i.e", "etc", "vs", "no", "mt", "capt", "lt", "col", "gen"
    )

    private fun isSentenceBreak(text: String, dot: Int): Boolean {
        if (text[dot] != '.') return true
        if (dot > 0 && dot + 1 < text.length && text[dot - 1].isDigit() && text[dot + 1].isDigit()) {
            return false
        }
        val m = WORD_BEFORE_DOT.find(text.substring(0, dot))
        val word = m?.groupValues?.get(1)?.lowercase() ?: ""
        if (word in ABBREV || (word.length == 1 && word[0].isLetter())) return false
        return true
    }

    private fun lastBoundary(text: String, start: Int, end: Int): Int? {
        val para = text.lastIndexOf("\n\n", (end - 2).coerceAtLeast(0))
        if (para > start) {
            var pos = para + 2
            while (pos < end && text[pos] == '\n') pos++
            return pos
        }
        var best: Int? = null
        val sub = text.substring(start, end)
        for (m in SENTENCE_END.findAll(sub)) {
            val matchEnd = start + m.range.last + 1
            val matchStart = start + m.range.first
            if (matchEnd <= end && matchEnd > start && isSentenceBreak(text, matchStart)) {
                best = matchEnd
            }
        }
        if (best != null) return best

        var fallback: Int? = null
        for (i in end downTo start + 1) {
            if (text[i - 1].isWhitespace()) {
                if (fallback == null) fallback = i
                var j = i - 1
                while (j > start && text[j - 1].isWhitespace()) j--
                if (j > start && text[j - 1] == '.' && !isSentenceBreak(text, j - 1)) continue
                return i
            }
        }
        return fallback
    }

    fun chunkText(text: String, maxChars: Int = DEFAULT_MAX_CHARS): List<String> {
        require(maxChars >= 1) { "maxChars must be >= 1" }
        if (text.isBlank()) return emptyList()
        val chunks = mutableListOf<String>()
        var start = 0
        val n = text.length
        while (n - start > maxChars) {
            val end = start + maxChars
            var cut = lastBoundary(text, start, end)
            if (cut == null || cut <= start) cut = end
            chunks.add(text.substring(start, cut))
            start = cut
        }
        chunks.add(text.substring(start))
        return chunks
    }
}

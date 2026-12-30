package com.hanreader.app.ja

/** One short meaning from a dictionary sense, for the line over the text. */
internal object JaGloss {
    private val number = Regex("""^(?:\d+[.)]|[а-я]\))\s*""")
    private val cyrillic = Regex("[А-Яа-яЁё]{2,}|^[А-Яа-яЁё]!?$")
    private val japanese = Regex("[\u3040-\u30ff\u4e00-\u9fff～]")
    private val reference = Regex("""\s*\((?:\([^()]*\)|[^()])*(?:ср|см|ант|тж)\.(?:\([^()]*\)|[^()])*\)?""")
    private val foreign = Regex("""\s*\((?:\([^()]*\)|[^()])*[\u3040-\u30ff\u4e00-\u9fff](?:\([^()]*\)|[^()])*\)?""")
    private val counting = Regex("""счётный суф\.\s+(для [^).;]+)""")

    /**
     * The first meaning that is Russian: labels, numbering, old spellings and references are skipped,
     * «(уст.) 麦酒; ((голл.) bier) пиво» → «пиво», «1. прошлый год» → «прошлый год».
     */
    fun short(sense: String): String? = parts(sense).firstNotNullOfOrNull { part ->
        var s = part
        while (true) {
            val next = unlabelled(s).replace(number, "").trim()
            if (next == s) break
            s = next
        }
        s = s.replace(reference, "").replace(foreign, "").trim(' ', ',', ';', ':', '.', '…', '[', ']').let { if (it.count { c -> c == '[' } != it.count { c -> c == ']' }) it.replace("[", "").replace("]", "") else it }
        s.takeIf { cyrillic.containsMatchIn(it) && !japanese.containsMatchIn(it) }?.let(::cut)
    }

    /** «(счётный суф. для томов и книг)» → «для томов и книг (счёт)». */
    fun counter(sense: String): String? = counting.find(sense)?.let { cut(it.groupValues[1].trim()) + " (счёт)" }

    /** Up to 48 characters, never in the middle of a word or a bracket. */
    private fun cut(s: String): String {
        if (s.length <= 48) return s
        val open = s.indexOf('(')
        if (open in 3..48) return s.substring(0, open).trim()
        return s.substring(0, 48).substringBeforeLast(' ').trim(' ', ',')
    }

    private fun unlabelled(s: String): String {
        var i = 0
        while (i < s.length) {
            if (s[i] == '(') {
                var depth = 0
                while (i < s.length) {
                    when (s[i]) { '(' -> depth++; ')' -> depth-- }
                    i++
                    if (depth == 0) break
                }
            } else if (s[i].isWhitespace() || s[i] in ";,:=") i++
            else break
        }
        return s.substring(i)
    }

    /** Split at commas and semicolons outside brackets. */
    private fun parts(s: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var from = 0
        for (k in s.indices) when (s[k]) {
            '(' -> depth++
            ')' -> depth = maxOf(0, depth - 1)
            ',', ';' -> if (depth == 0) { out += s.substring(from, k); from = k + 1 }
        }
        out += s.substring(from)
        return out
    }

    /**
     * As the hints were cut up to 0.53.1; kept for the keys of stored answers. The meaning itself, without labels: «(кн.) идти (о дожде, снеге), падать» → «идти (о дожде, снеге)»;
     * null when a sense has nothing but labels and references.
     */
    fun before(s: String): String? {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '(') {
                var depth = 0
                while (i < s.length) {
                    when (s[i]) { '(' -> depth++; ')' -> depth-- }
                    i++
                    if (depth == 0) break
                }
            } else if (c.isWhitespace() || c == ';' || c == ',' || c == ':' || c == '=') i++
            else break
        }
        val bare = s.substring(i)
        // Up to the first comma or semicolon outside brackets: «идти (о дожде, снеге)».
        var depth = 0
        val end = bare.indices.firstOrNull { k ->
            when (bare[k]) { '(' -> depth++; ')' -> depth-- }
            depth == 0 && (bare[k] == ',' || bare[k] == ';')
        } ?: bare.length
        return bare.substring(0, end).trim().take(48).ifEmpty { null }
    }
}

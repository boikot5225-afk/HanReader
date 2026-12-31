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

    /** «вежливый, учтивый2) аккуратный»: the number of the next meaning stuck to the last. */
    private val glued = Regex("(?<=[а-яё)])[2-9]\\)\\s*")
    private val side = Regex("""^\s*\((?:～|(?:перен|уст|кн|спорт|воен|физ|биол|связ|тех|мед|юр|хим|мат|муз|лит|грам|редк|разг|прост|бран|вульг|диал|обр|ист|эк|полит|театр|астр|геол|бот|зоол|анат|мор|ж-д|тк|жарг)[. ])""")
    private val cases = Regex("""\s*\((?:\([^()]*\)|[^()])*-(?:л|н)\.(?:\([^()]*\)|[^()])*\)""")

    /** The meanings of a dictionary article one by one: a sense of the dictionary keeps them all in one line, divided by «;». */
    fun list(senses: List<String>): List<String> = senses.flatMap { split(it.replace(glued, "; "), ";") }.map { part ->
        val s = part.trim()
        // «старшая сестра; сестрица (обращение).)»: a bracket left over in the source.
        if (s.count { it == ')' } > s.count { it == '(' }) s.removeSuffix(")").trimEnd('.', ' ') else s
    }
        .filter { cyrillic.containsMatchIn(it) }.distinct()

    /**
     * One or two words for the card instead of the whole article: 乗る «садиться (на лошадь, …); ехать (в чём-л.); влезать…» → «садиться; ехать».
     * Synonyms of the first sense, else the next sense when it is no figure of speech and no derived form.
     */
    fun brief(senses: List<String>): String? {
        val groups = list(senses)
        for ((at, group) in groups.withIndex()) {
            val own = words(group)
            val first = own.firstOrNull() ?: continue
            own.drop(1).firstOrNull { first.length + it.length <= BRIEF }?.let { return "$first, $it" }
            val next = groups.drop(at + 1).take(2).filterNot(side::containsMatchIn).flatMap { words(it).take(1) }
                .firstOrNull { it != first && first.length + it.length <= BRIEF }
            return if (next == null) first else "$first; $next"
        }
        return null
    }

    /** Every meaning of the article alone, without labels and cases: «двигаться», «передвигаться», «шелохнуться». */
    fun items(senses: List<String>): List<String> = list(senses).flatMap(::words).distinct()

    private const val BRIEF = 40

    /** «ехать (в чём-л., на чём-л.)» → «ехать»: the words of one meaning without labels, cases and signs. */
    private fun words(group: String): List<String> = split(group.replace(cases, ""), ",").mapNotNull(::short)
        
        .map { if ('(' in it && (it.length > 28 || ')' !in it)) it.substringBefore('(').trim() else it }.filter { it.isNotEmpty() }.distinct()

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
    private fun parts(s: String): List<String> = split(s, ",;")

    private fun split(s: String, at: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var from = 0
        for (k in s.indices) when (s[k]) {
            '(' -> depth++
            ')' -> depth = maxOf(0, depth - 1)
            in at -> if (depth == 0) { out += s.substring(from, k); from = k + 1 }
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

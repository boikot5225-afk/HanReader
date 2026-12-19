package com.hanreader.app.ja

import android.content.Context
import com.atilika.kuromoji.ipadic.Tokenizer
import com.hanreader.app.BookWord
import com.hanreader.app.epub.BookSource
import com.hanreader.app.epub.EpubBlock
import com.hanreader.app.epub.EpubRuby
import com.hanreader.app.lang.*
import com.hanreader.app.reader.BookAnalysis
import com.hanreader.app.reader.RToken
import com.hanreader.app.reader.Ruby
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.*

/**
 * Japanese: Kuromoji splits the text, a verb or an adjective keeps its endings as one word
 * (食べさせられた → 食べる), furigana stands over the kanji only, meanings come from JMdict.
 * [RToken.pinyin] holds the dictionary form (the key of cards and «Знаю»), [RToken.ruby] the furigana.
 */
class JaEngine(val dictionary: JaDictionary, tokenizer: Tokenizer, override val loadMs: Long = 0) : AlphabeticModule {
    override val info get() = Languages.JAPANESE
    val text = JaText(tokenizer, dictionary::contains) { word, reading -> dictionary.entries(word).any { it.reading == reading } }
    private val cache = object : LinkedHashMap<String, JaWord>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JaWord>?) = size > 4_000
    }

    /** [word] read alone: one word when the tokenizer keeps it whole, else the whole string as its own lemma. */
    fun wordOf(word: String): JaWord {
        synchronized(cache) { cache[word] }?.let { return it }
        val words = text.words(word)
        val w = words.singleOrNull() ?: words.firstOrNull { it.kind == JaWord.Kind.WORD }?.takeIf { dictionary.contains(word) }?.let {
            JaWord(0, word.length, word, it.parts, word, null, null, JaWord.Kind.WORD)
        } ?: JaWord(0, word.length, word, listOf(JaPart(word, null, word, "名詞", "*", "*")), word, null, null, JaWord.Kind.WORD)
        return synchronized(cache) { cache.getOrPut(word) { w } }
    }

    private fun entriesOf(w: JaWord): List<JaEntry> {
        val all = dictionary.lookup(w.lemma, w.lemmaReading).ifEmpty { if (w.surface != w.lemma) dictionary.lookup(w.surface, w.reading) else emptyList() }
        // A word in kana has many homonyms (じゃ: 邪 «зло», じゃあ «ну»; と, よ, ね): the part of speech picks one.
        if (w.core != 1 || all.size < 2 || !w.lemma.all(JaScript::isKana)) return all
        val pos = POS[w.head.pos1 + "-" + w.head.pos2] ?: POS[w.head.pos1] ?: return all
        return all.sortedBy { if (it.pos in pos) 0 else 1 }
    }

    private val calendarMonth = Regex("(?:[一二三四五六七八九十]|十一|十二|[0０]?[1-9１-９]|[1１][0-2０-２])月$")

    fun tokens(paragraph: String): List<RToken> = text.words(paragraph).map { w ->
        val kind = when (w.kind) {
            JaWord.Kind.WORD -> TokenKind.HAN
            JaWord.Kind.PUNCT -> TokenKind.PUNCT
            JaWord.Kind.SPACE -> TokenKind.SPACE
            JaWord.Kind.OTHER -> TokenKind.OTHER
        }
        val word = kind == TokenKind.HAN
        // Do not cache a paragraph's reading or part of speech as the isolated word.
        RToken(w.surface, if (word) w.lemma else "", kind, w.start, w.end,
            word && (dictionary.contains(w.lemma) || dictionary.contains(w.surface)),
            ruby = if (word) JaText.furigana(w.surface, w.reading).map { Ruby(it.from, it.to, it.text) } else emptyList(),
            jaReading = w.reading)
    }.let { tokens ->
        if ("一日" !in paragraph) return@let tokens
        val out = ArrayList<RToken>(tokens.size)
        for (token in tokens) {
            val prev = out.lastOrNull()
            when {
                token.text == "一日" && calendarMonth.containsMatchIn(paragraph.substring(maxOf(0, token.start - 3), token.start)) ->
                    out.add(token.copy(jaReading = "ついたち", ruby = listOf(Ruby(0, 2, "ついたち"))))
                token.text == "中" && prev?.text == "一日" && prev.jaReading == "いちにち" &&
                    dictionary.contains("一日中") ->
                    out[out.lastIndex] = prev.copy(text = "一日中", display = "一日中", pinyin = "一日中",
                        end = token.end, jaReading = "いちにちじゅう", ruby = listOf(Ruby(0, 3, "いちにちじゅう")))
                else -> out.add(token)
            }
        }
        out
    }

    /** EPUB readings can cover part of a token or a whole name split by the tokenizer. */
    internal fun withAuthorRuby(paragraph: String, tokens: List<RToken>, spans: List<EpubRuby>): List<RToken> {
        val out = tokens.toMutableList()
        val authorSpans = spans.filter { it.start >= 0 && it.start < it.end && it.end <= paragraph.length }
        for (span in authorSpans) {
            val at = out.binarySearchBy(span.start) { it.start }
            val first = (if (at >= 0) at else -at - 2).coerceAtLeast(0)
            if (first !in out.indices || out[first].end <= span.start) continue
            var last = first
            while (last + 1 < out.size && out[last].end < span.end) last++
            val group = out.subList(first, last + 1)
            val token = group.first()
            val end = group.last().end
            val surface = paragraph.substring(token.start, end)
            val from = span.start - token.start
            val to = span.end - token.start
            val ruby = group.flatMap { part -> part.ruby.orEmpty().map { r ->
                val shift = part.start - token.start
                r.copy(from = r.from + shift, to = r.to + shift)
            } }.filter { it.from >= to || it.to <= from } + Ruby(from, to, span.reading)
            val ordered = ruby.sortedBy { it.from }
            val complete = buildString {
                var prior = 0
                for (r in ordered) {
                    append(surface, prior, r.from)
                    append(r.text)
                    prior = r.to
                }
                append(surface.substring(prior))
            }.let(JaScript::hiragana).takeIf { it.all(JaScript::isKana) }
            val revised = if (group.size == 1) token else RToken(surface, wordOf(surface).lemma,
                TokenKind.HAN, token.start, end, dictionary.contains(surface))
            group.clear()
            out.add(first, revised.copy(ruby = ordered, jaReading = complete, authorRuby = true))
        }
        return out
    }

    override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText = { p -> PreparedText(p, p, tokens(p)) }

    private fun analyses(w: JaWord): List<LexAnalysis> {
        val grammar = JaText.grammar(w)
        return entriesOf(w).map { e ->
            val entry = LexEntry(w.lemma, e.pos, e.russian, e.english, rank = if (e.common) 1 else 0,
                key = w.lemma, pronunciation = e.reading.takeIf { it != w.lemma }.orEmpty(), source = if (e.machineRussian) "JMdict, перевод с английского DeepSeek" else "JMdict")
            LexAnalysis(w.surface, entry, grammar)
        }
    }

    override fun cardAnalyses(tokens: List<RToken>, text: String, a: Int, b: Int): List<LexAnalysis> {
        val surface = text.substring(tokens[a].start, tokens[b].end)
        if (a != b) return analyses(wordOf(surface))
        return analyses(occurrence(tokens[a]))
    }

    override fun phraseAt(tokens: List<RToken>, text: String, index: Int): IntRange? = null
    override fun phraseKey(tokens: List<RToken>, text: String, a: Int, b: Int): String? = null

    override fun formNote(tokens: List<RToken>, index: Int, analyses: List<LexAnalysis>): FormNote? {
        val grammar = analyses.firstOrNull()?.grammar?.takeIf { it.isNotBlank() } ?: return null
        val lemma = analyses.first().entry.lemma
        return FormNote(grammar, null, "Словарная форма: $lemma. Окончания разобраны по порядку, слева направо.")
    }

    // Surface kana may include a copula or conjugation (開いた → 開く). Keep only the
    // dictionary ending when selecting a sense. Other callers may pass the lemma as a key.
    private fun withReading(w: JaWord, reading: String?): JaWord {
        val kana = reading?.takeIf { it.isNotBlank() && it.all(JaScript::isKana) }?.let(JaScript::hiragana) ?: return w
        val base = JaText.lemmaReading(w.head.copy(surface = w.surface, reading = kana, base = w.lemma))
            ?: kana
        return w.copy(reading = kana, lemmaReading = base)
    }

    private fun occurrence(token: RToken): JaWord {
        val isolated = wordOf(token.text)
        val lemma = token.pinyin.ifBlank { isolated.lemma }
        val word = if (isolated.lemma == lemma) isolated else isolated.copy(lemma = lemma, lemmaReading = null)
        return withReading(word, token.jaReading)
    }

    fun lemmaReading(token: RToken): String? = occurrence(token).let { w ->
        w.lemmaReading ?: entriesOf(w).firstOrNull()?.reading
    }

    private fun entry(word: String, reading: String?): JaEntry? =
        entriesOf(withReading(wordOf(word), reading)).firstOrNull()

    override fun glossShort(token: RToken): String? =
        token.contextMeaning ?: entriesOf(occurrence(token)).firstOrNull()?.let(::shortEntry)

    override fun glossShort(word: String, reading: String?): String? = entry(word, reading)?.let(::shortEntry)

    private fun shortEntry(e: JaEntry): String? =
        SHORT[e.word + "|" + e.reading] ?: SHORT[e.word] ?: e.russian.firstNotNullOfOrNull(::short)
            ?: e.english.firstOrNull()?.substringBefore(';')?.take(48)

    override fun cardTranslation(word: String, reading: String?): String? =
        entry(word, reading)?.let { it.russian.ifEmpty { it.english }.take(2).joinToString("; ").ifEmpty { null } }

    /** A particle, an auxiliary or a sign alone: は, が, です, の. */
    fun isFunctionWord(word: String): Boolean = word in PARTICLES || wordOf(word).let { w ->
        w.parts.take(w.core).all { it.pos1 in FUNCTION || it.pos1 == "名詞" && it.pos2 == "非自立" && it.surface in setOf("の", "ん") }
    }

    override fun lemma(word: String): String = wordOf(word).lemma
    override fun reading(word: String): String? = wordOf(word).let { w -> entriesOf(w).firstOrNull()?.reading ?: w.lemmaReading }
    override fun studyable(word: String): Boolean = !isName(word) && entry(word, null) != null
    /** Names, and particles with auxiliaries too: neither is a word to learn, to underline or to hint (は, が, よ). */
    override fun isName(word: String): Boolean = wordOf(word).isName || isFunctionWord(word)
    override fun knownByParts(word: String, known: Set<String>): Boolean = lemma(word) in known

    /** JLPT N5…N1 from the unofficial lists (tanos.co.uk); level 1 = N5. */
    override val levels: WordLevels = object : WordLevels {
        private val byLevel = (1..5).map { l -> dictionary.jlpt.filterValues { it <= l }.keys }
        override val name = "JLPT"
        override val scaleTitle = "JLPT N5–N1 (неофициальные списки)"
        override val about = "Все слова до выбранного уровня станут знакомыми, фуригана над ними исчезнет. " +
            "Официальных списков JLPT нет: здесь списки Джонатана Уоллера (tanos.co.uk), около 8 000 слов. Слова «Знаю» не изменятся."
        override val all = (1..5).toList()
        override fun title(level: Int) = if (level in 1..5) "N${6 - level}" else "N1+"
        override fun of(word: String): Int = dictionary.jlpt[word] ?: entriesOf(wordOf(word)).firstOrNull()?.jlpt ?: 0
        override fun estimate(word: String): Int = of(word).takeIf { it > 0 } ?: 6
        override fun knownAt(level: Int): Set<String> = if (level <= 0) emptySet() else byLevel[level.coerceAtMost(5) - 1]
    }

    override fun analyze(bookId: Long, book: BookSource, onProgress: (Int, Int) -> Unit): BookAnalysis {
        val counts = LinkedHashMap<String, IntArray>()
        val names = HashSet<String>()
        var total = 0
        for (c in book.chapters) {
            for (b in book.blocks(c.index)) {
                val t = (b as? EpubBlock.Text)?.text ?: continue
                for (w in text.words(t)) {
                    if (w.kind != JaWord.Kind.WORD || isFunctionWord(w.surface)) continue
                    total++
                    if (w.isName) names += w.lemma
                    counts.getOrPut(w.lemma) { intArrayOf(0, c.index) }[0]++
                }
            }
            onProgress(c.index + 1, book.chapters.size)
        }
        return BookAnalysis(counts.map { (word, count) -> BookWord(bookId, word, count[0], count[1], ignored = word in names) }, total)
    }

    companion object {
        // In isolation Kuromoji may treat a particle such as が as a noun.
        private val PARTICLES = setOf("は", "が", "を", "に", "へ", "と", "の", "も", "で", "か", "ね", "よ")
        private val FUNCTION = setOf("助詞", "助動詞", "記号", "フィラー")

        /** Kuromoji's part of speech → the dictionary's. */
        private val POS = mapOf(
            "助詞" to setOf("частица"), "助動詞" to setOf("вспом.", "связка"), "副詞" to setOf("нар."),
            "連体詞" to setOf("опред.", "мест."), "接続詞" to setOf("союз"), "感動詞" to setOf("межд."),
            "動詞" to setOf("гл."), "形容詞" to setOf("прил."), "接頭詞" to setOf("преф."),
            "名詞-代名詞" to setOf("мест."), "名詞-数" to setOf("числ."), "名詞-接尾" to setOf("суфф.", "счётн."),
            "名詞-形容動詞語幹" to setOf("na-прил."), "名詞" to setOf("сущ.")
        )

        /** Very common words whose first dictionary sense reads oddly over the text (ない «не быть», 本当に «поистине»). */
        private val SHORT = mapOf(
            "ない|ない" to "нет", "ある|ある" to "есть, иметься", "いる|いる" to "быть, находиться",
            "本当に" to "действительно", "本当" to "правда", "その" to "тот, этот", "この" to "этот", "あの" to "тот",
            "まあ" to "ну, что ж", "時|とき" to "время, когда", "何|なに" to "что", "何|なん" to "что",
            "そう" to "так", "もう" to "уже; ещё", "まだ" to "ещё", "ええ" to "да", "はい" to "да", "いいえ" to "нет",
            "いい" to "хороший", "よい" to "хороший", "こと" to "дело, факт", "もの" to "вещь"
        )

        /**
         * The meaning itself, without labels: «(кн.) идти (о дожде, снеге), падать» → «идти (о дожде, снеге)»;
         * null when a sense has nothing but labels and references.
         */
        private fun short(s: String): String? {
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

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        @Volatile private var loading: CompletableDeferred<JaEngine>? = null
        fun release() { synchronized(this) { loading = null } }
        fun warmUp(context: Context): CompletableDeferred<JaEngine> = synchronized(this) {
            loading?.takeUnless { it.isCancelled } ?: CompletableDeferred<JaEngine>().also { deferred ->
                loading = deferred
                scope.launch {
                    runCatching {
                        val start = System.nanoTime()
                        // A tokenizer failure must fail this attempt, not escape the loader's launch.
                        coroutineScope {
                            val tokenizer = async { Tokenizer() }
                            val dictionary = JaDictionary.load(context)
                            JaEngine(dictionary, tokenizer.await(), (System.nanoTime() - start) / 1_000_000)
                        }
                    }.fold({ deferred.complete(it) }, { deferred.completeExceptionally(it) })
                }
            }
        }
    }
}

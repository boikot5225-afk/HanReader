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
    val text = JaText(tokenizer, dictionary::contains, { word ->
        // The usual reading first: 端 is はし (N3), not つま.
        dictionary.entries(word).sortedWith(compareBy({ if (it.jlpt == 0) 9 else it.jlpt }, { !it.common })).map { it.reading }
    }, { it in dictionary.jlpt }, dictionary.grammar)
    /** The construction a word of the page is (ほうがいい «лучше бы»), or null. */
    fun construction(token: RToken): JaPoint? = if (JaGrammar.isKey(token.pinyin)) dictionary.grammar[token.pinyin] else null
    private val cache = object : LinkedHashMap<String, JaWord>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JaWord>?) = size > 4_000
    }

    /** [word] read alone: one word when the tokenizer keeps it whole, else the whole string as its own lemma. */
    fun wordOf(word: String): JaWord {
        synchronized(cache) { cache[word] }?.let { return it }
        // The key of a construction (～ほうがいい) is no text to cut.
        if (JaGrammar.isKey(word) && dictionary.grammar[word] != null)
            return JaWord(0, word.length, word, listOf(JaPart(word, null, word, "名詞", "*", "*")), word, null, null, JaWord.Kind.WORD)
        val words = text.words(word, alone = true)
        val w = words.singleOrNull() ?: words.firstOrNull { it.kind == JaWord.Kind.WORD }?.takeIf { dictionary.contains(word) }?.let {
            JaWord(0, word.length, word, it.parts, word, null, null, JaWord.Kind.WORD)
        } ?: JaWord(0, word.length, word, listOf(JaPart(word, null, word, "名詞", "*", "*")), word, null, null, JaWord.Kind.WORD)
        return synchronized(cache) { cache.getOrPut(word) { w } }
    }

    private fun entriesOf(w: JaWord): List<JaEntry> = potentialOf(w)?.let { base ->
        dictionary.lookup(base.first, base.second).filter { it.pos == "гл." && it.word == base.first }
    } ?: ordered(w, found(w))

    private fun found(w: JaWord): List<JaEntry> =
        dictionary.lookup(w.lemma, w.lemmaReading).ifEmpty { if (w.surface != w.lemma) dictionary.lookup(w.surface, w.reading) else emptyList() }

    private fun ordered(w: JaWord, all: List<JaEntry>, meant: Boolean = true): List<JaEntry> {
        // A word in kana has many homonyms (じゃ: 邪 «зло», じゃあ «ну»; と, よ, ね): the part of speech picks one.
        val verb = meant && (w.head.pos1 == "動詞" || w.head.pos1 == "形容詞") // とって, かかった
        if (w.core != 1 && !verb || all.size < 2 || !w.lemma.all(JaScript::isKana)) return all
        val usual = if (meant) dictionary.hints.meant(w.lemma) else null
        val sorted = if (usual == null) all else all.sortedBy { if (it.word == usual) 0 else 1 }
        val pos = POS[w.head.pos1 + "-" + w.head.pos2] ?: POS[w.head.pos1] ?: return sorted
        return sorted.sortedBy { if (it.pos in pos) 0 else 1 }
    }

    /**
     * 書ける, 泳げる «can write, can swim»: the verb they come from and its reading, when the dictionary has no
     * Russian entry of their own (見える «be seen» has one).
     */
    private fun potentialOf(w: JaWord): Pair<String, String>? {
        if (w.head.pos1 != "動詞" || w.lemma.length < 2 || w.lemma.last() != 'る' || w.lemma.none(JaScript::isKanji)) return null
        val u = POTENTIAL[w.lemma[w.lemma.length - 2]] ?: return null
        val own = dictionary.entries(w.lemma).filter { it.word == w.lemma || it.reading == w.lemmaReading }
        // 叶える and 済ませる are verbs of their own; 話せる is only «can speak».
        if (own.isNotEmpty() && own.none { e -> e.russian.all { JaGloss.short(it) == null } && e.english.any { "able to" in it } }) return null
        val reading = w.lemmaReading?.takeIf { it.length > 2 && it.last() == 'る' && POTENTIAL[it[it.length - 2]] == u } ?: return null
        val base = w.lemma.dropLast(2) + u
        val baseReading = reading.dropLast(2) + u
        return (base to baseReading).takeIf { dictionary.entries(base).any { it.word == base && it.reading == baseReading && it.pos == "гл." } }
    }

    private val DUTY = setOf("～なくてはいけない", "～なければならない")
    private val calendarMonth = Regex("(?:[一二三四五六七八九十]|十一|十二|[0０]?[1-9１-９]|[1１][0-2０-２])月$")

    /** 本 after a number counts long things; 森 before さん is a family name. */
    private fun occurrenceMeaning(words: List<JaWord>, i: Int): String? {
        val w = words[i]
        if (w.core != 1 || w.kind != JaWord.Kind.WORD) return null
        val prev = words.getOrNull(i - 1)?.takeIf { it.end == w.start }
        if (prev != null && prev.parts.last().let { it.pos2 == "数" || it.surface == "何" }) JaReadings.meaning(prev.surface, w.head.surface)?.let { return it }
        return if (nameHere(words, i) && !isName(w.lemma)) "имя (фамилия)" else null
    }

    /** A word that is a name only here: 森さん. */
    private fun nameHere(words: List<JaWord>, i: Int): Boolean =
        words[i].isPersonOrPlace && words[i].head.pos3 == "人名" &&
            words.getOrNull(i + 1)?.let { it.start == words[i].end && it.head.surface in HONORIFICS } == true

    fun tokens(paragraph: String): List<RToken> = text.words(paragraph).let { words -> words.mapIndexed { index, w ->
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
            contextMeaning = if (word) occurrenceMeaning(words, index) else null,
            ruby = if (word) rubyOf(w) else emptyList(),
            jaReading = w.reading, readBefore = w.before, glossPrefix = if (word) JaText.meaningPrefix(w, paragraph.getOrNull(w.end))
                // しなくって|はいけない, しなければ|なりません: «делать» and «нужно», the «не» belongs to the construction.
                ?.takeUnless { (words.getOrNull(index + 1)?.takeIf { it.kind != JaWord.Kind.SPACE } ?: words.getOrNull(index + 2))?.lemma in DUTY } else null)
    } }.let { tokens ->
        if ("一日" !in paragraph) return@let tokens
        val out = ArrayList<RToken>(tokens.size)
        for (token in tokens) {
            val prev = out.lastOrNull()
            when {
                token.text == "一日" && calendarMonth.containsMatchIn(paragraph.substring(maxOf(0, token.start - 3), token.start)) ->
                    out.add(token.copy(jaReading = "ついたち", readBefore = null, ruby = listOf(Ruby(0, 2, "ついたち"))))
                token.text == "中" && prev?.text == "一日" && prev.jaReading == "いちにち" &&
                    dictionary.contains("一日中") ->
                    out[out.lastIndex] = prev.copy(text = "一日中", display = "一日中", pinyin = "一日中",
                        end = token.end, jaReading = "いちにちじゅう", ruby = listOf(Ruby(0, 3, "いちにちじゅう")))
                else -> out.add(token)
            }
        }
        out
    }

    /** Over 3日 the reading stands whole: みっか. */
    private fun rubyOf(w: JaWord): List<Ruby> {
        val head = w.head.surface
        val digits = head.takeWhile { it.isDigit() }.length
        if (digits > 0 && digits < head.length && !w.head.reading.isNullOrEmpty()) return listOf(Ruby(0, head.length, JaScript.hiragana(w.head.reading!!)))
        return JaText.furigana(w.surface, w.reading).map { Ruby(it.from, it.to, it.text) }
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
            val single = group.size == 1
            val revised = if (single) token else RToken(surface, wordOf(surface).lemma,
                TokenKind.HAN, token.start, end, dictionary.contains(surface))
            group.clear()
            // い over 行 of 行った: the book itself says 行く. Stored answers are keyed by what stood here before, see [before].
            val lemma = JaReadings.goOrDo(revised.text, revised.pinyin, complete)
            val earlier = if (single) JaReadings.goOrDo(token.text, token.pinyin, token.readBefore) else lemma
            out.add(first, revised.copy(pinyin = lemma, ruby = ordered, jaReading = complete, authorRuby = true,
                readBefore = if (earlier == lemma) null else if (earlier == "行う") "おこなっ" else "いっ"))
        }
        return out
    }

    override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText = { p -> PreparedText(p, p, tokens(p)) }

    private fun analyses(w: JaWord): List<LexAnalysis> {
        val base = potentialOf(w)
        val grammar = listOfNotNull(base?.let { "возможность: мочь, уметь (от ${it.first})" }, JaText.grammar(w).takeIf { it.isNotEmpty() }).joinToString(" · ")
        return entriesOf(w).mapIndexed { i, e ->
            val entry = LexEntry(w.lemma, e.pos, if (i == 0) russian(w, e) else JaGloss.list(e.russian), e.english, rank = if (e.common) 1 else 0,
                oneSense = e.russian.size == 1 && chosen(w, e) == null,
                key = w.lemma, pronunciation = (if (base != null) w.lemmaReading.orEmpty() else e.reading).takeIf { it != w.lemma }.orEmpty(), source = if (e.machineRussian) "JMdict, перевод с английского DeepSeek" else "JMdict")
            LexAnalysis(w.surface, entry, grammar)
        }
    }

    override fun cardAnalyses(tokens: List<RToken>, text: String, a: Int, b: Int): List<LexAnalysis> {
        val surface = text.substring(tokens[a].start, tokens[b].end)
        if (a != b) return analyses(wordOf(surface))
        val found = analyses(occurrence(tokens[a]))
        val here = tokens[a].contextMeaning ?: return found
        return found.mapIndexed { i, x -> if (i == 0) x.copy(entry = x.entry.copy(contextMeaning = here)) else x }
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

    override fun senses(entry: LexEntry): List<String> =
        entry.contextMeaning?.let { listOf(it) + entry.ru.filterNot { x -> x == it } } ?: entry.ru

    override fun glossShort(token: RToken): String? = token.contextMeaning ?: hint(occurrence(token))

    override fun glossShort(word: String, reading: String?): String? = hint(withReading(wordOf(word), reading))

    private fun hint(w: JaWord): String? {
        val gloss = entriesOf(w).firstOrNull()?.let { shortEntry(w, it) } ?: return null
        return if (potentialOf(w) == null) gloss else "мочь " + gloss
    }

    private fun shortEntry(w: JaWord, e: JaEntry): String? = chosen(w, e)
        ?: e.russian.firstNotNullOfOrNull(JaGloss::short) ?: e.russian.firstNotNullOfOrNull(JaGloss::counter)
        ?: e.english.firstOrNull()?.substringBefore(';')?.take(48)

    /** The meaning written by hand: of a construction, of ja/hints.tsv or of the most frequent words. */
    private fun chosen(w: JaWord, e: JaEntry): String? =
        dictionary.grammar[e.word]?.meaning ?: dictionary.hints.of(w.lemma, e) ?: SHORT[e.word + "|" + e.reading] ?: SHORT[e.word]

    /**
     * What the card says first, in a few words (空: «небо», not «наизусть»; 乗る: «садиться; ехать», not its whole article), then the
     * article line by line.
     */
    private fun russian(w: JaWord, e: JaEntry): List<String> {
        val whole = JaGloss.list(e.russian).ifEmpty { e.russian }
        val first = chosen(w, e) ?: JaGloss.brief(e.russian) ?: shortEntry(w, e).takeIf { e.russian.isNotEmpty() } ?: return whole
        return listOf(first) + whole.filter { it != first }
    }

    /**
     * What a stored DeepSeek answer was keyed by before the hints and readings were corrected: the hint, the
     * reading of the dictionary form and the reading in the text. The answer stays valid and is not paid for again.
     */
    fun before(token: RToken): Before {
        val lemma = JaReadings.goOrDo(token.text, token.pinyin, token.readBefore)
        // Under the furigana of the book the reading has always been the book's own.
        val old = token.copy(contextMeaning = null, pinyin = lemma, jaReading = if (token.authorRuby) token.jaReading else token.readBefore ?: token.jaReading)
        val w = occurrence(old)
        val entries = ordered(w, found(w), meant = false)
        val base = entries.firstOrNull()?.let { e ->
            SHORT[e.word + "|" + e.reading] ?: SHORT[e.word] ?: e.russian.firstNotNullOfOrNull(JaGloss::before)
                ?: e.english.firstOrNull()?.substringBefore(';')?.take(48)
        }
        return Before(base.orEmpty(), w.lemmaReading ?: entries.firstOrNull()?.reading, old.jaReading, lemma.takeIf { it != token.pinyin })
    }

    /** [lemma]: the earlier dictionary form, when it has changed (行った: 行う, now 行く). */
    class Before(val base: String, val lemmaReading: String?, val reading: String?, val lemma: String? = null)

    override fun cardTranslation(word: String, reading: String?): String? {
        val w = withReading(wordOf(word), reading)
        val e = entriesOf(w).firstOrNull() ?: return null
        val text = russian(w, e).firstOrNull() ?: e.english.firstOrNull()?.split("; ")?.take(3)?.joinToString("; ") ?: return null
        return if (potentialOf(w) == null) text else "мочь, уметь: $text"
    }

    override fun wholeMeaning(word: String, reading: String?): String? {
        val w = withReading(wordOf(word), reading)
        val e = entriesOf(w).firstOrNull() ?: return null
        return (listOfNotNull(chosen(w, e)) + e.russian).joinToString("; ").ifEmpty { cardTranslation(word, reading) }
    }

    /** What the cards of [word] were saved with up to 0.54.0: a whole article, or two of them. */
    internal fun articles(word: String, reading: String?): Set<String> {
        val w = withReading(wordOf(word), reading)
        val e = entriesOf(w).firstOrNull() ?: return emptySet()
        val hint = dictionary.hints.of(w.lemma, e)
        val old = listOfNotNull(hint) + e.russian.filter { it != hint }
        val text = old.take(2).joinToString("; ")
        return setOfNotNull(e.russian.firstOrNull(), text, "мочь, уметь: $text")
    }

    /** A particle, an auxiliary or a sign alone: は, が, です, の. */
    fun isFunctionWord(word: String): Boolean = word in PARTICLES || wordOf(word).let { w ->
        !JaGrammar.isKey(w.lemma) && w.parts.take(w.core).all { it.pos1 in FUNCTION || it.pos1 == "名詞" && it.pos2 == "非自立" && it.surface in setOf("の", "ん") }
    }

    override fun lemma(word: String): String = wordOf(word).lemma
    override fun reading(word: String): String? = wordOf(word).let { w -> entriesOf(w).firstOrNull()?.reading ?: w.lemmaReading }
    override fun studyable(word: String): Boolean = !isName(word) && entry(word, null) != null
    /** Names, and particles with auxiliaries too: neither is a word to learn, to underline or to hint (は, が, よ). */
    override fun isName(word: String): Boolean = properName(wordOf(word)) || isFunctionWord(word)

    /**
     * The tokenizer calls many ordinary words names when they stand alone (毎日, 森, スマホ). A word from the JLPT
     * lists is a word; so is a dictionary word that is neither a person nor a place. 田中 and 東京 stay names.
     */
    private fun properName(w: JaWord): Boolean =
        w.isName && dictionary.jlpt[w.lemma] == null && (w.isPersonOrPlace || !dictionary.contains(w.lemma))

    override fun knownByParts(word: String, known: Set<String>): Boolean {
        val w = wordOf(word)
        // ～ことができない follows from ～ことができる.
        if (JaGrammar.isKey(w.lemma)) return w.lemma in known || dictionary.grammar.affirmative(w.lemma)?.let { it in known } == true
        // 四時 follows from 時, 書ける from 書く.
        return w.lemma in known || JaReadings.counterOf(w.lemma)?.let { it in known } == true || potentialOf(w)?.let { it.first in known } == true
    }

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
                val words = text.words(t)
                for ((i, w) in words.withIndex()) {
                    if (w.kind != JaWord.Kind.WORD || isFunctionWord(w.surface)) continue
                    total++
                    if (properName(w)) names += w.lemma
                    if (nameHere(words, i)) continue // 森さん does not count the word 森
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
        private val HONORIFICS = setOf("さん", "君", "くん", "ちゃん", "様", "さま", "氏", "先輩")
        /** The kana before る in 書ける -> the ending of 書く. */
        private val POTENTIAL = mapOf('け' to 'く', 'げ' to 'ぐ', 'せ' to 'す', 'て' to 'つ', 'ね' to 'ぬ', 'べ' to 'ぶ', 'め' to 'む', 'れ' to 'る', 'え' to 'う')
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

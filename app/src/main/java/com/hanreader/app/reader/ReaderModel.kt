package com.hanreader.app.reader

import android.content.Context
import java.io.File
import com.hanreader.app.epub.EpubBlock
import com.hanreader.app.epub.BookSource
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.ZhDictionary
import com.hanreader.app.zh.ZhScript
import com.hanreader.app.ScriptMode
import com.hanreader.app.zh.ZhEntry
import com.hanreader.app.zh.ZhSegmenter
import com.hanreader.app.zh.ZhToken
import com.hanreader.app.zh.isHan
import com.hanreader.app.lang.LanguageInfo
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.PreparedText
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.lang.WordLevels
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

enum class HskSystem(val title: String, val levels: List<Int>) {
    HSK3("HSK 3.0", listOf(1, 2, 3, 4, 5, 6, 7)),
    HSK2("HSK 2.0", listOf(1, 2, 3, 4, 5, 6));

    fun levelTitle(level: Int): String = if (this == HSK3 && level == 7) "7–9" else level.toString()
}

/** HSK levels per word: new HSK 3.0 (1..6, 7 = 7–9) and old HSK 2.0 (1..6); 0 = not listed. */
class HskLevels(private val levels: Map<String, Int>) {
    fun hsk3(word: String): Int = (levels[word] ?: 0) shr 4
    fun hsk2(word: String): Int = (levels[word] ?: 0) and 0xF

    fun wordsUpTo(system: HskSystem, level: Int): List<String> = levels.keys.filter {
        val l = if (system == HskSystem.HSK3) hsk3(it) else hsk2(it)
        l in 1..level
    }

    companion object {
        /**
         * The level of the other HSK system with about the same vocabulary size.
         * HSK 2.0 levels hold 150/300/600/1,200/2,500/5,000 words in total; HSK 3.0 levels
         * 506/1,256/2,209/3,181/4,240/5,363/~11,000.
         */
        fun equivalent(from: HskSystem, level: Int): Int = when (from) {
            HskSystem.HSK2 -> intArrayOf(0, 1, 1, 1, 2, 3, 5)[level.coerceIn(0, 6)]
            HskSystem.HSK3 -> intArrayOf(0, 2, 4, 4, 5, 5, 6, 6)[level.coerceIn(0, 7)]
        }

        /** assets/zh/hsk.tsv: word \t hsk3Level \t hsk2Level. */
        fun parse(lines: Sequence<String>): HskLevels {
            val map = HashMap<String, Int>(16_000)
            for (line in lines) {
                val a = line.indexOf('\t')
                val b = line.indexOf('\t', a + 1)
                if (a <= 0 || b < 0) continue
                val n = line.substring(a + 1, b).toIntOrNull() ?: 0
                val o = line.substring(b + 1).trim().toIntOrNull() ?: 0
                map[line.substring(0, a)] = (n shl 4) or o
            }
            return HskLevels(map)
        }
    }
}

/** The Chinese language module: dictionary + segmenter, loaded once per process in the background. */
class ZhEngine(
    val dictionary: ZhDictionary,
    override val loadMs: Long,
    val hsk: HskLevels = HskLevels(emptyMap()),
    /** Russian meanings from the Russian Wiktionary (about 11.7k words), senses joined by " ; ". */
    private val russian: Map<String, String> = emptyMap(),
    /** Machine translation of CC-CEDICT meanings into Russian, senses joined by "; ". */
    private val russianAi: Map<String, String> = emptyMap(),
    /** Proper names (assets/zh/names.tsv): p = person, l = place, o = organisation. */
    private val names: Map<String, Char> = emptyMap(),
    /** Simplified <-> traditional tables. */
    val script: ZhScript = ZhScript.NONE,
    /** Single characters by reading (assets/zh/ru_chars.tsv): 得 -> [dé: получить…, de: частица…], most frequent first. */
    private val russianChars: Map<String, List<Pair<String, String>>> = emptyMap(),
    /** Measure words of nouns (assets/zh/measure.tsv): 桌子 -> [张, 套]. */
    private val measures: Map<String, List<String>> = emptyMap()
) : LanguageModule {
    override val info: LanguageInfo get() = Languages.CHINESE

    /** The measure words of noun [word] with their readings ("张 zhāng"), most common first; empty if none known. */
    fun measureWords(word: String): List<String> = measures[word].orEmpty().map { m ->
        val py = dictionary.lookup(m)?.pinyin?.substringBefore(' ')?.lowercase().orEmpty()
        if (py.isEmpty()) m else "$m $py"
    }

    enum class NameKind(val title: String) { PERSON("человек"), PLACE("место"), ORGANISATION("организация") }

    /** Kind of a proper name from the names lexicon, or null for an ordinary word. */
    fun nameKind(word: String): NameKind? = when (names[word]) {
        'p' -> NameKind.PERSON
        'l' -> NameKind.PLACE
        'o' -> NameKind.ORGANISATION
        else -> null
    }

    enum class RussianSource(val label: String) {
        WIKTIONARY("Викисловарь"),
        AI("по CC-CEDICT и Викисловарю, машинная редакция"),
        READING("машинный перевод CC-CEDICT, по чтению")
    }

    private fun russianKey(word: String): String {
        var key = word
        val visited = HashSet<String>()
        repeat(4) {
            if (!visited.add(key)) return word
            if (key in russianChars) return key
            val value = (russianAi[key] ?: russian[key])?.trim() ?: return key
            if (!value.startsWith("вариант ", ignoreCase = true)) return key
            val target = value.substringAfter(' ').trim().takeIf { it.isNotEmpty() && it.all { ch -> ch.isHan() } } ?: return key
            if (target !in russianAi && target !in russian && target !in russianChars) return key
            key = target
        }
        return key
    }

    /** Where the Russian meaning of a word comes from, or null when there is none. */
    fun russianSource(word: String): RussianSource? = russianKey(word).let { key -> when {
        key in russianChars -> RussianSource.READING
        key in russianAi -> RussianSource.AI
        key in russian -> RussianSource.WIKTIONARY
        else -> null
    } }

    /**
     * The entry of character [word] for [reading] (tone marks compared first, then without them),
     * else for the dictionary's reading, else the most frequent one. Null for words and unknown characters.
     */
    private fun charEntry(word: String, reading: String?): Pair<String, String>? {
        val list = russianChars[word] ?: return null
        fun pick(r: String?) = r?.lowercase()?.let { x ->
            list.firstOrNull { it.first.lowercase() == x } ?: list.firstOrNull { toneless(it.first) == toneless(x) }
        }
        return pick(reading) ?: pick(dictionary.lookup(word)?.pinyin?.substringBefore(' ')) ?: list.first()
    }

    /** The other readings of character [word] with their meanings ([reading] left out): "zhǎng — расти; глава". */
    fun otherReadings(word: String, reading: String?): List<Pair<String, String>> {
        val list = russianChars[word] ?: return emptyList()
        val here = charEntry(word, reading)
        return list.filter { it !== here }
    }

    /**
     * Russian senses of a word. A single character takes the meanings of the reading on the page
     * ([reading], e.g. 得 de after a verb), since a character's Wiktionary page mixes all its
     * readings. Words: the edited entry (ru_ai: frequent words ordered by use, idioms as
     * «смысл; букв.: …», made from CC-CEDICT, both Wiktionaries) first, else the Russian Wiktionary.
     */
    fun russianSenses(word: String, reading: String? = null): List<String> {
        val key = russianKey(word)
        charEntry(key, reading)?.let { e -> return e.second.split(";").map { it.trim() }.filter { it.isNotEmpty() } }
        russianAi[key]?.let { v -> return v.split(";").map { it.trim() }.filter { it.isNotEmpty() } }
        return russian[key]?.split(" ; ")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    }

    fun russianSenses(word: String, reading: String?, contextMeaning: String?): List<String> {
        val base = russianSenses(word, reading)
        return contextMeaning?.let { listOf(it) + base.filter { s -> s != it } } ?: base
    }

    fun cardTranslation(word: String, reading: String?, contextMeaning: String?): String? {
        if (contextMeaning == null) return cardTranslation(word, reading)
        return russianSenses(word, reading, contextMeaning).take(2).joinToString("; ")
    }

    private fun toneless(p: String): String = java.text.Normalizer.normalize(p.lowercase(), java.text.Normalizer.Form.NFD)
        .filter { it in 'a'..'z' }.replace("v", "u")

    /**
     * A word the dictionary does not define (a Jieba combination like 革命党 or 一件), split into
     * the fewest defined dictionary words; of equal splits, the one with the longest first word
     * (尖叫 + 声, not 尖 + 叫声). A doubled word (顺顺当当, 研究研究) is its base word (顺当, 研究).
     * Null if the word has a meaning of its own, is a single character, or cannot be covered by
     * defined words.
     */
    fun compose(word: String): List<ZhEntry>? {
        if (word.length < 2 || dictionary.lookup(word)?.hasDefinition == true) return null
        reduplicated(word)?.let { base -> dictionary.lookup(base)?.takeIf { it.hasDefinition }?.let { return listOf(it) } }
        val n = word.length
        // best[i]: the fewest words covering word[i..]; next[i]: the length of the first of them.
        val best = IntArray(n + 1) { Int.MAX_VALUE }
        val next = IntArray(n + 1)
        best[n] = 0
        for (i in n - 1 downTo 0) {
            for (len in minOf(n - i, dictionary.maxWordLength) downTo 1) {
                if (len == n || best[i + len] == Int.MAX_VALUE) continue
                if (dictionary.lookup(word.substring(i, i + len))?.hasDefinition != true) continue
                if (best[i + len] + 1 < best[i]) { best[i] = best[i + len] + 1; next[i] = len }
            }
        }
        if (best[0] == Int.MAX_VALUE) return null
        val parts = ArrayList<ZhEntry>()
        var k = 0
        while (k < n) { val len = next[k]; parts += dictionary.lookup(word.substring(k, k + len))!!; k += len }
        return parts
    }

    /** The base of a doubled word: AABB -> AB (顺顺当当 -> 顺当), ABAB -> AB (研究研究 -> 研究); else null. */
    private fun reduplicated(word: String): String? = when {
        word.length == 4 && word[0] == word[1] && word[2] == word[3] && word[0] != word[2] -> "${word[0]}${word[2]}"
        word.length == 4 && word[0] == word[2] && word[1] == word[3] && word[0] != word[1] -> word.substring(0, 2)
        else -> null
    }

    /** The first short sense of a defined word, Russian if possible. */
    private fun firstSense(word: String, reading: String? = null): String? {
        russianSenses(word, reading).firstNotNullOfOrNull { cleanSense(it) }?.let { return it }
        val e = dictionary.lookup(word)?.takeIf { it.hasDefinition } ?: return null
        return e.gloss.split("; ", "/").firstNotNullOfOrNull { s ->
            cleanSense(s.removePrefix("lit. ").removePrefix("to "))?.takeIf { !it.startsWith("variant of") && !it.startsWith("see ") }
        }
    }

    /**
     * The first part of a sense without remarks: brackets and leading labels such as «астрон.»,
     * «орнитол.», «перен. разг.» are dropped (a short note over the text has no room for them).
     */
    private fun cleanSense(x: String): String? = x.replace(Regex("\\([^)]*\\)|\\[[^]]*]|（[^）]*）"), " ")
        .replace(Regex("\\s+"), " ").trim().replace(Regex("^([а-яёa-z]{2,12}\\.\\s*)+", RegexOption.IGNORE_CASE), "")
        .split(',', ';', '；', '，').map { it.trim() }.firstOrNull { it.isNotEmpty() }

    /**
     * A character's meaning in a few words for the breakdown of a word: up to two short senses of
     * [reading] (the character's reading inside the word), so both senses of a merged character show
     * (须: «должен; борода»). Null if the character has no meaning.
     */
    fun charGloss(ch: String, reading: String? = null): String? {
        val senses = russianSenses(ch, reading).mapNotNull { cleanSense(it) }.distinct()
        val ru = senses.take(2).map { if (it.length > 14) it.take(13) + "…" else it }
        if (ru.isNotEmpty()) return ru.joinToString("; ")
        return firstSense(ch, reading)
    }

    /** The shortest of a word's first few senses: parts of a combination must fit side by side. */
    private fun shortSense(word: String): String? {
        val ru = russianSenses(word).take(3).mapNotNull { cleanSense(it) }
        return ru.minByOrNull { it.length } ?: firstSense(word)
    }

    /** "революция + партия" for a word made of dictionary words; null if it cannot be composed. */
    fun composedGloss(word: String): String? =
        compose(word)?.map { shortSense(it.word) ?: return null }?.joinToString(" + ")

    /**
     * A few words to write above an unknown word: the first Russian sense (first part, without
     * remarks in brackets or subject labels), else the first English sense; null if none.
     */
    override fun glossShort(word: String, reading: String?): String? =
        firstSense(word, reading) ?: com.hanreader.app.zh.ZhNumbers.gloss(word) ?: composedGloss(word)

    /**
     * The meaning stored on a flash card: Russian when available (first two senses), otherwise
     * the short English CC-CEDICT gloss, otherwise null.
     */
    override fun cardTranslation(word: String, reading: String?): String? {
        val ru = russianSenses(word, reading)
        if (ru.isNotEmpty()) return ru.take(2).joinToString("; ")
        return dictionary.lookup(word)?.takeIf { it.hasDefinition }?.shortGloss()
            ?: com.hanreader.app.zh.ZhNumbers.gloss(word) ?: composedGloss(word)
    }


    val segmenter = ZhSegmenter(dictionary)

    /**
     * A chapter in traditional script is segmented and looked up in simplified form (the
     * dictionary's), every conversion keeping offsets; [TextOptions.script] picks what is drawn.
     */
    override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText {
        val traditional = script.looksTraditional(paragraphs)
        return { raw ->
            val simple = if (traditional) script.toSimplified(raw) else raw
            val shown = when (options.script) {
                ScriptMode.AS_BOOK -> raw
                ScriptMode.SIMPLIFIED -> simple
                ScriptMode.TRADITIONAL -> if (traditional) raw else script.toTraditional(simple)
            }.takeIf { it.length == simple.length } ?: simple
            val rawTokens = segmenter.segment(simple, options.extra, options.blocked)
            val confirmed = coordinatedActors(simple, rawTokens, options)
            val segmented = if (confirmed.isEmpty()) rawTokens else rawTokens.flatMap { token ->
                if (token.start - 2 !in confirmed || token.text.length != 2) listOf(token)
                else token.text.mapIndexed { offset, c ->
                    val start = token.start + offset
                    ZhToken(c.toString(), start, start + 1, TokenKind.HAN, dictionary.lookup(c.toString()))
                }
            }
            val tokens = segmented.mapIndexed { k, tok ->
                // A standalone polyphone reads as its neighbours say (慢慢地 de, 很长 cháng).
                val contextual = com.hanreader.app.zh.Polyphones.reading(segmented, k)
                    ?: ChapterBuilder.insideReading(this, segmented, k)
                RToken(
                    text = tok.text,
                    pinyin = contextual?.replace(" ", "") ?: pinyinOf(tok),
                    kind = tok.kind,
                    start = tok.start,
                    end = tok.end,
                    defined = tok.entry?.hasDefinition == true,
                    display = if (shown === simple) tok.text else shown.substring(tok.start, tok.end),
                    syllables = contextual?.split(' ') ?: syllablesOf(tok),
                    contextMeaning = com.hanreader.app.zh.ZhRules.current.meaning(segmented, k)
                )
            }
            val named = joinActors(simple, markGrammar(tokens), options, confirmed)
            PreparedText(simple, shown, literaryWords(simple, named, options))
        }
    }

    /** Independent parts only. Never combine an explicit reader split or cross an existing word. */
    private fun literaryWords(text: String, tokens: List<RToken>, options: TextOptions): List<RToken> {
        if ("公表" !in text || "公表" in options.blocked) return tokens
        val out = ArrayList<RToken>(tokens.size)
        for (t in tokens) {
            val left = out.lastOrNull()
            if (t.text == "表" && left?.text == "公" && left.end == t.start &&
                left.contextMeaning == null && t.contextMeaning == null &&
                text.getOrNull(left.start - 1) !in setOf('老', '外', '办', '公') &&
                (t.end == text.length || !text[t.end].isHan() || text[t.end] in "了的过此其这该消结决名声")) {
                out[out.lastIndex] = left.copy(text = "公表", display = left.display + t.display,
                    end = t.end, pinyin = "gōngbiǎo", syllables = listOf("gōng", "biǎo"),
                    contextMeaning = "обнародовать", defined = true)
            } else out.add(t)
        }
        return out
    }


    private val degreeAdverbs = setOf("很", "非常", "极其", "十分", "太")

    private val counts = "一二两三四五六七八九十百千万几0123456789"
    // Only unambiguous uses of 张 here. Some measure entries also form verbs (张嘴, 张弓).
    private val flatObjects = setOf(
        "纸", "白纸", "纸条", "纸片", "纸币", "钞票", "报纸", "照片", "相片", "图片", "地图",
        "牌", "扑克牌", "卡片", "名片", "明信片", "票", "机票", "车票", "门票", "发票", "收据",
        "桌子", "餐桌", "书桌", "床", "床单"
    )

    // Resolve only adjacent tokens. Preserve explicit contextual senses and boundaries.
    private fun markGrammar(tokens: List<RToken>): List<RToken> {
        var result: MutableList<RToken>? = null
        for ((i, token) in tokens.withIndex()) {
            if (token.contextMeaning != null) continue
            val meaning = when (token.text) {
                "张" -> {
                    val count = tokens.getOrNull(i - 1)?.text ?: continue
                    if (token.pinyin != "zhāng" || count.isEmpty() || !count.all { it in counts }) continue
                    val next = tokens.getOrNull(i + 1)
                    // A compatible noun, or 抽一张 with the object left implicit.
                    val noun = next?.text in flatObjects
                    val omitted = tokens.getOrNull(i - 2)?.text == "抽" &&
                        (next == null || next.kind == TokenKind.PUNCT)
                    if (!noun && !omitted) continue
                    "счётное слово для плоских предметов"
                }
                "从来" -> {
                    val next = tokens.getOrNull(i + 1) ?: continue
                    if (next.text != "没有" && next.text != "未曾" &&
                        !(next.text == "没" && next.pinyin == "méi")) continue
                    "никогда"
                }
                "了" -> {
                    if (token.pinyin != "le" || tokens.getOrNull(i - 2)?.text != "不会" ||
                        tokens[i - 1].kind != TokenKind.HAN) continue
                    val next = tokens.getOrNull(i + 1)
                    if (next != null && (next.kind != TokenKind.PUNCT || next.text.first() !in "。！？!?")) continue
                    "конечная частица"
                }
                "的" -> {
                    if (token.pinyin != "de" || i < 2 || i == tokens.lastIndex) continue
                    val left = tokens[i - 2]
                    val prev = tokens[i - 1]
                    val next = tokens[i + 1]
                    if (left.kind != TokenKind.HAN || prev.kind != TokenKind.HAN || next.kind != TokenKind.HAN) continue
                    if (next.text.first() in "是就却不都还也有没才在又更最话要能可会了么吗吧呀呢啊我你他她它") continue
                    val aspect = (prev.text == "着" && prev.pinyin == "zhe") ||
                        (prev.text == "过" && prev.pinyin == "guo")
                    val degree = left.text in degreeAdverbs && prev.text.length <= 2 &&
                        prev.text.first() !in "我你他她它"
                    if (!aspect && !degree) continue
                    "частица определения"
                }
                else -> continue
            }
            if (result == null) result = tokens.toMutableList()
            result[i] = token.copy(contextMeaning = meaning)
        }
        return result ?: tokens
    }

    // BookAnalyzer needs several mentions. On the first one, accept only a clause-initial
    // speaker or actor. Only reconsider a lexical boundary with independent evidence below.
    private val actorCue = Regex("""[也又]?(?:笑着|笑了|笑道|苦笑|点点头|点头|摇摇头|摇头|皱眉|皱着眉|叹息|叹了口气|问道|说道|[说问道答][：:“「])""")
    private val givenChars = "明晓文华章伟贵平光辉海林远志宏东勇强军涛杰云峰龙阳清玉梅兰丽芳春秋英国安玲慧珍翔红萍秀雪雅婷鹏飞宁岚宇俊荣浩建敏"

    // In a coordination like 陈贵平和她, 平和 may be a single dictionary token.
    // Require a second, independently segmented mention before separating 和.
    private fun coordinatedActors(text: String, tokens: List<ZhToken>, options: TextOptions): Set<Int> {
        if ('和' !in text) return emptySet()
        val confirmed = mutableSetOf<Int>()
        for (i in 2 until tokens.lastIndex) {
            val pair = tokens[i].text
            if (pair.length != 2 || pair.last() != '和' || pair.first() !in givenChars ||
                pair in options.extra || tokens[i + 1].text !in setOf("我", "你", "他", "她")) continue
            val start = tokens[i - 2].start
            if (tokens[i].start != start + 2 || !ChineseNames.isSurname(text[start]) ||
                text[start + 1] !in givenChars) continue
            val name = text.substring(start, start + 3)
            if (name in options.extra || name in options.blocked || name.take(2) in options.blocked ||
                name.takeLast(2) in options.blocked || dictionary.contains(name)) continue
            val other = (0 until tokens.size - 2).firstOrNull { j ->
                tokens[j + 2].end == tokens[j].start + 3 && text.startsWith(name, tokens[j].start)
            } ?: continue
            confirmed.add(start)
            confirmed.add(tokens[other].start)
        }
        return confirmed
    }

    private val shortActorCue = Regex("""站在|坐在|愣住了|并没有|笑着说|摇摇头|点点头""")

    private fun joinActors(text: String, tokens: List<RToken>, options: TextOptions, confirmed: Set<Int>): List<RToken> {
        var result: MutableList<RToken>? = null
        var start = 0
        fun boundary(i: Int) = i < 0 || tokens[i].kind == TokenKind.PUNCT || tokens[i].kind == TokenKind.SPACE
        for ((i, first) in tokens.withIndex()) {
            if (first.kind != TokenKind.HAN || i < start || (first.text.length != 1 && first.text.length != 3)) continue
            val at = first.start
            if (at + 2 >= text.length || !ChineseNames.isSurname(text[at]) || text[at + 1] !in givenChars) continue
            val initial = boundary(i - 1)
            val short = first.text.length == 1 && (initial || (tokens[i - 1].text == "但" && boundary(i - 2))) &&
                shortActorCue.matchesAt(text, at + 2)
            val end = at + if (short) 2 else 3
            if (!short && at !in confirmed && (!initial || end >= text.length ||
                    text[at + 2] !in givenChars || !actorCue.matchesAt(text, end))) continue
            val name = text.substring(at, end)
            if (name in options.blocked) continue
            val last = if (short) {
                // Apply the book analyser's stricter surname filter for two-character names.
                if (tokens.getOrNull(i + 1)?.end != end || dictionary.contains(name) || name in options.extra ||
                    ChineseNames.candidates(tokens.subList(i, i + 2), { it.text }, { it.kind == TokenKind.HAN })
                        .none { it.first == name }) continue
                i + 1
            } else if (first.text.length == 3) {
                if (name !in options.extra || first.contextMeaning != null) continue
                i
            } else {
                if (tokens.getOrNull(i + 2)?.end != end || name.take(2) in options.blocked ||
                    name.takeLast(2) in options.blocked || name in options.extra) continue
                i + 2
            }
            val parts = tokens.subList(i, last + 1)
            val syllables = parts.flatMap { it.syllables }
            if (syllables.size != name.length) continue
            val meaning = com.hanreader.app.zh.Palladius.name(syllables, chinese = true) ?: continue
            if (result == null) result = ArrayList(tokens.size)
            result.addAll(tokens.subList(start, i))
            result.add(first.copy(text = name, end = end, display = parts.joinToString("") { it.display },
                pinyin = syllables.joinToString(""), syllables = syllables, contextMeaning = meaning, defined = false))
            start = last + 1
        }
        if (result == null) return tokens
        result.addAll(tokens.subList(start, tokens.size))
        return result
    }

    override fun reading(word: String): String? = dictionary.lookup(word)?.pinyin

    override fun studyable(word: String): Boolean = VocabularyStats.studyable(word, dictionary)

    /** A proper name outside the HSK lists: in the names lexicon, or a CC-CEDICT reading with a capital. */
    override fun isName(word: String): Boolean {
        if (hsk.hsk3(word) > 0 || hsk.hsk2(word) > 0) return false
        if (nameKind(word) != null) return true
        return dictionary.lookup(word)?.pinyin?.firstOrNull()?.isUpperCase() == true
    }

    override fun nameCandidates(tokens: List<RToken>): List<IntRange> =
        NameRuns.runs(tokens, { it.text }, { it.kind == TokenKind.HAN }, dictionary)

    override fun sureNames(tokens: List<RToken>): List<IntRange> =
        DotNames.runs(tokens, { it.text }, { it.kind == TokenKind.HAN }, dictionary)

    /** HSK 3.0 (1..7, 7 = 7–9). HSK 2.0, chosen in the library, is mapped onto it. */
    override val levels: WordLevels = object : WordLevels {
        override val name = "HSK"
        override val scaleTitle = "HSK 3.0"
        override val all = HskSystem.HSK3.levels
        override fun title(level: Int) = HskSystem.HSK3.levelTitle(level)
        override fun of(word: String) = hsk.hsk3(word)

        /** Words outside the lists: a level guessed from general frequency. */
        override fun estimate(word: String): Int {
            hsk.hsk3(word).takeIf { it > 0 }?.let { return it }
            val f = dictionary.freq(word)
            return when {
                f >= 20_000 -> 2
                f >= 5_000 -> 4
                f >= 1_000 -> 6
                f >= 200 -> 7
                else -> 8
            }
        }

        override fun knownAt(level: Int): Set<String> {
            val listed = hsk.wordsUpTo(HskSystem.HSK3, level).toHashSet()
            return listed + KnownExpansion.expand(listed, dictionary)
        }
    }

    /**
     * Jieba's lexicon has many transparent compounds that HSK lists never include (一个人, 看着,
     * 走进, 打电话); a token outside the HSK lists is known when it splits into known words and
     * either has no dictionary meaning of its own (a Jieba-only phrase) or is a known word plus a
     * particle or direction/result complement (看 + 着, 走 + 进). Idioms and other CC-CEDICT words
     * whose meaning is not the sum of parts are never split.
     */
    override fun knownByParts(word: String, known: Set<String>): Boolean {
        if (word.length < 2) return false
        if (hsk.hsk3(word) > 0 || hsk.hsk2(word) > 0) return false // a listed word must be learned as such
        val defined = dictionary.lookup(word)?.hasDefinition == true
        if (!defined) return splits(word, known)
        if (word.length > 4) return false
        // known head + one or two complement characters (看着, 走进, 拿出来)
        for (tail in 1..2) {
            if (word.length - tail < 1) continue
            val head = word.substring(0, word.length - tail)
            val rest = word.substring(word.length - tail)
            if (head in known && rest.all { it in COMPLEMENTS } && rest.all { it.toString() in known }) return true
        }
        return false
    }

    /** True if [word] is a sequence of at least two known words. */
    private fun splits(word: String, known: Set<String>): Boolean {
        val n = word.length
        val ok = BooleanArray(n + 1).also { it[0] = true }
        val parts = IntArray(n + 1)
        for (i in 0 until n) {
            if (!ok[i]) continue
            for (j in i + 1..n) {
                if (j - i == n) continue // the whole word is not a split
                if (word.substring(i, j) in known) {
                    ok[j] = true
                    parts[j] = maxOf(parts[j], parts[i] + 1)
                }
            }
        }
        return ok[n] && parts[n] >= 2
    }

    override fun expandKnown(base: Collection<String>): Set<String> = KnownExpansion.expand(base, dictionary)

    /** Matched in simplified form: a traditional book is found with simplified input and back. */
    override fun searchForm(text: String): String = script.toSimplified(text)

    override fun isReadingQuery(query: String): Boolean = BookSearch.isPinyinQuery(query)

    override fun readingMatches(text: String, query: String): List<IntRange> {
        val key = BookSearch.toneless(query)
        return if (key.isEmpty()) emptyList() else BookSearch.pinyinMatches(text, key, this)
    }

    /** Also finds the book's transliterated names and names next to a middle dot. */
    override fun analyze(bookId: Long, book: BookSource, onProgress: (Int, Int) -> Unit): BookAnalysis =
        BookAnalyzer.analyze(bookId, book, segmenter, dictionary, script, onProgress)

    /** Word pinyin without spaces ("Zhōngguó"); for words without a CEDICT entry, built from characters. */
    fun pinyinOf(token: ZhToken): String {
        if (token.kind != TokenKind.HAN) return ""
        val p = token.entry?.pinyin.orEmpty()
        if (p.isNotEmpty()) return p.replace(" ", "")
        // Built from single characters: CC-CEDICT may list a character's surname reading first ("Zhāng"),
        // so lower-case it; inside an ordinary word it is the common reading.
        return token.text.map {
            dictionary.lookup(it.toString())?.pinyin?.substringBefore(' ').orEmpty().lowercase()
        }.joinToString("")
    }

    /** One reading per character of a Han token (for tone colours); empty if they do not line up. */
    fun syllablesOf(token: ZhToken): List<String> {
        if (token.kind != TokenKind.HAN) return emptyList()
        val p = token.entry?.pinyin.orEmpty()
        val parts = if (p.isNotEmpty()) p.split(' ').filter { it.isNotEmpty() }
        else token.text.map { dictionary.lookup(it.toString())?.pinyin?.substringBefore(' ').orEmpty().lowercase() }
        return if (parts.size == token.text.length && parts.none { it.isEmpty() }) parts else emptyList()
    }

    /** Dictionary entry for a word; for an unknown combination, null. */
    fun lookup(word: String): ZhEntry? = dictionary.lookup(word)

    /** Per-character breakdown for words the dictionary does not define. */
    fun characters(word: String): List<ZhEntry> =
        word.mapNotNull { dictionary.lookup(it.toString())?.takeIf { e -> e.hasDefinition } }

    companion object {
        /** Aspect/structural particles and the common direction and result complements. */
        private const val COMPLEMENTS = "了着过的地得们来去上下进出回起开到完好见住走掉成"

        fun parseNames(lines: Sequence<String>): Map<String, Char> {
            val map = HashMap<String, Char>(80_000)
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab > 0 && tab + 1 < line.length) map[line.substring(0, tab)] = line[tab + 1]
            }
            return map
        }

        fun parseRussian(lines: Sequence<String>): Map<String, String> {
            val map = HashMap<String, String>(16_000)
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                // Character pages of the Wiktionary sometimes give reference data instead of a meaning
                // ("ключ 109 目+7 черт, метод ввода cangjie…"): those senses are left out.
                val senses = line.substring(tab + 1).split(" ; ").filter { !REFERENCE.containsMatchIn(it) }
                if (senses.isNotEmpty()) map[line.substring(0, tab)] = senses.joinToString(" ; ")
            }
            return map
        }

        private val REFERENCE = Regex("ключ \\d+|\\d+ черт|cangjie|метод ввода|четырёхугольник", RegexOption.IGNORE_CASE)

        /** assets/zh/ru_chars.tsv: character \t reading \t senses, readings in order of frequency. */
        /** assets/zh/measure.tsv: noun \t measure words, comma-separated. */
        fun parseMeasures(lines: Sequence<String>): Map<String, List<String>> {
            val map = HashMap<String, List<String>>(4_000)
            for (line in lines) {
                if (line.startsWith("#")) continue
                val tab = line.indexOf('\t')
                if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1).split(',').filter { it.isNotBlank() }
            }
            return map
        }

        fun parseRussianChars(lines: Sequence<String>): Map<String, List<Pair<String, String>>> {
            val map = HashMap<String, MutableList<Pair<String, String>>>(8_000)
            for (line in lines) {
                val p = line.split('\t')
                if (p.size == 3 && p[0].isNotEmpty() && p[1].isNotEmpty() && p[2].isNotEmpty()) map.getOrPut(p[0]) { ArrayList(2) } += p[1] to p[2]
            }
            return map
        }

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** Starts loading if needed; await the result where the engine is required. */
        @Volatile private var full: CompletableDeferred<ZhEngine>? = null
        @Volatile private var core: CompletableDeferred<ZhEngine>? = null

        /** Lets the loaded dictionaries go (another language is read now); the next [warmUp] loads them again. */
        fun release() { synchronized(this) { full = null; core = null } }

        /** The complete engine: dictionary plus Russian meanings, HSK levels and names. */
        fun warmUp(context: Context): CompletableDeferred<ZhEngine> = synchronized(this) { start(context); full!! }

        /** The dictionary alone, ready in milliseconds: enough to segment and show a chapter. */
        fun core(context: Context): CompletableDeferred<ZhEngine> = synchronized(this) { start(context); core!! }

        /** Take both stages under one lock, even if the first one fails immediately. */
        internal fun loadBoth(context: Context) = synchronized(this) {
            start(context)
            com.hanreader.app.lang.EngineLoad(core!!, full!!)
        }

        // Caller holds the companion lock. Failed and cancelled attempts are never reused.
        private fun start(context: Context) {
            if (full?.isCancelled == false && core?.isCancelled == false) return
            val c = CompletableDeferred<ZhEngine>()
            val f = CompletableDeferred<ZhEngine>()
            core = c
            full = f
            val app = context.applicationContext
            scope.launch {
                try {
                    val t = System.nanoTime()
                    val dict = ZhDictionary.map(lexiconFile(app))
                    val ms = (System.nanoTime() - t) / 1_000_000
                    com.hanreader.app.zh.ZhRules.current = runCatching { app.assets.open("zh/context.tsv").use { com.hanreader.app.zh.ZhRules.load(it) } }
                        .getOrDefault(com.hanreader.app.zh.ZhRules.EMPTY)
                    val script = runCatching { app.assets.open("zh/script.tsv").use { ZhScript.parse(it) } }.getOrDefault(ZhScript.NONE)
                    com.hanreader.app.zh.ZhReadings.current = runCatching { app.assets.open("zh/readings_before.tsv").use { com.hanreader.app.zh.ZhReadings.load(it, script) } }
                        .getOrDefault(com.hanreader.app.zh.ZhReadings.EMPTY)
                    c.complete(ZhEngine(dict, ms, script = script))
                    val hsk = app.assets.open("zh/hsk.tsv").bufferedReader().useLines { HskLevels.parse(it) }
                    val ru = app.assets.open("zh/ru.tsv").bufferedReader().useLines { parseRussian(it) }
                    val ruAi = app.assets.open("zh/ru_ai.tsv").bufferedReader().useLines { parseRussian(it) }
                    val names = app.assets.open("zh/names.tsv").bufferedReader().useLines { parseNames(it) }
                    val ruChars = runCatching { app.assets.open("zh/ru_chars.tsv").bufferedReader().useLines { parseRussianChars(it) } }.getOrDefault(emptyMap())
                    val measures = runCatching { app.assets.open("zh/measure.tsv").bufferedReader().useLines { parseMeasures(it) } }.getOrDefault(emptyMap())
                    f.complete(ZhEngine(dict, ms, hsk, ru, ruAi, names, script, ruChars, measures))
                } catch (e: Throwable) {
                    c.completeExceptionally(e)
                    f.completeExceptionally(e)
                }
            }
        }

        /**
         * The binary lexicon, copied once from the APK (where it is compressed) into app storage,
         * so it can be mapped into memory. A new install or update makes a fresh copy.
         */
        private fun lexiconFile(app: Context): File {
            val stamp = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrDefault(0L)
            val dir = File(app.filesDir, "lexicon").apply { mkdirs() }
            val file = File(dir, "lexicon-$stamp.bin")
            if (file.exists() && file.length() > 0) return file
            dir.listFiles()?.forEach { it.delete() }
            val tmp = File(dir, "copy.tmp")
            app.assets.open("zh/lexicon.bin").use { src -> tmp.outputStream().use { src.copyTo(it, 1 shl 16) } }
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            return file
        }
    }
}

/**
 * Words the reader knows, plus the ones marked «Не знаю» ([unknown]): those stay unknown even
 * when the level, learned cards or known parts would count them.
 */
class KnownWords(private val words: Set<String>, val unknown: Set<String>) : Set<String> by words

/** A token ready to draw: text, pinyin and whether it can be tapped (Han word). */
data class RToken(
    val text: String,
    val pinyin: String,
    val kind: TokenKind,
    val start: Int,
    val end: Int,
    val defined: Boolean,
    /** What is drawn: [text] in the script the reader chose (traditional, as in the book). */
    val display: String = text,
    /** The reading of each character, in order; empty when unknown. Joined, they make [pinyin]. */
    val syllables: List<String> = emptyList(),
    /** The locally selected sense of this occurrence; never appended to visible pinyin. */
    val contextMeaning: String? = null,
    /** Original reading for gloss lookup when only the displayed reading has changed. */
    val glossReading: String? = null,
    /**
     * Japanese: the line above the word is furigana over its kanji only, while [pinyin] keeps the
     * dictionary key. Null for other languages (the line above shows [pinyin]); empty: no line.
     */
    val ruby: List<Ruby>? = null,
    val jaReading: String? = null,
    val authorRuby: Boolean = false,
    /** Dictionary form of a contextual phrase, including at its dependent tokens. */
    val phraseLemma: String? = null,
    /** Where a later rule corrected the reading: the tokenizer's (Japanese) or the dictionary key (English). Stored answers are keyed by it. */
    val readBefore: String? = null,
    /** English: a later rule chose [contextMeaning]; this is the meaning that stood here before, empty when none did. */
    val glossBefore: String? = null,
    /** Japanese: what the endings add to the meaning over the word («не», «нужно»). Only drawn, never a part of the hint itself. */
    val glossPrefix: String? = null
) {
    /** A hint cache distinguishes senses of the same spelling and pronunciation. */
    val glossKey: String get() = text + "|" + (glossReading ?: pinyin) + (jaReading?.let { "|" + it } ?: "") + (contextMeaning?.let { "|" + it } ?: "")
}

/** A reading [text] over characters [from, to) of a token (furigana over one run of kanji). */
data class Ruby(val from: Int, val to: Int, val text: String)

/** A footnote mark in a paragraph: characters [start, end) and the note's text. */
data class ReaderNote(val start: Int, val end: Int, val text: String)

sealed interface ReaderBlock {
    /** [text]: simplified (dictionary, search, cards); [shown]: as drawn, same length; [notes]: footnote marks. */
    data class Text(
        val text: String,
        val heading: Boolean,
        val tokens: List<RToken>,
        val shown: String = text,
        val notes: List<ReaderNote> = emptyList(),
        val style: com.hanreader.app.epub.EpubTextStyle = com.hanreader.app.epub.EpubTextStyle()
    ) : ReaderBlock
    data class Image(val path: String) : ReaderBlock
}

data class ChapterContent(
    val index: Int,
    val title: String,
    val blocks: List<ReaderBlock>,
    val parseMs: Long,
    val chars: Int
)

object ChapterBuilder {
    /**
     * Builds a chapter through the language module ([engine]): it splits each paragraph into words
     * and writes the line above them. [script]: Chinese only, the characters to draw.
     */
    fun build(
        book: BookSource,
        index: Int,
        engine: LanguageModule,
        extra: Set<String> = emptySet(),
        script: ScriptMode = ScriptMode.AS_BOOK,
        /** Words the reader split: never kept whole. */
        blocked: Set<String> = emptySet(),
        checkCancelled: () -> Unit = {}
    ): ChapterContent {
        val t = System.nanoTime()
        var chars = 0
        val source = book.blocks(index)
        val prepare = engine.chapter(source.mapNotNull { (it as? EpubBlock.Text)?.text }, TextOptions(extra, blocked, script))
        val blocks = source.map { b ->
            checkCancelled()
            when (b) {
                is EpubBlock.Image -> ReaderBlock.Image(b.path)
                is EpubBlock.Text -> {
                    chars += b.text.length
                    val p = prepare(b.text)
                    val notes = b.notes.mapNotNull { n -> book.note(index, n.ref)?.let { ReaderNote(n.start, n.end, it) } }
                    val tokens = if (engine is com.hanreader.app.ja.JaEngine && b.ruby.isNotEmpty())
                        engine.withAuthorRuby(p.text, p.tokens, b.ruby) else p.tokens
                    ReaderBlock.Text(p.text, b.heading, tokens, p.shown, notes, b.style)
                }
            }
        }
        return ChapterContent(index, book.chapters[index].title, blocks, (System.nanoTime() - t) / 1_000_000, chars)
    }

    private val SENTENCE_END get() = Languages.current.sentenceEnd
    private const val MAX_SENTENCE = 140

    /**
     * A combination without its own reading (两行, 数一数) whose characters the polyphone rules
     * decide: its syllables joined by spaces, the dictionary's where no rule decides; else null.
     */
    internal fun insideReading(engine: ZhEngine, tokens: List<com.hanreader.app.zh.ZhToken>, k: Int): String? {
        val inside = com.hanreader.app.zh.Polyphones.readingsInside(tokens, k) ?: return null
        val base = engine.syllablesOf(tokens[k])
        if (base.size != inside.size) return null
        return inside.indices.joinToString(" ") { inside[it] ?: base[it] }
    }

    /** The active engine can differ from the app language while preparing another book. */
    fun sentence(text: String, start: Int, end: Int, sentenceEnd: String = SENTENCE_END): String {
        var s = start
        // A full stop after an abbreviation (Sr. Ortega) does not end the sentence.
        while (s > 0 && !(text[s - 1] in sentenceEnd && Sentences.ends(text, s - 1))) s--
        var e = end
        while (e < text.length && !(text[e] in sentenceEnd && Sentences.ends(text, e))) e++
        if (e < text.length) e++
        // Keep a closing quote that belongs to the sentence.
        while (e < text.length && text[e] in "”’」』\"")  e++
        // Window the original coordinates: trimming first displaced the focus after indentation.
        while (s < start && (text[s].isWhitespace() || text[s] in "”’」』")) s++
        while (e > end && text[e - 1].isWhitespace()) e--
        if (e - s <= MAX_SENTENCE) return text.substring(s, e).trim()
        val before = ((MAX_SENTENCE - (end - start)) / 2).coerceAtLeast(0)
        var from = (start - before).coerceIn(s, e - MAX_SENTENCE)
        var to = from + MAX_SENTENCE
        if (text[from].isLowSurrogate()) from++
        if (text[to - 1].isHighSurrogate()) to--
        return (if (from > s) "…" else "") + text.substring(from, to).trim() + (if (to < e) "…" else "")
    }
}

/** How much of a chapter the reader already knows, counted over word occurrences. */
data class KnownCoverage(val total: Int, val known: Int, val unknownDistinct: Int) {
    val percent: Int get() = if (total == 0) 0 else (known * 100 / total)

    companion object {
        fun of(chapter: ChapterContent, known: Set<String>): KnownCoverage = of(chapter, KnownMatcher(known, null))

        /** [names]: the book's names and «Не учить» words, left out of the count. */
        fun of(
            chapter: ChapterContent,
            matcher: KnownMatcher,
            names: Set<String> = emptySet(),
            engine: LanguageModule? = null
        ): KnownCoverage {
            var total = 0
            var k = 0
            val unknown = HashSet<String>()
            for (b in chapter.blocks) {
                if (b !is ReaderBlock.Text) continue
                val inNames = if (engine != null) VocabularyStats.nameTokens(b, names, engine) else emptySet()
                for ((i, t) in b.tokens.withIndex()) {
                    if (t.kind != TokenKind.HAN || i in inNames || t.text in names) continue
                    if (engine != null && VocabularyStats.isName(t.text, engine)) continue
                    total++
                    if (matcher.isKnown(t.text)) k++ else unknown += t.text
                }
            }
            return KnownCoverage(total, k, unknown.size)
        }
    }
}

/**
 * Words that HSK lists leave out because they follow from words on the list: 他 → 他们,
 * 那 + 些 → 那些, 一 + 个 → 一个, 没 + 有 → 没有. A derived word counts only when every part is
 * known and the combination is a real lexicon word. Deliberately narrow: 不 + X and other
 * combinations whose meaning can shift (不过, 东西) are not derived.
 */
object KnownExpansion {
    private const val PREFIXES = "这那哪一每几"
    private const val SUFFIXES = "个些里边儿样么种次天年位件本张家点下会"

    fun expand(base: Collection<String>, dict: ZhDictionary): Set<String> {
        val known = base as? Set<String> ?: base.toHashSet()
        val out = HashSet<String>()
        fun add(w: String) { if (w !in known && dict.contains(w)) out += w }
        for (w in known) {
            if (w.all { it.isHan() } && w.length <= 3) add(w + "们")
        }
        for (p in PREFIXES) {
            if (p.toString() !in known) continue
            for (x in SUFFIXES) if (x.toString() in known) add("$p$x")
        }
        if ("没" in known && "有" in known) add("没有")
        return out
    }
}

/**
 * Decides whether a token counts as known: in the known set, or following from known words as
 * the language module says ([LanguageModule.knownByParts]; Chinese: 一个人, 看着, 走进).
 */
class KnownMatcher(private val known: Set<String>, private val engine: LanguageModule?) {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val unknown: Set<String> = (known as? KnownWords)?.unknown ?: emptySet()

    fun isKnown(word: String): Boolean {
        if (known.isEmpty()) return false
        if (word in unknown) return false
        if (word in known) return true
        val e = engine ?: return false
        return cache.getOrPut(word) { e.knownByParts(word, known) }
    }

    /** A fast check for drawing a token while the chapter's vocabulary is being recalculated. */
    fun isDirectlyKnown(token: RToken): Boolean {
        if (token.kind != TokenKind.HAN) return false
        val key = if (engine is com.hanreader.app.lang.AlphabeticModule)
            com.hanreader.app.lang.ContextRules.key(token.pinyin).substringBefore('/') else ""
        val phrase = token.phraseLemma ?: key.takeIf { ' ' in it }
        if (phrase != null) return phrase !in unknown &&
            (phrase in known || key != com.hanreader.app.lang.IN_PHRASE && key in known && key !in unknown)
        if (token.text in unknown) return false
        if (token.text in known) return true
        return key.isNotEmpty() && key != com.hanreader.app.lang.IN_PHRASE && key in known && key !in unknown
    }

    /** Words of a chapter treated as known: the set the renderer hides pinyin for. */
    fun knownIn(chapter: ChapterContent): Set<String> {
        val out = HashSet<String>()
        for (b in chapter.blocks) {
            if (b !is ReaderBlock.Text) continue
            for (t in b.tokens) if (t.kind == TokenKind.HAN && isKnown(t.text)) out += t.text
        }
        return out
    }
}

package com.hanreader.app.zh

import java.io.File
import java.io.InputStream

/**
 * Chinese context rules as data (assets/zh/context.tsv), like the Spanish ones: which reading a
 * polyphone takes among its neighbours (慢慢地 de, 很长 cháng) and where a dictionary word is cut in
 * two (却说 after a subject is 却 + 说). One rule per line:
 *
 *   read  \t 字 or 词 \t conditions \t reading ("-" keeps the dictionary's) \t note
 *   split \t 词,词     \t conditions \t where to cut (0 = keep whole)       \t note
 *   sense \t 词       \t conditions \t Russian sense of this occurrence    \t note
 *   set   \t NAME      \t value — then $NAME anywhere in conditions stands for the value
 *
 * The reserved ATOMIC_NAMES set also proposes complete names to the segmenter. Keep this
 * list narrow: names.tsv alone contains ambiguous sequences that can be ordinary words.
 * Conditions are joined by " & ", all must hold; "!" before one negates it; "*" always holds.
 * prev / next are the neighbouring Chinese words (inside a combination: the rest of it).
 *  - prev, next            — there is one (!prev: the clause starts here);
 *  - prev:CHARS            — prev ends with one of these characters; next:CHARS — next starts with one;
 *  - prev0:CHARS           — prev starts with one of these;
 *  - prev=a,b / next=a,b   — prev / next is one of these words;
 *  - prev~a,b / next^a,b   — prev contains / next starts with one of these;
 *  - next~a,b             — next contains one of these;
 *  - after:REGEX          — pattern at the start of the following Han tokens, up to 8 adjacent tokens;
 *  - near:a,b              — cue within 16 tokens either side, within the sentence;
 *  - long-prev             — prev has two characters or more;
 *  - earlier:a,b           — one of these words in the six before, same clause;
 *  - later:a,b             — one of these words in the eight after, same clause;
 *  - next-any:CHARS        — the next token of any kind (a comma too) starts with one of these.
 * The first rule of a word that holds wins.
 */
class ZhRules private constructor(
    private val reads: Map<String, List<Rule>>,
    private val splits: Map<String, List<Rule>>,
    private val senses: Map<String, List<Rule>> = emptyMap(),
    internal val atomicNames: Set<String> = emptySet()
) {
    private class Rule(val conditions: List<Condition>, val result: String)

    private class Condition(val kind: String, val arg: String, val negated: Boolean) {
        val chars: String = arg
        val words: Set<String> = arg.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val pattern: Regex? = if (kind == "after:") Regex(arg) else null
    }

    /** Where a rule looks: [prev] / [next] words, and the tokens when the word is a token of its own. */
    private class Place(val prev: String?, val next: String?, val tokens: List<ZhToken>?, val i: Int)

    val isEmpty: Boolean get() = reads.isEmpty() && splits.isEmpty() && senses.isEmpty() && atomicNames.isEmpty()

    /** A Russian sense for this occurrence, independent of its pinyin. */
    fun meaning(tokens: List<ZhToken>, i: Int): String? {
        val t = tokens[i]
        if (t.kind != TokenKind.HAN || isEmpty || (t.text !in senses && t.text !in LOCAL_PATTERNS)) return null
        val prev = tokens.getOrNull(i - 1)?.takeIf { it.kind == TokenKind.HAN }?.text
        val next = tokens.getOrNull(i + 1)?.takeIf { it.kind == TokenKind.HAN }?.text
        first(senses[t.text], Place(prev, next, tokens, i))?.let { return it }
        // Keep the dictionary reading and word boundaries. A token of another kind
        // (including punctuation) always ends the local construction.
        return when (t.text) {
            "夏初" -> "начало лета"
            "夏" -> if (XIA_TITLE.containsMatchIn(after(tokens, i))) "Ся (фамилия)" else null
            "表" -> if (RESPECT.containsMatchIn(after(tokens, i))) "выражать" else null
            "打算" -> when {
                prev == "什么" || prev == "何" -> "планы"
                prev == "的" && (next == null || next == "是") -> "планы"
                prev == "有" && (next == null || next == "吗" || next == "呢") -> "планы"
                else -> null
            }
            "一家" -> if (next in ESTABLISHMENTS) "одно (о заведении)" else null
            "后" -> if (prev in EVENTS && next !in SPATIAL_PARTS) "после" else null
            "开" -> when {
                next in VEHICLES && !VEHICLE_PART.containsMatchIn(after(tokens, i)) -> "водить"
                next == "的" && driverBefore(tokens, i) -> "водить"
                else -> null
            }
            else -> null
        }
    }

    /** 车是小王开的. 小王 may be one name or two tokens. Don't infer a driver from 车 elsewhere. */
    private fun driverBefore(tokens: List<ZhToken>, i: Int): Boolean {
        val left = StringBuilder()
        for (j in i - 1 downTo maxOf(0, i - 5)) {
            val token = tokens[j]
            if (token.kind != TokenKind.HAN || token.end != tokens[j + 1].start) break
            left.insert(0, token.text)
            if (DRIVER.matches(left)) return true
        }
        return false
    }

    /** Whether [word] has reading rules. */
    fun readsOf(word: String): Boolean = word in reads

    /**
     * The reading the rules give [word] between [prev] and [next]: null when no rule holds,
     * "" when a rule keeps the dictionary's. [tokens] and [i] for the clause-wide conditions.
     */
    fun reading(word: String, prev: String?, next: String?, tokens: List<ZhToken>? = null, i: Int = -1): String? =
        first(reads[word], Place(prev, next, tokens, i))?.let { if (it == "-") "" else it }

    /** Where token [i] is cut by a rule; null when no rule is about it. */
    fun splitAt(tokens: List<ZhToken>, i: Int, prev: String?, next: String?): Int? {
        val rules = splits[tokens[i].text] ?: return null
        val cut = first(rules, Place(prev, next, tokens, i))?.toIntOrNull() ?: 0
        return if (cut in 1 until tokens[i].text.length) cut else 0
    }

    private fun first(rules: List<Rule>?, p: Place): String? =
        rules?.firstOrNull { r -> r.conditions.all { holds(it, p) != it.negated } }?.result

    private fun holds(c: Condition, p: Place): Boolean {
        val prev = p.prev
        val next = p.next
        return when (c.kind) {
            "*" -> true
            "prev" -> prev != null
            "next" -> next != null
            "long-prev" -> prev != null && prev.length >= 2
            "prev:" -> prev != null && prev.last() in c.chars
            "prev0:" -> prev != null && prev[0] in c.chars
            "next:" -> next != null && next[0] in c.chars
            "prev=" -> prev != null && prev in c.words
            "next=" -> next != null && next in c.words
            "prev~" -> prev != null && c.words.any { prev.contains(it) }
            "next^" -> next != null && c.words.any { next.startsWith(it) }
            "next~" -> next != null && c.words.any { next.contains(it) }
            "next-any:" -> p.tokens?.getOrNull(p.i + 1)?.text?.firstOrNull()?.let { it in c.chars } == true
            "after:" -> p.tokens != null && c.pattern?.matchAt(after(p.tokens, p.i), 0) != null
            "earlier:" -> p.tokens != null && earlier(p.tokens, p.i, c.words)
            "later:" -> p.tokens != null && later(p.tokens, p.i, c.words)
            "near:" -> p.tokens != null && near(p.tokens, p.i, c.words)
            else -> false
        }
    }

    private fun after(tokens: List<ZhToken>, i: Int): String = buildString {
        for (j in i + 1 until minOf(i + 9, tokens.size)) {
            if (tokens[j].kind != TokenKind.HAN || tokens[j - 1].end != tokens[j].start) break
            append(tokens[j].text)
        }
    }

    /** Up to 16 tokens either side, within a sentence; a Chinese comma is not a sentence end. */
    private fun near(tokens: List<ZhToken>, i: Int, words: Set<String>): Boolean {
        for (direction in listOf(-1, 1)) {
            var k = i + direction
            while (k in tokens.indices && kotlin.math.abs(k - i) <= 16) {
                val t = tokens[k]
                if (t.text.any { it in "。！？!?；;\n" }) break
                if (t.kind == TokenKind.HAN) {
                    if (t.text in words) return true
                    // A contextual cue may itself have been split (洛 + 哈特). Match bounded
                    // adjacent Han tokens too, never through punctuation or a sentence boundary.
                    var phrase = t.text
                    var j = k + 1
                    while (j < tokens.size && j <= k + 3 && j <= i + 16 && tokens[j].kind == TokenKind.HAN && phrase.length < 12) {
                        phrase += tokens[j].text
                        if (phrase in words) return true
                        j++
                    }
                }
                k += direction
            }
        }
        return false
    }

    /** One of [words] is among the six tokens before [i] in the same clause. */
    private fun earlier(tokens: List<ZhToken>, i: Int, words: Set<String>): Boolean {
        var k = i - 1
        while (k >= 0 && k >= i - 6) {
            val t = tokens[k]
            if (t.kind == TokenKind.PUNCT) return false
            if (t.text in words) return true
            k--
        }
        return false
    }

    /** One of [words] is among the eight tokens after [i], before the clause ends. */
    private fun later(tokens: List<ZhToken>, i: Int, words: Set<String>): Boolean {
        var k = i + 1
        while (k < tokens.size && k <= i + 8) {
            val t = tokens[k]
            if (t.kind == TokenKind.PUNCT && t.text[0] in "，。！？；,.!?;、：:") return false
            if (t.text in words) return true
            k++
        }
        return false
    }

    companion object {
        private val LOCAL_PATTERNS = setOf("打算", "一家", "后", "开", "夏", "夏初", "表")
        private val RESPECT = Regex("^(?:(?:特别|格外|深深|由衷|崇高)的)?(?:敬意|谢意|崇敬|崇奉|感谢|歉意|同情|敬佩)")
        private val XIA_TITLE = Regex("^(?:家(?:的|人|兄弟|姐妹)|先生|女士|老师|教授|医生|[一二三四五六七八九十]?(?:爷|奶奶|太太|小姐|少爷))")
        private val ESTABLISHMENTS = setOf("书店", "餐厅", "饭店", "商店", "咖啡馆", "酒店", "公司", "医院",
            "银行", "工厂", "超市", "餐馆", "小店", "旅馆", "店", "出版社", "药店")
        private val EVENTS = setOf("毕业", "离开", "出发", "到达", "结束", "回家", "下班", "起床", "结婚", "退休", "出院")
        private val SPATIAL_PARTS = setOf("面", "边", "方", "门", "院", "台", "排", "座")
        private val VEHICLES = setOf("公共汽车", "公交车", "出租车", "汽车", "卡车", "货车", "大巴", "轿车", "小汽车", "校车")
        private val VEHICLE_NAMES = VEHICLES.joinToString("|")
        private val VEHICLE_PART = Regex("^(?:$VEHICLE_NAMES)的?(?:门|窗|后盖|站|厂|公司)")
        private val DRIVER = Regex("(?:车|$VEHICLE_NAMES)是(?:我|你|他|她|谁|司机|爸爸|妈妈|[小老阿][一-龥])")

        val EMPTY = ZhRules(emptyMap(), emptyMap())

        /** The rules in use: assets/zh/context.tsv once the Chinese engine has loaded. */
        @Volatile
        var current: ZhRules = EMPTY

        private val KINDS = listOf("next-any:", "after:", "earlier:", "later:", "near:", "prev0:", "prev:", "next:", "prev=", "next=", "prev~", "next~", "next^")

        fun load(input: InputStream): ZhRules = input.bufferedReader().useLines { parse(it) }

        fun load(file: File): ZhRules = file.inputStream().use { load(it) }

        fun parse(lines: Sequence<String>): ZhRules {
            val sets = LinkedHashMap<String, String>()
            val reads = LinkedHashMap<String, MutableList<Rule>>()
            val splits = LinkedHashMap<String, MutableList<Rule>>()
            val senses = LinkedHashMap<String, MutableList<Rule>>()
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                val p = line.split('\t')
                if (p.size < 3) continue
                val kind = p[0].trim()
                if (kind == "set") { sets[p[1].trim()] = p[2].trim(); continue }
                if (p.size < 4 || kind !in setOf("read", "split", "sense")) continue
                var text = p[2].trim()
                // Longer names first: $COUNT_CHARS is not $COUNT + "_CHARS".
                for (name in sets.keys.sortedByDescending { it.length }) text = text.replace("$$name", sets.getValue(name))
                val conditions = text.split(" & ").map { it.trim() }.filter { it.isNotEmpty() }.map { raw ->
                    val negated = raw.startsWith("!")
                    val c = raw.removePrefix("!")
                    val k = KINDS.firstOrNull { c.startsWith(it) }
                    if (k != null) Condition(k, c.substring(k.length), negated) else Condition(c, "", negated)
                }
                val result = p[3].trim()
                if (conditions.isEmpty() || result.isEmpty()) continue
                val target = when (kind) { "read" -> reads; "split" -> splits; else -> senses }
                for (w in p[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }) target.getOrPut(w) { ArrayList() } += Rule(conditions, result)
            }
            val names = sets["ATOMIC_NAMES"].orEmpty().split(',').map { it.trim() }
                .filter { it.length > 1 }.toSet()
            return ZhRules(reads, splits, senses, names)
        }
    }
}

package com.hanreader.app.ja

import java.io.InputStream

/**
 * A construction read as one word: 寝た|ほうがいい «лучше бы». [lemma] starts with ～, so it never meets a dictionary word.
 * [meaning] stands over the text; [scheme], [why] and [example] are for the card.
 */
data class JaPoint(val lemma: String, val level: Int, val meaning: String, val scheme: String, val why: String,
                   val example: String, val exampleRu: String) {
    /** The kana of the construction itself, or empty when it has kanji. */
    val kana: String get() = lemma.drop(1).takeIf { it.all(JaScript::isKana) }.orEmpty()
}

/** Japanese constructions of ja/grammar.tsv: found over the morphemes of the tokenizer, never by spelling alone. */
class JaGrammar private constructor(private val rules: List<Rule>, private val points: Map<String, JaPoint>) {
    /** [fixed] text, then one of [bases] with its endings. [negative]: null none allowed, ! always, else the lemma of the negated form. */
    private class Rule(val lemma: String, val before: Set<String>, val fixed: String, val bases: Set<String>, val negative: String?,
                       /** Only one morpheme: のに «хотя», not の + に. */ val single: Boolean, /** Only with だ or at the end of a clause. */ val closes: Boolean)

    /** Morphemes [from, until) are the construction [lemma]. */
    class Found(val until: Int, val lemma: String)

    private val byStart = rules.filter { it.fixed.isNotEmpty() }.groupBy { it.fixed[0] }
    private val inflected = rules.filter { it.fixed.isEmpty() }

    val all: Collection<JaPoint> get() = points.values
    operator fun get(lemma: String): JaPoint? = points[lemma]
    private val negated = rules.filter { it.negative != null && it.negative != ALWAYS }.associate { it.negative!! to it.lemma }
    /** ～ことができない -> ～ことができる. */
    fun affirmative(lemma: String): String? = negated[lemma]

    /**
     * The longest construction from morpheme [i] of [parts]. [alone]: a word taken out of its sentence, where what stood
     * before is unknown. [ending]: whether a morpheme continues an inflected word; [copula]: where だ, です after a noun end.
     */
    internal fun at(parts: List<Pair<Int, JaPart>>, i: Int, alone: Boolean, adjacent: (Int) -> Boolean,
                    ending: (JaPart) -> Boolean, copula: (Int) -> Int): Found? {
        if (points.isEmpty()) return null
        val first = parts[i].second
        val before = if (i > 0 && adjacent(i)) parts[i - 1].second else null
        val free = before == null && alone && i == 0
        val start = before == null || before.pos1 == "記号"
        var best: Found? = null
        for (r in byStart[first.surface[0]].orEmpty() + if (first.base in inflectedBases) inflected else emptyList()) {
            // いる or みる looked up alone is the verb itself, not 食べて いる.
            if (!(free && (r.fixed.isNotEmpty() || "*" in r.before)) && !(start && START in r.before) && (before == null || r.before.none { follows(it, parts, i) })) continue
            var k = i
            var length = 0
            while (k < parts.size && length < r.fixed.length && (k == i || adjacent(k)) && r.fixed.startsWith(parts[k].second.surface, length)) {
                length += parts[k].second.surface.length
                k++
            }
            if (length != r.fixed.length || r.single && k != i + 1) continue
            // より «скорее» and まで of another part of speech are other words.
            if (r.fixed.length <= 2 && r.bases.isEmpty() && k == i + 1 && before != null && first.pos1 != "助詞" && first.pos1 != "名詞" &&
                // 降る そうだ, 寝巻の まま: after a space the tokenizer takes them for adverbs.
                first.surface != "そう" && first.surface != "まま") continue
            if (r.bases.isNotEmpty()) {
                val word = parts.getOrNull(k)?.takeIf { k == i || adjacent(k) }?.second ?: continue
                if (word.base !in r.bases) continue
                val tail = k + 1
                k = tail
                while (k < parts.size && k - tail < 8 && adjacent(k) && ending(parts[k].second)) k++
                val not = negative(word) || (tail until k).any { negative(parts[it].second) }
                if (not != (r.negative == ALWAYS) && (not && r.negative == null || r.negative == ALWAYS)) continue
                val lemma = if (not && r.negative != ALWAYS) r.negative!! else r.lemma
                if (best == null || k > best.until) best = Found(k, lemma)
            } else {
                val core = k
                if (parts[k - 1].second.let { it.pos1 == "名詞" || it.surface == "そう" }) k = copula(k)
                // 訳ではない, ようでもない: the negation goes on after で.
                if (r.closes && k > core && parts[k - 1].second.surface == "で" && parts.getOrNull(k)?.second?.surface in setOf("は", "も")) continue
                if (r.closes && k == core && parts.getOrNull(k)?.takeIf { adjacent(k) }?.second?.let { it.pos1 != "記号" && it.pos2 != "終助詞" } == true) continue
                if (another(r.lemma, before, parts, k)) continue
                val not = (core until k).any { negative(parts[it].second) }
                if (not && r.negative == null) continue
                val lemma = if (not && r.negative != ALWAYS) r.negative!! else r.lemma
                if (best == null || k > best.until) best = Found(k, lemma)
            }
        }
        return best
    }

    /** The same text in another role, seen from its neighbours. */
    private fun another(lemma: String, before: JaPart?, parts: List<Pair<Int, JaPart>>, next: Int): Boolean = when (lemma) {
        "～について" -> parts.getOrNull(next)?.second?.let { it.pos1 == "動詞" && it.base in FOLLOWING } == true // 後について行く
        "～によると" -> before?.surface == "こと" || before?.surface == "事" // ことによると «возможно»
        // つけるのに骨が折れる: an aim, not «хотя».
        "～のに" -> before?.conjugation?.startsWith("基本形") == true && !negative(before) &&
            (next until minOf(parts.size, next + 5)).takeWhile { parts[it].second.pos1 != "記号" }.any { parts[it].second.base in EFFORT }
        else -> false
    }

    private val inflectedBases = inflected.flatMapTo(HashSet()) { it.bases }

    private fun negative(p: JaPart) = p.base == "ない" || p.base == "無い" || p.pos1 == "助動詞" && (p.base == "ぬ" || p.base == "ん")

    /** Whether what stands before morpheme [i] is [kind] (the third column of the file). */
    private fun follows(kind: String, parts: List<Pair<Int, JaPart>>, i: Int): Boolean {
        val p = parts[i - 1].second
        val earlier = parts.getOrNull(i - 2)?.second
        fun inflects(x: JaPart?) = x != null && (x.pos1 == "動詞" || x.pos1 == "形容詞" || x.pos1 == "助動詞")
        val copula = p.pos1 == "助動詞" && (p.base == "だ" || p.base == "です")
        // だ is the past only in 飲んだ, 泳いだ; after a noun it is the copula.
        val past = p.pos1 == "助動詞" && (p.surface == "た" || p.surface == "だ" && inflects(earlier))
        val plain = inflects(p) && p.conjugation.startsWith("基本形") && !past && !copula && !negative(p)
        return when (kind) {
            // 部屋がくらい is 暗い: nothing of these follows が and を.
            "*" -> (p.pos1 != "記号" || p.surface in CLOSING) && !(p.pos2 == "格助詞" && (p.surface == "が" || p.surface == "を"))
            "た" -> past
            "ない" -> negative(p) && p.surface in setOf("ない", "無い", "ぬ", "ん") && inflects(p)
            "る" -> plain
            "行" -> plain && p.base !in STATES && p.pos1 != "形容詞"
            "て" -> p.pos1 == "助詞" && (p.surface == "て" || p.surface == "で") && p.pos2 == "接続助詞" && inflects(earlier) && !negative(earlier!!)
            "ちゃ" -> p.pos1 == "助詞" && (p.surface == "ちゃ" || p.surface == "じゃ") && inflects(earlier) && !negative(earlier!!)
            // しなくてはいけない is a duty, してはいけない a ban.
            "なくて" -> p.pos1 == "助詞" && p.surface in setOf("て", "ちゃ") && earlier != null && negative(earlier)
            // Only met across a space (しなければ なりません): without it the whole is one word.
            "なければ" -> p.surface == "ば" && earlier != null && negative(earlier)
            "たら" -> p.pos1 == "助動詞" && (p.surface == "たら" || p.surface == "だら")
            "ば" -> p.surface == "ば" && p.pos1 == "助詞"
            // Not だろう and でしょう: 来るだろうと思う is a guess.
            "う" -> p.pos1 == "助動詞" && (p.base == "う" || p.base == "よう") && earlier != null && (earlier.pos1 == "動詞" || earlier.base in setOf("せる", "させる", "れる", "られる"))
            "ず" -> p.surface == "ず"
            "の" -> p.surface == "の"
            "な" -> p.surface == "な" && copula
            "だ" -> p.surface == "だ" && copula
            "数" -> number(p)
            "n" -> p.pos1 == "名詞" && !number(p)
            else -> false
        }
    }

    private fun number(p: JaPart) = p.pos1 == "名詞" && (p.pos2 == "数" || p.pos3 == "助数詞")

    companion object {
        private val FOLLOWING = setOf("来る", "くる", "行く", "いく", "いる", "回る", "まわる", "歩く", "ゆく")
        private val EFFORT = setOf("時間", "必要", "使う", "便利", "かかる", "掛かる", "大変", "苦労", "骨", "役", "役立つ", "要る", "忙しい", "精一杯", "十分")
        private const val ALWAYS = "!"
        private const val START = "^"
        /** Not actions: 分かるために is a reason or a quality, not an aim. */
        private val CLOSING = setOf("」", "』", "）", ")", "”")
        private val STATES = setOf("ある", "いる", "居る", "できる", "出来る", "要る", "違う")
        val EMPTY = JaGrammar(emptyList(), emptyMap())

        /** Whether [lemma] is the key of a construction. */
        fun isKey(lemma: String) = lemma.length > 1 && lemma[0] == '～'

        fun read(input: InputStream): JaGrammar {
            val rules = ArrayList<Rule>()
            val points = LinkedHashMap<String, JaPoint>()
            input.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank() || line.startsWith("#")) continue
                    val f = line.split('\t')
                    require(f.size == 10) { "ja/grammar.tsv: ${f.size} fields: ${f[0]}" }
                    val point = JaPoint(f[0], f[1].toInt(), f[4], f[6], f[7], f[8], f[9])
                    points[f[0]] = point
                    val negative = when (val n = f[5]) {
                        "-" -> null
                        ALWAYS -> ALWAYS
                        else -> n.substringBefore('=').also { key ->
                            points.putIfAbsent(key, point.copy(lemma = key, meaning = n.substringAfter('=')))
                        }
                    }
                    for (form in f[3].split(' ')) {
                        val bases = form.substringAfter('+', "").split('|').filter { it.isNotEmpty() }.toSet()
                        val fixed = form.substringBefore('+').removePrefix("=").removeSuffix("$")
                        require(fixed.isNotEmpty() || bases.isNotEmpty()) { "ja/grammar.tsv: empty form of ${f[0]}" }
                        rules += Rule(f[0], f[2].split(',').toSet(), fixed, bases, negative, form.startsWith("="), form.endsWith("$"))
                    }
                }
            }
            return JaGrammar(rules, points)
        }
    }
}

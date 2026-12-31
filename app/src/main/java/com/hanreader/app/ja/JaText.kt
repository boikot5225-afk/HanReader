package com.hanreader.app.ja

import com.atilika.kuromoji.ipadic.Token
import com.atilika.kuromoji.ipadic.Tokenizer
import java.text.Normalizer

/** Japanese scripts. Pure Kotlin: the reader's Japanese text model is tested on the JVM. */
object JaScript {
    fun isKanji(c: Char): Boolean {
        val x = c.code
        return x in 0x4E00..0x9FFF || x in 0x3400..0x4DBF || x in 0xF900..0xFAFF || c == '々' || c == '〆' || c == 'ヶ' || c == '〇'
    }
    fun isHiragana(c: Char) = c in '\u3041'..'\u309F'
    fun isKatakana(c: Char) = c in '\u30A1'..'\u30FF' && c != '・' || c in '\u31F0'..'\u31FF'
    fun isKana(c: Char) = isHiragana(c) || isKatakana(c)
    fun isJapanese(c: Char) = isKanji(c) || isKana(c)

    /** Katakana as hiragana (ー and others stay). */
    fun hiragana(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in '\u30A1'..'\u30F6') c - 0x60 else c)
    }
}

/** One morpheme from the tokenizer. */
data class JaPart(val surface: String, val reading: String?, val base: String, val pos1: String, val pos2: String, val conjugation: String,
                  val pos3: String = "*", /** The tokenizer's reading, where a rule corrected it. */ val before: String? = null)

/** A reading [text] over characters [from, to) of a word. */
data class JaRuby(val from: Int, val to: Int, val text: String)

/**
 * A word as the reader shows it: a verb or an adjective together with its endings
 * (食べさせられた, 読みませんでした), a noun with the copula after it (学生だった, 静かな),
 * so one tap gives the dictionary word and what the endings mean.
 */
data class JaWord(
    val start: Int,
    val end: Int,
    val surface: String,
    val parts: List<JaPart>,
    /** The dictionary form (食べる); the surface when the tokenizer knows none. */
    val lemma: String,
    /** The reading of the surface in hiragana; null when unknown. */
    val reading: String?,
    /** The reading of [lemma] in hiragana (たべる); null when unknown. */
    val lemmaReading: String?,
    val kind: Kind,
    /** How many of [parts] make the word itself; the rest is the copula (学生 + でした). */
    val core: Int = parts.size,
    /** The tokenizer's own reading of [surface] in hiragana, when a rule corrected it. */
    val before: String? = null
) {
    enum class Kind { WORD, PUNCT, SPACE, OTHER }
    val head: JaPart get() = parts.first()
    val isName: Boolean get() = head.pos1 == "名詞" && head.pos2 == "固有名詞"
    /** A person or a place, not merely a word the tokenizer does not know (スマホ). */
    val isPersonOrPlace: Boolean get() = isName && (head.pos3 == "人名" || head.pos3 == "地域")
}

/**
 * [contains]: whether the dictionary has a word; [readings]: how it is read there. A number and its counter are one
 * word only when they are read so (九時 くじ), a phrase with a particle too (彼の かれの is not 彼の かの «тот»).
 * [listed]: an ordinary word of the JLPT lists, whatever name the tokenizer takes it for (金 かね, not Ким).
 */
class JaText(private val tokenizer: Tokenizer, private val contains: (String) -> Boolean = { false },
             private val readings: (String) -> List<String> = { emptyList() }, private val listed: (String) -> Boolean = { false },
             private val grammar: JaGrammar = JaGrammar.EMPTY) {

    fun parts(text: String): List<Pair<Int, JaPart>> = tokenizer.tokenize(text).map { it.position to part(it) }

    private fun part(t: Token) = JaPart(t.surface, t.reading?.takeIf { it != "*" }, t.baseForm?.takeIf { it != "*" } ?: t.surface,
        t.partOfSpeechLevel1, t.partOfSpeechLevel2, t.conjugationForm ?: "*", t.partOfSpeechLevel3 ?: "*")

    /** Words covering [text] without gaps. [alone]: a word taken out of its sentence, not a paragraph. */
    fun words(text: String, alone: Boolean = false): List<JaWord> {
        val raw = JaReadings.correct(parts(text).map { JaRaw(it.first, it.second) }, readings).map { it.start to it.part }
        val out = ArrayList<JaWord>()
        var at = 0
        var i = 0
        fun gap(until: Int) {
            if (until > at) out += plain(text, at, until)
            at = until
        }
        fun adjacent(k: Int) = raw[k].first == raw[k - 1].first + raw[k - 1].second.surface.length
        // Books for children put a space between the words (行った ことが ありません): a construction is looked for across it.
        val blanks = raw.any { it.second.surface.isBlank() }
        val solid = if (blanks) raw.filter { it.second.surface.isNotBlank() } else raw
        val places = if (blanks) raw.runningFold(0) { n, x -> if (x.second.surface.isBlank()) n else n + 1 } else null
        fun near(k: Int): Boolean {
            val from = solid[k - 1].first + solid[k - 1].second.surface.length
            val gap = solid[k].first - from
            return gap == 0 || gap == 1 && text[from].let { it == ' ' || it == '\u3000' || it == '\u00A0' }
        }
        fun construction(k: Int): JaGrammar.Found? {
            if (raw[k].second.surface.isBlank()) return null
            val found = grammar.at(solid, places?.get(k) ?: k, alone, ::near, ::isEnding) { copulaEnd(solid, it, ::near) } ?: return null
            if (places == null) return found
            var until = k
            while (places[until] < found.until) until++
            return JaGrammar.Found(until, found.lemma)
        }
        while (i < raw.size) {
            val (start, p) = raw[i]
            if (start < at) { i++; continue }
            gap(start)
            val point = construction(i)
            // 眠くてしょうがない «ужасно» against しょうがない «ничего не поделаешь»: the construction knows what stands before.
            val phrase = phraseAt(raw, i, ::adjacent)?.takeIf { point == null || it.first > point.until }
            if (phrase != null) {
                val (until, lemma) = phrase
                val parts = raw.subList(i, until).map { it.second }
                val end = start + parts.sumOf { it.surface.length }
                val word = word(text.substring(start, end), start, parts)
                // 昔々: the tokenizer has no reading for 々.
                val reading = word.reading?.takeIf { it.all(JaScript::isKana) } ?: readings(lemma).firstOrNull()?.takeIf { word.surface == lemma }
                out += word.copy(lemma = lemma, reading = reading, lemmaReading = null)
                at = end
                i = until
                continue
            }
            if (point != null) {
                val parts = raw.subList(i, point.until).map { it.second }
                val end = start + parts.sumOf { it.surface.length }
                out += word(text.substring(start, end), start, parts).copy(lemma = point.lemma, lemmaReading = null)
                at = end
                i = point.until
                continue
            }
            var j = i + 1
            var whole: String? = null
            if (canInflect(p)) {
                while (j < raw.size && j - i < 10 && adjacent(j)) {
                    if (isEnding(raw[j].second)) { j++; continue }
                    // しなくてはいけない, 行かなくてはならない: one obligation, not «not doing» + は + いける.
                    if (raw[j].second.surface == "は" && raw[j - 1].second.surface == "て" && raw[j - 2].second.surface == "なく" && j + 1 < raw.size &&
                        adjacent(j + 1) && raw[j + 1].second.base in setOf("いける", "なる")) { j += 2; continue }
                    break
                }
            } else if (p.pos1 == "助動詞") {
                while (j < raw.size && adjacent(j) && raw[j].second.pos1 == "助動詞") j++
            } else if (p.pos1 in OPENERS) {
                // A compound or a set phrase the dictionary has (私たち, 東京駅, 女の人, その時, 何も): one word.
                var k = minOf(raw.size, i + 4)
                while (k > i + 1) {
                    val run = raw.subList(i, k).map { it.second }
                    val joined = run.joinToString("") { it.surface }
                    if ((i + 1 until k).all(::adjacent) && (run.all(::nounish) || run.none { it.pos1 == "記号" } && closesPhrase(run.last())) &&
                        contains(joined)) {
                        val known = readings(joined)
                        val spoken = if (run.all { it.reading != null }) JaScript.hiragana(run.joinToString("") { it.reading!! }) else null
                        val fits = spoken != null && known.any { JaScript.hiragana(it) == spoken }
                        val phraseOfParts = !run.all(::nounish) && run.last().pos1 == "助詞" && run.any { q -> q.surface.any(JaScript::isKanji) }
                        if (fits || run.none { it.pos2 == "数" } && !phraseOfParts) {
                            // 空 + 箱: joined by sound changes the parts do not show (からばこ).
                            if (!fits && spoken != null && run.all(::nounish)) whole = known.distinct().singleOrNull()?.takeIf { it.all(JaScript::isKana) }
                            break
                        }
                    }
                    k--
                }
                j = maxOf(j, k)
            }
            val core = j - i
            if (raw[j - 1].second.pos1 == "名詞") j = copulaEnd(raw, j, ::adjacent)
            val parts = raw.subList(i, j).map { it.second }
            val end = start + parts.sumOf { it.surface.length }
            val word = word(text.substring(start, end), start, parts, core)
            out += whole?.let { reading ->
                val rest = JaScript.hiragana(parts.drop(core).joinToString("") { it.reading.orEmpty() })
                word.copy(reading = JaScript.hiragana(reading) + rest, lemmaReading = JaScript.hiragana(reading), before = word.before ?: word.reading)
            } ?: if (parts.last().pos3 == "助動詞語幹" && canInflect(p) && contains(word.surface))
                word.copy(lemma = word.surface, lemmaReading = word.reading) // かわいそう is not «looks cute»
            else usualReading(word)
            at = end
            i = j
        }
        gap(text.length)
        return out
    }

    /** A greeting or a set phrase from [i]: its end and dictionary form. */
    private fun phraseAt(raw: List<Pair<Int, JaPart>>, i: Int, adjacent: (Int) -> Boolean): Pair<Int, String>? {
        if (raw[i].second.surface[0] !in PHRASE_STARTS) return null
        val joined = StringBuilder()
        var best: Pair<Int, String>? = null
        for (k in i until minOf(raw.size, i + 9)) {
            if (k > i && !adjacent(k)) break
            joined.append(raw[k].second.surface)
            val s = joined.toString()
            val lemma = PHRASES[s] ?: continue
            if (!contains(lemma)) continue
            // パンをいただきます is the verb; the greeting stands alone.
            if (s in ALONE && (i > 0 && raw[i - 1].second.pos1 != "記号" || k + 1 < raw.size && raw[k + 1].second.pos1 != "記号")) continue
            best = k + 1 to lemma
        }
        return best?.takeIf { it.first > i + 1 }
    }

    /**
     * A word the dictionary lists under other readings only takes the first of them: 帰す かえす, 引分け ひきわけ.
     * Names and unknown readings stay as they are.
     */
    private fun usualReading(w: JaWord): JaWord {
        if (w.kind != JaWord.Kind.WORD || w.lemmaReading == null || w.lemma.none(JaScript::isKanji) || w.isPersonOrPlace && !listed(w.lemma) ||
            w.lemma.endsWith("来る")) return w
        // A number, or a word read by its neighbours: the rules have decided already.
        if (w.before != null || w.parts.take(w.core).any { it.pos2 == "数" } || JaReadings.isCounter(w.head) && w.head.pos2 == "接尾") return w
        val known = readings(w.lemma).map(JaScript::hiragana)
        if (known.isEmpty() || w.lemmaReading in known) return w
        val base = known.first().takeIf { it.all(JaScript::isKana) } ?: return w
        if (w.core > 1 || w.head.surface == w.lemma) {
            val rest = if (w.core < w.parts.size || canInflect(w.head)) JaScript.hiragana(w.parts.drop(w.core.coerceAtMost(if (canInflect(w.head)) 1 else w.core)).joinToString("") { it.reading.orEmpty() }) else ""
            return w.copy(reading = base + rest, lemmaReading = base, before = w.before ?: w.reading)
        }
        // 帰し(た): the kanji keep the reading they have in 帰す.
        var k = 0
        while (k < w.head.surface.length && k < w.lemma.length && w.head.surface[k] == w.lemma[k]) k++
        val lemmaRest = JaScript.hiragana(w.lemma.substring(k))
        val surfaceRest = JaScript.hiragana(w.head.surface.substring(k))
        if (!lemmaRest.all(JaScript::isKana) || !surfaceRest.all(JaScript::isKana) || !base.endsWith(lemmaRest)) return w
        val rest = JaScript.hiragana(w.parts.drop(1).joinToString("") { it.reading.orEmpty() })
        return w.copy(reading = base.dropLast(lemmaRest.length) + surfaceRest + rest, lemmaReading = base, before = w.before ?: w.reading)
    }

    private fun canInflect(p: JaPart) = p.pos1 == "動詞" || p.pos1 == "形容詞"

    private fun nounish(p: JaPart) = p.pos1 == "名詞" || p.pos1 == "接頭詞"

    /**
     * A phrase of mixed parts may end in a noun, an adverb or a closing particle (女の人, 何も, まあね),
     * not in a case particle, は or an inflecting word: 家の前に is 前 + に, 今日は雨 is not こんにちは.
     */
    private fun closesPhrase(p: JaPart) = when (p.pos1) {
        "助詞" -> p.pos2 != "格助詞" && p.pos2 != "接続助詞" && p.surface != "は"
        "助動詞", "動詞", "形容詞" -> false
        else -> true
    }

    /** Where the copula after a noun ends (学生|だった, 学生|じゃありません, 静か|な); [from] when there is none. */
    private fun copulaEnd(raw: List<Pair<Int, JaPart>>, from: Int, adjacent: (Int) -> Boolean): Int {
        fun at(k: Int) = raw.getOrNull(k)?.second?.takeIf { adjacent(k) }
        var m = from
        val first = at(m) ?: return from
        when {
            first.pos1 == "助動詞" && (first.base == "だ" || first.base == "です") -> m++
            // じゃ / では + ない or ある: the negative copula.
            first.pos1 == "助詞" && (first.surface == "じゃ" || first.surface == "で") -> {
                var n = m + 1
                if (first.surface == "で") { if (at(n)?.surface != "は") return from; n++ }
                val neg = at(n) ?: return from
                if (neg.base != "ない" && neg.base != "ある") return from
                m = n + 1
            }
            else -> return from
        }
        while (at(m)?.pos1 == "助動詞") m++
        return m
    }

    private fun isEnding(p: JaPart): Boolean = when (p.pos1) {
        "助動詞" -> true
        "動詞", "形容詞" -> p.pos2 == "非自立" || p.pos2 == "接尾"
        // 降りそうだ, 高そうに: «looks like».
        "名詞" -> p.pos2 == "接尾" && p.pos3 == "助動詞語幹"
        "助詞" -> p.pos2 == "接続助詞" && p.surface in setOf("て", "で", "ちゃ", "じゃ", "ば", "ながら") || p.surface == "たり" || p.surface == "だり"
        else -> false
    }

    private fun plain(text: String, from: Int, to: Int): JaWord {
        val s = text.substring(from, to)
        return JaWord(from, to, s, listOf(JaPart(s, null, s, "記号", "*", "*")), s, null, null, kindOf(s, "記号"))
    }

    private fun kindOf(s: String, pos1: String): JaWord.Kind = when {
        s.isNotEmpty() && s.all { it.isWhitespace() } -> JaWord.Kind.SPACE
        s.any { JaScript.isJapanese(it) } -> JaWord.Kind.WORD
        pos1 == "記号" || s.none { it.isLetterOrDigit() } -> JaWord.Kind.PUNCT
        s.any { it.isLetter() } -> JaWord.Kind.WORD
        else -> JaWord.Kind.OTHER
    }

    private fun word(surface: String, start: Int, parts: List<JaPart>, core: Int = parts.size): JaWord {
        val head = parts.first()
        fun readingOf(ps: List<JaPart>) = if (ps.all { it.reading != null || it.surface.isBlank() }) JaScript.hiragana(ps.joinToString("") { it.reading ?: "" }) else null
        val reading = readingOf(parts)
        val own = parts.take(core)
        val compound = core > 1 && !canInflect(head)
        val lemma = if (compound) own.joinToString("") { it.surface } else head.base
        val lemmaReading = if (compound) readingOf(own) else lemmaReading(head)
        val before = if (parts.none { it.before != null }) null
            else JaScript.hiragana(parts.joinToString("") { it.before ?: it.reading.orEmpty() })
        return JaWord(start, start + surface.length, surface, parts, lemma, reading, lemmaReading, kindOf(surface, head.pos1), core, before)
    }

    companion object {
        private val OPENERS = setOf("名詞", "接頭詞", "連体詞", "副詞", "感動詞")

        /** Greetings and set phrases the tokenizer cuts into a verb and its endings -> the dictionary form. */
        private val PHRASES: Map<String, String> = buildMap {
            for (s in listOf("かもしれない", "かもしれません", "かもしれなかった", "かも知れない", "かも知れません")) put(s, "かもしれない")
            for (s in listOf("しょうがない", "しょうがありません", "しょうがなかった")) put(s, "しょうがない")
            for (s in listOf("仕方がない", "仕方ない", "仕方がありません", "しかたがない", "しかたない", "仕方がなかった")) put(s, "仕方がない")
            for (s in listOf("行ってきます", "いってきます", "行って来ます")) put(s, "行ってきます")
            for (s in listOf("行ってらっしゃい", "いってらっしゃい")) put(s, "行ってらっしゃい")
            put("いただきます", "いただきます"); put("頂きます", "いただきます")
            for (s in listOf("ごちそうさまでした", "ごちそうさま", "ご馳走様でした", "ご馳走様", "ごちそう様でした")) put(s, "ご馳走様")
            for (s in listOf("お疲れ様でした", "お疲れ様です", "お疲れ様", "お疲れさまでした", "お疲れさまです", "おつかれさまでした")) put(s, "お疲れ様")
            for (s in listOf("ありがとうございます", "ありがとうございました", "有難うございます")) put(s, "ありがとうございます")
            put("おはようございます", "おはようございます")
            for (s in listOf("お願いします", "お願い致します", "お願いいたします")) put(s, "お願いします")
            for (s in listOf("よろしくお願いします", "宜しくお願いします", "よろしくお願いいたします", "よろしくお願い致します")) put(s, "よろしくお願いします")
            for (s in listOf("すみません", "すみませんでした", "すいません", "すいませんでした")) put(s, "すみません")
            for (s in listOf("ごめんなさい")) put(s, "ごめんなさい")
            for (s in listOf("おやすみなさい", "お休みなさい")) put(s, "お休みなさい")
            for (s in listOf("お帰りなさい", "おかえりなさい")) put(s, "お帰りなさい")
            put("いらっしゃいませ", "いらっしゃいませ")
            for (s in listOf("申し訳ありません", "申し訳ございません", "申し訳ない", "申し訳ありませんでした", "申し訳ございませんでした")) put(s, "申し訳ない")
            for (s in listOf("はじめまして", "初めまして")) put(s, "初めまして")
            put("どういたしまして", "どういたしまして"); put("もしかしたら", "もしかしたら"); put("もしかすると", "もしかすると")
            put("もしかして", "もしかして"); put("昔々", "昔々"); put("おめでとうございます", "おめでとうございます")
        }
        private val PHRASE_STARTS: Set<Char> = PHRASES.keys.mapTo(HashSet()) { it[0] }
        private val ALONE = setOf("いただきます", "頂きます", "昔々")

        /** 降っ (ふっ) with base 降る → ふる; 美味しく → おいしい. */
        fun lemmaReading(p: JaPart): String? {
            val reading = p.reading?.let(JaScript::hiragana) ?: return null
            var k = 0
            while (k < p.surface.length && k < p.base.length && p.surface[k] == p.base[k]) k++
            val surfaceRest = JaScript.hiragana(p.surface.substring(k))
            val baseRest = JaScript.hiragana(p.base.substring(k))
            if (!surfaceRest.all(JaScript::isKana) || !baseRest.all(JaScript::isKana) || !reading.endsWith(surfaceRest)) return null
            return reading.dropLast(surfaceRest.length) + baseRest
        }

        /**
         * Furigana over the kanji of [surface] only: 食べさせられた (たべさせられた) → た over 食;
         * 取り消す → と over 取, け over 消. Empty when there is no kanji or the reading does not fit.
         */
        fun furigana(surface: String, reading: String?, strict: Boolean = false): List<JaRuby> {
            if (reading == null || surface.none(JaScript::isKanji)) return emptyList()
            val runs = ArrayList<IntRange>()
            var i = 0
            while (i < surface.length) {
                val kanji = JaScript.isKanji(surface[i])
                var j = i + 1
                while (j < surface.length && JaScript.isKanji(surface[j]) == kanji) j++
                runs += i until j
                i = j
            }
            fun isKanjiRun(r: IntRange) = JaScript.isKanji(surface[r.first])
            val literal = runs.map { r -> JaScript.hiragana(surface.substring(r.first, r.last + 1)) }
            val matches = ArrayList<JaRuby>()
            val visited = HashSet<Pair<Int, Int>>()
            fun align(run: Int, at: Int): Boolean {
                if (run == runs.size) return at == reading.length
                if (!visited.add(run to at)) return false
                val range = runs[run]
                if (!isKanjiRun(range)) return reading.startsWith(literal[run], at) && align(run + 1, at + literal[run].length)
                for (end in at + 1..reading.length) {
                    val count = matches.size
                    matches += JaRuby(range.first, range.last + 1, reading.substring(at, end))
                    if (align(run + 1, end)) return true
                    matches.removeAt(count)
                }
                return false
            }
            if (runs.indices.all { isKanjiRun(runs[it]) || literal[it].all(JaScript::isKana) } && align(0, 0)) return matches
            if (strict) return emptyList()
            val first = surface.indexOfFirst(JaScript::isKanji)
            val last = surface.indexOfLast(JaScript::isKanji) + 1
            val before = JaScript.hiragana(surface.substring(0, first))
            val after = JaScript.hiragana(surface.substring(last))
            if (!reading.startsWith(before) || !reading.endsWith(after) || reading.length <= before.length + after.length) return emptyList()
            return listOf(JaRuby(first, last, reading.substring(before.length, reading.length - after.length)))
        }

        /** Accept only kana for a complete surface word, with its written okurigana in place. */
        internal fun checkedReading(surface: String, reading: String): String? {
            if (surface.length !in 1..100 || !surface.all(JaScript::isJapanese)) return null
            val kana = JaScript.hiragana(Normalizer.normalize(reading.trim(), Normalizer.Form.NFKC))
            return kana.takeIf { it.length in 1..100 && it.all(JaScript::isKana) && furigana(surface, it, strict = true).isNotEmpty() }
        }

        private val COPULA = mapOf(
            "だ" to "связка «есть» (だ)", "です" to "вежливая связка «есть» (です)",
            "だった" to "был, была, было (だった)", "でした" to "был, была, было — вежливо (でした)",
            "だろう" to "наверное, должно быть (だろう)", "でしょう" to "наверное, не так ли — вежливо (でしょう)",
            "な" to "na-прилагательное перед существительным (～な)", "で" to "связка: «является и…» (で)",
            "じゃない" to "не является (じゃない / ではない)", "じゃないです" to "не является — вежливо (じゃないです)",
            "じゃなかった" to "не был, не была (じゃなかった)", "じゃありません" to "не является — вежливо (じゃありません)",
            "じゃありませんでした" to "не был — вежливо (じゃありませんでした)"
        )

        private val ENDINGS = mapOf(
            "ます" to "вежливая форма (-ます)",
            "ない" to "отрицание (-ない)", "ぬ" to "отрицание (-ん / -ぬ)",
            "て" to "«и…», фраза продолжается; в конце фразы просьба (-て)", "で" to "«и…», фраза продолжается; в конце фразы просьба (-で)",
            "いる" to "действие длится или состояние (-ている)", "しまう" to "действие завершено, часто с сожалением (-てしまう)",
            "おく" to "сделать заранее (-ておく)", "みる" to "попробовать сделать (-てみる)",
            "くる" to "действие приближается или начинается (-てくる)", "いく" to "действие удаляется или продолжается (-ていく)",
            "ある" to "результат действия (-てある)", "せる" to "побудительный залог: заставить, позволить (-せる)",
            "させる" to "побудительный залог: заставить, позволить (-させる)", "れる" to "страдательный залог или возможность (-れる)",
            "られる" to "страдательный залог или возможность (-られる)", "たい" to "желание (-たい)",
            "う" to "намерение или предложение (-う)", "よう" to "намерение или предложение (-よう)",
            "ば" to "условие (-ば)", "です" to "вежливая связка (-です)", "そう" to "по виду; говорят, что (-そう)",
            "たり" to "перечисление действий: то…, то… (-たり)", "だり" to "перечисление действий: то…, то… (-だり)",
            "ながら" to "одновременно с другим действием (-ながら)",
            "てる" to "действие длится или состояние (-てる = -ている)", "でる" to "действие длится или состояние (-でる = -でいる)",
            "ちゃう" to "действие завершено, часто с сожалением (-ちゃう = -てしまう)", "じゃう" to "действие завершено, часто с сожалением (-じゃう = -でしまう)",
            "とく" to "сделать заранее (-とく = -ておく)", "どく" to "сделать заранее (-どく = -でおく)",
            "くれる" to "кто-то делает это для меня (-てくれる)", "もらう" to "мне делают это по просьбе (-てもらう)",
            "あげる" to "сделать для другого (-てあげる)", "やる" to "сделать для другого (-てやる)",
            "いただく" to "мне делают это, вежливо (-ていただく)", "頂く" to "мне делают это, вежливо (-ていただく)",
            "くださる" to "вежливая просьба: пожалуйста (-てください)", "下さる" to "вежливая просьба: пожалуйста (-てください)",
            "なさる" to "мягкий приказ (-なさい)", "すぎる" to "слишком (-すぎる)", "過ぎる" to "слишком (-すぎる)",
            "始める" to "начать делать (-はじめる)", "はじめる" to "начать делать (-はじめる)", "終わる" to "закончить делать (-おわる)", "おわる" to "закончить делать (-おわる)",
            "続ける" to "продолжать делать (-つづける)", "つづける" to "продолжать делать (-つづける)", "出す" to "внезапно начать (-だす)", "だす" to "внезапно начать (-だす)",
            "やすい" to "легко делать (-やすい)", "易い" to "легко делать (-やすい)", "にくい" to "трудно делать (-にくい)", "難い" to "трудно делать (-にくい)",
            "づらい" to "трудно, неудобно делать (-づらい)", "ほしい" to "хочу, чтобы это сделали (-てほしい)", "欲しい" to "хочу, чтобы это сделали (-てほしい)",
            "べし" to "следует сделать (-べき)", "まい" to "не будет, не стану (-まい)", "みたい" to "похоже, как будто (-みたい)",
            "合う" to "делать вместе, друг другу (-あう)", "切る" to "сделать полностью (-きる)", "きる" to "сделать полностью (-きる)",
            "らしい" to "похоже, что (-らしい)", "ちゃ" to "разговорное сокращение (-ちゃ = -ては)", "じゃ" to "разговорное сокращение (-じゃ = -では)"
        )

        /** What the endings of [word] mean, in order: «вежливая форма (-ます) · отрицание (-ん / -ぬ) · прошедшее время (-た)». */
        fun grammar(word: JaWord): String {
            if (word.core < word.parts.size && !(word.head.pos1 == "動詞" || word.head.pos1 == "形容詞")) {
                val ending = word.parts.drop(word.core).joinToString("") { it.surface }
                return COPULA[ending.replace("では", "じゃ")] ?: "связка ($ending)"
            }
            if (word.surface in PHRASES || word.parts.size < 2 || !(word.head.pos1 == "動詞" || word.head.pos1 == "形容詞")) return ""
            val all = word.parts.drop(1)
            // «Not doing — won't do» is one meaning: должен.
            val text = all.joinToString("") { it.surface }
            val must = MUST.find(text)
            if (must != null) {
                var at = 0
                val head = all.takeWhile { p -> (at < must.range.first).also { at += p.surface.length } }
                at = 0
                val tail = all.dropWhile { p -> (at <= must.range.last).also { at += p.surface.length } }
                val obligation = "обязательно, нужно: «нельзя не…» (-${must.value})"
                return (explain(head) + obligation + explain(tail)).distinct().joinToString(" · ")
            }
            return explain(all).distinct().joinToString(" · ")
        }

        /**
         * What the endings add to the meaning over the word: «не», «нужно», «хотеть». 来ない is glossed «приходить», and
         * the page would say the opposite of the text. Only what is certain; [next] is the text after the word.
         * «=нет» stands instead of the meaning (ありません).
         */
        fun meaningPrefix(word: JaWord, next: Char? = null): String? {
            if (word.kind != JaWord.Kind.WORD || word.parts.size < 2 || word.surface in PHRASES || JaGrammar.isKey(word.lemma) ||
                // 思いがけない is a word of its own, its «не» is in the dictionary meaning.
                word.lemma == word.surface || word.lemma.endsWith("ない") && word.lemma.length > 2) return null
            val inflected = word.head.pos1 == "動詞" || word.head.pos1 == "形容詞"
            val tail = word.parts.drop(if (inflected) 1 else word.core)
            if (tail.isEmpty()) return null
            val endings = tail.joinToString("") { it.surface }
            if (inflected && MUST.containsMatchIn(endings)) return "нужно"
            // 静かで|なければならない: ない itself is the word, the duty stands instead of «нет».
            if (word.head.base == "ない" && MUST.containsMatchIn(word.surface)) return "=нужно"
            if (inflected && BAN.containsMatchIn(endings)) return "нельзя"
            fun has(vararg base: String) = tail.any { it.base in base }
            val not = tail.count { it.pos1 != "動詞" && it.base in NOT }
            // いいじゃない agrees, 学生じゃないか asks: neither denies.
            // 帰っていい, 見ればいい, 会えてよかった: いい is an ending here.
            tail.indexOfFirst { it.pos1 == "形容詞" && it.base in setOf("いい", "よい", "良い") }.takeIf { it > 0 && not == 0 }?.let { at ->
                return when (tail[at - 1].surface) {
                    "て", "で" -> if (tail[at].surface.startsWith("よかっ") || tail[at].surface.startsWith("良かっ")) "хорошо, что" else "можно"
                    "ば" -> "надо"
                    else -> null
                }
            }
            // 行きませんか invites.
            val rhetorical = not == 1 && (next == 'か' || next == '？' || next == '?' || inflected && tail.any { it.surface == "じゃ" })
            if (rhetorical) return null
            val condition = tail.any { it.surface == "ば" || it.surface == "なら" && it.pos1 == "助動詞" }
            if (not == 1 && !condition && word.lemma in setOf("ある", "有る", "在る")) return "=нет"
            return listOfNotNull(
                if (condition) "если" else null,
                if (not == 1) "не" else null,
                if (!inflected) null else if (has("べし")) "следует" else if (has("たい")) "хотеть" else if (has("すぎる", "過ぎる")) "слишком"
                    else if (has("やすい", "易い")) "легко" else if (has("にくい", "難い", "づらい")) "трудно"
                    else if (tail.any { it.base == "みる" && it.pos1 == "動詞" }) "попробовать" else null
            ).takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

        private val NOT = setOf("ない", "無い", "ぬ", "ん", "ず")

        private val MUST = Regex("(?:なければ|なくては|なくちゃ|なくっちゃ|なきゃ|なけりゃ|ねば)(?:なら(?:ない|なかった|ぬ|ん|なく)|なりません|いけ(?:ない|ません|なかった|なく))|なくちゃ|なくっちゃ|なきゃ")
        private val BAN = Regex("(?:ちゃ|じゃ)(?:なら(?:ない|なかった|ぬ|ん)|なりません|いけ(?:ない|ません|なかった))")

        private fun explain(endings: List<JaPart>): List<String> =
            endings.mapIndexedNotNull { k, p ->
                val next = endings.getOrNull(k + 1)
                when {
                    // -て before いる, しまう…: the construction names it; でした after ませ is the polite past.
                    p.pos1 == "助詞" && next != null && (next.pos1 == "動詞" || next.base == "ほしい" || next.base == "欲しい") -> null
                    p.base == "です" && endings.take(k).any { it.base == "ます" } -> null
                    p.pos1 == "形容詞" && p.base in setOf("いい", "よい", "良い") -> when (endings.getOrNull(k - 1)?.surface) {
                        "て", "で" -> if (p.surface.endsWith("かっ")) "хорошо, что так вышло (-てよかった)" else "можно (-ていい)"
                        "ば" -> "стоит, надо сделать (-ばいい)"
                        else -> null
                    }
                    p.surface == "だろ" -> "наверное, должно быть (-だろう)"
                    p.surface == "でしょ" -> "наверное, не так ли — вежливо (-でしょう)"
                    p.base == "う" && endings.getOrNull(k - 1)?.surface.let { it == "だろ" || it == "でしょ" } -> null
                    // だ is the past only after ん and い: 飲んだ, 泳いだ.
                    p.base == "だ" && p.surface in setOf("だ", "な", "で", "だっ") && endings.getOrNull(k - 1)?.pos1 == "名詞" -> null
                    p.pos1 == "助動詞" && (p.base == "た" || p.base == "だ") ->
                        if (p.surface == "たり" || p.surface == "だり") ENDINGS["たり"]
                        else if (p.surface.startsWith("たら") || p.surface.startsWith("だら")) "условие (-たら)" else "прошедшее время (-た)"
                    p.pos1 == "助動詞" && p.base == "ん" -> ENDINGS["ぬ"]
                    else -> ENDINGS[p.base]
                }
            }
    }
}

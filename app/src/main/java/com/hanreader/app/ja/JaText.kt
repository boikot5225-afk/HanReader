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
data class JaPart(val surface: String, val reading: String?, val base: String, val pos1: String, val pos2: String, val conjugation: String)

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
    val core: Int = parts.size
) {
    enum class Kind { WORD, PUNCT, SPACE, OTHER }
    val head: JaPart get() = parts.first()
    val isName: Boolean get() = head.pos1 == "名詞" && head.pos2 == "固有名詞"
}

/**
 * [contains]: whether the dictionary has a word; [readsAs]: whether it has the word read so (九時 is くじ, not
 * the tokenizer's きゅうじ, so 九 + 時 stay apart rather than get a wrong reading).
 */
class JaText(private val tokenizer: Tokenizer, private val contains: (String) -> Boolean = { false },
             private val readsAs: (String, String) -> Boolean = { _, _ -> true }) {

    fun parts(text: String): List<Pair<Int, JaPart>> = tokenizer.tokenize(text).map { it.position to part(it) }

    private fun part(t: Token) = JaPart(t.surface, t.reading?.takeIf { it != "*" }, t.baseForm?.takeIf { it != "*" } ?: t.surface,
        t.partOfSpeechLevel1, t.partOfSpeechLevel2, t.conjugationForm ?: "*")

    /** Words covering [text] without gaps. */
    fun words(text: String): List<JaWord> {
        val raw = parts(text)
        val out = ArrayList<JaWord>()
        var at = 0
        var i = 0
        fun gap(until: Int) {
            if (until > at) out += plain(text, at, until)
            at = until
        }
        fun adjacent(k: Int) = raw[k].first == raw[k - 1].first + raw[k - 1].second.surface.length
        while (i < raw.size) {
            val (start, p) = raw[i]
            if (start < at) { i++; continue }
            gap(start)
            var j = i + 1
            if (canInflect(p)) {
                while (j < raw.size && j - i < 10 && adjacent(j) && isEnding(raw[j].second)) j++
            } else if (p.pos1 in OPENERS) {
                // A compound or a set phrase the dictionary has (私たち, 東京駅, 女の人, その時, 何も): one word.
                var k = minOf(raw.size, i + 4)
                while (k > i + 1) {
                    val run = raw.subList(i, k).map { it.second }
                    val joined = run.joinToString("") { it.surface }
                    if ((i + 1 until k).all(::adjacent) && (run.all(::nounish) || run.none { it.pos1 == "記号" } && closesPhrase(run.last())) &&
                        contains(joined) && (run.none { it.pos2 == "数" } || run.all { it.reading != null } &&
                            readsAs(joined, JaScript.hiragana(run.joinToString("") { it.reading!! })))) break
                    k--
                }
                j = maxOf(j, k)
            }
            val core = j - i
            if (raw[j - 1].second.pos1 == "名詞") j = copulaEnd(raw, j, ::adjacent)
            val parts = raw.subList(i, j).map { it.second }
            val end = start + parts.sumOf { it.surface.length }
            out += word(text.substring(start, end), start, parts, core)
            at = end
            i = j
        }
        gap(text.length)
        return out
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
        "助詞" -> p.pos2 == "接続助詞" && p.surface in setOf("て", "で", "ちゃ", "じゃ", "ば")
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
        fun readingOf(ps: List<JaPart>) = if (ps.all { it.reading != null }) JaScript.hiragana(ps.joinToString("") { it.reading!! }) else null
        val reading = readingOf(parts)
        val own = parts.take(core)
        val compound = core > 1 && !canInflect(head)
        val lemma = if (compound) own.joinToString("") { it.surface } else head.base
        val lemmaReading = if (compound) readingOf(own) else lemmaReading(head)
        return JaWord(start, start + surface.length, surface, parts, lemma, reading, lemmaReading, kindOf(surface, head.pos1), core)
    }

    companion object {
        private val OPENERS = setOf("名詞", "接頭詞", "連体詞", "副詞", "感動詞")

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
            "て" to "te-форма: связывает действия, просьба (-て)", "で" to "te-форма (-で)",
            "いる" to "действие длится или состояние (-ている)", "しまう" to "действие завершено, часто с сожалением (-てしまう)",
            "おく" to "сделать заранее (-ておく)", "みる" to "попробовать сделать (-てみる)",
            "くる" to "действие приближается или начинается (-てくる)", "いく" to "действие удаляется или продолжается (-ていく)",
            "ある" to "результат действия (-てある)", "せる" to "побудительный залог: заставить, позволить (-せる)",
            "させる" to "побудительный залог: заставить, позволить (-させる)", "れる" to "страдательный залог или возможность (-れる)",
            "られる" to "страдательный залог или возможность (-られる)", "たい" to "желание (-たい)",
            "う" to "намерение или предложение (-う)", "よう" to "намерение или предложение (-よう)",
            "ば" to "условие (-ば)", "です" to "вежливая связка (-です)", "そう" to "по виду; говорят, что (-そう)",
            "らしい" to "похоже, что (-らしい)", "ちゃ" to "разговорное сокращение (-ちゃ = -ては)", "じゃ" to "разговорное сокращение (-じゃ = -では)"
        )

        /** What the endings of [word] mean, in order: «вежливая форма (-ます) · отрицание (-ん / -ぬ) · прошедшее время (-た)». */
        fun grammar(word: JaWord): String {
            if (word.core < word.parts.size && !(word.head.pos1 == "動詞" || word.head.pos1 == "形容詞")) {
                val ending = word.parts.drop(word.core).joinToString("") { it.surface }
                return COPULA[ending.replace("では", "じゃ")] ?: "связка ($ending)"
            }
            if (word.parts.size < 2 || !(word.head.pos1 == "動詞" || word.head.pos1 == "形容詞")) return ""
            val endings = word.parts.drop(1)
            return endings.mapIndexedNotNull { k, p ->
                val next = endings.getOrNull(k + 1)
                when {
                    // -て before いる, しまう…: the construction names it; でした after ませ is the polite past.
                    p.pos1 == "助詞" && next != null && next.pos1 == "動詞" -> null
                    p.base == "です" && endings.take(k).any { it.base == "ます" } -> null
                    p.pos1 == "助動詞" && (p.base == "た" || p.base == "だ") ->
                        if (p.surface.startsWith("たら") || p.surface.startsWith("だら")) "условие (-たら)" else "прошедшее время (-た)"
                    p.pos1 == "助動詞" && p.base == "ん" -> ENDINGS["ぬ"]
                    else -> ENDINGS[p.base]
                }
            }.distinct().joinToString(" · ")
        }
    }
}

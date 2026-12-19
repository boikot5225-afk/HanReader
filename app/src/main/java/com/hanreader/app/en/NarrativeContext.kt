package com.hanreader.app.en

import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.reader.RToken
import com.hanreader.app.zh.TokenKind

private val numerals = mapOf(
    "one" to "один", "two" to "два", "three" to "три", "four" to "четыре", "five" to "пять",
    "six" to "шесть", "seven" to "семь", "eight" to "восемь", "nine" to "девять", "ten" to "десять",
    "eleven" to "одиннадцать", "twelve" to "двенадцать", "thirteen" to "тринадцать",
    "fourteen" to "четырнадцать", "fifteen" to "пятнадцать", "sixteen" to "шестнадцать",
    "seventeen" to "семнадцать", "eighteen" to "восемнадцать", "nineteen" to "девятнадцать",
    "twenty" to "двадцать", "thirty" to "тридцать", "forty" to "сорок", "fifty" to "пятьдесят",
    "sixty" to "шестьдесят", "seventy" to "семьдесят", "eighty" to "восемьдесят",
    "ninety" to "девяносто", "hundred" to "сто", "thousand" to "тысяча"
)
private val timeUnits = setOf("minutes", "hours", "seconds", "days", "weeks", "months", "years")
private val ordinals = Regex("""(?:ground|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|top|upper|lower|\d+(?:st|nd|rd|th))""")
private val objectsByTouch = setOf("stool", "chair", "switch", "wall", "knob", "handle", "rail", "key", "keys", "pocket", "gun", "pulse")
private val positionWords = setOf("a", "an", "the", "his", "her", "your", "my", "their", "our")
private val colors = setOf("red", "green", "blue", "pink", "brown", "yellow", "gray", "grey", "purple", "orange")
private val moneyVerbs = setOf("spend", "spent", "spending", "cost", "pay", "paid", "money", "cash", "owe", "owed", "lent", "gave")
internal val personalObjects = setOf("me", "you", "him", "her", "us", "them", "someone", "somebody", "anyone", "anybody")
private val passiveForms = setOf("am", "is", "are", "was", "were", "been", "wasn't", "weren't", "isn't", "aren't")
private val subjectPronouns = setOf("i", "you", "he", "she", "we", "they")
private val movementVerbs = setOf("go", "goes", "went", "come", "came", "stay", "stayed", "sit", "sat", "stand", "stood")
private val aircraft = setOf("down", "downed", "enemy", "fighter", "war", "flying", "flew", "pilots", "landed", "airport")

/** Resolve local senses only inside an unbroken sequence of words. Existing phrase heads may
 * be refined, but another expression's dependent words and stored offsets always stay intact. */
internal fun applyNarrativeContext(tokens: MutableList<RToken>, text: String) {
    for ((i, token) in tokens.withIndex()) {
        if (token.kind != TokenKind.HAN || token.contextMeaning != null || token.pinyin == IN_PHRASE) continue
        if (token.phraseLemma == "go jump in the lake") {
            tokens[i] = token.copy(contextMeaning = "иди к чёрту")
            continue
        }
        val word = EnForms.key(token.text)
        if (token.phraseLemma != null && token.phraseLemma !in setOf("feel for", "figure on", "draw a breath", "get fired")) continue
        fun at(n: Int): String? {
            val j = i + 2 * n
            val target = tokens.getOrNull(j) ?: return null
            if (target.kind != TokenKind.HAN && target.kind != TokenKind.OTHER) return null
            for (k in minOf(i, j) + 1 until maxOf(i, j) step 2) {
                val space = tokens[k]
                if (space.kind != TokenKind.SPACE || '\n' in space.text || '\r' in space.text) return null
            }
            return EnForms.key(target.text)
        }
        fun hint(value: String, key: String = token.pinyin) {
            tokens[i] = token.copy(pinyin = key, contextMeaning = value)
        }
        fun expression(words: Int, lemma: String, gloss: String) {
            val span = i until i + 2 * words step 2
            if (span.any { tokens[it].contextMeaning != null || tokens[it].phraseLemma?.let { name -> name != lemma } == true }) return
            for (j in span) tokens[j] = tokens[j].copy(
                pinyin = if (j == i) lemma else IN_PHRASE, phraseLemma = lemma,
                contextMeaning = if (j == i) gloss else null, defined = true)
        }
        when (word) {
            "convertible" -> {
                // A following vehicle noun keeps the adjective. A determiner and a
                // locative or temporal complement can instead close a noun phrase.
                if (at(1) in setOf("car", "cars", "sedan", "sedans", "coupe", "coupes"))
                    hint("с откидным верхом", "convertible/adj")
                else if (token.pinyin == "convertible/adj" && at(-1) in positionWords &&
                    at(1) in setOf("out", "where", "behind", "before", "after"))
                    hint("кабриолет", "convertible/noun")
            }
            "call", "calls", "called", "calling" -> if (token.pinyin == "call/verb" &&
                at(1) in personalObjects) {
                // Keep the recipient independent. Directional “up the stairs” and
                // summons “up to the stage” are not evidence of a telephone call.
                fun byPhone(n: Int) = at(n) == "on" && at(n + 1) == "the" &&
                    at(n + 2) in setOf("phone", "telephone")
                if (byPhone(2)) hint("позвонить")
                else if (at(2) == "up" && (byPhone(3) ||
                    (at(-1) !in setOf("army", "military", "teacher", "coach", "navy") &&
                        (at(3) == null || at(3) in setOf("and", "then", "late", "yesterday", "tomorrow", "tonight"))))) {
                    val particle = tokens[i + 4]
                    if (particle.phraseLemma == null && particle.contextMeaning == null) {
                        hint("позвонить")
                        tokens[i + 4] = particle.copy(contextMeaning = "часть call up")
                    }
                }
            }
            "told" -> {
                // "Told her to wait" and "was told to wait", but not "told it to her".
                val passive = at(-1) in passiveForms
                val recipient = at(1) in personalObjects ||
                    (at(1) != null && tokens[i + 2].text.firstOrNull()?.isUpperCase() == true)
                val start = if (passive) 1 else 2
                val infinitive = if (at(start) in setOf("not", "never")) start + 1 else start
                val instruction = (passive || recipient) && at(infinitive) == "to" &&
                    tokens[i + 2 * infinitive].pinyin == "to/particle"
                // Ellipsis in "go where I am told" requires a movement cue, unlike "I am told".
                val direction = passive && at(-2) in subjectPronouns && at(-3) == "where" &&
                    at(-4) in movementVerbs && at(1) == null
                if (instruction || direction) {
                    hint(if (at(-1) == "something") "подсказать" else "велеть", "tell/verb")
                }
            }
            "expect", "expects", "expected", "expecting" -> {
                // Restrict to a person at the end of the clause or an explicit arrival time.
                // "Expect him to ..." and "expect her call" have different complements.
                if (at(1) in personalObjects && (at(2) == null ||
                        (at(2) in setOf("here", "today", "tomorrow", "tonight", "soon", "now", "yesterday") && at(3) == null)))
                    hint("ждать", "expect/verb")
            }
            in numerals -> if (at(1)?.removeSuffix("'") in timeUnits) hint(numerals.getValue(word), "$word/num")
            "minutes'" -> if (at(-1) in numerals.keys) hint("минуты", "minute/noun")
            "plane", "planes" -> if ((-5..3).any { at(it) in aircraft } &&
                (-5..3).none { at(it) in setOf("geometry", "parallel", "coordinate", "inclined") })
                hint(if (word == "planes") "самолёты" else "самолёт", "plane/noun")
            "fired" -> if (at(-1) in setOf("get", "got", "getting", "gets") &&
                at(1) !in setOf("at", "on", "upon", "up", "into", "out", "through"))
                hint("быть уволенным", "fire/verb")
            "jar" -> if (at(-1) == "a" && at(-2) == "with" && at(1) != "of" &&
                (-6..-3).any { at(it) in setOf("down", "landed", "stopped", "shut", "closed", "hit", "fell") })
                hint("резкий толчок", "jar/noun")
            "feel", "feels", "feeling", "felt" -> if (at(1) == "for" &&
                (if (at(2) in positionWords) at(3) in objectsByTouch || at(4) in objectsByTouch else at(2) in objectsByTouch))
                expression(2, "feel for", "нащупать")
            "blast" -> if (at(-1) == "full" && at(-2) in setOf("going", "went", "go", "running", "playing", "at", "on"))
                hint("вовсю", "blast/noun")
            "figure", "figures", "figuring", "figured" -> if (at(1) == "on" && at(2) != null &&
                (word != "figure" && word != "figures" || token.pinyin == "figure/verb"))
                expression(2, "figure on", "рассчитывать на")
            "hunch" -> if (at(-1) in positionWords && at(-2) in setOf("play", "played", "follow", "followed", "have", "had", "on"))
                hint("чутьё, догадка", "hunch/noun")
            "head" -> if (at(-1) in positionWords && at(-2) in setOf("turn", "turned", "turning", "shook", "shake", "lifted", "raised", "lowered", "bent", "nodded"))
                hint("голова", "head/noun")
            "draw", "draws", "drew", "drawing", "drawn" -> if (at(1) == "a") {
                if (at(2) == "breath") expression(3, "draw a breath", "вдохнуть")
                else if (at(2) in setOf("long", "deep", "slow") && at(3) == "breath")
                    expression(4, "draw a ${at(2)} breath", if (at(2) == "slow") "медленно вдохнуть" else "глубоко вдохнуть")
            }
            "floor" -> if (at(-1)?.matches(ordinals) == true && at(-2) == "the" &&
                at(-3) in setOf("on", "to", "from", "at") && at(1) !in setOf("tile", "tiles", "board", "boards"))
                hint("этаж", "floor/noun")
            "shade" -> if (at(-1) in setOf("lighter", "darker", "paler", "deeper") || at(1) == "of" && at(2) in colors)
                hint("оттенок", "shade/noun")
            "bird" -> if (at(1) == "in" && at(2) in positionWords && (3..5).any { at(it) in setOf("suit", "coat", "uniform", "jacket") })
                hint("тип, парень (разг.)", "bird/noun")
            "joint" -> if (at(-1) in positionWords && at(-2) in setOf("in", "at", "into", "from") &&
                (-8..-3).any { at(it) in moneyVerbs } && at(1) !in setOf("venture", "account", "project", "fund", "operation"))
                hint("заведение (разг.)", "joint/noun")
            "rug" -> if (at(-1) in positionWords && at(-2) in setOf("threw", "throw", "spread", "pulled", "draped", "tucked") &&
                at(1) in setOf("over", "around") && at(2) in setOf("him", "her", "them", "me", "us", "myself", "himself", "herself"))
                hint("плед", "rug/noun")
            "bucks" -> if ((at(-1) in numerals.keys || at(-1)?.toIntOrNull() != null) &&
                ((-5..-2).any { at(it) in moneyVerbs } || at(1) in setOf("each", "for", "per") ||
                    token.end < text.length && text[token.end] in ",.!?" && at(-2) == null) &&
                (-5..4).none { at(it) in setOf("deer", "antlers", "hunt", "hunted", "shot", "herd") })
                hint("долларов (разг.)", "buck/noun")
        }
    }
}

package com.hanreader.app.ja

import com.hanreader.app.reader.RToken
import com.hanreader.app.zh.TokenKind

/**
 * What the -て of a verb or an adjective does in this very sentence: 手がふるえて、火がつきません «руки дрожат, и поэтому…», 待って。 «подожди».
 * «Поэтому» only where the first half is no deliberate act (ふるえて, 寒くて, できなくて); else both readings are named.
 */
object JaTe {
    /** What happens to one rather than what one does: the next half tells what came of it. */
    private val HAPPENS = setOf("震える", "ふるえる", "疲れる", "つかれる", "驚く", "おどろく", "困る", "こまる", "濡れる", "ぬれる", "壊れる", "こわれる",
        "倒れる", "たおれる", "遅れる", "おくれる", "怖がる", "慌てる", "あわてる", "緊張する", "心配する", "安心する", "びっくりする", "痛む", "死ぬ",
        "分かる", "わかる", "できる", "出来る", "見える", "みえる", "聞こえる", "きこえる", "足りる", "たりる", "眠る", "切れる", "滑る", "迷う",
        "酔う", "降る", "ふる", "止まる", "とまる", "消える", "きえる", "失敗する", "負ける", "感動する")

    /** 持って行く, 走って来る: carrying or moving, one way together. */
    private val WAY = setOf("持つ", "もつ", "連れる", "つれる", "走る", "はしる", "歩く", "あるく", "飛ぶ", "とぶ", "乗る", "のる", "運ぶ", "はこぶ", "急ぐ", "いそぐ", "泳ぐ", "およぐ", "付く", "つく", "登る", "のぼる")

    private fun ends(t: RToken) = t.kind != TokenKind.HAN && t.text.any { it in "。．！？!?」』）)…\n" }

    /** Null when [tokens]\[i] does not end in -て, or when the word after it is a part of the verb and says what they mean together. */
    fun note(engine: JaEngine, tokens: List<RToken>, i: Int): String? {
        val t = tokens.getOrNull(i)?.takeIf { it.kind == TokenKind.HAN } ?: return null
        val w = engine.wordOf(t.text)
        val last = w.parts.lastOrNull() ?: return null
        if (w.parts.size < 2 || last.pos2 != "接続助詞" || last.surface != "て" && last.surface != "で" || JaGrammar.isKey(t.pinyin)) return null
        val adjective = w.head.pos1 == "形容詞"
        if (!adjective && w.head.pos1 != "動詞") return null
        val mark = "-${last.surface}"
        val before = w.parts[w.parts.size - 2]
        val not = before.base == "ない" && before.pos1 != "動詞" && w.parts.size > 2

        var k = i + 1
        while (k < tokens.size && tokens[k].kind == TokenKind.SPACE && '\n' !in tokens[k].text) k++
        val next = tokens.getOrNull(k)
        if (next == null || ends(next)) return when {
            adjective || not && last.surface == "て" -> "$mark в конце: причина названа, а вывод оставлен собеседнику."
            not -> "$mark в конце фразы: просьба «не делай этого»."
            else -> "$mark в конце фразы: просьба «сделай». Иногда мысль просто не договорена."
        }
        if (next.kind == TokenKind.HAN) {
            if (JaGrammar.isKey(next.pinyin)) return "$mark здесь часть конструкции: смысл дают оба слова вместе, нажми на ${next.text}."
            when (next.text) {
                "から" -> return "$mark + から: «после того как». Время смотри у последнего глагола."
                "も" -> return "$mark + も: «даже если», «хотя»."
                "は" -> return "$mark + は: «если» или «когда так делаешь», дальше обычно «не»."
            }
            if (t.pinyin in WAY) when (next.pinyin) {
                "行く", "いく" -> return "$mark + ${next.pinyin}: одно движение туда, «${if (t.pinyin in setOf("持つ", "もつ", "運ぶ", "はこぶ")) "унести с собой" else if (t.pinyin in setOf("連れる", "つれる")) "взять с собой" else "отправиться так"}»."
                "来る", "くる" -> return "$mark + ${next.pinyin}: одно движение сюда, «${if (t.pinyin in setOf("持つ", "もつ", "運ぶ", "はこぶ")) "принести с собой" else if (t.pinyin in setOf("連れる", "つれる")) "привести с собой" else "прибыть так"}»."
            }
        }

        // The predicate that closes the sentence carries the time and the «не» for both halves.
        var end = k
        while (end < tokens.size && !ends(tokens[end])) end++
        // Named only when it surely closes the sentence: 置きました, 眠れなかった。, 行く; not 始めて or a word far before the end.
        val closing = (end - 1 downTo k).filter { tokens[it].kind == TokenKind.HAN }.take(3).firstOrNull { j ->
            val p = engine.wordOf(tokens[j].text).parts
            !JaGrammar.isKey(tokens[j].pinyin) && p.isNotEmpty() && p[0].pos1.let { it == "動詞" || it == "形容詞" } &&
                p.last().let { it.pos1 == "助動詞" || (it.pos1 == "動詞" || it.pos1 == "形容詞") && it.surface == it.base }
        }?.let { tokens[it].text }
        val time = if (closing == null) "Время смотри в конце фразы." else "Время смотри в конце фразы: $closing."
        val meaning = when {
            not && last.surface == "で" -> "«не сделав этого…», «без этого…»."
            // 高くて強い is «высокий и сильный», 寒くて眠れない «холодно, и поэтому».
            adjective -> "«…, и…», часто «и поэтому…». Фраза не закончена, дальше ещё одно свойство или то, что вышло."
            not || t.pinyin in HAPPENS -> "«…, и поэтому…». Фраза не закончена, дальше то, что из этого вышло."
            else -> "«…, и…». Фраза не закончена: дальше следующее действие, иногда следствие («поэтому»)."
        }
        return "$mark: $meaning $time"
    }
}

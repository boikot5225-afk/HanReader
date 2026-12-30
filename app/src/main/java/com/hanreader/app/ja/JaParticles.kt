package com.hanreader.app.ja

import com.hanreader.app.reader.RToken
import com.hanreader.app.zh.TokenKind

/**
 * Why a particle stands here, in one sentence, for a tap on it. Says what the neighbouring words prove;
 * where they do not, lists the possible roles instead of guessing.
 */
object JaParticles {
    private val MOTION = setOf("行く", "来る", "帰る", "入る", "着く", "戻る", "向かう", "出かける", "乗る", "登る", "上がる", "いく", "くる", "かえる")
    private val BEING = setOf("ある", "いる", "居る", "住む", "座る", "立つ", "残る", "泊まる")
    private val THROUGH = setOf("歩く", "通る", "渡る", "出る", "飛ぶ", "走る", "過ぎる", "曲がる", "降りる", "登る", "離れる", "散歩する")
    private val SPEECH = setOf("言う", "いう", "思う", "おもう", "聞く", "考える", "書く", "答える", "呼ぶ", "話す", "叫ぶ", "信じる", "感じる", "尋ねる", "伝える", "読む")
    private val TIME = Regex("(?:時|分|日|月|年|朝|夜|晩|昼|週|曜日|春|夏|秋|冬|時間|頃|ころ)$")

    fun note(engine: JaEngine, tokens: List<RToken>, i: Int): String? {
        val t = tokens.getOrNull(i) ?: return null
        val before = tokens.getOrNull(i - 1)?.takeIf { it.kind == TokenKind.HAN && it.end == t.start }
        // 海へ 行った: a book for children has a space after the particle.
        val after = tokens.getOrNull(i + 1)?.let { if (it.kind == TokenKind.SPACE && '\n' !in it.text) tokens.getOrNull(i + 2) else it }
            ?.takeIf { it.kind == TokenKind.HAN }
        val last = before?.let { engine.wordOf(it.text).parts.last() }
        // 食べ|た, 高い, だ: a finished phrase; a noun or another particle is not one.
        val phrase = last != null && last.pos1 in setOf("動詞", "形容詞", "助動詞")
        val linked = last != null && last.pos1 == "助詞" && (last.surface == "て" || last.surface == "で") && engine.wordOf(before.text).parts.size > 1
        val next = after?.pinyin.orEmpty()
        return when (t.text) {
            "は" -> "Тема: о чём идёт речь, «что касается…». Главное — то, что сказано дальше."
            "が" -> if (phrase) "Соединяет две фразы: «но», «а»." else if (last == null) null
                else "Кто или что: подлежащее. В отличие от は, выделяет именно это слово или вводит новое."
            "を" -> if (next in THROUGH) "Место, по которому движутся или которое покидают." else "На что направлено действие: кого, что."
            "に" -> when {
                next in setOf("なる", "成る") -> "Кем или каким становится."
                next in MOTION -> "Куда."
                next in BEING -> "Где находится."
                before != null && TIME.containsMatchIn(before.text) -> "Когда."
                else -> "Куда, где, когда или кому: решает глагол, к которому относится слово."
            }
            "で" -> "Где происходит действие, чем или на чём, из-за чего. Где что-то просто находится, стоит に."
            "へ" -> "Куда: направление. Читается え."
            "と" -> when {
                next in SPEECH -> "Перед と — то, что сказано или подумано: «что…»."
                phrase -> "После фразы — «если, когда» или пересказ чужих слов."
                before != null -> "«И» между предметами или «вместе с»."
                else -> null
            }
            "の" -> when {
                phrase -> "Превращает фразу перед собой в «то, что…». В конце предложения — вопрос или пояснение."
                after != null && before != null -> "Связывает два слова: чьё, какое, из чего. Главное слово — после の."
                else -> null
            }
            "も" -> if (linked) "После -て: «даже если», «хотя»." else "«Тоже», «и». С отрицанием — «ни»."
            "か" -> if (after != null && !phrase) "«Или» между словами; в конце фразы — вопрос." else "Вопрос или сомнение: «ли»."
            "から" -> when {
                linked -> "После -て: «после того как»."
                phrase -> "Причина: «потому что», стоит после неё."
                before != null -> "Откуда или с какого времени: «от, из, с»."
                else -> null
            }
            "や" -> "«И» в неполном перечислении: есть и другие."
            "し" -> if (phrase) "Перечисляет доводы: «да и», «к тому же»." else null
            "って" -> "Разговорное: «что…» при пересказе или «что касается»."
            "ね" -> "Ждёт согласия: «правда?», «да?»."
            "よ" -> "Сообщает новое или настаивает: «знай»."
            "な" -> if (phrase) "В конце фразы: запрет после словарной формы глагола или мысль вслух." else null
            "ぞ", "ぜ", "さ", "わ" -> "Усиливает сказанное, разговорное."
            "のだ", "のです", "んだ", "んです", "なのだ", "なんだ", "なのです", "なんです" -> "Пояснение: «дело в том, что…»."
            else -> null
        }
    }
}

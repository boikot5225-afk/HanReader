package com.hanreader.app.writing

import com.hanreader.app.WordCard
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.Normalizer

/** In Japanese the okurigana supplied by the trainer do not count as handwriting targets. */
internal fun WordCard.recognitionOnly(script: WritingScript, profiles: Map<String, HanziProfile>): Boolean {
    val written = script.wordAnswer(word)
    val signs = written?.first ?: word.studySigns()
    return signs.isNotEmpty() && signs.indices.all { it in written?.second.orEmpty() || profiles[signs[it]]?.goal == HanziGoal.Recognize }
}

/** Filter the text actually presented, including a translation, a gloss or another occurrence
 * outside a cloze. The full example and the text sent to the speaker stay unchanged. */
internal fun HanziDrill.hideAnswers(text: String): String {
    val targets = if (answer.isEmpty()) card?.word?.studySigns().orEmpty() else required.map { answer[it] }
    return targets.distinct().fold(text) { clue, sign -> if (sign.isEmpty()) clue else clue.replace(sign, "□") }
}

internal fun HanziDrill.maskedWordClue(word: WordCard, includeReading: Boolean): String {
    val cue = listOf(word.word, word.reading.takeIf { includeReading }.orEmpty(), word.translation)
        .filter(String::isNotBlank).joinToString(" · ")
    val repeated = word.word.indexOf(subject) != word.word.lastIndexOf(subject)
    return hideAnswers(cue) + if (repeated) "\nОдин знак для всех пропусков" else ""
}

/** A different card id, spacing or punctuation is not a different sentence. Neither the title
 * nor any text from the book goes into the writing profile. */
internal fun String.writingContextId(): String {
    val key = Normalizer.normalize(this, Normalizer.Form.NFKC).replace(nonLetters, "").lowercase()
    val bytes = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
    return java.lang.Long.toHexString(ByteBuffer.wrap(bytes).long).padStart(16, '0')
}

private val nonLetters = Regex("[^\\p{L}\\p{N}]+")

internal fun HanziPracticeHistory.rememberContext(task: HanziDrill): HanziPracticeHistory {
    val text = when {
        task.sentence != null -> task.sentence.sentence
        task.type == HanziDrillType.ContextAudio || task.type == HanziDrillType.SentenceAudio -> task.audio
        task.card != null && (task.wordLevel == WordLevel.Context || task.wordLevel == null) -> task.card.example
        else -> null
    }?.takeIf { it.isNotBlank() } ?: return this
    // A card example may contain several sentences. A later drill may extract just one.
    val ids = HanziSentenceExamples.SENTENCES.findAll(text).map { it.value }
        .filter { line -> task.answer.any { it.isNotBlank() && it in line } }
        .map { it.writingContextId() }.distinct().take(5).toList()
    return if (ids.isEmpty()) this else copy(recentContexts = (ids + recentContexts).distinct().take(5))
}

/** Short stand-alone examples for the meaning drill, even before the reader has saved a book.
 * Keep these separate from book-based transfer checks. */
private val meaningExamples = mapOf(
    "晴" to listOf("雨停了，天晴了。" to "Дождь закончился, прояснилось.", "明天是晴天。" to "Завтра будет солнечно."),
    "情" to listOf("他今天心情很好。" to "У него сегодня отличное настроение.", "他们的友情很深。" to "Их связывает крепкая дружба."),
    "请" to listOf("请再说一遍。" to "Пожалуйста, скажите ещё раз.", "我想请你喝茶。" to "Я хочу пригласить тебя на чай."),
    "請" to listOf("請再說一遍。" to "Пожалуйста, скажите ещё раз.", "我想請你喝茶。" to "Я хочу пригласить тебя на чай."),
    "清" to listOf("现在我听清楚了。" to "Теперь я хорошо расслышал.", "河水很清。" to "Вода в реке прозрачная."),
    "青" to listOf("他喜欢青色。" to "Ему нравится сине-зелёный цвет."),
    "轻" to listOf("这个包很轻。" to "Эта сумка очень лёгкая."),
    "睛" to listOf("他的眼睛很大。" to "У него большие глаза.", "她睁开了眼睛。" to "Она открыла глаза."),
    "精" to listOf("这幅画很精美。" to "Это изящная картина."),
    "猜" to listOf("你能猜到答案吗？" to "Можешь угадать ответ?", "别乱猜了。" to "Хватит гадать наугад."),
    "在" to listOf("我在图书馆看书。" to "Я читаю в библиотеке."),
    "再" to listOf("他明天再来。" to "Он придёт завтра ещё раз."),
    "带" to listOf("请带上护照。" to "Возьмите с собой паспорт."),
    "戴" to listOf("她戴上了帽子。" to "Она надела шляпу."),
    "右" to listOf("过了桥往右拐。" to "За мостом поверни направо."),
    "又" to listOf("他昨天来过，今天又来了。" to "Он приходил вчера и сегодня снова пришёл."),
)

// Same syllable AND tone in these examples. A shared graphic part alone is insufficient.
internal val meaningContrasts = listOf("晴情", "清青轻", "睛精", "在再", "带戴", "右又")

internal fun defaultMeaningExercises(sign: String): List<HanziSentenceExercise> =
    meaningExamples[sign].orEmpty().map { (text, meaning) ->
        val offset = text.indexOf(sign)
        HanziSentenceExercise(text, offset until offset + sign.length, meaning, source = null)
    }

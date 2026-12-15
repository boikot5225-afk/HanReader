package com.hanreader.app

import androidx.room.withTransaction
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.reader.ZhEngine

internal data class SenseItem(val card: WordCard, val context: CardExample) {
    val sentence get() = context.example
}

internal fun senseItems(cards: List<WordCard>, examples: List<CardExample>): List<SenseItem> {
    val byCard = examples.groupBy { it.cardId }
    return cards.flatMap { card ->
        byCard[card.id].orEmpty().ifEmpty {
            listOf(CardExample(cardId = card.id, example = card.example, exampleTranslation = card.exampleTranslation))
        }.map { SenseItem(card, it) }
    }.filter { it.sentence.isNotBlank() && it.sentence.trim() != it.card.word }
}

internal fun ZhEngine.contextSense(word: String, sentence: String): String? {
    if (sentence.isBlank() || sentence.length > 4000) return null
    val target = searchForm(word)
    return chapter(listOf(sentence), TextOptions())(sentence).tokens.singleOrNull { it.text == target }
        ?.contextMeaning?.takeIf { it.isNotBlank() }
}

internal class SenseConflict(message: String) : Exception(message)

/** One sense per card. An in-place correction keeps the review schedule and every answer.
 * Splitting an example leaves the original progress with the original sense. */
internal suspend fun LexiconDatabase.applySense(item: SenseItem, meaning: String, expectedSplit: Boolean? = null) = withTransaction {
    val dao = cardDao()
    val card = dao.getById(item.card.id)
    val text = meaning.trim()
    val example = item.context
    if (card == null || card.language != item.card.language || card.word != item.card.word ||
        card.translation != item.card.translation || card.reading != item.card.reading ||
        example.cardId != card.id || text.isBlank() || text == card.translation || text.length > 240)
        throw SenseConflict("Карточка изменилась. Проверь её ещё раз.")
    val rows = dao.examplesFor(card.id)
    if ((expectedSplit != null && expectedSplit != (rows.size > 1)) ||
        item !in senseItems(listOf(item.card), rows) || (rows.isEmpty() && card.example != item.sentence))
        throw SenseConflict("Пример изменился. Проверь его ещё раз.")
    val otherId = dao.findCardId(card.language, card.word, text)
    if (rows.size <= 1) {
        if (otherId != null) throw SenseConflict("Такое значение уже есть. Выбери более точный перевод, чтобы сохранить обе истории.")
        dao.updateCardText(card.id, card.word, card.reading, text)
    } else {
        val target = otherId ?: dao.insertOne(WordCard(language = card.language, word = card.word,
            reading = card.reading, translation = text, example = item.sentence, exampleTranslation = example.exampleTranslation))
        check(target > 0)
        if (otherId != null && dao.examplesFor(otherId).isEmpty()) {
            val old = checkNotNull(dao.getById(otherId))
            if (old.example.isNotBlank()) dao.insertExample(CardExample(cardId = otherId,
                example = old.example, exampleTranslation = old.exampleTranslation))
        }
        dao.insertExample(example.copy(id = 0, cardId = target))
        dao.deleteExampleRow(example.id)
        val remaining = rows.filterNot { it.id == example.id }
        if (remaining.none { it.example == item.sentence }) dao.moveSources(card.id, target, item.sentence)
        if (card.example == item.sentence) dao.update(card.copy(example = remaining.first().example,
            exampleTranslation = remaining.first().exampleTranslation))
    }
}

package com.hanreader.app.reader

import com.hanreader.app.lang.*
import org.junit.Assert.assertEquals
import org.junit.Test

class DailyVocabularyTest {
    @Test fun everyLanguageKeepsTheDictionaryChoiceEvenIfTheDictionaryChanges() {
        val cases = listOf(
            Languages.CHINESE to LookupCard("还", "huán", "вернуть"),
            Languages.JAPANESE to LookupCard("一日", "ついたち", "первое число"),
            Languages.ENGLISH to LookupCard("charge", "tʃɑːdʒ", "плата"),
            Languages.SPANISH to LookupCard("banco", "сущ.", "скамейка")
        )
        for ((language, card) in cases) {
            val engine = object : LanguageModule {
                override val info = language
                override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText =
                    error("No new analysis for an existing snapshot")
                override fun glossShort(word: String, reading: String?) = error("No dictionary fallback")
                override fun cardTranslation(word: String, reading: String?) = error("No dictionary fallback")
            }
            val position = WordEncounter("w", "f", language.tag, card.word, card.word, 8000,
                8000 + card.word.length, 100, 1, lookupWord = card.word, lookupReading = card.reading,
                lookupMeaning = card.meaning)
            val row = RecentExample(position, 42L, "Test", 5, "Chapter", 8000, card.word)
            val draft = draftCard(row, engine, "общее значение")
            assertEquals(card.word, draft.word)
            assertEquals(card.reading, draft.reading)
            assertEquals(card.meaning, draft.translation)
            assertEquals(card.word, draft.sentence)
        }
    }
}

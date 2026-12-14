package com.hanreader.app.writing

import com.hanreader.app.CardExample
import com.hanreader.app.WordCard
import com.hanreader.app.WordSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HanziSentenceExerciseTest {
    @Test fun bookExamplesTakePriorityAndKeepTheirSourceWhenASentenceIsDuplicated() {
        val first = "彼は学校に通う。"
        val fromBook = "おはよう。$first"
        val second = "その学校は近い。"
        val card = WordCard(id = 1, language = "ja", word = "学校", reading = "がっこう", translation = "школа",
            example = "私の学校は遠い。", exampleTranslation = "Моя школа далеко.")
        val examples = HanziSentenceExamples(
            listOf(CardExample(cardId = 1, example = first, exampleTranslation = "Он ходит в школу."),
                CardExample(cardId = 1, example = fromBook, exampleTranslation = "Доброе утро. Он ходит в школу."),
                CardExample(cardId = 1, example = second, exampleTranslation = "Та школа близко.")),
            listOf(WordSource(cardId = 1, bookId = 2, bookTitle = "Первая книга", chapterIndex = 0,
                chapterTitle = "", sentence = fromBook),
                WordSource(cardId = 1, bookId = 3, bookTitle = "Вторая книга", chapterIndex = 0,
                    chapterTitle = "", sentence = second)),
        )

        val exercise = requireNotNull(examples.exercise("学", card))
        assertEquals("彼は□校に通う。", exercise.masked)
        assertEquals("Первая книга", exercise.bookTitle)
        assertEquals("школа", exercise.meaning)

        val next = requireNotNull(examples.exercise("学", card.copy(writingSuccessfulReviews = 1)))
        assertEquals("その□校は近い。", next.masked)
        assertEquals("Вторая книга", next.bookTitle)
        assertEquals("Та школа близко.", next.meaning)
    }

    @Test fun usesOldCardExamplesAndRejectsPromptsThatCannotHideASingleSign() {
        val card = WordCard(language = "zh", word = "清楚", reading = "qīngchu", translation = "ясно",
            example = "他说得很清楚。", exampleTranslation = "清楚 — ясно")
        val examples = HanziSentenceExamples()
        val exercise = requireNotNull(examples.exercise("清", card))
        assertEquals("他说得很□楚。", exercise.masked)
        assertEquals("清", exercise.sentence.substring(exercise.gap))
        assertEquals("ясно", exercise.meaning)
        assertNull(exercise.bookTitle)

        for (example in listOf("清。", "我很清醒。", "你说清楚，我听清楚了。", "Example: 清楚。", "他说□很清楚。")) {
            assertNull(example, examples.exercise("清", card.copy(example = example)))
        }
        assertNull(examples.exercise("清楚", card))
        assertNull(examples.exercise("清", card.copy(language = "en")))
    }
}

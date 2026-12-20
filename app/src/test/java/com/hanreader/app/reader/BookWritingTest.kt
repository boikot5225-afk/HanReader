package com.hanreader.app.reader

import com.hanreader.app.BookEntity
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.writing.HanziGoal
import com.hanreader.app.writing.HanziProfile
import com.hanreader.app.writing.HanziSentenceExamples
import com.hanreader.app.zh.ZhSegmenterTest
import org.junit.Assert.*
import org.junit.Test

internal class WritingFixture {
    val engine = ZhEngine(ZhSegmenterTest.dict, 0)
    val book = BookEntity(1, "Пример", "", "test.epub", 3, chapterIndex = 1)
    fun chapter(text: String, index: Int = 1): ChapterContent {
        val tokens = engine.chapter(listOf(text), TextOptions())(text).tokens
        return ChapterContent(index, "Урок", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
    }

    fun request(text: String, from: Int = 0, end: Int = text.length, history: Boolean = false,
        ignored: Set<String> = emptySet(), meanings: Map<String, String> = emptyMap()) =
        BookWritingRequest(book, chapter(text), listOf(WikiVisibleSpan(0, from, end)), engine, meanings,
            emptyList(), ignored, setOf("喜欢"), emptySet(), history)

    fun batch(text: String, index: Int = 0, bookId: Long = book.id,
        visible: List<WikiVisibleSpan> = listOf(WikiVisibleSpan(0, 0, text.length))) =
        WordHistory.batch(EncounterSource("book:$bookId", book.title, bookId), chapter(text, index), visible, engine, 100)
}

class BookWritingTest {
    private val fixture = WritingFixture()

    @Test fun onlyCompleteWordsOnThePageAndSeveralDifferentMaskedExamples() {
        val visible = "我喜欢看书。他喜欢看书。"
        val input = "北京。$visible" + "银行。"
        val start = input.indexOf(visible)
        val page = fixture.request(input, from = start, end = start + visible.length,
            meanings = mapOf("喜欢" to "нравиться")).choices(null, emptyMap(), 100) { true }.page
        val like = page.cards.first()
        assertEquals("喜欢", like.word)
        assertEquals("нравиться", like.translation)
        assertTrue(page.cards.all { it.id < 0 && it.successfulReviews == 0 && it.writingSuccessfulReviews == 0 })
        assertEquals(page.cards.size, page.cards.map { it.id }.distinct().size)
        assertTrue(page.examples.none { "北京" in it.example || "银行" in it.example })
        val prompts = HanziSentenceExamples(page.examples).candidates("喜", like, shortOnly = true).map { it.masked }
        assertEquals(setOf("我□欢看书。", "他□欢看书。"), prompts.toSet())
        val partial = fixture.request("我喜欢看书", end = 2).choices(null, emptyMap(), 100) { true }
        assertTrue(partial.page.cards.none { "喜" in it.word })
    }

    @Test fun scopeRespectsBookLanguagePositionAndDisabledHistory() {
        val old = fixture.batch("我喜欢看书。")
        val current = fixture.request("他喜欢看书。", history = true)
        val choices = current.choices(old, emptyMap(), 100) { true }
        val recent = requireNotNull(choices.recent)
        val sameWord = recent.cards.single { it.word == "喜欢" }
        val examples = recent.examples.filter { it.cardId == sameWord.id }.map { it.example }
        assertEquals(2, examples.size)
        assertTrue(examples.any { it.startsWith("我") } && examples.any { it.startsWith("他") })
        assertNull(fixture.request("他喜欢看书。").choices(old, emptyMap(), 100) { true }.recent)
        for (other in listOf(fixture.batch("我喜欢看书。", bookId = 2),
                fixture.batch("我喜欢看书。", index = 2),
                old.copy(words = old.words.map { it.copy(language = "ja-JP") }))) {
            assertNull(current.choices(other, emptyMap(), 100) { true }.recent)
        }
    }

    @Test fun unseenPassageBetweenTwoObservedRunsNeverEntersTheLesson() {
        val first = "我喜欢看书。"
        val text = first + "银行。" + "他喜欢看书。"
        val batch = fixture.batch(text, visible = listOf(WikiVisibleSpan(0, 0, first.length),
            WikiVisibleSpan(0, text.indexOf("他"), text.length)))
        val choices = fixture.request("。", history = true).choices(batch, emptyMap(), 100) { true }
        val recent = requireNotNull(choices.recent)
        assertTrue(recent.cards.isNotEmpty())
        assertTrue(recent.examples.none { "银行" in it.example })
    }

    @Test fun neverTestsIgnoredMissingModelsOrRecognitionOnlyWords() {
        val request = fixture.request("我喜欢看书。", ignored = setOf("看书"))
        assertTrue(request.choices(null, emptyMap(), 100) { true }.page.cards.none { it.word == "看书" })
        val goals = listOf("我", "喜", "欢").associateWith { HanziProfile(goal = HanziGoal.Recognize) }
        assertTrue(request.choices(null, goals, 100) { true }.page.cards.isEmpty())
        assertTrue(request.choices(null, emptyMap(), 100) { false }.page.cards.isEmpty())
    }

    @Test fun occurrenceSpecificGlossDoesNotSpreadToAnotherMeaning() {
        val choices = fixture.request("我喜欢看书。他喜欢看书。", meanings = mapOf(
            ContextMeanings.here(1, 1, 0, 1) to "контекст А", "喜欢" to "контекст Б"
        )).choices(null, emptyMap(), 100) { true }
        val card = choices.page.cards.single { it.word == "喜欢" }
        assertEquals("контекст А", card.translation)
        assertEquals("我喜欢看书。", choices.page.examples.single { it.cardId == card.id }.example)
    }
}

package com.hanreader.app.reader

import com.hanreader.app.BookEntity
import com.hanreader.app.BookWord
import com.hanreader.app.epub.BookSource
import com.hanreader.app.epub.EpubBlock
import com.hanreader.app.epub.EpubChapter
import com.hanreader.app.epub.TocEntry
import org.junit.Assert.*
import org.junit.Test

class BookChoiceTest {
    private fun book(id: Long, author: String) = BookEntity(
        id = id, title = "Book $id", author = author, fileName = "title-$id.txt",
        chapterCount = 3, chapterIndex = 1, blockIndex = 2, charOffset = 5, addedAt = id
    )
    private val shelf = listOf(book(1, "Река"), book(2, "Лес"), book(3, " лес "), book(4, ""))

    @Test fun interestAndAuthorAreExplicitAndReversible() {
        val prefs = mapOf(3L to BookPreference(interested = true))
        val picks = bookPicks(shelf, prefs, emptyMap(), ReadingGoal.INTEREST)
        assertEquals(listOf(3L, 2L, 1L, 4L), picks.map { it.book.id })
        assertTrue(picks[1].familiarAuthor)
        assertFalse(picks[0].familiarAuthor)
        assertFalse(picks[3].familiarAuthor)
        assertEquals(setOf(2L, 3L), bookPicks(shelf, prefs, emptyMap(), ReadingGoal.AUTHOR, "ЛЕС")
            .map { it.book.id }.toSet())
        assertEquals(shelf, bookPicks(shelf, emptyMap(), emptyMap(), ReadingGoal.INTEREST).map { it.book })
    }

    @Test fun shortlistIsDiverseAndCanExcludeTheCurrentBook() {
        val prefs = mapOf(3L to BookPreference(interested = true))
        val fits = mapOf(2L to ReadingFit(99), 1L to ReadingFit(75))
        val picks = bookPicks(shelf, prefs, fits, ReadingGoal.SHORTLIST)
        assertEquals(listOf(3L, 2L, 1L), picks.map { it.book.id })
        assertEquals(listOf(2L, 1L, 4L), bookPicks(shelf.filterNot { it.id == 3L }, prefs, fits, ReadingGoal.SHORTLIST)
            .map { it.book.id })
        assertEquals(1, bookPicks(shelf.take(1), prefs, fits, ReadingGoal.SHORTLIST).size)
        assertTrue(bookPicks(emptyList(), prefs, fits, ReadingGoal.SHORTLIST).isEmpty())
    }

    @Test fun difficultyIsOptionalAndExplicitJudgmentWins() {
        val fits = mapOf(1L to ReadingFit(99), 2L to ReadingFit(87), 3L to ReadingFit(90))
        val prefs = mapOf(1L to BookPreference(rating = TrialRating.HARD))
        val easier = bookPicks(shelf, prefs, fits, ReadingGoal.EASY)
        val harder = bookPicks(shelf, prefs, fits, ReadingGoal.CHALLENGE)
        assertEquals(listOf(3L, 2L, 1L, 4L), easier.map { it.book.id })
        assertEquals(listOf(1L, 2L, 3L, 4L), harder.map { it.book.id })
        assertNull(harder.last().ease)
    }

    @Test fun countOccurrencesForCoverageAndDifferentLemmasForReturns() {
        val rows = listOf(BookWord(1, "lamp", 7, 0), BookWord(1, "moon", 3, 0),
            BookWord(1, "name", 10, 0), BookWord(1, "skip", 7, 0, true))
        val targets = rows.mapTo(hashSetOf()) { it.word }
        val fit = readingFit(rows, true, { it == "lamp" }, { it == "name" }, targets)
        assertEquals(ReadingFit(70, 1, listOf("moon")), fit)
        val cold = readingFit(rows, false, { false }, { it == "name" }, targets)
        assertNull(cold.percent)
        assertEquals(2, cold.distinctReturns)
        val result = bookPicks(shelf, emptyMap(), mapOf(1L to fit, 3L to cold), ReadingGoal.REVIEW)
        assertEquals(listOf(3L, 1L), result.map { it.book.id })
    }

    private class SampleSource(val content: List<List<EpubBlock>>) : BookSource {
        override val title = "Trial"
        override val author = ""
        override val chapters = content.indices.map { EpubChapter(it, "chapter$it", "") }
        override val toc = emptyList<TocEntry>()
        override fun blocks(chapterIndex: Int) = content[chapterIndex]
        override fun bytes(path: String): ByteArray? = null
        override fun cover(): ByteArray? = null
        override fun close() = Unit
    }

    @Test fun trialSkipsImagesAndStartsAtSavedCharacterWithoutChangingPosition() {
        val source = SampleSource(listOf(listOf(EpubBlock.Image("cover")), listOf(
            EpubBlock.Text("Heading", true), EpubBlock.Image("art"), EpubBlock.Text("Past Next scene.", false))))
        val book = shelf.first()
        val before = book.copy()
        assertEquals("Next scene.", readTrialText(source, book.chapterIndex, book.blockIndex, book.charOffset))
        assertEquals(before, book)
        assertTrue(readTrialText(source, 0, 0, 0).endsWith("Next scene."))
        assertEquals("", readTrialText(SampleSource(emptyList()), 0, 0, 0))
    }

    @Test fun boundedTrialDoesNotLeaveHalfASurrogate() {
        val long = "x".repeat(1199) + "🔵" + "tail"
        val source = SampleSource(listOf(listOf(EpubBlock.Text(long, false))))
        assertEquals("x".repeat(1199) + "…", readTrialText(source, 0, 0, 0))
        assertEquals("🔵tail", readTrialText(source, 0, 0, 1200))
    }

    @Test fun trialSignalsUseOnlyCompleteWindowsAndDoNotInferUnknownsWithoutVocabulary() {
        val engine = com.hanreader.app.en.EnEngineTest.engine
        val text = "if " + "cat ".repeat(6) + "dog ".repeat(3) + "cat ".repeat(14) + "."
        val tokens = engine.chapter(listOf(text), com.hanreader.app.lang.TextOptions())(text).tokens
        val blocks = listOf(ReaderBlock.Text(text, false, tokens))
        val profile = trialProfile(blocks, setOf("if", "cat"), emptySet(), engine)!!
        assertEquals(24, profile.words)
        assertEquals(1, profile.long)
        assertEquals(1, profile.linked)
        assertEquals(2, profile.windows)
        assertEquals(1, profile.dense)
        assertEquals(profile, TrialProfile.decode(profile.encode()))
        assertNull(TrialProfile.decode("1,2,3"))
        val cold = trialProfile(blocks, emptySet(), emptySet(), engine)!!
        assertNull(cold.percent)
        assertFalse(cold.lexicalLoad)
        assertTrue(cold.syntaxLoad)
    }

    @Test fun lastSampleAffectsEqualCoverageButManualRatingOverridesIt() {
        val demanding = TrialProfile(100, 92, 3, 1, 2, 10, 0)
        val ordinary = TrialProfile(100, 92, 7, 0, 0, 10, 0)
        val ratings = mapOf(1L to BookPreference(profile = demanding), 2L to BookPreference(profile = ordinary))
        val fits = mapOf(1L to ReadingFit(92), 2L to ReadingFit(92))
        assertEquals(2L, bookPicks(shelf, ratings, fits, ReadingGoal.EASY).first().book.id)
        assertEquals(1L, bookPicks(shelf, ratings, fits, ReadingGoal.CHALLENGE).first().book.id)
        val withRating = ratings + (1L to BookPreference(rating = TrialRating.EASY, profile = demanding))
        assertEquals(1L, bookPicks(shelf, withRating, fits, ReadingGoal.EASY).first().book.id)
    }
}

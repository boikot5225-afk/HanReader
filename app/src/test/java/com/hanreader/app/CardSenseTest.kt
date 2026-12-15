package com.hanreader.app

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.ai.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val sample = WordCard(id = 1, language = "zh-CN", word = "所", reading = "suǒ", translation = "место",
    example = "所涉及的问题", exampleTranslation = "", recognitionLapses = 31, introducedAt = 1, intervalDays = 30)

class CardSenseTest {
    @Test fun difficultyIsRecentAndIndependentBySkill() {
        var card = sample
        assertTrue(WordFilter.LEARNED.accepts(card))
        assertFalse(WordFilter.HARD.accepts(card))
        fun answer(mode: ReviewMode, ok: Boolean, t: Long) { card = CardHistory.rate(card, ok, t, mode) }
        answer(ReviewMode.WRITING, false, 1)
        answer(ReviewMode.RECOGNITION, false, 2)
        assertFalse(WordFilter.HARD.accepts(card))
        answer(ReviewMode.WRITING, false, 3)
        assertTrue(WordFilter.HARD.accepts(card))
        answer(ReviewMode.RECOGNITION, true, 4)
        answer(ReviewMode.RECOGNITION, true, 5)
        assertEquals(2, card.recentErrors())
        answer(ReviewMode.WRITING, true, 6)
        assertTrue(WordFilter.HARD.accepts(card))
        answer(ReviewMode.WRITING, true, 7)
        assertFalse(WordFilter.HARD.accepts(card))
        assertEquals(32, card.recognitionLapses)
        assertEquals(2, card.writingLapses)
        val copy = BackupFormat.decode(BackupFormat.encode(Backup(1, listOf(card), emptyList(), emptyList()))).cards.single()
        assertEquals((7L downTo 1L).toList(), CardHistory.read(copy.practiceResults).map { it.time })
        assertEquals(3, WordPractice.recognition(copy.practiceResults).attempts)
        assertTrue(CardHistory.read("bad").isEmpty())
    }

    @Test fun cannotApplyReplyForAnotherWordOrAnIncompleteRequest() {
        val items = senseItems(listOf(sample), emptyList())
        val payload = CardSenseAi.payload(items)
        assertFalse(payload.toString().contains("recognitionLapses"))
        val reply = AiReply("""{"results":[{"id":0,"word":"所","status":"change","translation":"частица","reason":"Перед глаголом"}]}""", 50, true)
        assertEquals("частица", CardSenseAi.parse(reply, items).values.single().translation)
        for (bad in listOf(reply.copy(finished = false), reply.copy(content = reply.content.replace("所","月")),
            reply.copy(content = """{"results":[]}"""), reply.copy(content = "not json"))) {
            assertThrows(AiFailure::class.java) { CardSenseAi.parse(bad, items) }
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardSenseStorageTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), LexiconDatabase::class.java).build()
    private val dao = db.cardDao()
    @After fun close() { db.close() }

    @Test fun correctingOneLegacyExamplePreservesHistoryAndRejectsStaleEdits() = runBlocking {
        val original = CardHistory.rate(sample, true, 8000, ReviewMode.RECOGNITION)
        dao.insertOne(original)
        val item = senseItems(listOf(original), emptyList()).single()
        db.applySense(item, "частица")
        assertEquals(original.copy(translation = "частица"), dao.getById(original.id))
        assertTrue(runCatching { db.applySense(item, "другое") }.exceptionOrNull() is SenseConflict)
        assertEquals(1, dao.allCards().size)
    }

    @Test fun splitMovesOnlySelectedExampleAndSourceToIndependentSchedule() = runBlocking {
        dao.insertOne(sample)
        val other = "那个地方是他的住所。"
        for (text in listOf(sample.example, other)) {
            dao.insertExample(CardExample(cardId = 1, example = text, exampleTranslation = ""))
            dao.insertSource(WordSource(cardId = 1, bookId = 1, bookTitle = "Book", chapterIndex = 0, chapterTitle = "", sentence = text))
        }
        val item = senseItems(listOf(sample), dao.allExamples()).first { it.sentence == sample.example }
        db.applySense(item, "частица")
        val target = dao.allCards().single { it.translation == "частица" }
        assertEquals(0, target.recognitionLapses)
        assertEquals(0L, target.introducedAt)
        assertEquals(sample.copy(example = other), dao.getById(1))
        assertEquals(other, dao.examplesFor(1).single().example)
        assertEquals(sample.example, dao.examplesFor(target.id).single().example)
        assertEquals(target.id, dao.sourcesByLanguage(sample.language).single { it.sentence == sample.example }.cardId)
        assertTrue(runCatching { db.applySense(item, "третье") }.exceptionOrNull() is SenseConflict)
    }
}

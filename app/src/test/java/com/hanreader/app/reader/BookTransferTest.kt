package com.hanreader.app.reader

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.BookEntity
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.StudyEncounter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookTransferTest {
    private val language = "en-US"
    private val now = 20L * TRANSFER_DAY
    private val first = row("The bank has closed.", 1)
    private val second = row("She entered the bank.", 2)

    private fun row(text: String, n: Int): StudyEncounter {
        val start = text.lastIndexOf("bank")
        val fragment = n.toString()
        val id = WordHistory.wordId(fragment, start, start + 4, "bank")
        return StudyEncounter(
            WordEncounter(id, fragment, language, "bank", "bank", start, start + 4, now - 3 + n,
                lookups = 1, lookupWord = "bank", lookupReading = "bæŋk", lookupMeaning = "банк"),
            "test", "", "book:1", 0, text
        )
    }

    @Test fun requiresDistinctLookedUpExamplesForTheSameReadingAndGloss() {
        val pair = bookPairs(language, listOf(second, first)).single()
        assertEquals("bank", pair.earlier.sentence.substring(pair.earlier.focus))
        assertEquals(second.text, pair.later.sentence)
        val e = second.encounter
        val invalid = listOf(
            second.copy(sourceKey = "wiki:entry"),
            second.copy(encounter = e.copy(language = "es-ES")),
            second.copy(encounter = e.copy(lookups = 0)),
            second.copy(encounter = e.copy(lookupMeaning = "берег")),
            second.copy(encounter = e.copy(lookupReading = "other")),
            second.copy(encounter = e.copy(lookupWord = "bank account")),
            second.copy(encounter = e.copy(start = 0)),
            second.copy(encounter = e.copy(original = "lake")),
            row("The   bank has closed!", 3), row("bank.", 4)
        )
        for (other in invalid) assertTrue(bookPairs(language, listOf(first, other)).isEmpty())
        assertTrue(bookPairs("ja-JP", listOf(first, second).map {
            it.copy(encounter = it.encounter.copy(language = "ja-JP", lookupReading = ""))
        }).isEmpty())
    }

    @Test fun chapterBridgeRequiresAnExactSenseAndASeparateExercise() {
        val item = TransferBank.byId("zh-give-back")!!
        val prompt = RecallPrompt("他还了书。", 1..1, item.meaning, item.reading, MeaningSource.USER)
        val word = SummaryItem(item.word, item.word, false, 1, false, true, 0, 0)
        fun offer(p: RecallPrompt = prompt, w: SummaryItem = word,
                  state: TransferProgress = TransferProgress(), decisions: Map<String, SummaryDecision> = emptyMap()) =
            chapterTransfer(item.language, listOf(ReviewWord(w, emptyList(), p)), decisions, state)
        assertEquals(item, offer()?.item)
        assertEquals(item, offer(prompt.copy(answer = item.synonyms.first()))?.item)
        assertNull(offer(prompt.copy(answer = "всё ещё")))
        assertNull(offer(prompt.copy(reading = "hái")))
        assertNull(offer(prompt.copy(source = MeaningSource.PROPOSED)))
        assertNull(offer(prompt.copy(sentence = item.practice.text)))
        assertNull(offer(prompt.copy(sentence = transferScenario(item.id).scene.text)))
        assertNull(offer(w = word.copy(tapped = false)))
        assertNull(offer(decisions = mapOf(word.key to SummaryDecision.KNOWN)))
        assertNull(offer(state = TransferProgress().update(item.id, SenseProgress().enroll(now))))
    }

    @Test fun storedReviewSurvivesReorderingAndMissingOrCorrectedLookupsAreDropped() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, LexiconDatabase::class.java).build()
        try {
            db.bookDao().insert(BookEntity(1, "Test", "", "test.epub", 1))
            val dao = db.wordHistoryDao()
            for (row in listOf(first, second)) {
                val f = ReadingFragment(row.encounter.fragmentId, row.sourceKey, 1, "test", "", 0, 0, 0, row.text)
                dao.record(EncounterBatch(listOf(f), listOf(row.encounter)))
            }
            val pair = bookQueue(dao, language, emptySet(), emptyMap(), now).ready.single()
            assertEquals(first.text, pair.earlier.sentence)
            val recall = pair.review(now, BookResult.ALONE)
            val saved = mapOf(pair.id to recall)
            val week = now + 7 * TRANSFER_DAY
            val waiting = bookQueue(dao, language, setOf("bank"), saved, week - 1)
            assertTrue(waiting.ready.isEmpty())
            assertEquals(week, waiting.upcoming)
            assertEquals(pair, bookQueue(dao, language, emptySet(), saved, week).ready.single())
            val rejected = mapOf(pair.id to pair.review(now, BookResult.DIFFERENT))
            assertTrue(bookQueue(dao, language, setOf("bank"), rejected, week).ready.isEmpty())
            dao.updateLookup(first.encounter.id, 0, "bank", "bæŋk", "берег")
            assertTrue(bookQueue(dao, language, emptySet(), saved, week).ready.isEmpty())
            dao.clearWord(language, "bank")
            assertTrue(bookQueue(dao, language, emptySet(), saved, week).validIds.isEmpty())
        } finally { db.close() }
    }

    @Test fun backupCarriesOnlyOpaqueReferencesAndSeparatePracticeResults() {
        val pair = bookPairs(language, listOf(second, first)).single()
        assertEquals(now + TRANSFER_DAY, pair.review(now, BookResult.HELP).due)
        assertEquals(now + TRANSFER_DAY, pair.review(now, BookResult.VIEWED).due)
        assertTrue(pair.review(now, BookResult.COMPLETED).finished)
        val review = pair.review(now, BookResult.ALONE)
        val data = TransferProgress().withBook(pair.id, review, emptySet())
        assertTrue(data.senses.isEmpty())
        val backup = data.encode()
        for (text in listOf("bank", "банк", "bæŋk", "test")) assertFalse(backup.contains(text))
        assertEquals(data, TransferProgress.decode(backup, language))
        assertThrows(IllegalArgumentException::class.java) {
            TransferProgress.decode(backup.replace(pair.earlier.id, "private"), language)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TransferProgress.decode(backup.replace(review.due.toString(), "0"), language)
        }
    }
}

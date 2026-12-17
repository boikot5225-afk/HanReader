package com.hanreader.app.reader

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.CardHistory
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.RecallGrade
import com.hanreader.app.WordCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadingReviewStoreTest {
    private val day = 20261217
    private val original = WordCard(language = "en-US", word = "charge", reading = "",
        translation = "плата", example = "", exampleTranslation = "", createdAt = 1)

    private fun testDatabase() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Application>(), LexiconDatabase::class.java
    ).build()

    @Test fun twoFastAnswersChangeOnlyTheSelectedCardAndCountOnce() = runBlocking {
        val db = testDatabase()
        try {
            val cards = db.cardDao()
            val other = original.copy(translation = "обвинение")
            val ids = cards.insert(listOf(original, other))
            val shown = cards.getById(ids.first())!!
            db.saveReadingReview(shown, ReadingAnswer.INDEPENDENT, false, day)
            assertEquals(shown, cards.getById(shown.id))
            assertTrue(db.statsDao().allDays().isEmpty())
            List(2) {
                async(Dispatchers.Default) { db.saveReadingReview(shown, ReadingAnswer.HELPED, false, day) }
            }.awaitAll()
            val result = cards.getById(shown.id)!!
            assertEquals(RecallGrade.HELPED, CardHistory.read(result.practiceResults).single().grade)
            assertEquals(other.copy(id = ids.last()), cards.getById(ids.last()))
            assertEquals(1, db.statsDao().allDays().single().reviews)
            assertEquals(day, db.statsDao().allDays().single().day)
        } finally { db.close() }
    }

    @Test fun anEarlierReminderDoesNotCountAsAReview() = runBlocking {
        val db = testDatabase()
        try {
            val cards = db.cardDao()
            val later = original.copy(successfulReviews = 3, introducedAt = 1,
                nextReviewAt = System.currentTimeMillis() + 7 * 86_400_000L)
            val id = cards.insertOne(later)
            val shown = cards.getById(id)!!
            db.saveReadingReview(shown, ReadingAnswer.SOONER, false, day)
            val changed = cards.getById(id)!!
            assertTrue(changed.nextReviewAt < shown.nextReviewAt)
            assertEquals(shown.copy(nextReviewAt = changed.nextReviewAt), changed)
            assertTrue(db.statsDao().allDays().isEmpty())
        } finally { db.close() }
    }
}

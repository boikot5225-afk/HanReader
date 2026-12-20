package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.Appearance
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.Speaker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class BookWritingUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val fixture = WritingFixture()

    @Test fun roomRestrictsHistoryToThisBookAndStopsAtThePageEnd() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, LexiconDatabase::class.java).build()
        try {
            val dao = db.wordHistoryDao()
            val text = "我喜欢看书。银行。"
            db.bookDao().insert(fixture.book)
            db.bookDao().insert(fixture.book.copy(id = 2, fileName = "other.epub"))
            dao.record(fixture.batch(text, index = 1))
            dao.record(fixture.batch(text, bookId = 2))
            dao.record(fixture.batch(text, index = 2))
            val request = fixture.request(text, end = text.indexOf("银行"), history = true)
            val batch = requireNotNull(request.history(dao))
            assertEquals(1, batch.fragments.size)
            assertEquals(1L, batch.fragments.single().bookId)
            assertEquals(1, batch.fragments.single().chapter)
            assertTrue(batch.words.any { it.original == "喜欢" })
            assertTrue(batch.words.none { it.original == "银行" })
            assertNull(fixture.request(text).history(dao))
        } finally {
            db.close()
        }
    }

    @Test fun openBookLessonWithoutCardsOrHistoryAndReturnToTheSamePosition() {
        val cards = LexiconDatabase.get(app).cardDao()
        val before = runBlocking { cards.allCards() }
        val speech = Speaker(app)
        val request = fixture.request("我喜欢看书。")
        var closed = 0
        try {
            compose.setContent {
                var open by remember { mutableStateOf(false) }
                ReaderBottomPanel(ReadingProgress(position = 5, count = 8), 0, 1, null, Appearance(),
                    onJump = { error("Unexpected page jump") }, onPrevChapter = { error("Unexpected chapter") },
                    onNextChapter = { error("Unexpected chapter") }, onToc = {}, onPrepare = {},
                    onBookWriting = { open = true })
                if (open) BookWritingDialog(request, speech) { closed++; open = false }
            }
            compose.onNodeWithText("Письмо по книге").performScrollTo().performClick()
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("Диктант по смыслу").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("С этой страницы · Пример").assertExists()
            compose.onNodeWithText("Диктант по смыслу").performScrollTo().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("После просмотра", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("С этой страницы · Пример").assertDoesNotExist()
            compose.onNodeWithText("Закрыть").performClick()
            compose.onNodeWithText("стр. 6/8", substring = true).assertExists()
            compose.runOnIdle { assertEquals(1, closed) }
            assertEquals(before, runBlocking { cards.allCards() })
        } finally {
            speech.close()
        }
    }
}

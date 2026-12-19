package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlotPracticeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val chapter = ChapterContent(0, "Тест",
        listOf(ReaderBlock.Text("Ян ушел.", false, emptyList(), "Ян ушёл.")), 0L, 8)

    private fun tap(text: String) {
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed().performClick()
    }

    @Test fun optionalCheckUsesThisChapterKeepsDraftAndDoesNotWriteScores() {
        val before = TransferStore.prefs(app).all.toMap()
        compose.setContent { MaterialTheme { ChapterPractice(chapter, "zh-CN") } }
        compose.onNodeWithText("Проверить понимание и пересказать").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Мой пересказ")
        tap("Факт, причина или догадка?")
        compose.onNodeWithText("Ян ушёл.").assertDoesNotExist()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Сверить с текстом главы").fetchSemanticsNodes().isNotEmpty() }
        tap("Сверить с текстом главы")
        compose.onNodeWithText("Ян ушёл.").assertExists()
        tap("Попробовать на учебной истории")
        compose.onNodeWithText("Ян ушёл.").assertDoesNotExist()
        val first = PlotBank.forLanguage("zh-CN").first().claims.first()
        compose.onNodeWithText(first.explanation).assertDoesNotExist()
        tap("Сказано прямо")
        compose.onNodeWithText(first.explanation).assertExists()
        tap("Следующее утверждение")
        compose.onNodeWithText(first.explanation).assertDoesNotExist()
        tap("Пропустить")
        compose.onNodeWithText("К пересказу").performClick()
        compose.onNodeWithText("Мой пересказ").assertExists()
        compose.onNodeWithText("Закрыть").performClick()
        compose.runOnIdle { assertEquals(before, TransferStore.prefs(app).all) }
    }

    private val parts = listOf("Tom left the office.", "He bought a ticket.", "He got on the train.")
    private val book = ChapterContent(1, "Journey", parts.map { ReaderBlock.Text(it, false, emptyList()) }, 0L, 60)
    private fun orders() = TransferStore.read(TransferStore.prefs(app), "en-US").totals.orders

    private fun openPractice() {
        compose.onNodeWithText("Проверить понимание и пересказать").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("Восстановить порядок").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun reopenPractice() {
        compose.onNodeWithText("Закрыть").performClick()
        compose.waitForIdle()
        openPractice()
    }

    private fun submitOrder() {
        tap("Восстановить порядок")
        parts.forEach { tap(it) }
        tap("Проверить порядок")
        compose.onNodeWithText("Порядок верный").assertExists()
    }

    @Test fun chapterRevealPreventsScoringEvenAfterClosingDialog() {
        val before = TransferStore.prefs(app).all.toMap()
        compose.setContent { MaterialTheme { ChapterPractice(book, "en-US") } }
        openPractice()
        tap("Факт, причина или догадка?")
        compose.waitUntil(5000) { compose.onAllNodesWithText("Сверить с текстом главы").fetchSemanticsNodes().isNotEmpty() }
        tap("Сверить с текстом главы")
        reopenPractice()
        submitOrder()
        compose.runOnIdle { assertEquals(before, TransferStore.prefs(app).all) }
    }

    @Test fun viewingOrderedExcerptsInSelfAssessmentPreventsScoringOnReopen() {
        val before = orders()
        compose.setContent { MaterialTheme { ChapterPractice(book, "en-US") } }
        openPractice()
        tap("Сразу к самооценке")
        compose.onNodeWithText("Опорные отрывки").assertExists()
        reopenPractice()
        submitOrder()
        compose.runOnIdle { assertEquals(before, orders()) }
    }

    @Test fun onlyFirstSubmissionCountsAndClosingWithoutRevealDoesNotConsumeIt() {
        val before = orders()
        compose.setContent { MaterialTheme { ChapterPractice(book, "en-US") } }
        openPractice()
        reopenPractice()
        submitOrder()
        compose.runOnIdle { assertEquals(before + 1, orders()) }
        reopenPractice()
        submitOrder()
        compose.runOnIdle { assertEquals(before + 1, orders()) }
    }
}

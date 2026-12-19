package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransferFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val language = "zh-CN"
    private val id = "zh-postpone"
    private val prefs get() = TransferStore.prefs(app)
    private fun progress() = TransferStore.read(prefs, language)

    @Before @After fun reset() { prefs.edit().clear().commit() }
    private fun tap(label: String) {
        compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
    }

    @Test fun closedReadingAidStillCountsAndResultSurvivesBackup() {
        val item = TransferBank.byId(id)!!
        val day = TRANSFER_DAY
        val start = System.currentTimeMillis() - day * 8 - 10000
        val s = SenseProgress().enroll(start).begin(start + day)!!.answer(true, true, 0, true)
        TransferStore.change(app, language) { it.update(id, s) }
        compose.setContent { MaterialTheme { TransferEntry(language, only = id) } }
        compose.onNodeWithText("Вторая встреча", substring = true).performClick()
        tap("Новая ситуация")
        compose.onNodeWithText(item.delayed.translation).assertDoesNotExist()
        tap("Показать чтение")
        compose.onNodeWithText(item.reading, substring = true).assertExists()
        compose.onNodeWithText(item.meaning).assertDoesNotExist()
        tap("Скрыть чтение")
        tap("Вспомнил смысл")
        tap(item.delayed.correct)
        compose.onNodeWithText(item.delayed.translation).assertDoesNotExist()
        tap(item.meaning)
        compose.onNodeWithText("Была помощь · чтение").assertExists()
        compose.runOnIdle {
            assertEquals(3, progress()[id].firstDelayed)
            val backup = TransferStore.export(app)
            prefs.edit().clear().commit()
            TransferStore.restore(app, backup)
            assertEquals(1, progress()[id].readingHelp)
            assertEquals(2, progress()[id].events)
        }
    }

    @Test fun switchingTopicsDoesNotGradeOrRequestHelp() {
        var action = ""
        compose.setContent { MaterialTheme {
            ChapterResponse({ action = "continue" }, { action = "help" }, { action = "choose" })
        } }
        compose.onNodeWithText("Как читалось?").performClick()
        tap("Хочу сменить тему · выбрать другую книгу")
        compose.runOnIdle {
            assertEquals("choose", action)
            assertTrue(prefs.all.isEmpty())
        }
    }

    @Test fun optionalRetellingKeepsOnlyRatings() {
        val chapter = ChapterContent(0, "Проверка", listOf(ReaderBlock.Text("The sun is shining.", false, emptyList())), 0, 19)
        compose.setContent { MaterialTheme { ChapterPractice(chapter, language) } }
        compose.onNodeWithText("Проверить понимание и пересказать").performClick()
        compose.waitUntil(5000) {
            compose.onAllNodes(hasText("Сверить пересказ") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("Never store this text")
        tap("Сверить пересказ")
        compose.onAllNodes(isToggleable())[0].performScrollTo().performClick()
        tap("Сохранить самооценку")
        compose.runOnIdle {
            assertEquals(1, progress().totals.fact)
            assertEquals(0, progress().totals.cause)
            assertFalse(TransferStore.export(app).contains("Never"))
        }
    }
}

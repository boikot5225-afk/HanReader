package com.hanreader.app.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChapterRecallUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val session = mutableStateOf<ChapterRecall?>(null)
    private var returned = false

    private fun show() {
        fun item(word: String, sentence: String, meaning: String, reading: String): ReviewWord {
            val start = sentence.indexOf(word)
            val prompt = RecallPrompt(sentence, start until start + word.length, meaning, reading, MeaningSource.USER)
            return ReviewWord(SummaryItem(word, word, false, 1, false, true, 0, 0), emptyList(), prompt)
        }
        session.value = ChapterRecall.start(listOf(
            item("行", "这样行吗？", "годится", "xíng"),
            item("一行", "一行字。", "одна строка", "yì háng")
        ), emptyMap())
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Box(Modifier.width(320.dp).height(450.dp)) {
                        session.value?.let { round ->
                            ChapterRecallPanel(round, { session.value = it }, { returned = true })
                        }
                    }
                }
            }
        }
    }

    private fun tap(label: String) = compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()

    @Test fun meaningAndReadingStayHiddenUntilRequestedEvenOnTheRetry() {
        show()
        compose.onNodeWithText("这样行吗？").assertExists()
        compose.onNodeWithText("годится").assertDoesNotExist()
        compose.onNodeWithText("xíng").assertDoesNotExist()
        tap("Показать значение")
        compose.onNodeWithText("годится").assertExists()
        compose.onNodeWithText("xíng").assertExists()
        tap("Повторить в конце")
        compose.onNodeWithText("一行字。").assertExists()
        compose.onNodeWithText("годится").assertDoesNotExist()
        compose.onNodeWithText("одна строка").assertDoesNotExist()
        tap("Пропустить")
        compose.onNodeWithText("这样行吗？").assertExists()
        compose.onNodeWithText("годится").assertDoesNotExist()
        tap("Показать значение")
        compose.onNodeWithText("Повторить в конце").assertDoesNotExist()
        tap("Завершить")
        compose.runOnIdle { assertNull(session.value) }
    }

    @Test fun leavingForTheListOrBookDoesNotRequireRevealingAnAnswer() {
        show()
        tap("К книге")
        compose.runOnIdle { assertTrue(returned); assertFalse(session.value!!.revealed) }
        tap("К списку")
        compose.runOnIdle { assertNull(session.value) }
    }

    @Test fun summaryStartsAndEndsWithoutChangingCardsOrKnowledge() {
        val engine = com.hanreader.app.en.EnBookContextAuditTest.engine
        val line = "He entered the bank. We reached the bank of the river."
        val chapter = ChapterBuilder.build(com.hanreader.app.epub.TxtBook(line.toByteArray(), "test"), 0, engine)
        val items = ChapterSummary.items(chapter, engine, null, 3, { _, _ -> false }, { _, _ -> false }, setOf("bank"))
            .filter { it.key == "bank" }
        val block = items.single().block
        val own = mapOf(
            ContextMeanings.here(1, 0, block, line.indexOf("bank")) to "банк",
            ContextMeanings.here(1, 0, block, line.lastIndexOf("bank")) to "берег"
        )
        val meanings = ChapterMeanings(1, chapter, engine, own, emptyList())
        compose.setContent {
            MaterialTheme {
                ChapterSummarySheet(chapter, items, engine, null,
                    onKnown = { _, _ -> error("Practice cannot alter knowledge") },
                    onSave = { _, _, _, _ -> error("Practice cannot add cards") },
                    onDismiss = { error("Completing practice should return to the summary") },
                    meanings = meanings, tappedAt = mapOf("bank" to (block to line.lastIndexOf("bank"))))
            }
        }
        val start = "Вспомнить в контексте"
        compose.waitUntil(10_000L) { compose.onAllNodesWithText(start).fetchSemanticsNodes().isNotEmpty() }
        tap(start)
        compose.onNodeWithText("We reached the bank of the river.").assertExists()
        compose.onNodeWithText("берег").assertDoesNotExist()
        tap("Показать значение")
        compose.onNodeWithText("берег").assertExists()
        compose.onNodeWithText("банк").assertDoesNotExist()
        tap("Завершить")
        compose.onNodeWithText(start).assertExists()
        compose.onNodeWithText("берег").assertDoesNotExist()
    }
}

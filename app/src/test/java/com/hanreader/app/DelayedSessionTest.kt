package com.hanreader.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.Kokoro
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class DelayedSessionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val played = mutableListOf<String>()
    private val speaker = Speaker(app) { _, text, _ -> played.add(text) }
    private val grades = mutableListOf<Pair<SkillTask, RecallGrade>>()
    private val target = "She closed the book."
    private fun open(ready: Boolean = true) {
        app.getSharedPreferences("kokoro", 0).edit().putString(Kokoro.key(Languages.ENGLISH), "af_alloy").apply()
        val history = SkillPractice.rate("", WordPracticeSkill.Pronunciation, RecallGrade.GOOD, 0,
            if (ready) 123456L else System.currentTimeMillis(), 1)
        val card = WordCard(2, "en-US", "book", "bʊk", "книга", "Read a book.", "", practiceResults = history)
        val examples = listOf(CardExample(1, 2, card.example, ""), CardExample(2, 2, target, ""))
        compose.setContent {
            MaterialTheme {
                WordPracticeSession(listOf(card), examples, speaker, onClose = {},
                    onGrade = { _, _, _ -> error("Unexpected word rating") },
                    onSkillGrade = { task, grade, _ -> grades.add(task to grade) })
            }
        }
        compose.onNodeWithText("Произношение через неделю").performScrollTo().performClick()
        compose.waitUntil(5000) {
            compose.onAllNodesWithText(if (ready) target else "Через семь дней", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(played.isEmpty())
    }
    @After fun close() = speaker.close()

    @Test fun noNewPhraseOrSampleBeforeDueDate() {
        open(ready = false)
        compose.onNodeWithText(target).assertDoesNotExist()
        compose.onNodeWithText("Записать").assertDoesNotExist()
        assertTrue(grades.isEmpty())
    }

    @Test fun newSentenceIsTheModelAndOnlyTheTransferIsGraded() {
        open()
        compose.onNodeWithText("Read a book.").assertDoesNotExist()
        compose.onNodeWithText("вслух без записи", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Образец ·", substring = true).performScrollTo().performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Удалось").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Удалось").performClick()
        compose.onNodeWithText("Самостоятельно · 1 из 1", substring = true).assertExists()
        assertEquals(listOf(target), played)
        val (task, grade) = grades.single()
        assertEquals(WordPracticeSkill.DelayedPronunciation, task.skill)
        assertEquals(2L, task.exampleId)
        assertEquals(RecallGrade.GOOD, grade)
    }
}

package com.hanreader.app.writing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class ChineseSessionUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val script = WritingScript.CHINESE
    private val grades = mutableListOf<Boolean>()

    private fun tap(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed().performClick()
    }

    private fun lesson(word: String, body: () -> Unit) {
        val speaker = Speaker(context)
        val card = WordCard(id = 8, language = script.languageTag, word = word,
            reading = if (word == "一") "yī" else "shèn", translation = if (word == "一") "один" else "пугать",
            example = "", exampleTranslation = "", writingSuccessfulReviews = 1)
        try {
            compose.setContent {
                HanziStudyScreen(cards = listOf(card), script = script, wordReview =
                    HanziWordReview(listOf(card), speaker, AutoSpeechMode.OFF) { _, passed -> grades += passed }, onClose = {})
            }
            tap("Без лимита")
            tap("Начать письмо")
            body()
        } finally {
            speaker.close()
        }
    }

    @Test fun secondMissEndsTheOptionalCorrectionWithoutGradingTheCardAgain() = lesson("一") {
        tap("Забыл написание")
        tap("Исправить сейчас")
        tap("Забыл написание")
        compose.onNodeWithText("Исправить сейчас").assertDoesNotExist()
        tap("Следующее задание")
        assertEquals(listOf(false), grades)
        assertEquals(1, HanziProgressStore(context, script).all().getValue("一").skill(HanziSkill.Memory).attempts)
    }

    @Test fun explicitDeferralDoesNotCreditOrRequeueTheSign() = lesson("一") {
        tap("Забыл написание")
        tap("Отложить знак до следующего занятия")
        compose.onNodeWithText("Временно отложено · 1").assertExists()
        assertEquals(listOf(false), grades)
        val skill = HanziProgressStore(context, script).all().getValue("一").skill(HanziSkill.Memory)
        assertEquals(1, skill.attempts)
        assertEquals(0, skill.successes)
    }

    @Test fun keyboardFallbackDoesNotProveHandwriting() = lesson("瘆") {
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Введи слово").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("瘆")
        tap("Проверить")
        tap("Следующее задание")
        assertTrue(grades.isEmpty())
        assertNull(HanziProgressStore(context, script).all()["瘆"])
    }

    @Test fun batchKeepsTheCorrectCharactersAndSkipsMissingEntries() {
        val repository = HanziStrokeDataRepository.get(context, script)
        val signs = listOf("过", "未", "末", "过", " ", "瘆")
        val loaded = runBlocking { repository.loadAll(signs) }
        assertEquals(setOf("过", "未", "末"), loaded.keys)
        for ((sign, model) in loaded) {
            assertEquals(sign, model.character)
            assertEquals(model.strokeShapes.size, model.medians.size)
            assertSame(model, runBlocking { repository.load(sign) })
        }
    }
}

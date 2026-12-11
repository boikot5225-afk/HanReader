package com.hanreader.app.diary

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class DiaryTranslationUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sentenceShowsHintsBeforeRevealingTheTranslationAndCopyButton() {
        val result = DiaryTranslation("В целом я устал", "Overall, I'm tired.", "", "Разговорная фраза.",
            listOf("All in all, I'm tired."), isSentence = true,
            hints = listOf(DiaryWord("Overall", "", "в целом")))
        var copied: String? = null
        compose.setContent {
            MaterialTheme { Column { TranslationResult(result, true, onCopy = { copied = it }, onAdd = {}) } }
        }

        compose.onNodeWithText("Overall — в целом").assertIsDisplayed()
        compose.onNodeWithText(result.text).assertDoesNotExist()
        compose.onNodeWithText(result.alternatives.single()).assertDoesNotExist()
        compose.onNodeWithText("Скопировать").assertDoesNotExist()

        compose.onNodeWithText("Показать полный перевод").performClick()
        compose.onNodeWithText(result.text).assertIsDisplayed()
        compose.onNodeWithText(result.alternatives.single()).assertIsDisplayed()
        compose.onNodeWithText("Добавить в словарь").assertDoesNotExist()
        compose.onAllNodesWithText("Скопировать")[0].performClick()
        compose.runOnIdle { assertEquals(result.text, copied) }
        compose.onNodeWithText("Скрыть полный перевод").performClick()
        compose.onNodeWithText(result.text).assertDoesNotExist()
        compose.onNodeWithText("Скопировать").assertDoesNotExist()
    }

    @Test fun shortExpressionKeepsItsTranslationAndDictionaryActionVisible() {
        val result = DiaryTranslation("в целом", "overall", "", "Вводный оборот.", emptyList())
        var added: String? = null
        compose.setContent {
            MaterialTheme { Column { TranslationResult(result, true, onCopy = {}, onAdd = { added = it }) } }
        }
        compose.onNodeWithText(result.text).assertIsDisplayed()
        compose.onNodeWithText("Скопировать").assertIsDisplayed()
        compose.onNodeWithText("Показать полный перевод").assertDoesNotExist()
        compose.onNodeWithText("Добавить в словарь").performClick()
        compose.runOnIdle { assertEquals(result.text, added) }
    }
}

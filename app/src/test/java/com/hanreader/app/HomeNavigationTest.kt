package com.hanreader.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hanreader.app.reader.LanguageChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val selected = mutableStateOf(Tab.READ)

    private fun show(scale: Float = 2f, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                LexiconTheme {
                    Scaffold(bottomBar = { BottomNav(selected.value) { selected.value = it } }) { padding ->
                        Column(
                            Modifier.fillMaxSize().padding(padding)
                                .verticalScroll(rememberScrollState()).padding(16.dp)
                        ) { content() }
                    }
                }
            }
        }
    }

    private fun layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun assertWholeLine(label: String) {
        compose.onNodeWithText(label).assertIsDisplayed()
        val text = layout(label)
        assertEquals(label, 1, text.lineCount)
        assertFalse(label, text.isLineEllipsized(0))
        assertEquals(label, label.length, text.getLineEnd(0, visibleEnd = true))
        // Paragraph metrics are fractional pixels while the composable's bounds are integers.
        assertTrue("$label right ${text.getLineRight(0)} > ${text.size.width}",
            text.getLineRight(0) <= text.size.width + 1f)
        assertTrue("$label bottom ${text.getLineBottom(0)} > ${text.size.height}",
            text.getLineBottom(0) <= text.size.height + 1f)
    }

    @Test fun chapterSuggestionAtDoubleScaleLeavesThePageReadable() {
        var prepared = false
        var dismissed = false
        show {
            com.hanreader.app.reader.HardChapterPill(83, { prepared = true }, { dismissed = true })
        }
        assertWholeLine("Знакомо 83%")
        assertWholeLine("Подготовиться")
        compose.onNodeWithText("Подготовиться").performClick()
        compose.onNodeWithContentDescription("Скрыть").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(prepared && dismissed) }
    }

    @Test fun languageNamesAreWholeClickableLabelsAtDoubleScale() {
        val labels = listOf("Китайский", "Английский", "Испанский", "Японский")
        var picked = ""
        show { labels.forEach { label -> LanguageChoice(label) { picked = label } } }
        labels.forEach { label ->
            assertWholeLine(label)
            compose.onNodeWithText(label).performClick()
            compose.runOnIdle { assertEquals(label, picked) }
        }
    }

    @Test fun allFiveTabsStayVisibleAtNormalScaleWhenTheyFit() {
        show(scale = 1f) {}
        Tab.entries.forEach { assertWholeLine(it.title) }
        compose.onNodeWithText("Ещё").assertDoesNotExist()
    }

    @Test fun largeFontKeepsEveryTabReachableAndTheThreeBottomLabelsIntact() {
        show {}
        listOf("Читать", "Учить", "Ещё").forEach(::assertWholeLine)
        for (tab in listOf(Tab.DIARY, Tab.IMPORT, Tab.WORDS, Tab.TODAY, Tab.READ)) {
            if (tab != Tab.READ && tab != Tab.TODAY) compose.onNodeWithText("Ещё").performClick()
            compose.onNodeWithText(tab.title).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(tab, selected.value) }
        }
    }

    @Test fun longTitleStartsAtTwoLinesAndCanBeReadInFull() {
        val title = "Дневник путешественника по северным морям и тропическим островам"
        var opened = false
        show { HomeAction(title, "Раздел 3 из 5", "Продолжить", false) { opened = true } }
        assertEquals(2, layout(title).lineCount)
        compose.onNodeWithText("Продолжить").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened) }
        compose.onNodeWithText(title).performClick()
        assertTrue(layout(title).lineCount > 2)
    }

    @Test fun emptyVocabularyOffersReadingAndKeepsImport() {
        var read = false
        var imported = false
        show { EmptyCards(false, onRead = { read = true }, onImport = { imported = true }) }
        compose.onNodeWithText("К книгам").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Перейти к импорту").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(read && imported) }
    }
}

package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.Appearance
import com.hanreader.app.GlossMode
import com.hanreader.app.KnownWord
import com.hanreader.app.ReadingProfile
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import com.hanreader.app.ja.JaEngineTest
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.ZhContextRegressionTest
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryControlsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val previous = Languages.current
    private var speaker: Speaker? = null
    private val mark = MutableStateFlow<KnownWord?>(null)

    @After fun cleanup() {
        speaker?.close()
        Languages.current = previous
    }

    private fun show(engine: LanguageModule, text: String, word: String, mode: PinyinMode,
                     cards: List<WordCard> = emptyList()) {
        Languages.current = engine.info
        val sound = Speaker(app).also { speaker = it }
        val paragraph = engine.chapter(listOf(text), TextOptions())(text)
        val block = ReaderBlock.Text(paragraph.text, false, paragraph.tokens)
        val index = paragraph.tokens.indexOfFirst { it.text == word }
        require(index >= 0)
        compose.setContent {
            var reading by remember { mutableStateOf(mode) }
            WordSheet(Selection(0, index, index), block, engine, emptySet(), emptySet(),
                { false }, { mark }, sound,
                compact = true, onKnown = { w, known ->
                    mark.value = KnownWord(w, if (known) "manual" else "unknown", language = engine.info.tag)
                },
                onClearKnown = { mark.value = null }, highlight = null, onHighlight = { _, _, _ -> },
                onNote = { _, _ -> }, onRemoveHighlight = {}, onChange = {}, onDismiss = {},
                onReadFromHere = {}, onSave = { _, _, _, _, _ -> },
                appearance = Appearance(profile = ReadingProfile.ADAPTIVE, pinyinMode = reading, gloss = GlossMode.UNKNOWN),
                bookVoiceLabel = "Kokoro",
                onSelectiveReading = { reading = PinyinMode.UNKNOWN },
                onMeaningOnly = { mark.value = KnownWord(it, MEANING_ONLY, language = engine.info.tag) },
                writingCards = cards.groupBy { it.word })
        }
        compose.waitForIdle()
    }

    @Test fun selectiveChineseHasThreeDistinctChoicesAndLabelsEachAudioSource() {
        show(ZhContextRegressionTest.engine, "妖精看守着银行的金库。", "妖精", PinyinMode.ALL,
            listOf(WordCard(language = "zh-CN", word = "妖精", reading = "yāojing",
                translation = "нечистая сила", example = "妖精躲在洞里。", exampleTranslation = "")))
        compose.onNodeWithText("Android").assertIsDisplayed()
        compose.onNodeWithText("Знаю смысл").assertDoesNotExist()
        compose.onNodeWithText("Только незнакомые").performScrollTo().performClick()
        compose.onNodeWithText("Знаю смысл").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(MEANING_ONLY, mark.value?.source) }
        compose.onNodeWithText("Знаю").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("manual", mark.value?.source) }
        compose.onNodeWithText("Не знаю").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("unknown", mark.value?.source) }
        compose.onNodeWithText("Сравнить две фразы").performScrollTo().performClick()
        compose.onNodeWithText("妖精躲在洞里。").assertExists()
        compose.onNodeWithText("Подробнее").performScrollTo().performClick()
        compose.onNodeWithText("Произношение · Android").assertExists()
        compose.onNodeWithText("Книга · Kokoro").assertExists()
        compose.onNodeWithText("Читать отсюда").performScrollTo().assertIsDisplayed()
    }

    @Test fun japaneseInflectionsMarkTheDictionaryWordAndKeepTheActualReading() {
        show(JaEngineTest.engine, "彼女に食べさせられたケーキは美味しくなかった。", "食べさせられた",
            PinyinMode.UNKNOWN)
        compose.onNodeWithText("Знаю смысл").performScrollTo().performClick().assertIsSelected()
        compose.runOnIdle {
            assertEquals("食べる", mark.value?.word)
            assertEquals(Languages.JAPANESE.tag, mark.value?.language)
        }
        compose.onNodeWithText("Фраза в фокусе").performScrollTo().performClick()
        compose.onNodeWithText("食べさせられた — ", substring = true).assertExists()
    }
}

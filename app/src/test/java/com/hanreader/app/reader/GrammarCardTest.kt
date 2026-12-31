package com.hanreader.app.reader

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.Appearance
import com.hanreader.app.GlossMode
import com.hanreader.app.LexiconTheme
import com.hanreader.app.Speaker
import com.hanreader.app.ja.JaEngineTest
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.zh.ZhContextRegressionTest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A construction in the quick card: its meaning at once, the reason from the third meeting. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GrammarCardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val previous = Languages.current
    private var speaker: Speaker? = null

    @After fun cleanup() {
        speaker?.close()
        Languages.current = previous
    }

    private fun met(vararg texts: String): List<WordHistoryContext> = texts.map { t ->
        val at = t.indexOf("ほうがいい")
        WordHistoryContext("ほうがいい", at, at + 5, 0, 0, "Книга", "1", 0, t)
    }

    private fun show(engine: LanguageModule, text: String, word: String, meaning: String? = null, onSave: (String, String) -> Unit = { _, _ -> },
        history: ((String) -> Flow<List<WordHistoryContext>>)? = null) {
        Languages.current = engine.info
        val sound = Speaker(app).also { speaker = it }
        val paragraph = engine.chapter(listOf(text), TextOptions())(text)
        val block = ReaderBlock.Text(paragraph.text, false, paragraph.tokens)
        val index = paragraph.tokens.indexOfFirst { it.text == word }
        require(index >= 0) { paragraph.tokens.map { it.text } }
        val here = paragraph.tokens[index]
        val row = meaning?.let {
            com.hanreader.app.ai.AiCheck("check", 1L, 0, 0, "context", here.start, here.end, here.start, here.end, here.text, "", it, null,
                "high", "accepted")
        }
        compose.setContent {
            LexiconTheme {
                WordSheet(Selection(0, index, index), block, engine, emptySet(), emptySet(), { false }, { flowOf(null) }, sound,
                    compact = true, aiCheck = row, aiAvailable = row != null, aiEnabled = row != null, onKnown = { _, _ -> }, onClearKnown = {}, highlight = null, onHighlight = { _, _, _ -> },
                    onNote = { _, _ -> }, onRemoveHighlight = {}, onChange = {}, onDismiss = {}, onSave = { saved, _, translation, _, _ -> onSave(saved, translation) },
                    appearance = Appearance(gloss = GlossMode.UNKNOWN, pinyinMode = PinyinMode.UNKNOWN), grammarHistory = history)
            }
        }
        compose.waitForIdle()
    }

    private val sentence = "今日は早く寝たほうがいい。"
    private val why = "Дословно «этот вариант лучше»"

    private fun shot(name: String) {
        val root = compose.activity.window.decorView
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(image))
        File("build/screens").apply { mkdirs() }.resolve(name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun atFirstOnlyTheMeaningAndTheReasonOnRequest() {
        show(JaEngineTest.engine, sentence, "ほうがいい") { flowOf(met("行かないほうがいい。")) }
        compose.onNodeWithText("лучше бы").assertExists()
        compose.onNodeWithText("Грамматика · глагол на -た или -ない + ほうがいい").assertExists()
        compose.onNodeWithText(why, substring = true).assertDoesNotExist()
        compose.onNodeWithText("Почему так").performScrollTo().performClick()
        compose.onNodeWithText(why, substring = true).assertExists()
        compose.onNodeWithText("行かないほうがいい。").assertExists()
        compose.waitForIdle()
        shot("ja_grammar_card.png")
    }

    @Test fun fromTheThirdMeetingTheReasonOpensByItself() {
        var asked = ""
        show(JaEngineTest.engine, sentence, "ほうがいい") { key ->
            asked = key
            flowOf(met(sentence, "行かないほうがいい。", "休んだほうがいい。", "飲まないほうがいい。"))
        }
        assertEquals("～ほうがいい", asked)
        compose.onNodeWithText(why, substring = true).assertExists()
        compose.onNodeWithText("行かないほうがいい。").assertExists()
        compose.onNodeWithText("休んだほうがいい。").assertExists()
        compose.onNodeWithText("飲まないほうがいい。").assertDoesNotExist() // two are enough
        compose.onNodeWithText("Свернуть").performScrollTo().performClick()
        compose.onNodeWithText(why, substring = true).assertDoesNotExist()
    }

    @Test fun withoutHistoryNothingIsHeldBack() {
        show(JaEngineTest.engine, sentence, "ほうがいい")
        compose.onNodeWithText(why, substring = true).assertExists()
    }

    @Test fun aParticleAndTheEndingsAreExplainedInOneLine() {
        show(JaEngineTest.engine, "学校に行きませんでした。", "に")
        compose.onNodeWithText("Куда.").assertExists()
    }

    @Test fun theEndingsOfAVerbAreInTheQuickCard() {
        show(JaEngineTest.engine, "学校に行きませんでした。", "行きませんでした")
        compose.onNodeWithText("Форма: вежливая форма (-ます) · отрицание", substring = true).assertExists()
        compose.onNodeWithText("Грамматика", substring = true).assertDoesNotExist()
    }

    /** 動く is saved, so its card says «двигаться», though the feet of the sentence «не двигаются». */
    @Test fun theCardIsSavedWithTheMeaningOfItsOwnForm() {
        var saved: Pair<String, String>? = null
        show(JaEngineTest.engine, "でも、足が動きません。", "動きません", meaning = "не двигаются",
            onSave = { word, translation -> saved = word to translation })
        compose.onAllNodesWithText("не двигаются", substring = true).onFirst().assertExists()
        compose.onNodeWithText("Изучать").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("動く" to "двигаться; передвигаться", saved)
    }

    @Test fun aChineseConstructionIsInTheQuickCardToo() {
        show(ZhContextRegressionTest.engine, "虽然很累，但是他还在工作。", "虽然") { flowOf(emptyList()) }
        compose.onNodeWithText("Грамматика · 虽然 … 但是", substring = true).assertExists()
        compose.onNodeWithText("Почему так").assertExists()
    }

    @Test fun whatTheEndingsAddIsWrittenOverTheWord() {
        assertEquals("не приходить", withPrefix("не", "приходить"))
        assertEquals("не приходить", withPrefix("не", "не приходить"))
        assertEquals("нет", withPrefix("=нет", "есть"))
        assertEquals("приходить", withPrefix(null, "приходить"))
        assertEquals("", withPrefix("не", ""))
    }
}

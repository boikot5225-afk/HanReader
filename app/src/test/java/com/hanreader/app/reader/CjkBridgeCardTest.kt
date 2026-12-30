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
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The word of the other language in the card of a word. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CjkBridgeCardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val previous = Languages.current
    private var speaker: Speaker? = null

    @After fun cleanup() {
        speaker?.close()
        Languages.current = previous
    }

    private fun show(engine: LanguageModule, text: String, word: String, bridge: Boolean = true, clear: Boolean = false) {
        Languages.current = engine.info
        val sound = Speaker(app).also { speaker = it }
        val paragraph = engine.chapter(listOf(text), TextOptions())(text)
        val block = ReaderBlock.Text(paragraph.text, false, paragraph.tokens)
        val index = paragraph.tokens.indexOfFirst { it.text == word }
        require(index >= 0) { paragraph.tokens.map { it.text } }
        compose.setContent {
            LexiconTheme {
                WordSheet(Selection(0, index, index), block, engine, emptySet(), emptySet(), { false }, { flowOf(null) }, sound,
                    compact = true, onKnown = { _, _ -> }, onClearKnown = {}, highlight = null, onHighlight = { _, _, _ -> },
                    onNote = { _, _ -> }, onRemoveHighlight = {}, onChange = {}, onDismiss = {}, onSave = { _, _, _, _, _ -> },
                    appearance = Appearance(gloss = GlossMode.UNKNOWN, pinyinMode = PinyinMode.UNKNOWN, cjkBridge = bridge),
                    clearThroughChinese = clear)
            }
        }
        compose.waitForIdle()
    }

    @Test fun aJapaneseFalseFriendIsMarked() {
        show(JaEngineTest.engine, "昨日、手紙を書いた。", "手紙")
        compose.waitUntilExactlyOneExists(hasText("Ложный друг"), 20_000)
        compose.onNodeWithText("По-китайски 手纸 shǒu zhǐ").assertExists()
        compose.onNodeWithText("Там это «туалетная бумага», а здесь «письмо»").assertExists()
    }

    @Test fun theUsualChineseWordIsUnderThePair() {
        show(JaEngineTest.engine, "白黒の写真を見た。", "写真")
        compose.waitUntilExactlyOneExists(hasText("По-китайски обычно 照片 zhào piàn"), 20_000)
        compose.onNodeWithText("Там: «портрет, фотосессия». Совпадает не во всём").assertExists()
        val root = compose.activity.window.decorView
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(image))
        File("build/screens").apply { mkdirs() }.resolve("cjk_usual.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun twoUsualWordsAreToldApart() {
        show(JaEngineTest.engine, "町で偉い人に会った。", "偉い")
        compose.waitUntilExactlyOneExists(hasText("По-китайски обычно 伟大 wěi dà (", substring = true), 20_000)
        compose.onNodeWithText("厉害 lì hai (", substring = true).assertExists()
    }

    @Test fun aWordClearFromChineseSaysWhyItHasNoTranslation() {
        show(JaEngineTest.engine, "公園で動物を見た。", "動物", clear = true)
        compose.waitUntilExactlyOneExists(hasText("По-китайски 动物 dòng wù"), 20_000)
        compose.onNodeWithText("Значение то же").assertExists()
        compose.onNodeWithText("Смысл знаком по китайскому, перевод скрыт", substring = true).assertExists()
        compose.onNodeWithText("Подробнее").performScrollTo().performClick()
        compose.onNodeWithText("動 dòng → どう", substring = true).assertExists()
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(image))
        File("build/screens").apply { mkdirs() }.resolve("cjk_card.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun aChineseWordShowsItsJapanesePair() {
        show(ZhContextRegressionTest.engine, "他买了一辆汽车。", "汽车")
        compose.waitUntilExactlyOneExists(hasText("Ложный друг"), 20_000)
        compose.onNodeWithText("По-японски 汽車 きしゃ").assertExists()
    }

    @Test fun theSwitchTurnsItOff() {
        show(JaEngineTest.engine, "昨日、手紙を書いた。", "手紙", bridge = false)
        Thread.sleep(500)
        compose.waitForIdle()
        compose.onNodeWithText("Ложный друг").assertDoesNotExist()
        compose.onNodeWithText("По-китайски", substring = true).assertDoesNotExist()
    }
}

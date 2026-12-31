package com.hanreader.app.writing

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.hanreader.app.cjk.CjkBridgeTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ChineseLinkUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val signs = File("src/main/assets/cjk/writing.tsv").useLines { ChineseWriting.read(it) }
    private val lexicon = JaSignLexicon(File("src/main/assets/ja/kanji.tsv").useLines { KanjiTable.read(it) })

    private fun shot(name: String) {
        val root = compose.activity.window.decorView
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(image))
        File("build/screens").apply { mkdirs() }.resolve(name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun knownSignsAreOfferedForACheckFirst() {
        val link = ChineseWriting(signs, listOf("学", "山", "时").associateWith {
            HanziProfile(skills = mapOf(HanziSkill.Memory to HanziSkillProgress(3, 3, 1L)))
        })
        var started = emptyList<HanziDrill>()
        compose.setContent { MaterialTheme { Surface {
            FormsPanel(Modifier.fillMaxSize(), CjkBridgeTest.bridge.forms, lexicon, emptyMap(), onSelect = {}, onStart = { started = it }, link = link)
        } } }
        compose.onNodeWithText("Уже умеешь из китайского: 2").assertIsDisplayed()
        compose.waitForIdle()
        shot("ja_writing_through_chinese.png")
        compose.onNodeWithText("Проверить").performClick()
        assertEquals(setOf("学", "山"), started.map { it.subject }.toSet())
        assertTrue(started.all { it.type == HanziDrillType.Memory })
    }

    @Test fun theNoteShowsBothDrawings() {
        compose.setContent { MaterialTheme { Surface { CompositionLocalProvider(LocalWritingScript provides WritingScript.JAPANESE) {
            androidx.compose.foundation.layout.Column {
                ChineseSignNote(signs.getValue("海"), written = false)
                ChineseSignNote(signs.getValue("学"), written = true)
            }
        } } } }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Китайский · 10 черт").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Японский · 9 черт").assertExists()
        compose.onNodeWithText("По-китайски 海 hǎi · почти так же").assertExists()
        compose.onNodeWithText("По-китайски 学 xué · пишется так же").assertExists()
        compose.onNodeWithText("Ты уже пишешь его по-китайски, осталось проверить.").assertExists()
        shot("ja_writing_note.png")
    }
}

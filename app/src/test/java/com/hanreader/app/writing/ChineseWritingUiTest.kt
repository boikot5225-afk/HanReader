package com.hanreader.app.writing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.WordCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Replay bundled Chinese medians through the pad and check the persisted grade. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class ChineseWritingUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val script = WritingScript.CHINESE
    private val wei = WordCard(id = 1, language = script.languageTag, word = "未", reading = "wèi",
        translation = "ещё не", example = "", exampleTranslation = "")
    private val heaven = wei.copy(word = "天", reading = "tiān", translation = "небо")

    @Test fun memoryDistinguishesTheTopHorizontals() = checkConfusion(wei, "末", HanziSkill.Memory)

    @Test fun dictationDistinguishesTheTopHorizontals() = checkConfusion(wei, "末", HanziSkill.Dictation)

    @Test fun memoryDetectsTheExtraCrossing() = checkConfusion(heaven, "夫", HanziSkill.Memory)

    @Test fun correctDictationCreditsOnlyDictation() {
        val profile = submit(wei, "未", HanziSkill.Dictation)
        assertEquals(1, profile.skill(HanziSkill.Dictation).attempts)
        assertEquals(1, profile.skill(HanziSkill.Dictation).successes)
        assertEquals(0, profile.skill(HanziSkill.Memory).attempts)
        assertNull(profile.correction)
    }

    @Test fun correctMemoryCreditsOnlyMemory() {
        val profile = submit(heaven, "天", HanziSkill.Memory)
        assertEquals(1, profile.skill(HanziSkill.Memory).attempts)
        assertEquals(1, profile.skill(HanziSkill.Memory).successes)
        assertEquals(0, profile.skill(HanziSkill.Dictation).attempts)
        assertNull(profile.correction)
    }

    @Test fun hintKeepsTheInkWithoutCreditingIndependentRecall() {
        val profile = submit(wei, "未", HanziSkill.Memory, hint = true)
        compose.onNodeWithText("Написано с подсказкой").assertExists()
        assertEquals(1, profile.hintsUsed)
        assertEquals(0, profile.skill(HanziSkill.Memory).successes)
        assertNull(profile.correction)
    }

    private fun checkConfusion(target: WordCard, written: String, skill: HanziSkill) {
        val profile = submit(target, written, skill)
        assertEquals(1, profile.skill(skill).attempts)
        assertEquals(0, profile.skill(skill).successes)
        assertEquals(HandwritingIssue.Confusion, profile.correction?.issue)
        assertEquals(skill, profile.correction?.skill)
        assertEquals(written, profile.correction?.confusedWith)
    }

    private fun awaitText(label: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun submit(target: WordCard, written: String, skill: HanziSkill, hint: Boolean = false): HanziProfile {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val strokes = runBlocking { checkNotNull(HanziStrokeDataRepository.get(context, script).load(written)).medians }
        val choice = if (skill == HanziSkill.Dictation) "Диктант" else "По памяти"
        compose.setContent {
            HanziStudyScreen(initialSign = target.word, cards = listOf(target), script = script, onClose = {})
        }
        awaitText(choice)
        compose.onNodeWithText(choice).performScrollTo().performClick()
        val description = "Поле для самостоятельного письма"
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        val pad = compose.onNodeWithContentDescription(description)
        strokes.forEach { stroke ->
            pad.performTouchInput {
                fun point(p: StrokePoint) = Offset(p.x * width, p.y * height)
                down(point(stroke.first()))
                for (p in stroke.drop(1)) moveTo(point(p))
                up()
            }
        }
        if (hint) {
            compose.onNodeWithText("Подсказка").performClick()
            awaitText("Следующая подсказка")
            awaitText("Проверить")
        }
        compose.onNodeWithText("Проверить").performClick()
        // The check button disappears while grading is still in progress.
        awaitText("Следующее задание")
        return compose.runOnIdle { HanziProgressStore(context, script).all().getValue(target.word) }
    }
}

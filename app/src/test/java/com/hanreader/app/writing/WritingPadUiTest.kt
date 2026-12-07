package com.hanreader.app.writing

import android.graphics.Path
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class WritingPadUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun bundledComplexStrokesStillMatchWithSmallHandwritingDeviations() {
        ZipFile(File("src/main/assets/hanzi/hanzi-strokes.zip")).use { archive ->
            for (char in "一月用股永飛学學手杖風心走我") {
                val medians = archive.mediansFor(char)
                for ((i, model) in medians.withIndex()) {
                    val drawn = model.mapIndexed { j, point ->
                        point.copy(x = point.x + .010f, y = point.y + if (j % 2 == 0) .002f else -.002f)
                    }
                    assertEquals("$char ${i + 1}", StrokeIssue.Correct, StrokeMatcher.evaluate(drawn, i, medians).issue)
                }
            }
        }
    }

    @Test fun recognizesCurvesRecordedDuringWritingReview() {
        ZipFile(File("src/main/assets/hanzi/hanzi-strokes.zip")).use { archive ->
            val attempts = listOf(
                Triple('股', 4, listOf(280 to 444, 278 to 442, 285 to 452, 292 to 473, 292 to 509,
                    281 to 542, 241 to 587)),
                Triple('牌', 0, listOf(152 to 449, 148 to 448, 144 to 463, 149 to 499, 150 to 552,
                    136 to 606, 111 to 644, 91 to 681)),
            )
            for ((character, index, input) in attempts) {
                val medians = archive.mediansFor(character)
                // Touch positions from the screen recording at half resolution.
                val drawn = input.map { (x, y) -> StrokePoint((x - 80) / 380f, (y - 381) / 380f) }
                for (tracing in listOf(false, true)) {
                    fun check(points: List<StrokePoint>) = StrokeMatcher.evaluate(
                        points, index, medians, listOf(index), medians.indices.drop(index), tracing,
                    ).issue
                    assertEquals("$character ${index + 1}, tracing=$tracing", StrokeIssue.Correct, check(drawn))
                    assertTrue(check(drawn.reversed()) != StrokeIssue.Correct)
                    assertTrue(check(drawn.take(2)) != StrokeIssue.Correct)
                }
            }
        }
    }

    private fun ZipFile.mediansFor(character: Char): List<List<StrokePoint>> {
        val entry = getEntry("characters/${character.code.toString(16).uppercase()}.json")
        val json = JSONObject(getInputStream(entry).bufferedReader().use { it.readText() })
        val raw = json.getJSONArray("medians")
        return (0 until raw.length()).map { i ->
            val points = raw.getJSONArray(i)
            (0 until points.length()).map { j ->
                val point = points.getJSONArray(j)
                StrokePoint(point.getInt(0) / 1024f, (900 - point.getInt(1)) / 1024f)
            }
        }
    }

    @Test fun verticalAndSlowStrokesStayOnThePadInsideAScrollableSheet() {
        val state = WritingPadState()
        compose.runOnUiThread {
            state.prepareLoading("小")
            val medians = listOf(
                listOf(StrokePoint(.5f, .22f), StrokePoint(.5f, .80f)),
                listOf(StrokePoint(.2f, .72f), StrokePoint(.2f, .29f)),
                listOf(StrokePoint(.72f, .50f), StrokePoint(.77f, .55f)),
            )
            state.installData("小", HanziCharacterData("小", medians.map { Path() }, medians))
        }
        var scrollOffset = -1
        compose.setContent {
            val scroll = rememberScrollState()
            scrollOffset = scroll.value
            Column(Modifier.height(340.dp).verticalScroll(scroll)) {
                Box(Modifier.size(240.dp).testTag("writing-pad").captureWritingStrokes(state))
                Spacer(Modifier.height(400.dp))
            }
        }
        val pad = compose.onNodeWithTag("writing-pad")
        pad.performTouchInput { swipe(Offset(width * .5f, height * .22f), Offset(width * .5f, height * .80f)) }
        compose.runOnIdle {
            assertEquals(1, state.completedStrokeCount)
            assertEquals(0, scrollOffset)
        }
        pad.performTouchInput {
            down(Offset(width * .2f, height * .72f))
            advanceEventTime(400)
            moveTo(Offset(width * .2f, height * .45f))
            moveTo(Offset(width * .2f, height * .29f))
            up()
        }
        pad.performTouchInput { swipe(Offset(width * .72f, height * .50f), Offset(width * .77f, height * .55f)) }
        compose.runOnIdle {
            assertEquals(0, scrollOffset)
            assertEquals(3, state.completedStrokeCount)
            assertTrue(state.isComplete)
        }
    }

    @Test fun hintStillAcceptsAStrokeCopiedBesideTheGuide() {
        val state = WritingPadState()
        val median = listOf(StrokePoint(.2f, .5f), StrokePoint(.8f, .5f))
        compose.runOnUiThread {
            state.prepareLoading("一")
            state.installData("一", HanziCharacterData("一", listOf(Path()), listOf(median)))
            state.revealHint()
            state.begin(StrokePoint(.24f, .6f), 0L)
            state.append(StrokePoint(.5f, .61f), 40L)
            state.append(StrokePoint(.78f, .6f), 80L)
            state.finish()
        }
        compose.runOnIdle { assertTrue(state.isComplete) }
    }

    @Test fun aSecondFingerDoesNotBreakTheStroke() {
        val state = WritingPadState()
        compose.runOnUiThread {
            state.prepareLoading("一")
            val median = listOf(StrokePoint(.2f, .5f), StrokePoint(.8f, .5f))
            state.installData("一", HanziCharacterData("一", listOf(Path()), listOf(median)))
        }
        compose.setContent { Box(Modifier.size(240.dp).testTag("writing-pad").captureWritingStrokes(state)) }
        compose.onNodeWithTag("writing-pad").performTouchInput {
            down(0, Offset(width * .2f, height * .5f))
            moveTo(0, Offset(width * .4f, height * .5f))
            down(1, Offset(width * .9f, height * .9f))
            moveTo(0, Offset(width * .6f, height * .5f))
            up(1)
            moveTo(0, Offset(width * .8f, height * .5f))
            up(0)
        }
        compose.runOnIdle { assertTrue(state.isComplete) }
    }

    @Test fun recallHidesTheAnswerAndReportsOneResultForTheWholeWord() {
        checkRecall(revealHint = false)
    }

    @Test fun hintForTheFirstCharacterMakesTheWholeWordAssisted() {
        checkRecall(revealHint = true)
    }

    @Test fun tracingUpdatesTheStrokeCountAndAdvancesToTheNextCharacter() {
        val characters = ZipFile(File("src/main/assets/hanzi/hanzi-strokes.zip")).use { archive ->
            "钉子".map { char ->
                val medians = archive.mediansFor(char)
                HanziCharacterData(char.toString(), medians.map { Path() }, medians)
            }
        }
        compose.setContent { WritingTraceInput(characters) }
        val pad = compose.onNodeWithContentDescription("Поле для обводки")
        for (character in characters) {
            val total = character.medians.size
            compose.onNodeWithContentDescription("Черт: 0 из $total").assertExists()
            for ((index, stroke) in character.medians.withIndex()) {
                pad.performTouchInput {
                    fun point(p: StrokePoint) = Offset(p.x * width, p.y * height)
                    down(point(stroke.first()))
                    for (p in stroke.drop(1)) moveTo(point(p))
                    up()
                }
                if (index + 1 < total) {
                    compose.onNodeWithContentDescription("Черт: ${index + 1} из $total").assertExists()
                }
            }
            compose.mainClock.advanceTimeBy(600)
        }
        compose.onNodeWithText("Обвести ещё раз").assertExists().performClick()
        compose.onNodeWithContentDescription("Черт: 0 из 7").assertExists()
    }

    @Test fun freeWritingKeepsTheOriginalStrokesAndStoresThemSeparately() {
        val ink = FreeInk()
        compose.setContent { FreeHanziPad(ink, Modifier.size(240.dp), enabled = true) }
        val pad = compose.onNodeWithContentDescription("Поле для самостоятельного письма")
        pad.performTouchInput {
            down(Offset(width * .2f, height * .35f))
            moveTo(Offset(width * .5f, height * .45f))
            moveTo(Offset(width * .8f, height * .30f))
            up()
        }
        pad.performTouchInput {
            swipe(Offset(width * .7f, height * .2f), Offset(width * .7f, height * .75f))
        }
        val actual = compose.runOnIdle {
            assertEquals(2, ink.strokes.size)
            assertTrue(ink.strokes[0].any { it.y in .44f..0.46f })
            assertTrue(ink.strokes[1].all { it.x in .69f..0.71f })
            ink.strokes.toList()
        }
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = HanziProgressStore(context)
        val profile = HanziProfile(goal = HanziGoal.Write).record(HanziSkill.Memory, HandwritingIssue.Missing, "青", null, 1234)
        store.save("请", profile)
        store.rememberInk("请", actual)
        assertEquals(profile, HanziProgressStore(context).all()["请"])
        assertEquals(actual, HanziProgressStore(context).ink("请"))
        assertNull(store.all()["清"])
    }

    @Test fun wholeSignComparisonDistinguishesTheTwoHorizontalsOfWeiAndMo() {
        ZipFile(File("src/main/assets/hanzi/hanzi-strokes.zip")).use { archive ->
            val wei = archive.mediansFor('未')
            val mo = archive.mediansFor('末')
            val trial = WholeHanziMatcher.check(mo, wei)
            val alternative = HanziCharacterData("末", mo.map { Path() }, mo)
            assertEquals("末", WholeHanziMatcher.closerAlternative(mo, trial, listOf(alternative)))
            assertNull(WholeHanziMatcher.closerAlternative(wei, WholeHanziMatcher.check(wei, wei), listOf(alternative)))
        }
    }

    private fun checkRecall(revealHint: Boolean) {
        val answers = mutableListOf<Boolean>()
        val stroke = listOf(StrokePoint(.2f, .5f), StrokePoint(.8f, .5f))
        val character = HanziCharacterData("一", listOf(Path()), listOf(stroke))
        // The pad must reset even when consecutive characters are identical.
        val word = listOf(character, character)
        compose.setContent { WritingRecallInput(word) { answers += it } }
        compose.onNodeWithText("一", useUnmergedTree = true).assertDoesNotExist()
        if (revealHint) compose.onNodeWithText("Подсказка").performClick()
        val canvas = compose.onNodeWithContentDescription("Поле для письма")
        repeat(2) { index ->
            canvas.performTouchInput { swipe(Offset(width * .2f, height * .5f), Offset(width * .8f, height * .5f)) }
            compose.mainClock.advanceTimeBy(600)
            compose.runOnIdle {
                assertEquals(if (index == 0) emptyList() else listOf(!revealHint), answers)
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle { assertEquals(listOf(!revealHint), answers) }
    }
}

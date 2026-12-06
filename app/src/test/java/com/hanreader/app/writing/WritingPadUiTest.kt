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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xhdpi")
class WritingPadUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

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
}

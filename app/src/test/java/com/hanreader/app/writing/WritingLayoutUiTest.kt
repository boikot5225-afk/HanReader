package com.hanreader.app.writing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h568dp-xhdpi")
class WritingLayoutUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun smallPhoneAllowsDrawingAndReachingControlsBelowALongTranslation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val speaker = Speaker(context)
        val script = WritingScript.CHINESE
        val card = WordCard(-1, script.languageTag, "晴", "qíng", "ясный", "雨停了，天晴了。",
            "После продолжительного дождя наконец прояснилось. ".repeat(12))
        val lesson = HanziWordReview(listOf(card), speaker, AutoSpeechMode.OFF, bookTitle = "Небо") { _, _ ->
            error("An exercise from a book must not grade the deck")
        }
        try {
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.35f)) {
                    HanziStudyScreen(cards = listOf(card), script = script, wordReview = lesson, onClose = {})
                }
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithText("Диктант по смыслу").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Диктант по смыслу").performScrollTo().performClick()
            val desc = "Поле для самостоятельного письма"
            compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription(desc).fetchSemanticsNodes().isNotEmpty() }
            val pad = compose.onNodeWithContentDescription(desc).performScrollTo().assertIsDisplayed()
            assertTrue(pad.getUnclippedBoundsInRoot().let { it.bottom - it.top } >= 200.dp)
            val model = runBlocking { checkNotNull(HanziStrokeDataRepository.get(context, script).load("晴")) }
            for (stroke in model.medians) pad.performTouchInput {
                fun point(p: StrokePoint) = Offset(p.x * width, p.y * height)
                down(point(stroke.first()))
                for (p in stroke.drop(1)) moveTo(point(p))
                up()
            }
            compose.onNodeWithText("Проверить").performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Следующее задание").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Следующее задание").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Форма верная · без зачёта диктанта").assertExists()
        } finally {
            speaker.close()
        }
    }
}

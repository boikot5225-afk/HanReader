package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OutcomeBreakdownTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val language = "zh-CN"

    @Before @After fun clearPractice() { TransferStore.prefs(app).edit().clear().commit() }

    @Test fun recognitionRecallAndUseStayDistinctAfterRestoreAndReset() {
        val enrolled = SenseProgress().enroll(0)
        val helped = enrolled.begin(enrolled.due)!!.answer(true, true, Aid.MEANING.bit, true)
        val guessed = helped.begin(helped.due)!!.answer(true, false, 0, false)
        val solo = guessed.begin(guessed.due)!!.answer(true, true, 0, true)
        val skipped = solo.begin(solo.due)!!.state
        val review = skipped.begin(solo.due)!!.answer(true, true, 0, true)
            .phraseAttempt(communicated = true, target = false)
            .production(true)
        TransferStore.change(app, language) { it.update("zh-postpone", review) }
        val backup = TransferStore.export(app)
        clearPractice()
        TransferStore.restore(app, backup)
        compose.setContent {
            MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { OutcomesPanel(language) } }
        }
        fun see(text: String) = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        see("Узнал значение среди вариантов · 4 из 4 · 100%")
        see("Вспомнил до вариантов без помощи · 2 из 3 · 66%")
        see("Употребил выражение до примера · 0 из 1 · 0%")
        see("Через 6–8 дней без помощи · нет попыток")
        see("Подробнее по навыкам").performClick()
        see("Передал смысл до примера, в том числе другими словами · 1 из 1 · 100%")
        see("Своя фраза после разбора по самооценке · 1 из 1 · 100%")
        see("Без ответа при первом открытии отложенной проверки · 1")
        see("Очистить результаты практики").performClick()
        compose.onNodeWithText("Очистить").performClick()
        see("Вспомнил до вариантов без помощи · нет попыток")
        compose.runOnIdle { Assert.assertEquals(TransferProgress(), TransferStore.read(TransferStore.prefs(app), language)) }
    }
}

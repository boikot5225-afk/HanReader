package com.hanreader.app.writing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.reader.ZhEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
class HanziFamilyLessonUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aVoluntarySecondRoundStartsWithTheMistake() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val graph = HanziComponents.read(sequenceOf("晴\t⿰日青\t日\t0,1\t日|青", "情\t⿰忄青\t忄\t0,1\t忄|青"))
        val lexicon = runBlocking { ZhSignLexicon(ZhEngine.warmUp(context).await()) }
        val resources = StudyResources(graph, lexicon, emptyMap())
        compose.setContent { HanziFamilyLesson("晴", resources, emptySet()) }
        compose.onNodeWithText("Изучить семейство 青").performClick()
        compose.onNodeWithText("Потренироваться").performClick()
        val sunny = familyExamples.getValue("晴").gap
        val weatherFirst = compose.onAllNodesWithText(sunny).fetchSemanticsNodes().isNotEmpty()
        val firstPrompt = if (weatherFirst) sunny else familyExamples.getValue("情").gap
        val secondSign = if (weatherFirst) "情" else "晴"
        compose.onNodeWithText(secondSign).performScrollTo().performClick()
        compose.onNodeWithText("Дальше").performClick()
        compose.onNodeWithText(secondSign).performScrollTo().performClick()
        compose.onNodeWithText("К разбору").performClick()
        compose.onNodeWithText("Верно с первой попытки · 1 из 2").assertExists()
        compose.onNodeWithText("Потренироваться").performClick()
        compose.onNodeWithText(firstPrompt).assertExists()
    }

    @Test fun familiesReportVisibleSignsAndOfferGuidedCopyOnlyAfterFeedback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resources = runBlocking {
            StudyResources(HanziComponents.load(context, WritingScript.CHINESE),
                ZhSignLexicon(ZhEngine.warmUp(context).await()), emptyMap())
        }
        val family = hanziFamily("请", resources, emptySet())!!
        val seen = mutableSetOf<String>()
        var copied: String? = null
        compose.setContent {
            HanziFamilyLesson("请", resources, emptySet(), onShow = { seen.addAll(it) }, onCopy = { copied = it })
        }
        compose.onNodeWithText("Изучить семейство 青").performClick()
        compose.onNodeWithText("Другой слог").performScrollTo().assertIsDisplayed()
        assertTrue(seen.containsAll(listOf("青", "情", "晴", "请", "猜", "忄", "日")))
        compose.onNodeWithText("Потренироваться").performClick()
        compose.onNodeWithText("Написать по образцу", substring = true).assertDoesNotExist()
        val options = family.members.filter { member ->
            compose.onAllNodesWithText(member.sign).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(options.size >= 2)
        val answer = options.single { member ->
            val prompt = member.example?.gap ?: "У какого знака смысловая часть ${member.componentLabel}?"
            compose.onAllNodesWithText(prompt).fetchSemanticsNodes().isNotEmpty()
        }
        val wrong = options.first { it != answer }
        compose.onNodeWithText(wrong.sign).performScrollTo().performClick()
        compose.onNodeWithText("Нужен знак ${answer.sign}").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Написать по образцу · ${answer.sign}").performScrollTo().performClick()
        compose.onNodeWithText("Изучить семейство 青").assertIsDisplayed()
        assertEquals(answer.sign, copied)
    }
}

package com.hanreader.app.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.hanreader.app.Appearance
import com.hanreader.app.GlossMode
import com.hanreader.app.HanFont
import com.hanreader.app.glyphLocale
import com.hanreader.app.ReaderTheme
import com.hanreader.app.lang.Languages
import com.hanreader.app.zh.TokenKind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderTypographyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun japaneseFaceAndResetLeaveLatinFontsAlone() {
        val ja = Languages.JAPANESE
        val defaults = Appearance(latinFont = HanFont.LORA)
        val zh = Languages.CHINESE
        val chosen = defaults.withReaderFont(zh, HanFont.KAI)
        val spec = ReaderTheme.PAPER.spec
        // The Chinese faces have no kana: Japanese is never set in them, and the choice for Chinese stays.
        assertEquals(HanFont.SYSTEM, chosen.hanFontFor(spec, ja))
        assertEquals(HanFont.SYSTEM, defaults.hanFontFor(spec, ja))
        assertEquals(HanFont.KAI, chosen.hanFontFor(spec, zh))
        assertEquals(HanFont.LORA, chosen.hanFontFor(spec, Languages.ENGLISH))
        assertEquals(defaults, chosen.withReaderFont(zh, null))
        assertEquals(listOf(HanFont.SYSTEM), HanFont.offered(ja))
        assertEquals("ja", glyphLocale(ja)!!.first().language)
        assertEquals(null, glyphLocale(zh))
        assertTrue("の" in HanFont.SYSTEM.sampleFor(ja))
        assertEquals("Rain", HanFont.LORA.sampleFor(Languages.ENGLISH))
        assertEquals("Lluvia", HanFont.LORA.sampleFor(Languages.SPANISH))
    }

    @Test fun previewShowsOnlyConfiguredWordsInEachChannel() {
        for (language in listOf(Languages.JAPANESE, Languages.CHINESE, Languages.ENGLISH, Languages.SPANISH)) {
            val preview = AppearancePreview(language)
            val known = checkNotNull(preview.known)
            val target = preview.recommended.keys.single()
            assertEquals(language.appearanceSample, preview.sample.tokens.joinToString("") { it.text })
            for (t in preview.sample.tokens) assertEquals(t.text, language.appearanceSample.substring(t.start, t.end))
            assertTrue(preview.sample.tokens.any { it.text == known })
            assertTrue(preview.sample.tokens.any { it.text == target })
            assertNull(preview.translations(GlossMode.OFF))
            assertFalse(known in preview.translations(GlossMode.UNKNOWN)!!)
            assertEquals(setOf(target), preview.translations(GlossMode.RECOMMENDED)!!.keys)
            assertNull(preview.hiddenReadings(PinyinMode.ALL))
            assertTrue(known in preview.hiddenReadings(PinyinMode.UNKNOWN)!!)
            assertTrue(target !in preview.hiddenReadings(PinyinMode.RECOMMENDED)!!)
            assertTrue((preview.newWords.keys - target).all { it in preview.hiddenReadings(PinyinMode.RECOMMENDED)!! })
        }
    }

    @Test fun trialIsBoundedAndDoesNotChangeWhichHintsAreVisible() {
        val a = Appearance(fontSize = 33, glossScale = 0.70f, lineSpacing = 0.88f, margin = 9,
            gloss = GlossMode.UNKNOWN, pinyinMode = PinyinMode.RECOMMENDED)
        val trial = ReaderAdjustment.entries.fold(a) { next, adjustment -> adjustment.applyTo(next) }
        assertEquals(a.copy(fontSize = 34, pinyinScale = 0.5f + 0.04f, margin = 8,
            lineSpacing = 0.9f, highContrastHints = true), trial)
        assertFalse(a.highContrastHints)
    }

    @Test fun smallTextAndEveryToneReachFourAndAHalfOnEveryPageBackground() {
        fun contrast(fg: Color, bg: Color): Float {
            val a = fg.luminance()
            val b = bg.luminance()
            return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        }
        for (theme in ReaderTheme.entries.filterNot { it == ReaderTheme.AUTO }) {
            val spec = theme.spec
            val colors = rubyColors(Appearance(), spec)
            val tones = if (spec.dark) Tones.DARK else Tones.LIGHT
            val fills = listOf(
                colors.wordBackground(true, true, true, true, Color.Yellow),
                colors.wordBackground(false, true, true, true, Color.Yellow),
                colors.wordBackground(false, false, true, true, Color.Yellow),
                colors.wordBackground(false, false, true, false, Color.Yellow)
            ) + Highlights.COLORS.map { colors.wordBackground(false, false, false, false, it) }
            for (fill in fills) for (ink in tones + colors.text) {
                val bg = checkNotNull(fill).compositeOver(spec.background)
                assertTrue(theme.name, contrast(ink, bg) >= 4.5f)
            }
            for (ink in tones + listOf(colors.gloss, colors.pinyin, colors.saved, colors.note)) {
                assertTrue(theme.name, contrast(ink, spec.background) >= 4.5f)
            }
            for (mark in Highlights.COLORS) {
                assertTrue(theme.name, contrast(colors.annotationInk(mark), spec.background) >= 3f)
            }
            val increased = rubyColors(Appearance(highContrastHints = true), spec)
            assertEquals(colors.text, increased.gloss)
            assertEquals(colors.text, increased.pinyin)
            assertEquals(colors.text, increased.savedReading)
        }
    }

    @Test fun crowdedLinesShowWholeHintsOrAnchoredMarkersAndKeepTheirGeometry() {
        val words = listOf("明", "白", "晴", "空", "雨", "雪", "月", "星")
        val tokens = words.mapIndexed { i, word -> RToken(word, "chuāng", TokenKind.HAN, i, i + 1, true) }
        val hints = words.associateWith { "очень длинное значение, которое не поместится" } + ("晴" to "я")
        val spec = ReaderTheme.CLASSIC.spec
        var checked = false
        compose.setContent {
            val a = Appearance(fontSize = 34, glossScale = 0.7f, pinyinScale = 0.7f)
            val metrics = rememberRubyMetrics(rememberTextMeasurer(), a, spec, spec.defaultHanFont.family)
            val width = with(LocalDensity.current) { 268.dp.toPx() }
            SideEffect {
                fun measure(hidden: Set<String>?, translations: Map<String, String>) =
                    layout(tokens, width, metrics, false, true, hidden, 3f, 8f, true, false, translations)
                val pending = measure(null, emptyMap())
                val ready = measure(words.toSet(), hints)
                val narrow = pending.items.first().width + metrics.emWidth * 0.5f
                val first = layout(tokens.take(1), narrow, metrics, false, true, null, 3f, 8f, true, true, hints)
                assertTrue(first.items.single().let { it.x + it.width <= narrow })
                assertTrue(first.glosses.single().anchor < narrow)
                assertEquals(pending.height, ready.height, 0f)
                assertEquals(pending.items.map { it.x to it.lineTop }, ready.items.map { it.x to it.lineTop })
                assertTrue(ready.items.all { it.pinyinLayout == null })
                assertEquals(tokens.size, ready.glosses.size)
                assertTrue(ready.glosses.any { it.compact })
                assertTrue(ready.glosses.any { !it.compact })
                for (g in ready.glosses) {
                    assertTrue(g.x >= 0 && g.x + g.layout.size.width <= width + 0.01f)
                    assertEquals(g.token, ready.glossAt(Offset(g.anchor, g.lineTop + 1f)))
                    if (!g.compact) {
                        assertFalse(g.layout.hasVisualOverflow)
                        assertEquals(hints[words[g.token]], g.layout.layoutInput.text.text)
                    }
                }
                for (row in ready.glosses.groupBy { it.lineTop }.values) {
                    row.zipWithNext().forEach { (a, b) -> assertTrue(a.x + a.layout.size.width <= b.x) }
                }
                checked = true
            }
        }
        compose.waitForIdle()
        assertTrue(checked)
    }

    @Test fun canvasReadsOnlyThisPageAndOpensTheChosenWordOnRequest() {
        val block = ReaderBlock.Text("甲乙\n丙", false, listOf("甲", "乙", "\n", "丙").mapIndexed { i, word ->
            RToken(word, "", if (word == "\n") TokenKind.SPACE else TokenKind.HAN, i, i + 1, true)
        })
        val taps = ArrayList<Int>()
        compose.setContent {
            val a = Appearance(indent = false)
            val spec = ReaderTheme.PAPER.spec
            val metrics = rememberRubyMetrics(rememberTextMeasurer(), a, spec, spec.defaultHanFont.family)
            RubyParagraph(block, metrics, false, null, emptySet(), null, rubyColors(a, spec), { taps += it },
                lines = 0..0, glossFor = mapOf("甲" to "подсказка"))
        }
        val node = compose.onNodeWithText("甲乙")
        fun perform(label: String) {
            val action = node.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }
            compose.runOnIdle { assertTrue(action.action()) }
            compose.waitForIdle()
        }
        perform("Первое слово")
        perform("Следующее слово")
        compose.runOnIdle { assertTrue(taps.isEmpty()) }
        perform("Открыть слово в словаре")
        compose.runOnIdle { assertEquals(listOf(1), taps) }
    }

    @Test fun edgeOfRefreshedLabelOpensItsOwnWordAndHiddenHintCannotIntercept() {
        val block = ReaderBlock.Text("甲乙丙", false, listOf("甲", "乙", "丙").mapIndexed { i, word ->
            RToken(word, "", TokenKind.HAN, i, i + 1, true)
        })
        val taps = ArrayList<Int>()
        var hints by mutableStateOf<Map<String, String>>(emptyMap())
        var hidden by mutableStateOf(false)
        compose.setContent {
            val a = Appearance(indent = false, glossScale = 0.6f)
            val spec = ReaderTheme.PAPER.spec
            val metrics = rememberRubyMetrics(rememberTextMeasurer(), a, spec, spec.defaultHanFont.family)
            val hide = hidden
            RubyParagraph(block, metrics, false, null, emptySet(), null, rubyColors(a, spec), { taps += it },
                modifier = Modifier.width(240.dp), glossFor = hints, hideKnownGloss = { _, _ -> hide })
        }
        compose.runOnIdle { hints = mapOf("甲" to "длинная подсказка") }
        compose.waitForIdle()
        val node = compose.onNodeWithText(block.text)
        node.performTouchInput { click(Offset(32.dp.toPx(), 6.dp.toPx())) }
        compose.runOnIdle { hidden = true }
        compose.waitForIdle()
        node.performTouchInput { click(Offset(32.dp.toPx(), 6.dp.toPx())) }
        compose.runOnIdle { assertEquals(listOf(0, 1), taps) }
    }
}

package com.hanreader.app.reader

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.hanreader.app.Appearance
import com.hanreader.app.ReaderTheme
import com.hanreader.app.zh.ZhSegmenterTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Pages of a chapter built from sample text written for this test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w900dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaginationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun openingParenthesisStaysWithTheYearInAHeading() {
        val tokens = plainWikiText("LOVELY (1940)").tokens
        val opener = tokens.indexOfFirst { it.text == "(" }
        val year = tokens.indexOfFirst { it.text == "1940" }
        assertTrue(opener >= 0 && year > opener)
        var checked = false
        compose.setContent {
            val theme = ReaderTheme.CLASSIC.spec
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), Appearance(), theme, theme.defaultHanFont.family)
            LaunchedEffect(Unit) {
                val width = metrics.han("LOVELY", true).size.width + metrics.emWidth * 0.3f +
                    metrics.han("(", true).size.width + 1f
                val result = layout(tokens, width, metrics, true, false, null, 0f, 4f, false, false)
                val byToken = result.items.associateBy { it.token }
                assertEquals(1, result.lineOf(byToken.getValue(opener)))
                assertEquals(1, result.lineOf(byToken.getValue(year)))
                checked = true
            }
        }
        compose.waitUntil(20_000) { checked }
    }

    @Test
    fun quotationGeometryAndCompactSpacingAgreeWithPagination() {
        val style = com.hanreader.app.epub.EpubTextStyle(inset = true, indent = false, alignment = "right")
        val first = block("他回来了。\n暖暖的灯光。\n看书。").copy(style = style)
        val next = first.copy(style = style.copy(compactBefore = true))
        var checked = false
        compose.setContent {
            val a = Appearance()
            val theme = ReaderTheme.CLASSIC.spec
            val m = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), a, theme, theme.defaultHanFont.family)
            val measurer = rememberTextMeasurer(cacheSize = 0)
            LaunchedEffect(Unit) {
                val width = 340f
                val quote = layout(first.tokens, width, m, false, false, null, 0f, 4f, true, true, style = style)
                assertEquals(3, quote.lineCount)
                val inset = minOf(m.emWidth * 1.4f, width * 0.12f)
                assertTrue(quote.items.all { it.x >= inset - 0.1f })
                for (line in quote.items.groupBy { it.lineTop }.values) {
                    assertEquals(width - inset, line.maxOf { it.x + it.width }, 0.1f)
                }
                val hinted = layout(first.tokens, width, m, false, false, null, 0f, 4f, true, true,
                    glossFor = first.tokens.associate { it.text to "Очень длинная подсказка перевода" }, style = style)
                assertTrue(hinted.glosses.isNotEmpty())
                assertTrue(hinted.glosses.all { it.x >= 0f && it.x + it.layout.size.width <= width + 0.1f })
                val ch = chapter.copy(blocks = listOf(first, next, first))
                val spec = PageSpec(width, 4000f, 24f, 0f, false, 0f, 4f, false, null, true, true)
                val pages = Paginator.paginateInBackground(ch, m.withMeasurer(measurer), spec) { null }
                assertEquals(Paginator.paginate(ch, m, spec) { null }, pages)
                val items = pages.single().items.filterIsInstance<PageItem.Lines>()
                assertEquals(listOf(false, false, true), items.map { it.spacingBefore })
                assertEquals(quote.lineCount, items.first().lines.count())
                checked = true
            }
        }
        compose.waitUntil(20_000) { checked }
    }

    private val engine = ZhEngine(ZhSegmenterTest.dict, 0)
    private val sentences = listOf(
        "那天晚上一直在下雨。", "街灯很暗，他站在旧书店门口，等一个不会来的人。",
        "门开了，老板看了他一眼，问他今天还是不买书吗。", "他笑了笑，没有回答。",
        "雨水顺着他的帽子流下来，落在地上，像一封没写完的信。", "远处有一辆车慢慢开过去，车灯照亮了半条街。"
    )

    private fun block(text: String) = ReaderBlock.Text(text, false, engine.segmenter.segment(text).map {
        RToken(it.text, engine.pinyinOf(it), it.kind, it.start, it.end, it.entry?.hasDefinition == true)
    })

    private val chapter = ChapterContent(
        index = 0,
        title = "雨夜",
        blocks = (0 until 14).map { i -> block((0..(i % 4) + 2).joinToString("") { sentences[(i + it) % sentences.size] }) },
        parseMs = 0,
        chars = 0
    )

    @Test
    fun everyLineOnExactlyOnePageInOrder() {
        val a = Appearance()
        val spec = ReaderTheme.CLASSIC.spec
        var result by mutableStateOf<Pair<List<Page>, PageSpec>?>(null)
        var lineCounts by mutableStateOf<List<Int>?>(null)
        compose.setContent {
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), a, spec, spec.defaultHanFont.family)
            val colors = rubyColors(a, spec)
            val d = LocalDensity.current
            val pageSpec = remember {
                with(d) {
                    PageSpec(
                        widthPx = 340.dp.toPx(), heightPx = 520.dp.toPx(), paragraphSpacingPx = a.paragraphSpacing.dp.toPx(),
                        bannerHeightPx = 64.dp.toPx(), showBanner = true, gapPx = colors.wordGap.toPx(),
                        lineGapPx = colors.lineGap.toPx(), showPinyin = true, hidePinyinFor = null,
                        justify = colors.justify, indent = colors.indent
                    )
                }
            }
            LaunchedEffect(Unit) {
                result = Paginator.paginate(chapter, metrics, pageSpec) { null } to pageSpec
                lineCounts = chapter.blocks.map { b ->
                    val t = b as ReaderBlock.Text
                    layout(t.tokens, pageSpec.widthPx, metrics, false, true, null, pageSpec.gapPx, pageSpec.lineGapPx, pageSpec.justify, pageSpec.indent).lineCount
                }
            }
        }
        compose.waitUntil(20_000) { result != null && lineCounts != null }
        val (pages, pageSpec) = result!!
        assertTrue("several pages expected, got ${pages.size}", pages.size >= 3)
        assertEquals(PageItem.Banner, pages.first().items.first())

        // Lines of each block, in reading order, across all pages.
        val seen = chapter.blocks.indices.associateWith { mutableListOf<Int>() }
        var lastBlock = -1
        for (p in pages) for (item in p.items) if (item is PageItem.Lines) {
            assertTrue(item.block >= lastBlock)
            lastBlock = item.block
            seen.getValue(item.block).addAll(item.lines)
        }
        chapter.blocks.indices.forEach { b -> assertEquals("block $b", (0 until lineCounts!![b]).toList(), seen.getValue(b)) }

        // The saved position (a block) opens the page that shows it.
        val target = 9
        val page = pages[Paginator.pageFor(pages, target)]
        assertTrue(page.firstBlock <= target)
        assertTrue(page.items.any { it.block == target } || pages.getOrNull(Paginator.pageFor(pages, target) + 1)?.firstBlock?.let { it > target } != false)
        assertEquals(pages.lastIndex, Paginator.pageFor(pages, ReaderViewModel.END_OF_CHAPTER))
        assertTrue(pages.all { it.chars > 0 || it.items == listOf(PageItem.Banner) })
        assertTrue(pageSpec.heightPx > 0)
    }

    /** A paragraph longer than a page: the saved spot inside it survives reopening and re-breaking. */
    @Test
    fun positionInsideLongParagraphSurvivesRepagination() {
        val a = Appearance()
        val spec = ReaderTheme.CLASSIC.spec
        val long = block((0 until 40).joinToString("") { sentences[it % sentences.size] })
        val ch = chapter.copy(blocks = listOf(chapter.blocks[0], long, chapter.blocks[1]))
        var result by mutableStateOf<Pair<List<Page>, List<Page>>?>(null)
        compose.setContent {
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), a, spec, spec.defaultHanFont.family)
            val colors = rubyColors(a, spec)
            val d = LocalDensity.current
            fun specOf(w: Float, h: Float) = with(d) {
                PageSpec(
                    widthPx = w.dp.toPx(), heightPx = h.dp.toPx(), paragraphSpacingPx = a.paragraphSpacing.dp.toPx(),
                    bannerHeightPx = 64.dp.toPx(), showBanner = true, gapPx = colors.wordGap.toPx(),
                    lineGapPx = colors.lineGap.toPx(), showPinyin = true, hidePinyinFor = null,
                    justify = colors.justify, indent = colors.indent
                )
            }
            LaunchedEffect(Unit) {
                result = Paginator.paginate(ch, metrics, specOf(340f, 420f)) { null } to
                    Paginator.paginate(ch, metrics, specOf(300f, 380f)) { null }
            }
        }
        compose.waitUntil(20_000) { result != null }
        val (pages, other) = result!!
        val inside = pages.withIndex().filter { it.value.firstBlock == 1 }
        assertTrue("the long paragraph spans pages: ${inside.size}", inside.size >= 3)
        // Continuation pages start further into the paragraph, each at its own character.
        val starts = inside.map { it.value.firstChar }
        assertEquals(starts.sorted(), starts)
        assertEquals(starts.size, starts.toSet().size)
        for ((k, p) in inside) {
            // Reopening with the same breaks opens exactly the page that was read.
            assertEquals(k, Paginator.pageFor(pages, p.firstBlock, p.firstChar))
            // With other breaks (font, hints) it opens the page holding that character.
            val o = Paginator.pageFor(other, p.firstBlock, p.firstChar)
            val start = other[o]
            assertTrue(start.firstBlock < 1 || start.firstChar <= p.firstChar)
            other.getOrNull(o + 1)?.let { next -> assertTrue(next.firstBlock > 1 || next.firstChar > p.firstChar) }
        }
    }

    /**
     * A page lower than one line (huge font with pinyin and translations in a split-screen window):
     * every line still gets a page, no endless loop.
     */
    @Test
    fun pageLowerThanALine() {
        val a = Appearance(fontSize = Appearance.FONT_SIZES.last, lineSpacing = Appearance.LINE_SPACING.endInclusive)
        val spec = ReaderTheme.CLASSIC.spec
        var result by mutableStateOf<Pair<List<Page>, Int>?>(null)
        compose.setContent {
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), a, spec, spec.defaultHanFont.family)
            val colors = rubyColors(a, spec)
            val d = LocalDensity.current
            LaunchedEffect(Unit) {
                val pageSpec = with(d) {
                    PageSpec(
                        widthPx = 300.dp.toPx(), heightPx = 40.dp.toPx(), paragraphSpacingPx = a.paragraphSpacing.dp.toPx(),
                        bannerHeightPx = 64.dp.toPx(), showBanner = true, gapPx = colors.wordGap.toPx(),
                        lineGapPx = colors.lineGap.toPx(), showPinyin = true, hidePinyinFor = null,
                        justify = colors.justify, indent = colors.indent, glossFor = mapOf("雨" to "дождь")
                    )
                }
                val small = ChapterContent(0, "雨夜", chapter.blocks.take(2), 0, 0)
                val lines = small.blocks.sumOf { b ->
                    val t = b as ReaderBlock.Text
                    layout(t.tokens, pageSpec.widthPx, metrics, false, true, null, pageSpec.gapPx, pageSpec.lineGapPx, pageSpec.justify, pageSpec.indent, pageSpec.glossFor).lineCount
                }
                result = Paginator.paginate(small, metrics, pageSpec) { null } to lines
            }
        }
        compose.waitUntil(20_000) { result != null }
        val (pages, lines) = result!!
        val shown = pages.sumOf { p -> p.items.filterIsInstance<PageItem.Lines>().sumOf { it.lines.count() } }
        assertEquals("every line on some page", lines, shown)
    }

    /** A page narrower than one word: every token on its own line, all of them shown. */
    @Test
    fun pageNarrowerThanAWord() {
        val a = Appearance(fontSize = Appearance.FONT_SIZES.last)
        val spec = ReaderTheme.CLASSIC.spec
        var result by mutableStateOf<Pair<List<Page>, Int>?>(null)
        compose.setContent {
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), a, spec, spec.defaultHanFont.family)
            val colors = rubyColors(a, spec)
            val d = LocalDensity.current
            LaunchedEffect(Unit) {
                val pageSpec = with(d) {
                    PageSpec(
                        widthPx = 12.dp.toPx(), heightPx = 300.dp.toPx(), paragraphSpacingPx = a.paragraphSpacing.dp.toPx(),
                        bannerHeightPx = 64.dp.toPx(), showBanner = false, gapPx = colors.wordGap.toPx(),
                        lineGapPx = colors.lineGap.toPx(), showPinyin = true, hidePinyinFor = null,
                        justify = colors.justify, indent = colors.indent
                    )
                }
                val small = ChapterContent(0, "雨夜", chapter.blocks.take(1), 0, 0)
                val t = small.blocks.first() as ReaderBlock.Text
                result = Paginator.paginate(small, metrics, pageSpec) { null } to t.tokens.count { it.kind != com.hanreader.app.zh.TokenKind.SPACE }
            }
        }
        compose.waitUntil(20_000) { result != null }
        val (pages, tokens) = result!!
        val lines = pages.sumOf { p -> p.items.filterIsInstance<PageItem.Lines>().sumOf { it.lines.count() } }
        // Closing punctuation hangs on the previous line, so at most one line per token.
        assertTrue("$lines lines for $tokens tokens", lines in 1..tokens)
    }

    @Test
    fun twoPagesSideBySide() {
        val a = Appearance()
        val spec = ReaderTheme.NOIR.spec
        var pages by mutableStateOf<List<Page>?>(null)
        compose.setContent {
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), a, spec, spec.defaultHanFont.family)
            val colors = rubyColors(a, spec)
            val d = LocalDensity.current
            val pageSpec = remember {
                with(d) {
                    PageSpec(340.dp.toPx(), 420.dp.toPx(), a.paragraphSpacing.dp.toPx(), 0f, false, colors.wordGap.toPx(),
                        colors.lineGap.toPx(), true, null, colors.justify, colors.indent)
                }
            }
            LaunchedEffect(Unit) { pages = Paginator.paginate(chapter, metrics, pageSpec) { null } }
            val list = pages
            if (list != null) {
                Row(Modifier.background(Color.DarkGray).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    list.take(2).forEach { page ->
                        Column(Modifier.width(380.dp).height(460.dp).background(spec.background).border(1.dp, spec.border).padding(20.dp)) {
                            for (item in page.items) if (item is PageItem.Lines) {
                                if (item.spacingBefore) Spacer(Modifier.height(a.paragraphSpacing.dp))
                                RubyParagraph(chapter.blocks[item.block] as ReaderBlock.Text, metrics, true, null, emptySet(), null, colors, {}, lines = item.lines)
                            }
                        }
                    }
                }
            }
        }
        compose.waitUntil(20_000) { pages != null }
        compose.waitForIdle()
        val root = compose.activity.window.decorView
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(android.graphics.Canvas(image))
        File("build/screens").apply { mkdirs() }.resolve("pages.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

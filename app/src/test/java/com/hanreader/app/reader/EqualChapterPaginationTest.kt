package com.hanreader.app.reader

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.*
import com.hanreader.app.epub.TxtBook
import com.hanreader.app.lang.Languages
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EqualChapterPaginationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val previous = Languages.current
    @After fun cleanup() { compose.activity.viewModelStore.clear(); Languages.current = previous }

    @Test fun analysisReplacingAnEqualCoverChapterDoesNotLosePreparedPages() {
        Languages.current = Languages.CHINESE
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ReaderViewModel(app)
        compose.activity.viewModelStore.put("reader", vm)
        val source = TxtBook("测试。".toByteArray(), "Fixture")
        val chapter = ChapterContent(0, "Cover", listOf(ReaderBlock.Image("cover.jpg")), 0, 0)
        val entity = BookEntity(id = 7, title = "Fixture", author = "", fileName = "fixture.epub", chapterCount = 1)
        var book by mutableStateOf(OpenBook(entity, source, chapter, false))
        var ready = false
        var registrations = 0
        compose.setContent {
            LexiconTheme {
                val appearance = Appearance(mode = ReadingMode.PAGES)
                val theme = LocalThemeSpec.current
                val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), appearance, theme,
                    appearance.hanFontFor(theme).family)
                PagedChapter(vm, book, book.chapter!!, metrics, rubyColors(appearance, theme), appearance,
                    showPinyin = true, hidePinyinFor = null, showBanner = false, glossFor = null,
                    banner = {}, paragraph = { _, _, _ -> }, bars = PaddingValues(), speed = 200f,
                    keysEnabled = false, onTapCenter = {}, onAnyTap = { false }, onProgress = { ready = true },
                    registerJump = { if (it != null) registrations++ }, registerBlockJump = {}, bookmarkedBlocks = emptySet())
            }
        }
        compose.waitUntil(20_000) { ready }
        compose.onNodeWithText("1 / 1").assertExists()
        val originalRegistrations = registrations
        val replacement = chapter.copy()
        assertEquals(chapter, replacement)
        assertNotSame(chapter, replacement)
        // Background vocabulary analysis updates the entity and rebuilds an image-only
        // chapter into another equal data object, often with the same 0 ms build time.
        compose.runOnIdle { book = book.copy(entity = entity.copy(analyzedTokens = 123), chapter = replacement) }
        compose.waitForIdle()
        compose.onNodeWithText("1 / 1").assertExists()
        compose.runOnIdle { book = book.copy(chapter = replacement.copy(parseMs = replacement.parseMs + 17, title = "Updated title")) }
        compose.waitForIdle()
        compose.onNodeWithText("1 / 1").assertExists()
        assertEquals("Chapter metadata recreated the pager", originalRegistrations, registrations)
        source.close()
    }
    @Test fun volumeKeysTurnOnlyTheActiveReader() {
        Languages.current = Languages.CHINESE
        val source = TxtBook("Una pista.".toByteArray(), "Fixture")
        val text = (1..600).joinToString(" ") { "palabra$it" }
        val p = plainWikiText(text)
        val chapter = ChapterContent(0, "Article", listOf(ReaderBlock.Text(text, false, p.tokens)), 0, text.length)
        val entity = BookEntity(id = -42, title = "Article", author = "", fileName = "wiki", chapterCount = 1)
        val book = OpenBook(entity, source, chapter, false)
        var parentPage = -1; var articlePage = -1
        compose.setContent { LexiconTheme {
            val appearance = Appearance(mode = ReadingMode.PAGES)
            val theme = LocalThemeSpec.current
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), appearance, theme, WordFont)
            androidx.compose.foundation.layout.Box {
                for (active in listOf(false, true)) {
                    // The suspended book finishes pagination AFTER the active article.
                    val shownChapter = if (active) chapter else chapter.copy(blocks = listOf(ReaderBlock.Image("slow")) + chapter.blocks)
                    PagedChapter(null, book.copy(chapter = shownChapter), shownChapter, metrics, rubyColors(appearance, theme), appearance,
                        showPinyin = false, hidePinyinFor = null, showBanner = false, glossFor = null,
                        banner = {}, paragraph = { _, _, _ -> }, bars = PaddingValues(), speed = 200f,
                        keysEnabled = active, onTapCenter = {}, onAnyTap = { false },
                        onProgress = { if (active) articlePage = it.position else parentPage = it.position },
                        registerJump = {}, registerBlockJump = {}, bookmarkedBlocks = emptySet(),
                        imageAspect = { kotlinx.coroutines.delay(750); .3f })
                }
            }
        } }
        compose.waitUntil(20_000) { parentPage == 0 && articlePage == 0 }
        assertTrue("A late inactive reader disabled the active article's volume keys", ReaderKeys.active)
        compose.runOnIdle { ReaderKeys.turns.tryEmit(1) }
        compose.waitUntil(20_000) { articlePage == 1 }
        assertEquals("A suspended book consumed the article's volume key", 0, parentPage)
        source.close()
    }

    @Test fun speechCanFollowASentenceAcrossTheActualPageBreak() {
        Languages.current = Languages.CHINESE
        val text = "他听见门外响起脚步声，".repeat(70) + "后来门开了。"
        val source = TxtBook(text.toByteArray(), "Fixture")
        val chapter = ChapterBuilder.build(source, 0, ZhEngine(com.hanreader.app.zh.ZhSegmenterTest.dict, 0))
        val sentence = Sentences.of(chapter).single()
        val entity = BookEntity(id = 8, title = "Fixture", author = "", fileName = "fixture.txt", chapterCount = 1)
        var page = -1
        var nextBreak: ((Spoken) -> Int?)? = null
        var speechOffset by mutableStateOf<Int?>(null)
        compose.setContent { LexiconTheme {
            val appearance = Appearance(mode = ReadingMode.PAGES)
            val theme = LocalThemeSpec.current
            val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), appearance, theme, WordFont)
            var follow by remember { mutableStateOf<(suspend (Int, Int) -> Unit)?>(null) }
            LaunchedEffect(follow, speechOffset) { speechOffset?.let { follow?.invoke(sentence.block, it) } }
            PagedChapter(null, OpenBook(entity, source, chapter, false), chapter, metrics, rubyColors(appearance, theme), appearance,
                showPinyin = false, hidePinyinFor = null, showBanner = false, glossFor = null,
                banner = {}, paragraph = { _, _, _ -> }, bars = PaddingValues(), speed = 200f,
                keysEnabled = false, onTapCenter = {}, onAnyTap = { false }, onProgress = { page = it.position },
                registerJump = {}, registerBlockJump = {}, bookmarkedBlocks = emptySet(),
                registerSpeechScroll = { follow = it }, registerNextSpeechPageStart = { nextBreak = it })
        } }
        compose.waitUntil(20_000) { shadowOf(Looper.getMainLooper()).idle(); page == 0 }
        compose.runOnUiThread { speechOffset = checkNotNull(nextBreak?.invoke(sentence)) }
        compose.waitUntil(20_000) { shadowOf(Looper.getMainLooper()).idle(); page == 1 }
        source.close()
    }

}

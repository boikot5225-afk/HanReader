package com.hanreader.app.reader

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.rememberTextMeasurer
import com.hanreader.app.*
import com.hanreader.app.epub.TxtBook
import com.hanreader.app.lang.Languages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderReturnPointTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun jumpAwayAndReturnToTheSamePageInOneLongParagraph() {
        val previous = Languages.current
        val text = "Una noche de lluvia. ".repeat(220)
        val source = TxtBook(text.toByteArray(), "Fixture")
        try {
            Languages.current = Languages.SPANISH
            val block = ReaderBlock.Text(text, false, plainWikiText(text).tokens)
            val chapter = ChapterContent(0, "Test", listOf(block), 0, text.length)
            val entity = BookEntity(title = "Fixture", author = "", fileName = "fixture.txt",
                chapterCount = 1, charOffset = text.length * 3 / 4)
            var book = OpenBook(entity, source, chapter, false)
            var page = -1
            var jump: ((Int) -> Unit)? = null
            var jumpToText: ((Int, Int) -> Unit)? = null
            compose.setContent {
                LexiconTheme {
                    val appearance = Appearance(mode = ReadingMode.PAGES)
                    val theme = LocalThemeSpec.current
                    val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), appearance, theme, WordFont)
                    PagedChapter(null, book, chapter, metrics, rubyColors(appearance, theme), appearance,
                        showPinyin = false, hidePinyinFor = null, showBanner = false, glossFor = null,
                        banner = {}, paragraph = { _, _, _ -> }, bars = PaddingValues(), speed = 200f,
                        keysEnabled = false, onTapCenter = {}, onAnyTap = { false },
                        onProgress = { page = it.position }, registerJump = { jump = it },
                        registerBlockJump = { jumpToText = it }, bookmarkedBlocks = emptySet(),
                        onPosition = { ch, b, offset ->
                            book = book.copy(entity = book.entity.copy(chapterIndex = ch, blockIndex = b, charOffset = offset))
                        })
                }
            }
            fun waitForPage(ready: () -> Boolean) = compose.waitUntil(20_000) {
                shadowOf(Looper.getMainLooper()).idle()
                ready()
            }
            waitForPage { page >= 0 }
            val originalPage = page
            assertTrue(originalPage > 0)
            val back = book.returnPoint()
            assertEquals(entity.charOffset, back.charOffset)
            compose.runOnIdle { checkNotNull(jump).invoke(0) }
            waitForPage { page == 0 }
            assertEquals(0, book.entity.charOffset)
            // A result within the same page does not trigger the pager's settled-page flow.
            compose.runOnIdle { checkNotNull(jumpToText).invoke(0, 2) }
            waitForPage { book.entity.charOffset == 2 }
            assertEquals(0, page)
            compose.runOnIdle { checkNotNull(jumpToText).invoke(back.block, back.charOffset) }
            waitForPage { page == originalPage && book.entity.charOffset == back.charOffset }
            compose.waitForIdle()
            assertEquals(back.charOffset, book.entity.charOffset)
        } finally {
            source.close()
            Languages.current = previous
        }
    }
}

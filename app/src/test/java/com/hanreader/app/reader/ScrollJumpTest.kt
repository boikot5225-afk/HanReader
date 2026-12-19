package com.hanreader.app.reader

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.*
import com.hanreader.app.epub.TxtBook
import com.hanreader.app.lang.Languages
import kotlinx.coroutines.runBlocking
import org.junit.After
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
class ScrollJumpTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val previous = Languages.current
    @After fun cleanup() { compose.activity.viewModelStore.clear(); Languages.current = previous }

    @Test fun restoreAndSeekInsideLongParagraphsWithoutChargingForSkippedText() {
        Languages.current = Languages.ENGLISH
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sentence = "A bird flew past the window. "
        val text = List(3) { sentence.repeat(55) }.joinToString("\n")
        val offset = 41 * sentence.length + 3
        val id = runBlocking {
            LexiconDatabase.get(app).bookDao().insert(BookEntity(title = "Fixture", author = "", fileName = "test.txt",
                chapterCount = 1, charOffset = offset))
        }
        val vm = ReaderViewModel(app, bookOpener = { TxtBook(text.toByteArray(), "Fixture") })
        compose.activity.viewModelStore.put("reader", vm)
        vm.openBook(id)
        compose.waitUntil(20_000) { shadowOf(Looper.getMainLooper()).idle(); vm.open.value?.chapter != null }

        val viewport = EncounterViewport()
        var jump: ((Int, Int) -> Unit)? = null
        var slider: ((Int) -> Unit)? = null
        val speed = vm.speed.value
        compose.setContent {
            LexiconTheme {
                val open by vm.open.collectAsState()
                val book = checkNotNull(open)
                val chapter = checkNotNull(book.chapter)
                val appearance = Appearance(mode = ReadingMode.SCROLL)
                val theme = LocalThemeSpec.current
                val metrics = rememberRubyMetrics(rememberTextMeasurer(cacheSize = 0), appearance, theme, WordFont)
                val colors = rubyColors(appearance, theme)
                Box(Modifier.fillMaxSize().onGloballyPositioned { viewport.viewport = it.boundsInWindow() }) {
                    ScrollChapter(vm, book, chapter, appearance, 22f,
                        paragraph = { block, i, _ ->
                            val key = i.toString()
                            DisposableEffect(key) {
                                onDispose { viewport.bounds.remove(key); viewport.lines.remove(key) }
                            }
                            RubyParagraph(block, metrics, false, null, emptySet(), null, colors, {},
                                modifier = Modifier.onGloballyPositioned {
                                    viewport.bounds[key] = i to Rect(it.positionInWindow(), it.size.toSize())
                                },
                                onLines = { viewport.lines[key] = it })
                        },
                        bars = PaddingValues(), speed = speed, banner = {}, footer = {}, onTap = {}, onProgress = {},
                        registerJump = { slider = it }, registerBlockJump = { jump = it }, registerSpeechScroll = {},
                        encounterViewport = viewport, playerVisible = false, onManualNavigation = {})
                }
            }
        }
        fun assertAt(block: Int, char: Int) {
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(1_500)
            compose.waitForIdle()
            val line = checkNotNull(viewport.lineBounds(block, char))
            assertTrue("Requested line $block/$char outside viewport", line.top >= viewport.viewport.top &&
                line.bottom <= viewport.viewport.bottom)
            val entity = checkNotNull(vm.open.value).entity
            assertEquals(block, entity.blockIndex)
            assertEquals(char, entity.charOffset)
            assertEquals(speed, vm.speed.value, 0f)
        }
        assertAt(0, offset)
        compose.runOnIdle { checkNotNull(jump).invoke(0, 3) }
        assertAt(0, 3)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        compose.runOnIdle { checkNotNull(jump).invoke(2, offset) }
        assertAt(2, offset)
        compose.runOnIdle { checkNotNull(slider).invoke(0) }
        assertAt(0, 0)
    }
}

package com.hanreader.app.reader

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.Appearance
import com.hanreader.app.AppearanceStore
import com.hanreader.app.GlossMode
import com.hanreader.app.LexiconTheme
import com.hanreader.app.ReadingMode
import com.hanreader.app.ReadingProfile
import com.hanreader.app.lang.Languages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingProfilesIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun reviewActionUsesTheExistingFooterAndKeepsThePageNumberInPlace() {
        val offered = androidx.compose.runtime.mutableStateOf(false)
        var opened = 0
        compose.setContent {
            LexiconTheme {
                RunningFooter("≈ 1 мин", "3 / 3", if (offered.value) ({ opened++ }) else null)
            }
        }
        val page = compose.onNodeWithText("3 / 3")
        val before = page.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("≈ 1 мин").assertExists()
        compose.onNodeWithText("Итог главы →").assertDoesNotExist()
        compose.runOnIdle { offered.value = true }
        compose.onNodeWithText("Итог главы →").performClick()
        assertEquals(before, page.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun bottomMenuCanSelectAndRestoreSettingsWithoutTurningPages() {
        AppearanceStore.load(ApplicationProvider.getApplicationContext<Application>())
        val original = AppearanceStore.appearance.value
        try {
            AppearanceStore.selectProfile(null)
            val personal = AppearanceStore.appearance.value
            compose.setContent {
                val settings by AppearanceStore.appearance.collectAsState()
                LexiconTheme {
                    ReaderBottomPanel(
                        progress = ReadingProgress(position = 2, count = 8),
                        chapterIndex = 1, chapterCount = 3, coverage = null, appearance = settings,
                        onJump = { error("Unexpected page jump") },
                        onPrevChapter = { error("Unexpected previous chapter") },
                        onNextChapter = { error("Unexpected next chapter") },
                        onToc = {}, onPrepare = {}
                    )
                }
            }
            compose.onNodeWithContentDescription("Режим чтения").performClick()
            compose.onNodeWithText("Мои настройки").assertIsSelected()
            compose.onNodeWithText(ReadingProfile.FREE.title).performClick()
            compose.runOnIdle { assertEquals(ReadingProfile.FREE, AppearanceStore.appearance.value.profile) }
            compose.onNodeWithContentDescription("Режим чтения").performClick()
            compose.onNodeWithText("Мои настройки").performClick()
            compose.runOnIdle { assertEquals(personal, AppearanceStore.appearance.value) }
        } finally {
            AppearanceStore.selectProfile(original.profile)
            AppearanceStore.update { original }
        }
    }

    @Test fun switchingProfilesRestoresPersonalHintsAndKeepsLayout() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val originalLanguage = Languages.current
        AppearanceStore.load(app)
        val original = AppearanceStore.appearance.value
        // The store survives this test. Restore both edited profiles, including the inactive one.
        AppearanceStore.selectProfile(ReadingProfile.ADAPTIVE)
        val previousAdaptive = AppearanceStore.appearance.value
        AppearanceStore.selectProfile(null)
        val previousPersonal = AppearanceStore.appearance.value
        try {
            Languages.current = Languages.CHINESE
            AppearanceStore.update { it.copy(gloss = GlossMode.RECOMMENDED, markRecommended = true) }
            val vm = ReaderViewModel(app)
            compose.activity.viewModelStore.put("profiles", vm)
            vm.setPinyinMode(PinyinMode.RECOMMENDED)
            val personal = AppearanceStore.appearance.value

            compose.setContent {
                val settings by AppearanceStore.appearance.collectAsState()
                LexiconTheme { Column { ReadingProfilePicker(settings) } }
            }

            fun choose(profile: ReadingProfile, gloss: GlossMode, reading: PinyinMode): Appearance {
                compose.onNodeWithText(profile.title).performClick().assertIsSelected()
                return compose.runOnIdle {
                    val settings = AppearanceStore.appearance.value
                    assertEquals(profile, settings.profile)
                    assertEquals(gloss, settings.gloss)
                    assertEquals(reading, vm.pinyinMode.value)
                    settings
                }
            }

            val free = choose(ReadingProfile.FREE, GlossMode.OFF, PinyinMode.OFF)
            assertFalse(free.markUnknown || free.markRecommended || free.markContextSenses || free.chapterSummary)
            val adaptive = choose(ReadingProfile.ADAPTIVE, GlossMode.UNKNOWN, PinyinMode.UNKNOWN)
            assertTrue(adaptive.glossFade)
            compose.runOnIdle {
                vm.setPinyinMode(PinyinMode.OFF)
                AppearanceStore.update { it.copy(gloss = GlossMode.RECOMMENDED, fontSize = 26, mode = ReadingMode.SCROLL) }
            }

            val intensive = choose(ReadingProfile.INTENSIVE, GlossMode.UNKNOWN, PinyinMode.ALL)
            assertFalse(intensive.glossFade)
            assertEquals(26, intensive.fontSize)
            assertEquals(ReadingMode.SCROLL, intensive.mode)
            choose(ReadingProfile.ADAPTIVE, GlossMode.RECOMMENDED, PinyinMode.OFF)
            compose.onNodeWithText("Мои настройки").performClick()
            compose.runOnIdle {
                val restored = AppearanceStore.appearance.value
                assertNull(restored.profile)
                assertEquals(personal.copy(fontSize = 26, mode = ReadingMode.SCROLL), restored)
                assertEquals(PinyinMode.RECOMMENDED, vm.pinyinMode.value)
            }
        } finally {
            compose.activity.viewModelStore.clear()
            AppearanceStore.update { previousAdaptive }
            AppearanceStore.update { previousPersonal }
            AppearanceStore.selectProfile(original.profile)
            AppearanceStore.update { original }
            Languages.current = originalLanguage
        }
    }
}

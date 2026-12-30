package com.hanreader.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.reader.PinyinMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadingProfilePreferencesTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun adaptiveHintsAreSeededOnlyForAVerifiedNewInstallation() {
        val prefs = AppearancePreferences(app)
        assertEquals(Appearance(), prefs.readAtLaunch(0, 0))
        assertEquals(Appearance(), prefs.readAtLaunch(10, 11))
        val initial = prefs.readAtLaunch(10, 10)
        assertEquals(ReadingProfile.ADAPTIVE, initial.profile)
        assertEquals(GlossMode.UNKNOWN, initial.gloss)
        assertEquals(PinyinMode.UNKNOWN, initial.pinyinMode)
        assertEquals(0.50f, initial.glossScale, 0f)
        assertEquals(initial, AppearancePreferences(app).readAtLaunch(10, 15))
        val custom = initial.copy(gloss = GlossMode.OFF, highContrastHints = true, glossScale = 0.62f)
        prefs.write(custom)
        assertEquals(custom, AppearancePreferences(app).readAtLaunch(10, 10))
    }

    @Test fun restoredLegacyReadingChoiceDisablesNewDefaults() {
        app.getSharedPreferences("reader_settings", 0).edit().putString("pinyin", "OFF").apply()
        assertEquals(Appearance(pinyinMode = PinyinMode.OFF), AppearancePreferences(app).readAtLaunch(10, 10))
    }

    @Test fun pronunciationRecoveryIsOptInAndProfileLocal() {
        val prefs = AppearancePreferences(app)
        val adaptive = prefs.withProfile(Appearance(), ReadingProfile.ADAPTIVE)
        assertEquals(false, adaptive.restoreFailedReading)
        prefs.write(adaptive.copy(restoreFailedReading = true))
        val restored = AppearancePreferences(app).read()
        assertEquals(true, restored.restoreFailedReading)
        assertEquals(false, prefs.withProfile(restored, null).restoreFailedReading)
        assertEquals(false, prefs.withProfile(restored, ReadingProfile.INTENSIVE).restoreFailedReading)
    }

    @Test fun temporaryHelpHonoursEachDisabledChannelIndependently() {
        for (reading in PinyinMode.entries) for (translation in GlossMode.entries) {
            val settings = Appearance(pinyinMode = reading, gloss = translation)
            val temporary = settings.withTemporaryHelp()
            assertEquals(reading == PinyinMode.OFF, temporary.pinyinMode == PinyinMode.OFF)
            assertEquals(translation == GlossMode.OFF, temporary.gloss == GlossMode.OFF)
            assertEquals(false, temporary.glossFade)
            assertEquals(reading, settings.pinyinMode)
            assertEquals(translation, settings.gloss)
        }
    }

    @Test fun upgradingKeepsLegacyChoicesEvenWhenTheFirstActionIsSelectingAPreset() {
        val legacy = app.getSharedPreferences("reader_settings", 0)
        legacy.edit().putString("pinyin", "RECOMMENDED").apply()
        app.getSharedPreferences("reader_appearance", 0).edit()
            .putString("gloss", "RECOMMENDED").putBoolean("glossFade", false)
            .putBoolean("markUnknown", true).putBoolean("colorUnknownByHistory", true)
            .putBoolean("markContextSenses", false).putString("tones", "BOTH")
            .putString("mode", "SCROLL").putInt("fontSize", 28).apply()

        val initial = AppearancePreferences(app)
        val personal = initial.read()
        assertEquals(Appearance(pinyinMode = PinyinMode.RECOMMENDED, gloss = GlossMode.RECOMMENDED,
            glossFade = false, markUnknown = true, colorUnknownByHistory = true, markContextSenses = false,
            tones = ToneColors.BOTH, mode = ReadingMode.SCROLL, fontSize = 28), personal)
        val free = initial.withProfile(personal, ReadingProfile.FREE)
        initial.write(free)

        val reopened = AppearancePreferences(app)
        assertEquals(free, reopened.read())
        assertEquals(PinyinMode.OFF, free.pinyinMode)
        assertEquals(ToneColors.OFF, free.tones)
        assertEquals(personal, reopened.withProfile(free, null))
        assertEquals("RECOMMENDED", legacy.getString("pinyin", null))
    }

    @Test fun eachProfileRestoresItsOwnAidsAfterRestartAndSharesPageGeometry() {
        val prefs = AppearancePreferences(app)
        val personal = Appearance(pinyinMode = PinyinMode.OFF, markRecommended = true,
            pinyinScale = .46f, glossScale = .58f)
        prefs.write(personal)
        val adaptive = prefs.withProfile(personal, ReadingProfile.ADAPTIVE).copy(
            gloss = GlossMode.RECOMMENDED, pinyinMode = PinyinMode.RECOMMENDED,
            recommendedPerChapter = 21, tones = ToneColors.HAN, chapterSummary = false)
        prefs.write(adaptive)
        val intensive = prefs.withProfile(adaptive, ReadingProfile.INTENSIVE).copy(
            markUnknown = true, colorUnknownByHistory = true, markContextSenses = false,
            margin = 30, lineSpacing = .6f)
        prefs.write(intensive)

        val reopened = AppearancePreferences(app)
        assertEquals(intensive, reopened.read())
        assertEquals(adaptive.copy(margin = 30, lineSpacing = .6f),
            reopened.withProfile(intensive, ReadingProfile.ADAPTIVE))
        val original = reopened.withProfile(intensive, null)
        reopened.write(original)
        assertEquals(personal.copy(margin = 30, lineSpacing = .6f), AppearancePreferences(app).read())
    }

    @Test fun unrecognisedProfileKeepsTheOriginalAidSettings() {
        app.getSharedPreferences("reader_appearance", 0).edit()
            .putString("profile", "FUTURE").putString("gloss", "UNKNOWN").apply()
        val current = AppearancePreferences(app).read()
        assertNull(current.profile)
        assertEquals(GlossMode.UNKNOWN, current.gloss)
    }

    @Test fun theBridgeBetweenJapaneseAndChineseIsOnUntilTurnedOffForEveryProfile() {
        val prefs = AppearancePreferences(app)
        assertEquals(true, prefs.read().cjkBridge)
        prefs.write(prefs.read().copy(cjkBridge = false))
        assertEquals(false, AppearancePreferences(app).read().cjkBridge)
        assertEquals(false, prefs.withProfile(prefs.read(), ReadingProfile.ADAPTIVE).cjkBridge)
    }

    @Test fun compactDictionaryIsIndependentForEachProfile() {
        val prefs = AppearancePreferences(app)
        val personal = Appearance()
        prefs.write(personal)
        val adaptive = prefs.withProfile(personal, ReadingProfile.ADAPTIVE)
        assertEquals(true, adaptive.compactDictionary)
        assertEquals(true, prefs.withProfile(personal, ReadingProfile.FREE).compactDictionary)
        val intensive = prefs.withProfile(personal, ReadingProfile.INTENSIVE)
        assertEquals(false, intensive.compactDictionary)
        prefs.write(adaptive.copy(compactDictionary = false))
        prefs.write(intensive.copy(compactDictionary = true))
        val reopened = AppearancePreferences(app)
        assertEquals(true, reopened.read().compactDictionary)
        assertEquals(false, reopened.withProfile(intensive, ReadingProfile.ADAPTIVE).compactDictionary)
        assertEquals(true, reopened.withProfile(adaptive, null).compactDictionary)
    }
}

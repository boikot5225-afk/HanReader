package com.hanreader.app

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class WordCueTest {
    private val quiet = ShortArray(3200)
    private fun sine(hz: Double, ms: Int = 100, gain: Int = 6000) =
        ShortArray(ms * 16) { (gain * sin(2 * PI * hz * it / 16000)).toInt().toShort() }

    private fun glide(a: Double, b: Double, gain: Int): ShortArray {
        var phase = 0.0
        return ShortArray(4800) { i ->
            phase += 2 * PI * (a + (b - a) * i / 4800) / 16000
            (gain * (sin(phase) + 0.5 * sin(phase * 2) + 0.2 * sin(phase * 3))).toInt().toShort()
        }
    }

    @Test fun onePinyinSyllableOnly() {
        assertEquals(1, MandarinTone.number("妈", "mā"))
        assertEquals(2, MandarinTone.number("国", "guo2"))
        assertEquals(3, MandarinTone.number("女", "Nǚ"))
        assertEquals(4, MandarinTone.number("去", "qu4"))
        assertEquals(5, MandarinTone.number("吗", "ma5"))
        assertNull(MandarinTone.number("行", "háng · xíng"))
        assertNull(MandarinTone.number("行", "háng/xíng"))
        assertNull(MandarinTone.number("行", "ha2ng"))
        assertNull(MandarinTone.number("马", "mǎ4"))
        assertNull(MandarinTone.number("你好", "nǐ hǎo"))
        assertNull(MandarinTone.number("A", "ā"))
    }

    @Test fun contourIsIndependentOfRegisterVolumeAndDisplayedCharacter() {
        for (base in listOf(118.0, 219.0)) for (gain in listOf(700, 9000)) {
            fun check(a: Double, b: Double, c: Double, number: Int) {
                val s = quiet + glide(base * a, base * b, gain) + glide(base * b, base * c, gain) + quiet
                val trace = SpeechAnalysis.practice(s, "zh-CN", "妈")!!
                assertEquals(trace, SpeechAnalysis.practice(s, "zh", "卖"))
                assertEquals(number, MandarinTone.observe(trace)?.number)
                assertEquals(SpeechAnalysis.analyze(s), SpeechAnalysis.practice(s, "zh-CN", "明天"))
                assertEquals(SpeechAnalysis.analyze(s), SpeechAnalysis.practice(s, "ja", "母"))
                assertNull(WordCue.guidance("zh", "吗", "ma5", s, trace))
                assertNull(WordCue.guidance("zh", "妈", "mā", s, trace.copy(clipping = true)))
                assertNull(WordCue.guidance("zh", "妈", "mā", s, trace.copy(timingReliable = false)))
                assertNull(WordCue.guidance("zh", "妈", "mā", s, trace.copy(pauses = 1)))
            }
            check(1.0, 1.0, 1.0, 1)
            check(1.0, 1.05, 1.45, 2)
            check(1.25, 0.8, 1.2, 3)
            check(1.5, 1.15, 0.8, 4)
        }
    }

    @Test fun aMissingEndAndAnUnvoicedBreakAreNotADip() {
        fun observe(notes: List<Float?>) =
            MandarinTone.observe(VoiceTrace(notes, List(notes.size) { 0.85f }, 0, false))
        assertNull(observe(List(20) { 0f } + List(7) { null }))
        assertNull(observe(List(8) { 3f } + List(6) { null } + List(8) { -4f }))
        assertNull(observe(List(20) { null }))
        assertNull(observe(List(45) { null } + List(9) { 0f }))
        assertNull(observe(List(10) { 0f } + List(3) { null } + List(10) { 4f }))
        assertNull(observe(listOf(3f, 2f, 1f, 0f, -1f, -2f, -3f, -4f, -5f, -6f, null, null, 2f, 2f, 2f)))
    }

    @Test fun breathMustBeSustainedAndAVowelAloneCannotProveBa() {
        val voice = sine(210.0, 260)
        fun read(word: ShortArray): String? {
            val pcm = quiet + word + quiet
            return LocalContrast.assess(SoundPair.drills("zh")[2], pcm, SpeechAnalysis.practice(pcm, "zh", "八")!!)!!.closer
        }
        val vowel = ShortArray(voice.size) { i ->
            (voice[i] + 5000 * sin(2 * PI * 840 * i / 16000)).toInt().toShort()
        }
        assertEquals("八", read(sine(250.0, 10, 1100) + vowel))
        assertNull(read(sine(210.0, 10, 1100) + voice))
        assertNull(read(sine(2600.0, 40, 1100) + ShortArray(640) + vowel))
        for (offset in 0..144 step 16) assertNull(read(ShortArray(offset) + voice))
        assertEquals("趴", read(sine(2600.0, 90, 1100) + voice))
        assertNull(read(voice))
        assertNull(read(sine(3400.0, 10, 1000) + voice))
    }

    @Test fun englishNeedsAnAgreedInitialFollowedByAVowel() {
        assertEquals('θ', WordCue.initial("/ˈθɪŋk/ · [θɪŋk]"))
        assertEquals('s', WordCue.initial("/sʌn/"))
        for (reading in listOf("ðɪs", "sθ", "ˈstɑːt", "ˈʃɪp", "/sʌn/ · /θʌn/", "θɪŋk/ðɪŋk", "θ", "")) {
            assertNull(WordCue.initial(reading))
        }
        val sample = quiet + sine(6000.0, 90, 1900) + sine(230.0, 260) + quiet
        val trace = SpeechAnalysis.analyze(sample)!!
        val match = WordCue.guidance("en-US", "sun", "sʌn", sample, trace)!!
        val retry = WordCue.guidance("en", "think", "/θɪŋk/", sample, trace)!!
        assertEquals(match.text.substringBefore('.'), retry.text.substringBefore('.'))
        assertTrue("между зубами" in retry.text)
        assertNull(WordCue.guidance("en", "this", "ðɪs", sample, trace))
        assertNull(WordCue.guidance("en", "think twice", "θɪŋk", sample, trace))
        assertNull(WordCue.guidance("es", "sí", "si", sample, trace))
        assertNull(WordCue.guidance("en", "think", "θɪŋk", sample, trace.copy(timingReliable = false)))
    }

    @Test fun anEnglishCardMustAgreeWithItsPronunciation() {
        val pairs = SoundPair.drills("en")
        assertTrue(WordCue.fitsPair(pairs[0], "ship", "[ʃɪp] · [ʃɪps]"))
        assertTrue(WordCue.fitsPair(pairs[1], "thin", "[θɪn] · /ˈθɪn/"))
        assertTrue(WordCue.fitsPair(pairs[2], "vest", "[vest] · /vɛst/"))
        assertTrue(WordCue.fitsPair(pairs[3], "cap", "[kæp] · [kʰæp]"))
        assertFalse(WordCue.fitsPair(pairs[3], "cab", "siː eɪ biː"))
        assertFalse(WordCue.fitsPair(pairs[1], "thin", "θɪn · ðɪn"))
        assertFalse(WordCue.fitsPair(pairs[1], "sin", "θɪn"))
        assertFalse(WordCue.fitsPair(pairs[0], "ship", ""))
    }

    @Test fun shortVowelDoesNotImplySheepEvenWithHighEnergyInUpperBand() {
        val hiss = sine(3800.0, 120, 1800)
        val sound = ShortArray(1120) { i ->
            val t = 2 * PI * i / 16000
            (4200 * sin(300 * t) + 2400 * sin(2400 * t)).toInt().toShort()
        }
        val s = quiet + hiss + sound + quiet
        assertNull(WordLandmarks.ship(DrillSignal.extract(s)!!))
    }

    @Test fun shiftsOfTheMeasurementGridMustNotDisagree() {
        val s = quiet + sine(200.0, 220) + quiet
        val first = DrillSignal.extract(s)!!
        fun outcome(strict: Boolean, vararg votes: Boolean?): Boolean? {
            var n = 0
            return WordLandmarks.stable(s, first, strict) {
                votes[n++]?.let { LocalContrast.Finding(it, "test") }
            }?.second
        }
        assertEquals(false, outcome(true, false, false, false, false, false))
        assertNull(outcome(true, true, true, null, true, true))
        assertNull(outcome(false, true, true, true, true, false))
        assertNull(outcome(false, false, null, false, null, null))
        assertEquals(true, outcome(false, null, true, null, true, true))
    }
}

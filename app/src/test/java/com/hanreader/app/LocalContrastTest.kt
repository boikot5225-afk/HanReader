package com.hanreader.app

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class LocalContrastTest {
    private fun tone(ms: Int, hz: Int = 200, gain: Int = 6000) = ShortArray(ms * 16) {
        (gain * sin(2 * PI * hz * it / 16000)).toInt().toShort()
    }
    private fun quiet(ms: Int) = ShortArray(ms * 16)
    private fun evaluate(tag: String, number: Int, sample: ShortArray): LocalContrast.Result {
        val pcm = quiet(200) + sample + quiet(200)
        return LocalContrast.assess(SoundPair.drills(tag)[number], pcm, SpeechAnalysis.analyze(pcm)!!)!!
    }

    @Test fun vowelLengthTracksTheInteriorOfTheWordNotOverallTempo() {
        fun word(ms: Int, speed: Int) = tone(100 * speed) + quiet(40 * speed) +
            tone(ms * speed) + tone(80 * speed, 5800, 1200) + tone(230 * speed)
        // A slow short vowel is longer in milliseconds than the fast long one.
        for (speed in 1..2) {
            assertEquals("おばさん", evaluate("ja", 1, word(120, speed)).closer)
            assertEquals("おばあさん", evaluate("ja", 1, word(200, speed)).closer)
        }
    }

    @Test fun noConclusionForSibilantWithoutAFollowingVowelOrMissingTap() {
        val incomplete = tone(150) + quiet(50) + tone(100) + tone(180, 6000, 2400)
        assertNull(evaluate("ja", 1, incomplete).closer)
        val steady = evaluate("ja", 2, tone(440))
        assertNull(steady.closer)
        assertFalse(steady.allowReference)
    }

    @Test fun firstVowelEndsAtTapAndRequiresFinalSyllable() {
        fun word(ms: Int, end: Int) = tone(ms) + tone(30, 150, 800) + tone(end, 250)
        fun bounded(ms: Int, end: Int) = tone(20, 180, 1300) + word(ms, end) + tone(20, 180, 1000)
        assertEquals("ビル", evaluate("ja", 2, bounded(140, 160)).closer)
        val cue = evaluate("ja", 2, bounded(310, 160))
        assertEquals("ビール", cue.closer)
        val pair = SoundPair.drills("ja")[2]
        for (second in listOf(false, true)) {
            assertTrue(cue.lines(pair, second).last().contains("ближе к «ビール»"))
        }
        assertNull(evaluate("ja", 2, bounded(310, 20)).closer)
        assertNull(evaluate("ja", 2, word(310, 160)).closer)
    }

    @Test fun noGeminateClaimForUnrelatedVowelsOrUnclearClosure() {
        val vowels = tone(100) + quiet(140) + tone(140)
        assertNull(evaluate("ja", 0, vowels).closer)
        val unsure = tone(50, 5100, 1300) + tone(120) + quiet(80) + tone(150)
        val cue = evaluate("ja", 0, unsure)
        assertNull(cue.closer)
        assertFalse(cue.allowReference)
    }

    @Test fun slowGeminateNeedsAConsonantAndASustainedFinalVowel() {
        val onset = tone(80, 4700, 1800) + tone(100)
        val long = onset + quiet(340) + tone(180)
        assertEquals("きって", evaluate("ja", 0, long).closer)
        assertNull(evaluate("ja", 0, tone(180) + quiet(340) + tone(180)).closer)
        assertNull(evaluate("ja", 0, onset + quiet(530) + tone(180)).closer)
        assertNull(evaluate("ja", 0, onset + quiet(340) + tone(40)).closer)
        val burst = onset + quiet(170) + tone(40, 5100, 1000) + tone(160)
        assertNotEquals("きて", evaluate("ja", 0, burst).closer)
    }

    @Test fun nasalNeedsLowFrequencyEnergyBeforeClosure() {
        val last = quiet(70) + tone(140)
        val a = tone(80) + tone(80, 800)
        // Synthetic harmonics give the pitch tracker a 200 Hz fundamental.
        val mixed = ShortArray(1600) { i ->
            (2600 * sin(2 * PI * 200 * i / 16000) + 4200 * sin(2 * PI * 800 * i / 16000)).toInt().toShort()
        }
        assertEquals("かこ", evaluate("ja", 3, mixed + last).closer)
        assertEquals("かんこ", evaluate("ja", 3, mixed + tone(140, 180, 3800) + last).closer)
        assertNull(evaluate("ja", 3, a + last).closer)
        assertNotEquals("かんこ", evaluate("ja", 3, mixed + quiet(150) + last).closer)
    }

    private fun trace(notes: List<Float?>) = VoiceTrace(notes, List(notes.size) { 0.8f }, 0, false)

    @Test fun octaveCorrectionNeedsBothEdgesAndDoesNotBridgeMissingPitch() {
        val flat = List(10) { 0f }
        val pair = SoundPair.drills("zh").first()
        fun checkNotes(notes: List<Float?>) = LocalContrast.assess(pair, quiet(600), trace(notes))!!
        assertEquals("妈", checkNotes(flat + List(4) { -12f } + flat).closer)
        for (bad in listOf(
            flat + List(5) { null } + flat,
            List(5) { listOf(-6f, -6f, 0f, 0f) }.flatten(),
            flat + List(5) { -12f },
            flat.take(8)
        )) {
            val cue = checkNotes(bad)
            assertNull(cue.closer)
            assertFalse(cue.allowReference)
            assertTrue(PhoneContrast.toneGuide(pair, false, trace(bad)).isEmpty())
        }
    }

    @Test fun risingDippingAndFallingAreDistinctAndLowPlateauAbstains() {
        fun cue(pair: Int, vararg levels: Int): String? {
            val notes = levels.flatMap { n -> List(4) { n.toFloat() } }
            return LocalContrast.assess(SoundPair.drills("zh")[pair], quiet(600), trace(notes))!!.closer
        }
        assertEquals("麻", cue(0, -2, -2, -1, 1, 4))
        assertEquals("买", cue(1, 2, 0, -4, -3, 1))
        assertEquals("卖", cue(1, 4, 3, 0, -2, -5))
        assertNull(cue(1, 4, 2, 0, 0, 0))
        assertNull(cue(0, 2, 0, -4, -3, 1))
    }

    @Test fun sustainedVowelAfterInitialFricationIsRequired() {
        val hiss = tone(80, 6000, 1800)
        val truncated = tone(220, 200, 800) + hiss + tone(20)
        assertNull(evaluate("en", 1, truncated).closer)
        assertNull(evaluate("zh", 3, truncated).closer)
        assertEquals("sin", evaluate("en", 1, hiss + tone(200)).closer)
        assertEquals("四", evaluate("zh", 3, hiss + tone(200)).closer)
        assertEquals("是", evaluate("zh", 3, tone(80, 3500, 1800) + tone(200)).closer)
    }

    @Test fun spanishStressNeedsTwoClearVowelsAndTrillNeedsRecovery() {
        fun word(a: Int, b: Int) = tone(140, 200, a) + quiet(80) + tone(140, 200, b)
        val first = evaluate("es", 1, word(6000, 3200))
        val second = evaluate("es", 1, word(3200, 6000))
        assertTrue("первый слог" in first.detail)
        assertTrue("второй слог" in second.detail)
        assertNull(first.closer)
        assertNull(second.closer)
        assertNull(evaluate("es", 1, word(6000, 6000)).closer)
        val tap = tone(10, 200, 1000)
        assertEquals("pero", evaluate("es", 0, tone(110) + tap + tone(110)).closer)
        assertEquals("perro", evaluate("es", 0, tone(110) + tap + tone(30) + tap + tone(110)).closer)
        assertNull(evaluate("es", 0, tone(270)).closer)
    }


    @Test fun devoicedOnsetAndSlowFinalVowelDoNotImplyGemination() {
        val weak = tone(70, 5200, 1200) + quiet(170) + tone(190)
        assertNull(evaluate("ja", 0, weak).closer)
        val clear = tone(70, 5200, 1200) + quiet(40) + tone(190)
        assertEquals("きて", evaluate("ja", 0, clear).closer)
    }

    @Test fun shipAndSheepRequireSharedInitialSoundAndDifferentVowelQuality() {
        val hiss = tone(100, 4300, 2400)
        fun example(low: Int, high: Int) = ShortArray(3200) { i ->
            val t = 2 * PI * i / 16000
            (3600 * sin(100 * t) + 4800 * sin(low * t) + 1700 * sin(high * t)).toInt().toShort()
        }
        val short = example(400, 2000)
        val long = example(300, 2500)
        assertEquals("ship", evaluate("en", 0, hiss + short).closer)
        assertEquals("sheep", evaluate("en", 0, hiss + long).closer)
        assertNull(evaluate("en", 0, long).closer)
        assertNull(evaluate("en", 0, hiss + short + hiss).closer)
    }

    @Test fun roomNoiseDuringAClosureMustNotCreateAShortGap() {
        val word = quiet(180) + tone(60, 5100, 1900) + tone(110) + quiet(220) + tone(160) + quiet(180)
        val random = kotlin.random.Random(123)
        for (offset in listOf(0, 40, 80, 120)) {
            val pcm = ShortArray(offset) + word
            for (i in pcm.indices) pcm[i] = (pcm[i] + random.nextInt(-440, 441)).toShort()
            val cue = LocalContrast.assess(SoundPair.drills("ja")[0], pcm, SpeechAnalysis.analyze(pcm)!!)!!
            assertNotEquals("きて", cue.closer)
        }
    }

    @Test fun shortAsymmetricStressWindowAbstainsEvenBetweenPitchFrames() {
        val pair = SoundPair.drills("es")[1]
        val sample = quiet(210) + tone(80) + quiet(20) + tone(10, 200, 600) + tone(10) + quiet(210)
        assertEquals(12, DrillSignal.extract(sample)!!.frames)
        val trace = SpeechAnalysis.analyze(sample)!!
        assertEquals(140, trace.millis)
        assertNull(LocalContrast.assess(pair, sample, trace)!!.closer)
        // Exercise every position of a two-frame weak interval in short clips.
        for (length in 12..24) for (boundary in 2 until length - 3) {
            val short = quiet(210) + tone(boundary * 10) + quiet(20) +
                tone((length - boundary - 2) * 10) + quiet(210)
            val signal = DrillSignal.extract(short) ?: continue
            WordLandmarks.spanishStress(signal)
        }
    }

    @Test fun allLocalDrillsRespectQualityVetoAndBoundaries() {
        val good = trace(List(16) { 0f })
        for (language in listOf("zh", "ja", "en", "es")) {
            for (pair in SoundPair.drills(language)) {
                for (bad in listOf(good.copy(clipping = true), good.copy(timingReliable = false), good.copy(pauses = 1))) {
                    val result = LocalContrast.assess(pair, tone(300), bad) ?: continue
                    assertNull(result.closer)
                    assertFalse(result.allowReference)
                }
            }
        }
        assertNull(DrillSignal.extract(quiet(300)))
        assertNull(DrillSignal.extract(tone(10)))
    }
}

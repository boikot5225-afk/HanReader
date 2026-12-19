package com.hanreader.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PronunciationTest {
    private fun tone(start: Double, end: Double = start, length: Int = 16000, level: Int = 6500): ShortArray {
        var phase = 0.0
        return ShortArray(length) { i ->
            phase += 2 * PI * (start + (end - start) * i / length) / 16000
            (level * sin(phase)).toInt().toShort()
        }
    }

    @Test fun silenceNoiseAndImpulseCannotBeInterpretedAsSpeech() {
        assertNull(SpeechAnalysis.analyze(ShortArray(32000)))
        assertNull(SpeechAnalysis.analyze(tone(140.0, length = 1600)))
        assertNull(SpeechAnalysis.analyze(ShortArray(16000) { 1450 }))
        assertNull(SpeechAnalysis.analyze(tone(200.0, level = 60)))
        assertNull(SpeechAnalysis.analyze(ShortArray(16000).also { it[600] = Short.MAX_VALUE }))
        val rng = Random(42)
        assertNull(SpeechAnalysis.analyze(ShortArray(16000) { rng.nextInt(-1800, 1800).toShort() }))
    }

    @Test fun movementIsRelativeToTheSpeaker() {
        val model = SpeechAnalysis.analyze(tone(140.0, 215.0))!!
        val lower = SpeechAnalysis.analyze(tone(99.0, 155.0))!!
        val opposite = SpeechAnalysis.analyze(tone(245.0, 140.0))!!
        assertEquals("подъём", model.movement)
        assertEquals(model.movement, lower.movement)
        assertEquals("снижение", opposite.movement)
        assertEquals("ровное звучание", SpeechAnalysis.analyze(tone(200.0))!!.movement)
        assertTrue(SpeechAnalysis.feedback(opposite, model, true).any { "снижение" in it })
        assertTrue(SpeechAnalysis.feedback(opposite, model, false).none { "снижение" in it })
    }

    @Test fun ignoreOuterSilenceButCountInteriorPausesAndClipping() {
        val sound = tone(160.0)
        val silence = ShortArray(8000)
        val take = SpeechAnalysis.analyze(silence + sound + silence + sound + silence)!!
        assertEquals(2500, take.millis)
        assertEquals(1, take.pauses)
        assertNull(take.pitch[60])
        assertTrue(SpeechAnalysis.feedback(take, SpeechAnalysis.analyze(sound), false).any { "пауз" in it })
        val clipped = SpeechAnalysis.analyze(sound.also { it.fill(Short.MAX_VALUE, 0, 230) })!!
        assertTrue(clipped.clipping)
        assertTrue(SpeechAnalysis.feedback(clipped, take, false).single().contains("микрофона"))
    }

    @Test fun acceptsMonoWavAndRejectsMalformedOrTooLongAudio() {
        val input = tone(195.0)
        val wav = SpeechAnalysis.wav(input)
        assertEquals(44 + 2 * input.size, wav.size)
        assertEquals(SpeechAnalysis.analyze(input), SpeechAnalysis.reference(wav))
        assertNull(SpeechAnalysis.reference(wav.copyOf(40)))
        assertNull(SpeechAnalysis.reference(wav.copyOf(wav.size - 2)))
        assertNull(SpeechAnalysis.reference(SpeechAnalysis.wav(ShortArray(16000 * 12 + 1))))
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(24, 24000)
        assertNotNull(SpeechAnalysis.reference(wav))
        header.putShort(22, 2)
        assertNull(SpeechAnalysis.reference(wav))
    }

    @Test fun guidanceDistinguishesSingleTonesAndLanguageFeatures() {
        assertTrue(SpeechAnalysis.tip("zh-CN", "马", "mǎ").contains("Третий"))
        assertTrue(SpeechAnalysis.tip("zh-CN", "麻", "ma2").contains("Второй"))
        assertFalse(SpeechAnalysis.tip("zh-CN", "你好", "nǐ hǎo").contains("Третий"))
        assertTrue(SpeechAnalysis.tip("en-US", "thin", "/θɪn/").contains("языка"))
        assertTrue(SpeechAnalysis.tip("es-ES", "árbol", "").contains("знаком"))
        assertTrue(SpeechAnalysis.tip("ja-JP", "切手", "きって").contains("паузу"))
    }

    @Test fun comparesWordsAndCharactersWithoutDroppingRepetitions() {
        assertTrue(LocalDictation.compare("Don't stop!", "don’t STOP", "en-US").exact)
        assertEquals(listOf("very"), LocalDictation.compare("very very good", "very good", "en-US").review)
        assertEquals(listOf("está"), LocalDictation.compare("¿Dónde está?", "dónde esta", "es-ES").review)
        assertEquals(listOf("好"), LocalDictation.compare("你好！", "你", "zh-CN").review)
        assertEquals(listOf("っ"), LocalDictation.compare("きって", "きて", "ja-JP").review)
        assertFalse(LocalDictation.compare("你好", "你很好", "zh-CN").exact)
    }

    @Test fun failedPronunciationReturnsBeforeOtherWordsWithoutChangingReading() {
        val word = WordCard(1, "es-ES", "casa", "", "дом", "", "", introducedAt = 1)
        val skill = WordPracticeSkill.Pronunciation
        val prior = WordPractice.recognize("", true)
        val history = CardHistory.add(WordPractice.grade(prior, skill, false), CardAnswer(1, skill.name, false))
        val practice = word.copy(practiceResults = history)
        val queue = SkillPractice.manualQueue(listOf(word.copy(id = 2, word = "cielo"), practice), emptyList(), skill)
        assertEquals(listOf(1L, 2L), queue.toList())
        assertEquals(WordPractice.recognition(prior), WordPractice.recognition(history))
        assertEquals(WordPracticeResult(1, 0), WordPractice.read(history)[skill])
    }

    @Test fun contrastDrillsAreDistinctAndAcceptedByTheirKokoroVoice() {
        for (language in com.hanreader.app.lang.Languages.ALL) {
            val pairs = SoundPair.drills(language.tag)
            assertEquals(4, pairs.size)
            assertEquals(8, pairs.flatMap { listOf(it.a, it.b) }.distinct().size)
            for (pair in pairs) {
                assertTrue(com.hanreader.app.reader.Kokoro.supports(language, pair.a))
                assertTrue(com.hanreader.app.reader.Kokoro.supports(language, pair.b))
                assertTrue(pair.focus.isNotBlank() && pair.first != pair.second)
            }
        }
    }

    @Test fun lowGainSpeechSurvivesButSteadyHighWhistlesHaveNoVoiceContour() {
        val speech = tone(135.0, 219.0, level = 54)
        val quiet = ShortArray(4800) + speech + ShortArray(1600)
        assertEquals("подъём", SpeechAnalysis.analyze(quiet)?.movement)
        for (hz in listOf(500.0, 700.0, 1000.0, 1500.0, 2000.0, 3500.0)) {
            assertNull(SpeechAnalysis.analyze(tone(hz)))
        }
    }

    @Test fun playbackRateIsAppliedBeforeGivingDurationAdvice() {
        val ref = SpeechAnalysis.analyze(tone(200.0))!!
        val slow = SpeechAnalysis.analyze(tone(200.0, length = 22857))!!
        assertTrue(SpeechAnalysis.feedback(slow, ref, false).any { "длиннее" in it })
        assertFalse(SpeechAnalysis.feedback(slow, ref, false, 0.7f).any { "длиннее" in it })
    }

    @Test fun preserveOriginalTokensAndAvoidHomographOnRetry() {
        assertEquals(listOf("We’ll"), LocalDictation.compare("We’ll go", "well go", "en-US").review)
        assertTrue(LocalDictation.compare("WE'LL go", "we’ll go", "en-US").exact)
        assertEquals(listOf("José"), LocalDictation.compare("Hola, José", "hola", "es-ES").review)
    }

    @Test fun voiceExamplesDoNotUseApproximateStemsOrOverlongFirstExample() {
        val card = WordCard(1, "es-ES", "casa", "", "дом", "Es mi casa.", "")
        val examples = listOf(CardExample(1, 1, "Casi nunca llueve.", ""),
            CardExample(2, 1, "casa ".repeat(60), ""))
        assertEquals("Es mi casa.", WordPractice.voiceExample(card, examples))
    }

    @Test fun sameSpellingDifferentReadingsBothReachPractice() {
        val card = WordCard(1, "zh-CN", "行", "xíng", "идти", "", "")
        assertEquals(setOf(1L, 2L), SkillPractice.manualQueue(listOf(card, card.copy(id = 2, reading = "háng")),
            emptyList(), WordPracticeSkill.Pronunciation).toSet())
    }

    @Test fun playbackGainNeverChangesTheInputOrClipsALoudRecording() {
        val quiet = tone(180.0, level = 100)
        val copy = quiet.clone()
        val loud = tone(180.0, level = 30000)
        val scaled = ByteBuffer.wrap(SpeechAnalysis.replay(quiet)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(12 * quiet[10], scaled.getShort(44 + 20).toInt())
        assertArrayEquals(copy, quiet)
        assertArrayEquals(SpeechAnalysis.wav(loud), SpeechAnalysis.replay(loud))
    }

    @Test fun practisedWordsCannotPermanentlyExcludeFreshWordsFromSpeaking() {
        val skill = WordPracticeSkill.Pronunciation
        val fresh = WordCard(1,"ja-JP","本","ほん","книга","","")
        val pool = (2L..7L).map { fresh.copy(id = it, word = "本$it", introducedAt = 1,
            practiceResults = WordPractice.grade("", skill, true)) }
        assertEquals(1L, SkillPractice.manualQueue(pool + fresh, emptyList(), skill).first())
    }
}

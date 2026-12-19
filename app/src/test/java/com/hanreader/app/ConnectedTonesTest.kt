package com.hanreader.app

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class ConnectedTonesTest {
    private val rise = List(9) { it * 0.5f - 2f }
    private val fall = rise.reversed()
    private val dip = listOf(1f, 0f, -1f, -2f, -3f, -2f, -1f, 0f, 1f)
    private val flat = List(9) { 0f }

    private fun speech(vararg syllables: List<Float>, gap: Int = 3): VoiceTrace {
        val values = mutableListOf<Float?>()
        for (syllable in syllables) {
            if (values.isNotEmpty()) repeat(gap) { values.add(null) }
            values.addAll(syllable)
        }
        return VoiceTrace(values, values.map { if (it == null) 0f else 0.9f },
            if (gap >= 15) syllables.size - 1 else 0, false)
    }

    private fun uncertain(text: String, mine: VoiceTrace, reference: VoiceTrace) {
        val lines = ConnectedTones.feedback(text, mine, reference)
        assertTrue(lines.single().contains("Повтори"))
    }

    @Test fun comparesSpokenSandhiInsteadOfExpectingTwoThirdToneDips() {
        val model = speech(rise, dip)
        val spoken = speech(rise.map { it - 3f }, dip.map { it - 3f })
        val aligned = ConnectedTones.feedback("你好！", spoken, model)
        assertTrue(aligned.first().contains("你↗  好↘↗"))
        assertFalse(aligned.last().contains("Сравни"))
        val difference = ConnectedTones.feedback("你好", speech(dip, dip), model)
        assertTrue(difference.last().contains("1-й слог «你»"))
        assertTrue(difference.last().contains("в образце подъём", ignoreCase = true))
    }

    @Test fun usesLocalValleysEvenWithoutSilenceAndShowsOnlyFirstDifference() {
        val spoken = speech(rise, fall, flat, gap = 0)
        val model = speech(rise, rise, rise, gap = 0)
        val energy = spoken.energy.toMutableList().apply { set(9, .25f); set(18, .3f) }
        val lines = ConnectedTones.feedback("我明白", spoken.copy(energy = energy), model.copy(energy = energy))
        assertTrue(lines.first().contains("我↗  明↘  白→"))
        assertTrue(lines.last().contains("2-й слог «明»"))
        assertFalse(lines.last().contains("3-й слог"))
        uncertain("我明白", spoken, model)
    }

    @Test fun shortWeakSyllableRemainsUnrated() {
        val spoken = speech(rise, fall, flat.take(4))
        val lines = ConnectedTones.feedback("学会了", spoken, spoken)
        assertTrue(lines.first().contains("了?"))
        assertTrue(lines.last().contains("мало данных"))
        uncertain("会了", speech(fall, flat.take(4)), speech(fall, flat))
    }

    @Test fun noComparisonAcrossChangedPausesOrDisplacedSyllables() {
        val normal = speech(rise, fall)
        val pause = speech(rise, fall, gap = 17)
        assertTrue(ConnectedTones.feedback("来，看", pause, pause).first().contains("来↗"))
        uncertain("来看", normal, pause)
        uncertain("来看", speech(rise + rise + rise + rise, fall), normal)
        uncertain("来看", normal, speech(rise, flat, fall))
        uncertain("来看", normal, normal.copy(energy = List(normal.energy.size) { 0f }))
    }

    @Test fun avoidFalseConfidenceForOctaveErrorsAndBorderlinePitch() {
        val model = speech(rise, fall)
        uncertain("不用", speech(rise.toMutableList().apply { set(4, 12f) }, fall), model)
        uncertain("不用", speech(List(9) { if (it % 2 == 0) 0f else 1.4f }, fall), model)
        uncertain("不用", speech(rise.map { it * 0.5f }, fall), model)
        uncertain("不用", model, model.copy(pitch = model.pitch.dropLast(1)))
        assertTrue(ConnectedTones.feedback("不用", model.copy(clipping = true), model).isEmpty())
    }

    @Test fun mergedSyllablesCanOnlyDescribeTheOpeningWithoutCharacterLabels() {
        val joined = speech(rise, fall, flat + flat)
        val lines = ConnectedTones.feedback("晚上八点", joined, joined)
        assertTrue(lines.first().contains("Первые два звучных участка"))
        assertTrue(lines.last().contains("Границы слогов неясны"))
        assertTrue(lines.none { it.any { c -> c in '一'..'鿿' } })
        uncertain("晚上八点", joined, speech(rise, fall, flat, flat))
        uncertain("晚上八点", joined, speech(rise, fall, flat + flat, gap = 12))
        assertTrue(ConnectedTones.feedback("晚上八点", joined.copy(timingReliable = false), joined).isEmpty())
    }

    @Test fun declineAmbiguousCharacterCounts() {
        val spoken = speech(rise, fall)
        for (text in listOf("来", "花儿", "这兒", "5月", "EN中文", "一🙂天")) {
            assertTrue(text, ConnectedTones.feedback(text, spoken, spoken).isEmpty())
        }
    }

    @Test fun comparesRealPcmAtMicAndKokoroRatesWithDifferentDurations() {
        fun sweep(rate: Int, start: Int, end: Int, frames: Int): ShortArray {
            val size = rate / 50 * frames
            var phase = 0.0
            return ShortArray(size) { i ->
                phase += 2 * PI * (start + (end - start) * i.toDouble() / size) / rate
                (5000 * sin(phase)).toInt().toShort()
            }
        }
        val pcm = sweep(16000, 130, 180, 13) + ShortArray(1600) + sweep(16000, 185, 132, 16)
        val sample = sweep(24000, 210, 290, 10) + ShortArray(1920) + sweep(24000, 195, 272, 12)
        val mine = SpeechAnalysis.analyze(pcm)!!
        val model = SpeechAnalysis.analyze(sample, 24000)!!
        val lines = ConnectedTones.feedback("中国", mine, model)
        assertTrue(lines.last(), lines.last().contains("2-й слог «国»"))
    }
}

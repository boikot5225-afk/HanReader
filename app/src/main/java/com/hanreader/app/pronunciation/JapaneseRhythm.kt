package com.hanreader.app

/**
 * Landmarks for the four specific kana contrasts in SoundPair. The ratio
 * is relative to this utterance, not the duration of someone else's voice.
 * No pitch-accent, phoneme or lexical recognition is implied.
 */
internal object JapaneseRhythm {
    private fun timing(label: String, frames: Int, long: Boolean) =
        LocalContrast.Finding(long, "$label · около ${frames * 10} мс.")

    fun closure(s: DrillSignal, slowStop: Boolean): LocalContrast.Finding? = with(s) {
        // The /i/ in /kite/ often devoices. Frication can be the only
        // evidence of the first mora. Don't trim up to the first pitch.
        fun vowel(i: Int) = level[i] > 0.27 && roughness[i] < 0.74
        fun hiss(i: Int) = level[i] > maxOf(0.035, noiseGate) && roughness[i] > 0.8
        val tail = (1 until frames).lastOrNull { vowel(it) && vowel(it - 1) } ?: return null
        if (tail < frames / 2 || frames - tail > 20) return null
        var onset = tail
        while (onset > 0 && vowel(onset - 1)) onset--
        if (onset < 5 || tail - onset < 2) return null
        // The release burst of /t/ can occupy more than one frame.
        // It cannot by itself be the first consonant of the word.
        val anchor = (1 until onset - 1).lastOrNull {
            (hiss(it) && hiss(it - 1) && (it < onset - 3 || (it >= 2 && hiss(it - 2)))) ||
                (vowel(it) && vowel(it - 1))
        } ?: return null
        // Without a front consonant the silence may split two unrelated
        // vowels. Do not apply the /kite/ timing rule to e.g. /oto/.
        if ((0..anchor).count(::hiss) < 2) return null
        val gap = onset - anchor - 1
        if (gap <= 6 && hiss(anchor)) {
            // A long release at /t/ can masquerade as the first mora.
            // Reject a short verdict if another sound precedes the burst
            // across a much longer silent stretch.
            var burst = anchor
            while (burst > 0 && hiss(burst - 1)) burst--
            val earlier = (0 until burst).lastOrNull { hiss(it) || vowel(it) }
            if (earlier != null && burst - earlier > 8) return null
        }
        if (gap !in 1..42 || gap.toDouble() > 0.60 * frames || strongest(onset, tail + 1) < 0.5) return null
        if (slowStop || gap >= 30) {
            if (gap < 28 || tail - onset < 5 || (0..anchor).count(::hiss) < 3 ||
                (anchor + 1 until onset - 2).any { level[it] > 0.24 }) return null
        }
        // An isolated stop release immediately before /e/ is expected.
        val quiet = (anchor + 1 until onset).count { level[it] < 0.22 }
        if (quiet < gap * 0.6) return null
        val fraction = gap.toDouble() / frames
        // If /i/ devoices, its quiet part and the closure can merge into
        // one apparent gap. A gap comparable to the final /e/ alone does
        // not justify marking a geminate in careful, slow speech.
        val sustainedI = (maxOf(2, anchor - 2)..anchor).any { i -> vowel(i - 2) && vowel(i - 1) && vowel(i) }
        val long = when {
            gap <= 6 && fraction <= 0.25 -> false
            gap >= 10 && fraction >= 0.30 && (sustainedI || gap > 1.35 * (frames - onset)) -> true
            else -> return null
        }
        return timing("Смычка перед /t/", gap, long)
    }

    fun middleA(s: DrillSignal): LocalContrast.Finding? = with(s) {
        if (frames < 30) return null
        // Locate /s/ by sustained aperiodic energy. A weak /s/ may be
        // nearly silent, so require a following voiced nucleus as well.
        fun hiss(i: Int) = roughness[i] > 0.72 && level[i] > maxOf(0.006, noiseGate)
        val end = (frames / 3..frames * 2 / 3).firstOrNull { i ->
            hiss(i) && (i..i + 4).count(::hiss) >= 2 && (i..i + 4).any { roughness[it] > 0.95 }
        } ?: return null
        val resumed = (end + 3..frames - 4).any { i ->
            (i..i + 3).all { roughness[it] < 0.65 && level[it] > maxOf(0.09, noiseGate) } &&
                strongest(i, i + 4) >= 0.17
        }
        if (!resumed) return null
        val stop = dip(frames / 10..end * 2 / 3, frames / 6, 0.61) ?: return null
        val peak = strongest(stop + 1, end)
        if (peak < 0.45) return null
        val start = (stop + 1 until end).firstOrNull { level[it] > peak * 0.36 } ?: return null
        val last = (start until end).lastOrNull { level[it] > peak * 0.17 } ?: return null
        val span = last + 1 - start
        if (span < 5 || end - last > 6 || (start..last).count { level[it] < 0.12 } > 1) return null
        val ratio = span.toDouble() / frames
        val long = when {
            ratio in 0.10..0.215 && span < 1.25 * start -> false
            ratio in 0.255..0.46 && span > start -> true
            else -> return null
        }
        return timing("Гласная /a/ перед /s/", span, long)
    }

    fun firstI(s: DrillSignal): LocalContrast.Finding? = with(s) {
        // Look for the brief reduction around /ɾ/. Do not infer vowel
        // length from the total word duration or a missing final vowel.
        if (frames < 21 || roughness.count { it > 0.9 } > 3) return null
        val start = indices.firstOrNull { level[it] > 0.24 } ?: return null
        val end = indices.lastOrNull { level[it] > 0.12 } ?: return null
        val length = end + 1 - start
        if (length < 20 || start > frames / 4) return null
        // Both boundaries cut through loud sound in some excerpts from
        // running speech. The denominator of the duration ratio is unknown.
        if (level[start] > 0.35 && level[end] > 0.42) return null
        val tap = dip(start + length / 3..start + 3 * length / 4, minOf(10, length / 4), 0.57) ?: return null
        val before = strongest(start, tap)
        val after = strongest(tap + 1, end + 1)
        if (minOf(before, after) < 0.35 || end - tap < 5) return null
        val last = (start until tap).lastOrNull { level[it] > before * 0.53 } ?: return null
        val next = (tap + 1..end).firstOrNull { level[it] > after * 0.53 } ?: return null
        if (end - next + 1 < 6 || next - last > 10 || (start..last).count { level[it] < before * 0.2 } > 1) return null
        val span = last - start + 1
        val ratio = span.toDouble() / length
        val long = when {
            ratio in 0.28..0.51 -> false
            ratio in 0.59..0.76 -> true
            else -> return null
        }
        return timing("Гласная /i/ перед /ɾ/", span, long)
    }

    fun beforeK(s: DrillSignal): LocalContrast.Finding? = with(s) {
        // Look for a low-frequency interval *before* the closure. A long
        // silence alone is not evidence of a nasal mora.
        fun voiced(i: Int) = level[i] > 0.23 && roughness[i] < 0.75
        val start = indices.firstOrNull(::voiced) ?: return null
        val end = indices.lastOrNull(::voiced) ?: return null
        val length = end + 1 - start
        if (length < 16) return null
        val gap = (start + length / 4..end - length / 4).minBy { level[it] }
        if (level[gap] > 0.12) return null
        val last = (start until gap).lastOrNull { level[it] > 0.16 } ?: return null
        val next = (gap + 1..end).firstOrNull { level[it] > 0.16 } ?: return null
        val span = last - start + 1
        val tail = end - next + 1
        if (minOf(span, tail) < 5 || next - last !in 3..22 ||
            (start..last).count { level[it] < 0.10 } > 1 ||
            (next..end).count { level[it] < 0.10 } > 1) return null
        val fraction = span.toDouble() / length
        val center = (last - 3..last).map { center(it, 1, 10) }.average()
        val rough = (last - 3..last).map { roughness[it] }.average()
        return when {
            fraction in 0.38..0.65 && span >= 9 && span > tail && center < 335 && rough < 0.18 ->
                timing("Перед /k/ слышен низкий гул. Длина первой части", span, true)
            fraction in 0.17..0.34 && span <= tail && center > 350 && rough > 0.19 ->
                timing("Перед /k/ первая часть короткая", span, false)
            else -> null
        }
    }
}

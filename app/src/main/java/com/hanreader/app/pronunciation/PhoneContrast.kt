package com.hanreader.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * Compare a known contrast against two examples from one voice. A match here
 * is acoustic similarity within a drill, never a phoneme or competence score.
 * Windows are approximate fractions of the trimmed word, not forced alignment.
 */
internal object PhoneContrast {
    private enum class Cue { SPECTRUM, RHYTHM, TONE, ASPIRATION }
    private data class Focus(val label: String, val from: Int, val to: Int, val cue: Cue = Cue.SPECTRUM)

    private fun focus(pair: SoundPair): Focus? = when (pair.a to pair.b) {
        "ship" to "sheep" -> Focus("Гласные /ɪ/ и /iː/", 28, 76)
        "thin" to "sin" -> Focus("Начальные /θ/ и /s/", 0, 35)
        "west" to "vest" -> Focus("Начальные /w/ и /v/", 0, 34)
        "cap" to "cab" -> Focus("Гласная и окончание /p/ или /b/", 28, 100, Cue.RHYTHM)
        "pero" to "perro" -> Focus("Середина слова · /ɾ/ и /r/", 26, 76, Cue.RHYTHM)
        "papa" to "papá" -> Focus("Ударение в двух слогах", 0, 100, Cue.RHYTHM)
        "caña" to "cana" -> Focus("Середина слова · /ɲ/ и /n/", 32, 76)
        "pala" to "para" -> Focus("Середина слова · /l/ и /ɾ/", 30, 76)
        "きて" to "きって" -> Focus("Смычка перед /t/", 12, 76, Cue.RHYTHM)
        "おばさん" to "おばあさん" -> Focus("Долгота /a/", 18, 72, Cue.RHYTHM)
        "ビル" to "ビール" -> Focus("Долгота /i/", 0, 78, Cue.RHYTHM)
        "かこ" to "かんこ" -> Focus("Носовая мора ん", 20, 76, Cue.RHYTHM)
        "妈" to "麻" -> Focus("Первый и второй тон", 0, 100, Cue.TONE)
        "买" to "卖" -> Focus("Третий и четвёртый тон", 0, 100, Cue.TONE)
        "八" to "趴" -> Focus("Придыхание в начале слога", 0, 35, Cue.ASPIRATION)
        "四" to "是" -> Focus("Начальные s и sh", 0, 40)
        else -> null
    }

    private data class Clip(val samples: ShortArray, val rate: Int, val trace: VoiceTrace) {
        fun usable() = trace.hasPitch && !trace.clipping && trace.timingReliable &&
            trace.pauses == 0 && trace.millis in 160..2400
    }

    private fun decode(bytes: ByteArray): Clip? {
        // reference() checks header, channels, depth, sample rate and data length.
        val trace = SpeechAnalysis.reference(bytes) ?: return null
        val wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray((bytes.size - 44) / 2)
        wav.position(44)
        wav.asShortBuffer().get(samples)
        return Clip(samples, wav.getInt(24), trace).takeIf { it.usable() }
    }

    private val unclear = listOf("Не получилось уверенно различить варианты. Сравни оба образца на слух.")

    // Give a production cue even offline. This measures the learner's contour
    // independently of whether the synthesizer can model the contrast.
    fun toneGuide(pair: SoundPair, second: Boolean, trace: VoiceTrace): List<String> {
        if (focus(pair)?.cue != Cue.TONE || trace.clipping || !trace.timingReliable ||
            trace.pauses != 0 || trace.millis !in 160..2400) return emptyList()
        val notes = pitchProfile(trace) ?: return emptyList()
        val target = if (second) pair.b else pair.a
        val start = notes.take(3).average()
        val middle = notes.slice(4..7).average()
        val end = notes.takeLast(3).average()
        fun arrow(delta: Double) = when {
            delta > 1.0 -> "↗"
            delta < -1.0 -> "↘"
            else -> "→"
        }
        val action = when (target) {
            "妈" -> "mā · удерживай ровный высокий звук без подъёма в конце."
            "麻" -> "má · начни в середине своего диапазона и подними голос к концу."
            "买" -> "mǎi · в отдельном слоге опусти голос к низкой точке, затем подними."
            "卖" -> "mài · начни высоко и резко опусти голос."
            else -> return emptyList()
        }
        return listOf("Твой голос · начало ${arrow(middle - start)} середина ${arrow(end - middle)} конец",
            "Попробуй ещё раз · $action")
    }

    // Estimate the delay before sustained voicing, not a precise release time.
    // Starting a voiced vowel earlier or later can change the spectral average
    // enough to reverse this contrast across speakers.
    private fun aspiration(clips: List<Clip>, pair: SoundPair, second: Boolean): List<String> {
        val delays = clips.map { clip ->
            val trace = clip.trace
            val i = (0 until trace.pitch.size - 2).firstOrNull { k ->
                trace.pitch[k] != null && trace.pitch[k + 1] != null && trace.pitch[k + 2] != null
            } ?: return unclear
            if (i > 7 || i * 2 > trace.pitch.size || trace.pitch.take(i).any { it != null }) return unclear
            i
        }
        val (mine, first, secondDelay) = delays
        if (first > 1 || secondDelay < 3 || secondDelay - first < 2) return unclear
        val a = abs(mine - first)
        val b = abs(mine - secondDelay)
        if (mine == 2 || min(a, b) > 2 || a == b) return unclear
        val closer = if (a < b) pair.a else pair.b
        val target = if (second) pair.b else pair.a
        val cue = if (target == pair.b) "Сравни выдох на ладони в pā и bā." else "В bā выдох слабее, чем в pā."
        return listOf("Начало звука до устойчивого голоса · около ${mine * 20} мс (шаг 20 мс).",
            "По времени ближе к образцу «$closer». $cue")
    }

    fun feedback(pair: SoundPair, second: Boolean, mine: ShortArray, a: ByteArray, b: ByteArray): List<String> {
        val part = focus(pair) ?: return emptyList()
        val trace = SpeechAnalysis.analyze(mine)
        val user = trace?.let { Clip(mine, SpeechAnalysis.RATE, it) }
        if (user == null || !user.usable()) return listOf("Запиши одно слово целиком в тишине, без длинных пауз и перегрузки.")
        val left = decode(a) ?: return unclear
        val right = decode(b) ?: return unclear
        val clips = listOf(user, left, right)
        if (clips.maxOf { it.trace.millis } > 2.5 * clips.minOf { it.trace.millis }) return unclear
        if (part.cue == Cue.ASPIRATION) return aspiration(clips, pair, second)
        val tone = part.cue == Cue.TONE
        val profiles = clips.map { clip ->
            if (tone) pitchProfile(clip.trace) ?: return unclear else spectrumProfile(clip, part)
        }
        // Some synthesizers give almost identical intonation to isolated
        // characters. Require evidence of the expected contrast in the models.
        if (tone && (!toneFits(pair.a, profiles[1]) || !toneFits(pair.b, profiles[2]))) {
            return listOf("В образцах тоны различаются недостаточно чётко. Ориентируйся на движение своего голоса.")
        }
        fun distance(i: Int, j: Int): Double {
            val x = profiles[i]
            val y = profiles[j]
            return sqrt(x.indices.sumOf { k -> (x[k] - y[k]).pow(2) } / BINS)
        }
        val apart = distance(1, 2)
        val da = distance(0, 1)
        val db = distance(0, 2)
        // Abstain on indistinguishable references, out-of-domain input or
        // a weak margin. Thresholds are conservative heuristics, not probabilities.
        if (apart < (if (tone) 1.25 else 0.17) ||
            min(da, db) > (if (tone) 2.4 else 0.72) ||
            abs(da - db) < max(apart * 0.20, max(da, db) * 0.14)) return unclear
        val closer = if (db < da) pair.b else pair.a
        if (tone && !toneFits(closer, profiles[0])) return unclear
        val target = if (second) pair.b else pair.a
        val cue = when (part.cue) {
            Cue.TONE -> "Движение голоса"
            Cue.ASPIRATION -> return unclear
            Cue.SPECTRUM -> "Спектр звука"
            Cue.RHYTHM -> "Ритм и спектр"
        }
        val start = user.trace.millis * part.from / 100
        val end = user.trace.millis * part.to / 100
        val suggestion = if (target == closer) "Сравни ещё раз на слух." else "Послушай «$target» и повтори."
        return listOf("${part.label} · примерно $start–$end мс от начала звучания.",
            "$cue ближе к образцу «$closer». $suggestion")
    }

    private fun pitchChange(notes: DoubleArray) =
        notes.takeLast(3).average() - notes.take(3).average()

    // These are isolated citation forms only. Do not apply these gates to a phrase.
    private fun toneFits(word: String, notes: DoubleArray): Boolean {
        val change = pitchChange(notes)
        val middle = notes.slice(4..7).average()
        return when (word) {
            "妈" -> abs(change) < 1.6 && notes.max() - notes.min() < 3.5
            "麻" -> change > 1.8
            "买" -> min(notes.take(3).average(), notes.takeLast(3).average()) > middle + 1.4
            "卖" -> change < -2.0
            else -> false
        }
    }

    // Compare trajectories in semitones relative to each speaker's median.
    // Ignore unvoiced portions but never infer a contour from a few isolated frames.
    private fun pitchProfile(trace: VoiceTrace): DoubleArray? {
        val notes = trace.pitch.filterNotNull()
        if (notes.size < 8 || notes.size * 2 < trace.pitch.size ||
            notes.zipWithNext().any { (x, y) -> abs(x - y) > 8 }) return null
        return DoubleArray(BINS) { bin ->
            val start = bin * notes.size / BINS
            val end = maxOf(start + 1, (bin + 1) * notes.size / BINS)
            notes.subList(start, end).average()
        }
    }

    // Triangular mel filterbank on a shared 50 Hz grid at both sample rates.
    // Pre-emphasis keeps fricative noise audible beside the following vowel.
    private const val BANDS = 16
    private const val BINS = 12
    private const val WIDTH = BANDS + 1
    private val mel = DoubleArray(141) { (BANDS + 1) * ln1p(it / 14.0) / ln(11.0) }

    private fun spectrumProfile(clip: Clip, part: Focus): DoubleArray {
        val length = clip.rate / 50
        val hann = DoubleArray(length) { 0.5 - 0.5 * cos(2 * PI * it / (length - 1)) }
        val coefficients = DoubleArray(mel.size) { 2 * cos(2 * PI * it / length) }
        val signal = DoubleArray(length)
        val bands = DoubleArray(BANDS + 2)
        val first = part.from * clip.trace.energy.size / 100
        val end = (part.to * clip.trace.energy.size + 99) / 100
        val profile = DoubleArray(BINS * WIDTH)
        for (frame in first until end) {
            val level = clip.trace.energy[frame].toDouble()
            if (level < 0.035) continue
            val offset = (clip.trace.startFrame + frame) * length
            for (i in signal.indices) {
                val index = offset + i
                val before = clip.samples[(index - 1).coerceAtLeast(0)]
                signal[i] = hann[i] * (clip.samples[index] - 0.96 * before)
            }
            bands.fill(0.0)
            for (k in 2 until coefficients.lastIndex) {
                val coefficient = coefficients[k]
                var previous = 0.0
                var earlier = 0.0
                for (sample in signal) {
                    val next = sample + coefficient * previous - earlier
                    earlier = previous
                    previous = next
                }
                val power = max(0.0, previous * previous + earlier * earlier - coefficient * previous * earlier)
                val band = mel[k].toInt()
                val fraction = mel[k] - band
                bands[band] += power * (1 - fraction)
                bands[band + 1] += power * fraction
            }
            val total = (1..BANDS).sumOf { bands[it] }.coerceAtLeast(1.0)
            // Integrate each frame over its overlap with normalized time bins.
            // Keep relative duration and closure gaps instead of warping them away.
            val lo = (frame - first) * BINS.toDouble() / (end - first)
            val hi = (frame + 1 - first) * BINS.toDouble() / (end - first)
            for (bin in lo.toInt() until ceil(hi).toInt()) {
                val weight = min(hi, bin + 1.0) - max(lo, bin.toDouble())
                val base = bin * WIDTH
                for (band in 1..BANDS) {
                    profile[base + band] += weight * sqrt(bands[band] / total)
                }
                profile[base] += weight * sqrt(level) * (if (part.cue == Cue.RHYTHM) 1.3 else 0.6)
            }
        }
        return profile
    }
}

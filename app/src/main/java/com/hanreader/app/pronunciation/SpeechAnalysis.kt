package com.hanreader.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Positions refer to 20 ms frames between the first and last active frame. */
internal data class VoiceTrace(
    val pitch: List<Float?>, // semitones from this speaker's median, null for unvoiced frames
    val energy: List<Float>, // relative RMS
    val pauses: Int,
    val clipping: Boolean,
    val startFrame: Int = 0, // Offset into the original PCM in 20 ms frames.
    val timingReliable: Boolean = true
) {
    val millis get() = energy.size * 20
    val hasPitch get() = pitch.count { it != null } >= 5
    val movement: String? get() {
        val notes = pitch.filterNotNull()
        if (notes.size < 6) return null
        val ends = max(2, notes.size / 4)
        val start = notes.take(ends).average()
        val end = notes.takeLast(ends).average()
        val middle = notes.drop(ends).dropLast(ends).average()
        return when {
            middle < min(start, end) - 1.6 -> "снижение и подъём"
            middle > max(start, end) + 1.6 -> "подъём и снижение"
            end - start > 1.5 -> "подъём"
            start - end > 1.5 -> "снижение"
            else -> "ровное звучание"
        }
    }
}

internal object SpeechAnalysis {
    const val RATE = 16000
    const val MAX_SECONDS = 12

    // Improve audibility of quiet microphones for A/B playback only. No gain
    // is applied to the measurement, clipping detection or dictation input.
    fun replay(samples: ShortArray): ByteArray {
        val peak = samples.maxOfOrNull { abs(it.toInt()) } ?: 0
        val gain = (12000 / peak.coerceAtLeast(1)).coerceIn(1, 12)
        if (gain == 1) return wav(samples)
        return wav(ShortArray(samples.size) { (samples[it] * gain).toShort() })
    }

    fun wav(samples: ShortArray): ByteArray {
        val size = samples.size * 2
        val buffer = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
        buffer.putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        buffer.put("data".toByteArray()).putInt(size)
        buffer.asShortBuffer().put(samples)
        return buffer.array()
    }

    // Only accept the mono, 16-bit PCM format emitted by our Kokoro service.
    fun reference(bytes: ByteArray): VoiceTrace? {
        if (bytes.size < 46) return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(i: Int) = String(bytes, i, 4, Charsets.US_ASCII)
        if (tag(0) != "RIFF" || tag(8) != "WAVE" || tag(12) != "fmt " || b.getInt(16) != 16 ||
            b.getShort(20).toInt() != 1 || b.getShort(22).toInt() != 1 ||
            b.getShort(34).toInt() != 16 || tag(36) != "data" || b.getInt(40) != bytes.size - 44 ||
            bytes.size % 2 != 0) return null
        val rate = b.getInt(24)
        if (rate !in listOf(RATE, 24000) || (bytes.size - 44) > rate * 2 * MAX_SECONDS) return null
        val data = ShortArray((bytes.size - 44) / 2)
        b.position(44)
        b.asShortBuffer().get(data)
        return analyze(data, rate)
    }

    fun practice(samples: ShortArray, language: String, text: String): VoiceTrace? {
        val trace = analyze(samples) ?: return null
        return if (language.substringBefore('-') == "zh" && text.length == 1 && text[0] in '一'..'鿿')
            SyllablePitch.refine(samples, trace) else trace
    }

    fun analyze(pcm: ShortArray, rate: Int = RATE): VoiceTrace? {
        require(rate == RATE || rate == 24000)
        if (pcm.size !in rate / 8..rate * MAX_SECONDS) return null
        // Average adjacent samples to a common 8 kHz for pitch tracking.
        val factor = rate / 8000
        val signal = DoubleArray(pcm.size / factor) { i ->
            var sum = 0
            for (j in 0 until factor) sum += pcm[i * factor + j]
            sum.toDouble() / factor
        }
        val raw = levels(signal)
        val sorted = raw.sorted()
        val peak = sorted.takeLast(3).average()
        val floor = sorted[sorted.size / 10]
        if (peak < 9.0) return null

        // Estimate broadband noise from first differences. Nearby voiced samples
        // tend to agree, whereas uncorrelated noise doubles its variance.
        val noise = if (floor < peak * 0.12) 0.0 else {
            val diff = DoubleArray(raw.size) { frame ->
                var sum = 0.0
                for (i in frame * 160 + 1 until (frame + 1) * 160) {
                    val d = signal[i] - signal[i - 1]
                    sum += d * d
                }
                sqrt(sum / (2 * 159))
            }
            diff.sort()
            diff[diff.size / 5]
        }
        val noisy = noise >= max(6.0, floor * 0.55)
        if (!noisy && peak < 120 && peak < floor * 3) return null
        val pitchSignal = if (noisy) smooth(signal) else signal
        val rms = if (noisy) {
            // RMS of independent noise after smoothing is scaled by the L2
            // norm of the filter. Keep loud unvoiced consonants at the edges.
            val band = levels(pitchSignal)
            val quiet = band.sorted()[band.size / 10]
            val bandGate = min(quiet * 1.55, noise * sqrt(146.0) / 36 * 1.55)
            val active = BooleanArray(raw.size) { i -> band[i] >= bandGate || raw[i] >= floor * 1.32 }
            // Isolated noise bursts must not extend the word or split a pause.
            DoubleArray(raw.size) { i ->
                val supported = (i > 0 && active[i - 1]) || (i < active.lastIndex && active[i + 1])
                if (active[i] && supported) raw[i] else 0.0
            }
        } else raw
        val gate = maxOf(2.0, peak * 0.055, min(floor * 1.8, peak * 0.33))
        val first = rms.indexOfFirst { it >= gate }
        val last = rms.indexOfLast { it >= gate }
        if (rms.count { it >= gate } < 5) return null
        var silence = 0
        var pauses = 0
        val estimates = (first..last).map { i ->
            if (rms[i] < gate) {
                if (++silence == 15) pauses++
                null
            } else {
                silence = 0
                frequency(pitchSignal, (160 * i - 80).coerceIn(0, signal.size - 320))
            }
        }
        // With a noisy background, require a consistent local pitch track.
        // A few accidental correlations in a long recording are not sufficient.
        val frequencies = if (!noisy) estimates else estimates.mapIndexed { i, hz ->
            if (hz == null) return@mapIndexed null
            fun close(j: Int): Boolean {
                val other = estimates.getOrNull(j) ?: return false
                return abs(log2(hz / other)) < 0.22
            }
            hz.takeIf { close(i - 1) || close(i + 1) }
        }
        val notes = frequencies.filterNotNull().sorted()
        val median = notes.getOrNull(notes.size / 2) ?: return null
        if (notes.size < 3 || noisy && notes.size < 5) return null
        val contour = frequencies.mapIndexed { i, hz ->
            if (hz == null) return@mapIndexed null
            val left = frequencies.getOrNull(i - 1)
            val right = frequencies.getOrNull(i + 1)
            // Drop an isolated octave jump. Do not draw through unvoiced gaps.
            if (left != null && right != null && abs(log2(left / right)) < 0.15 &&
                abs(log2(hz / left)) > 0.65) null
            else (12 * log2(hz / median)).toFloat()
        }
        val clipped = pcm.count { abs(it.toInt()) >= 32700 } > (last - first + 1) * rate / 5000
        return VoiceTrace(contour, (first..last).map { (rms[it] / peak).toFloat().coerceAtMost(1f) },
            pauses, clipped, startFrame = first, timingReliable = !noisy)
    }

    private fun levels(samples: DoubleArray) = DoubleArray(samples.size / 160) { frame ->
        var sum = 0.0
        var square = 0.0
        for (i in frame * 160 until (frame + 1) * 160) {
            sum += samples[i]
            square += samples[i] * samples[i]
        }
        sqrt(max(0.0, (square - sum * sum / 160) / 160))
    }

    // Symmetric triangular FIR at 8 kHz. Used only for the analysis path,
    // without changing raw samples, playback, clipping or local dictation.
    private fun smooth(samples: DoubleArray) = DoubleArray(samples.size) { i ->
        var sum = samples[i] * 6
        for (n in 1..5) {
            sum += (samples[max(0, i - n)] + samples[min(samples.lastIndex, i + n)]) * (6 - n)
        }
        sum / 36
    }

    // First strong peak of normalized autocorrelation, approximately 70–470 Hz.
    private fun frequency(signal: DoubleArray, start: Int): Double? {
        var sum = 0.0
        for (i in start until start + 320) sum += signal[i]
        val x = DoubleArray(320) { signal[start + it] - sum / 320 }
        val scores = DoubleArray(116)
        for (lag in 1..115) {
            var xy = 0.0
            var xx = 0.0
            var yy = 0.0
            for (i in lag until 320) {
                val a = x[i]
                val b = x[i - lag]
                xy += a * b
                xx += a * a
                yy += b * b
            }
            scores[lag] = xy / sqrt(max(1.0, xx * yy))
        }
        // A high whistle also correlates at multiples of its period. Reject
        // short periodicities rather than reporting a false low pitch.
        val best = (17..114).maxOf { scores[it] }
        if ((2..16).any { scores[it] >= 0.90 && scores[it] > scores[it - 1] &&
                scores[it] >= scores[it + 1] }) return null
        val threshold = max(0.58, best * 0.9)
        val lag = (17..114).firstOrNull {
            scores[it] >= threshold && scores[it] >= scores[it - 1] && scores[it] > scores[it + 1]
        } ?: return null
        return 8000.0 / lag
    }

    fun tip(language: String, text: String, reading: String): String = when (language.substringBefore('-')) {
        "zh" -> {
            when (MandarinTone.number(text, reading)) {
                1 -> "Первый тон. Держи голос высоко и ровно."
                2 -> "Второй тон. Подними голос к концу слога."
                3 -> "Третий тон. Опусти голос. В изоляции в конце возможен подъём."
                4 -> "Четвёртый тон. Резко понизь голос от высокого к низкому."
                5 -> "Нейтральный тон. Произнеси слог коротко и легко."
                else -> "Сравни движение голоса по слогам. В связной речи тоны могут меняться."
            }
        }
        "ja" -> when {
            'っ' in text + reading || 'ッ' in text + reading -> "Перед удвоенной согласной выдержи паузу длиной в одну мору."
            'ー' in text + reading -> "Удерживай долгую гласную две моры. Сравни перепад высоты с образцом."
            else -> "Сохрани ритм мор. Слушай, где голос переходит с высокой ноты на низкую."
        }
        "es" -> if (text.any { it in "áéíóúÁÉÍÓÚ" }) "Ударение отмечено знаком над гласной. Не ослабляй остальные гласные."
            else "Сравни ударный слог с образцом. Произнеси безударные гласные отчётливо."
        else -> when {
            "θ" in reading || "ð" in reading -> "Слегка высуни кончик языка между зубами и пропусти воздух. Для /ð/ добавь голос."
            "ˈ" in reading -> "Знак ˈ стоит перед ударным слогом. Выдели его длительностью и сравни ритм."
            else -> "Сравни ударные слоги и окончания. Не добавляй гласную после конечной согласной."
        }
    }

    fun feedback(mine: VoiceTrace, model: VoiceTrace?, single: Boolean, speed: Float = 1f): List<String> = buildList {
        if (mine.clipping) {
            add("Перегрузка микрофона. Отодвинь телефон и запиши ещё раз.")
            return@buildList
        }
        if (!mine.timingReliable || model?.timingReliable == false) {
            add("Из-за шума видны только отдельные участки голоса. Для сравнения ритма и тонов повтори в тишине.")
            return@buildList
        }
        if (model != null) {
            val ratio = mine.millis.toDouble() * speed / model.millis
            if (speed == 1f && mine.pauses > model.pauses) add("Длинных пауз больше, чем в образце. Повтори чуть более связно.")
            if (ratio > 1.35) add("Запись длиннее образца. Сравни длительность звуков.")
            if (ratio < 0.72) add("Запись короче образца. Сравни начало и конец на слух.")
            if (single && mine.movement != null && model.movement != null && mine.movement != model.movement)
                add("У тебя ${mine.movement}, в образце ${model.movement}. Сравни движение голоса ещё раз.")
        }
        if (!mine.hasPitch) add("Недостаточно звучных участков для графика высоты.")
        if (isEmpty()) add(if (model == null) "Послушай себя. Слышны ли начало и конец?"
            else "Послушай обе записи подряд. Сравни гласные, согласные и ритм.")
    }
}

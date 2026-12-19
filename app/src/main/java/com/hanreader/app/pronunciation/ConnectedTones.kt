package com.hanreader.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Compare surface contours, including sandhi as spoken in the full reference.
 * Neither an isolated character's dictionary tone nor an ASR transcript is a target.
 * This estimates syllable boundaries. It cannot confirm words, tone numbers or accuracy.
 */
internal object ConnectedTones {
    private enum class Shape(val arrow: String, val description: String) {
        UP("↗", "подъём"), DOWN("↘", "снижение"), LEVEL("→", "ровный голос"),
        DIP("↘↗", "снижение и подъём"), PEAK("↗↘", "подъём и снижение")
    }

    private data class Nucleus(val start: Int, val frames: Int, val pauseBefore: Boolean, val shape: Shape?)
    private const val UNCERTAIN = "Не удалось надёжно разделить слоги. Повтори короткую фразу в темпе образца."

    fun feedback(text: String, mine: VoiceTrace, model: VoiceTrace): List<String> {
        val han = text.filterNot { it.isWhitespace() || it in "。！？!?，、,：；…「」“”" }
        // Latin letters, numbers and erhua can break the one character per syllable assumption.
        if (han.length < 2 || han.any { it !in '一'..'鿿' } || han.drop(1).any { it == '儿' || it == '兒' })
            return emptyList()
        if (han.length > 8) return listOf("Для сравнения тонов выбери фразу из 2–8 иероглифов.")
        if (model.clipping || mine.clipping || !mine.timingReliable || !model.timingReliable) return emptyList()
        val reference = segment(model, han.length) ?: return listOf(UNCERTAIN)
        val attempt = segment(mine, han.length) ?: return listOf(UNCERTAIN)
        if (reference.size != attempt.size) return listOf(UNCERTAIN)
        val tempo = attempt.sumOf { it.frames }.toDouble() / reference.sumOf { it.frames }
        val comparable = attempt.indices.filter { i ->
            val a = attempt[i]
            val b = reference[i]
            // Allow a slower speaker, but reject locally inconsistent alignments.
            if (a.pauseBefore != b.pauseBefore || a.frames / (b.frames * tempo) !in 0.50..2.0)
                return listOf(UNCERTAIN)
            a.shape != null && b.shape != null
        }
        // Two similar recordings can both merge syllables. Describe only what
        // was measured at the beginning, without naming characters or tones.
        if (attempt.size < han.length) {
            if (attempt.size < 3 || comparable.take(2) != listOf(0, 1) ||
                (0..2).any { i ->
                    val a = attempt[i].start.toFloat() / mine.pitch.size
                    val b = reference[i].start.toFloat() / model.pitch.size
                    abs(a - b) > 0.05f || attempt[i].pauseBefore
                }) return listOf(UNCERTAIN)
            fun opening(parts: List<Nucleus>) = parts.take(2).joinToString("  ") { it.shape!!.arrow }
            return listOf("Первые два звучных участка · образец ${opening(reference)} · ты ${opening(attempt)}",
                "Границы слогов неясны. Для сравнения по слогам повтори более короткую фразу.")
        }
        if (comparable.size < 2 || comparable.size * 3 < han.length * 2) return listOf(UNCERTAIN)
        fun line(parts: List<Nucleus>) = han.indices.joinToString("  ") { i ->
            han[i].toString() + if (i in comparable) parts[i].shape!!.arrow else "?"
        }
        val chart = "Образец · ${line(reference)}\nТвоя запись · ${line(attempt)}"
        val difference = comparable.firstOrNull { attempt[it].shape != reference[it].shape }
        val tip = if (difference != null) {
            val own = attempt[difference].shape!!.description
            val other = reference[difference].shape!!.description
            "Сравни ${difference + 1}-й слог «${han[difference]}» в связке. В образце $other, у тебя $own."
        } else "Слушай тоны в связке. Перед третьим тоном другой третий обычно звучит как второй."
        return listOf(chart, tip + if (comparable.size < han.length) " Знак «?» означает мало данных." else "")
    }

    // Use the voiced nuclei, ignoring initial consonants. Do not divide a recording
    // into equal parts or impose the expected number of syllables on a flat signal.
    private fun segment(trace: VoiceTrace, count: Int): List<Nucleus>? {
        val energy = trace.energy
        if (trace.pitch.size != energy.size || energy.size !in count * 4..600 ||
            energy.any { it !in 0f..1f } || trace.pitch.any { it != null && !it.isFinite() }) return null
        val voiced = trace.pitch.indices.filter { trace.pitch[it] != null && energy[it] >= 0.05f }
        val groups = mutableListOf<MutableList<Int>>()
        for (i in voiced) {
            val last = groups.lastOrNull()?.lastOrNull()
            if (last == null || i - last >= 3 || valley(energy, last, i)) groups.add(mutableListOf())
            groups.last().add(i)
        }
        // An isolated frame is too short to anchor a syllable. A second plausible
        // segmentation, even a very brief extra nucleus, makes the mapping unsafe.
        val nuclei = groups.filter { it.size > 1 }
        if (nuclei.size !in 2..count || nuclei.any { it.size !in 4..40 }) return null
        val result = nuclei.mapIndexed { i, frames ->
            val gap = if (i == 0) 0 else frames.first() - nuclei[i - 1].last() - 1
            Nucleus(frames.first(), frames.size, gap >= 15, shape(frames.map { trace.pitch[it]!! }))
        }
        return result.takeIf { parts -> parts.count { it.pauseBefore } == trace.pauses }
    }

    // A dip of about 7 dB relative to BOTH neighbouring peaks can separate
    // adjacent voiced syllables even when the pitch tracker never drops out.
    private fun valley(energy: List<Float>, last: Int, i: Int): Boolean {
        val low = if (i == last + 2) last + 1 else i
        if (low == 0 || low == energy.lastIndex ||
            energy[low] >= energy[low - 1] || energy[low] > energy[low + 1]) return false
        val left = (max(0, low - 5) until low).maxOf { energy[it] }
        val right = (low + 1..min(energy.lastIndex, low + 5)).maxOf { energy[it] }
        return energy[low] <= min(left, right) * 0.45f
    }

    private fun shape(pitch: List<Float>): Shape? {
        if (pitch.size < 6 || pitch.zipWithNext().any { (a, b) -> abs(a - b) > 5f }) return null
        val width = pitch.size / 3
        fun centre(values: List<Float>): Float {
            val s = values.sorted()
            return (s[(s.size - 1) / 2] + s[s.size / 2]) * 0.5f
        }
        val start = centre(pitch.take(width))
        val middle = centre(pitch.subList(width, pitch.size - width))
        val end = centre(pitch.takeLast(width))
        // Reject noisy zigzags and leave a dead band between flat and sloping.
        val travel = pitch.zipWithNext().sumOf { (a, b) -> abs(a - b).toDouble() }
        if (travel > 2 * (pitch.max() - pitch.min()) + 3) return null
        return when {
            min(start, end) - middle >= 1.7f -> Shape.DIP
            middle - max(start, end) >= 1.7f -> Shape.PEAK
            end - start >= 1.7f -> Shape.UP
            start - end >= 1.7f -> Shape.DOWN
            pitch.max() - pitch.min() <= 1.3f -> Shape.LEVEL
            else -> null
        }
    }
}

package com.hanreader.app

import java.text.Normalizer
import kotlin.math.abs

/** Surface movement in an isolated syllable. A level contour need not be
 * high, and a low third tone need not rise. No correctness or SRS credit. */
internal object MandarinTone {
    enum class Shape(val number: Int, val description: String, val instruction: String) {
        LEVEL(1, "→ Голос держится ровно.", "Начни повыше и удержи высоту до конца."),
        RISE(2, "↗ Голос поднимается к концу слога.", "Начни в середине своего диапазона и подними голос к концу."),
        DIP(3, "↘↗ После низкой точки голос снова поднимается.", "Сначала опусти голос пониже. В отдельном слоге возможен подъём в конце."),
        FALL(4, "↘ Голос заметно опускается к концу слога.", "Начни высоко и сразу опусти голос.")
    }

    // One unambiguous pinyin syllable, including ü and numbered input.
    // Reject alternate readings, multiple tone marks and neutral tone guesses.
    fun number(text: String, reading: String): Int? {
        if (text.length != 1 || text[0] !in '一'..'鿿') return null
        val s = Normalizer.normalize(reading.trim().lowercase(), Normalizer.Form.NFD)
        if (s.length !in 2..9) return null
        var tone: Int? = null
        val letters = StringBuilder()
        for ((i, c) in s.withIndex()) {
            when {
                c in 'a'..'z' -> letters.append(c)
                c == '\u0308' && s.getOrNull(i - 1) == 'u' -> letters.setCharAt(letters.lastIndex, 'ü')
                c in '1'..'5' && i == s.lastIndex && tone == null -> tone = c.digitToInt()
                c in "\u0304\u0301\u030c\u0300" && tone == null &&
                    letters.isNotEmpty() && letters.last() in "aeiouü" ->
                    tone = "\u0304\u0301\u030c\u0300".indexOf(c) + 1
                else -> return null
            }
        }
        return tone?.takeIf { syllable.matches(letters) }
    }

    private val syllable = Regex("(?:[bpmfdtnlgkhjqxrzcswy]|[zcs]h)?(?:a[io]?|ang?|e[ir]?|eng?|ou?|ong|i(?:a[on]?|ang|e|ng?|ong|u)?|[uüv](?:a[in]?|ang|e|i|n|o)?)")

    fun observe(trace: VoiceTrace): Shape? {
        if (trace.clipping || !trace.timingReliable || trace.pauses != 0 || trace.millis !in 160..1600) return null
        // Initial frication (e.g. sì) is unpitched. Do not let it count as
        // a gap within a vowel. A missing ending may hide an entire turn.
        // A burst of frication can produce one or two spurious periods.
        val start = (0 until trace.pitch.size - 2).firstOrNull { i ->
            trace.pitch[i] != null && trace.pitch[i + 1] != null && trace.pitch[i + 2] != null
        } ?: return null
        if (start !in 0..25 || start * 3 > trace.pitch.size * 2 || trace.pitch.size - trace.pitch.indexOfLast { it != null } > 5) return null
        val voiced = trace.pitch.drop(start)
        // A change of pitch across silence is not a measured glide.
        var last = 0
        for (i in voiced.indices) {
            val next = voiced[i] ?: continue
            if (i - last >= 3 && abs(next - voiced[last]!!) >= 2f) return null
            last = i
        }
        val notes = LocalContrast.pitchTrack(voiced) ?: return null
        val bins = DoubleArray(5) { k ->
            val slice = notes.subList(k * notes.size / 5, (k + 1) * notes.size / 5).sorted()
            (slice[slice.size / 2] + slice[(slice.size - 1) / 2]) / 2
        }
        val high = maxOf(bins[0], bins[1])
        val end = bins[4]
        val middle = minOf(bins[2], bins[3])
        val fall = high - middle
        val recovery = end - middle
        val spread = bins.max() - bins.min()
        // A weak decline on the way into a second tone is normal. A
        // pronounced initial descent followed by a late rise is ambiguous.
        val earlyDrop = notes.take(3).sorted()[1] - middle
        // A restart at a higher pitch after the voice dies away is
        // not evidence of a third-tone recovery.
        val smoothTurn = notes.zipWithNext().none { (a, b) -> b - a > 4 }
        // A shallower turn needs sustained evidence around the trough.
        val dip = fall >= 3.5 && recovery >= 2.5 ||
            fall >= 2.7 && recovery >= 1.9 && notes.size >= 18 && notes.count { it <= middle + 0.6 } >= 5
        return when {
            // Allow a short lead-in consonant, but not a sustained final rise.
            spread <= 3.4 && bins.drop(1).let { it.max() - it.min() } <= 1.65 &&
                notes.max() - notes.min() <= 4.5 -> Shape.LEVEL
            end - high >= 2.5 && recovery >= 1.7 && fall < 2.5 && earlyDrop < 2.5 && bins[3] >= bins[2] - 0.75 -> Shape.RISE
            smoothTurn && dip && end - high < fall -> Shape.DIP
            high - end >= 3.5 && bins[2] - end >= 1.0 && recovery <= 0.75 &&
                bins[3] < bins[2] && bins[2] - high < 3.5 -> Shape.FALL
            else -> null
        }
    }

    fun guidance(tone: Int, trace: VoiceTrace): String? {
        val goal = Shape.entries.firstOrNull { it.number == tone } ?: return null
        val heard = observe(trace) ?: return null
        return heard.description + " " + when {
            heard == goal -> "Контур похож. Сверь высоту на слух."
            goal == Shape.DIP && heard == Shape.FALL ->
                "У третьего тона подъём бывает слабым. Проверь, слышна ли низкая точка."
            else -> goal.instruction
        }
    }
}

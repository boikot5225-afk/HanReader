package com.hanreader.app

import kotlin.math.abs

/** One acoustic cue, conditional on the learner attempting one of the two
 * prompts. The selected answer is only used to phrase the practice advice. */
internal object LocalContrast {
    data class Finding(val second: Boolean, val detail: String)
    data class Result(val closer: String?, val detail: String, val allowReference: Boolean = false) {
        fun lines(pair: SoundPair, second: Boolean): List<String> {
            val target = if (second) pair.b else pair.a
            if (closer == null) return listOf(detail)
            val action = if (target == closer) "Сверь на слух." else "Послушай «$target» и повтори."
            return listOf(detail, "По этому признаку ближе к «$closer». $action")
        }
    }

    // A null result reserves this pair for a separate comparison with Kokoro.
    // With Japanese timing, a weak boundary is also a veto on the old
    // fixed-window comparison: the speaker's tempo would change the answer.
    // A missing landmark in a supported pair means abstain, never guess.
    fun assess(pair: SoundPair, samples: ShortArray, trace: VoiceTrace): Result? {
        val key = pair.a to pair.b
        val advice = when (key) {
            "きて" to "きって" -> "Не удалось выделить смычку перед /t/. Повтори целиком, без паузы между слогами."
            "おばさん" to "おばあさん" -> "Неясна длина /a/ перед /s/. Повтори в ровном темпе, сохраняя окончание."
            "かこ" to "かんこ" -> "Не удалось различить носовую мору. В かんこ сохрани звучание ん перед /k/."
            "ビル" to "ビール" -> "Граница /i/ перед /ɾ/ неясна. Произнеси слово целиком, сохраняя последний слог."
            "妈" to "麻", "买" to "卖" -> "Контур тона неясен. Повтори один слог в обычном голосовом диапазоне."
            "八" to "趴" -> "Начало слога неясно. Запусти запись до выдоха и произнеси один слог."
            "四" to "是" -> "Не удалось различить s и sh. Повтори, не пропуская начало слога."
            "west" to "vest" -> "Переход к гласной неясен. Сравни округление губ в west и трение в vest."
            "cap" to "cab" -> "Неясна граница гласной. Произнеси всё слово без паузы перед концовкой."
            "thin" to "sin" -> "Начало слова неясно. Сравни шум перед гласной в обоих словах."
            "ship" to "sheep" -> "Гласная после /ʃ/ неясна. Меняй положение языка, сохраняя согласные."
            "pero" to "perro" -> "Не удалось различить один удар и вибрацию. Повтори в ровном темпе."
            "papa" to "papá" -> "Слоги близки по силе или граница неясна. Выдели ударный слог."
            else -> return null
        }
        // A slow Japanese geminate can cross the generic 300 ms pause
        // threshold. Only allow it if both sides of one stop are present.
        val slowStop = pair.a == "きて" && trace.pauses == 1
        if (trace.clipping || !trace.timingReliable || (trace.pauses != 0 && !slowStop) || trace.millis !in 140..1600)
            return Result(null, "Повтори одно слово целиком в тишине, без пауз и перегрузки.")
        val referenceUseful = pair.a in setOf("四", "ship", "thin", "pero")
        val cue = when (key) {
            "妈" to "麻", "买" to "卖" -> tone(trace, if (pair.a == "妈") 1 else 3)
            else -> DrillSignal.extract(samples)?.let { signal ->
                when (pair.a) {
                    "きて" -> JapaneseRhythm.closure(signal, slowStop)
                    "おばさん" -> JapaneseRhythm.middleA(signal)
                    "かこ" -> JapaneseRhythm.beforeK(signal)
                    "ビル" -> JapaneseRhythm.firstI(signal)
                    "八" -> WordLandmarks.aspiration(signal)
                    "四" -> WordLandmarks.sibilant(signal, english = false)
                    "thin" -> WordLandmarks.initialFriction(samples, signal)
                    "ship" -> WordLandmarks.stable(samples, signal, true, WordLandmarks::ship)
                    "west" -> WordLandmarks.stable(samples, signal, true, EnglishStops::west)
                    "cap" -> WordLandmarks.stable(samples, signal, false, EnglishStops::cap)
                        ?: return Result(null, EnglishStops.vowelDetail(signal) ?: advice)
                    "pero" -> WordLandmarks.spanishR(signal)
                    "papa" -> WordLandmarks.spanishStress(signal)
                    else -> null
                }
            }
        } ?: return Result(null, advice, allowReference = referenceUseful)
        // Phrase-level accent and final lengthening can put most energy
        // on the unstressed syllable. Describe that observation only.
        if (pair.a == "papa") return Result(null, cue.detail + " Сверь ударение на слух.")
        return Result(if (cue.second) pair.b else pair.a, cue.detail)
    }

    fun correctedPitch(pitch: List<Float?>): List<Float?> {
        val notes = pitch.filterNotNull().map { it.toDouble() }.toMutableList()
        // A short subharmonic track bounded by consistent pitches on
        // both sides is common in creaky voice. Never change a whole tail.
        for (i in 1 until notes.lastIndex) {
            if (notes[i - 1] - notes[i] !in 9.0..15.0) continue
            val end = (i + 1..minOf(notes.lastIndex, i + 6)).firstOrNull { j ->
                notes[j] - notes[j - 1] in 9.0..15.0 && abs(notes[j] - notes[i - 1]) < 3
            } ?: continue
            if (end - i <= notes.size / 4) for (k in i until end) notes[k] += 12
        }
        var i = 0
        return pitch.map { it?.let { notes[i++].toFloat() } }
    }

    fun pitchTrack(pitch: List<Float?>): List<Double>? {
        val notes = correctedPitch(pitch).filterNotNull().map { it.toDouble() }
        if (notes.size < 9 || notes.size * 3 < pitch.size * 2 ||
            pitch.windowed(5).any { gap -> gap.all { it == null } }) return null
        if (notes.zipWithNext().any { (a, b) -> abs(a - b) > 7 }) return null
        val travel = notes.zipWithNext().sumOf { (a, b) -> abs(a - b) }
        if (travel > 2 * (notes.max() - notes.min()) + 6) return null
        return notes
    }

    private fun tone(trace: VoiceTrace, first: Int): Finding? {
        val shape = MandarinTone.observe(trace) ?: return null
        if (shape.number !in first..first + 1) return null
        return Finding(shape.number != first, shape.description)
    }
}

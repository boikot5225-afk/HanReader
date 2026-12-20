package com.hanreader.app

/** Feedback on one observable feature of an ordinary card. Never infer
 * the target sound from spelling, especially th in think vs this. */
internal object WordCue {
    data class Hint(val text: String, val observed: Boolean)

    private val onset = Regex("^[ˈˌ]?([θs])[aeiouæɑɒɔɛəɜɚɝɐʌɪʊɨ]")
    private val word = Regex("[a-zA-Z]+")
    private val pairs = SoundPair.drills("en")

    // Dictionary readings may also list the plural as a second IPA variant.
    // Require the headword itself and reject alternate pronunciations.
    internal fun fitsPair(pair: SoundPair, goal: String, reading: String): Boolean {
        val prompt = if (goal == pair.a) pair.first else pair.second
        fun plain(value: String) = value.trim().removeSurrounding("/").removeSurrounding("[", "]")
            .removePrefix("ˈ").replace('ɛ', 'e').replace("ʰ", "").replace("ː", "")
        val ipa = plain(prompt.substringBefore('·'))
        val forms = reading.split('·').map(::plain)
        return ipa in forms && forms.all { it == ipa || it == ipa + "s" || it == ipa + "z" }
    }

    internal fun initial(reading: String): Char? {
        val variants = reading.split('·').map {
            val ipa = it.trim().removeSurrounding("/").removeSurrounding("[", "]")
            if (ipa.any { c -> c in "/,;|" || c.isWhitespace() }) return null
            onset.find(ipa)?.groupValues?.get(1)?.single() ?: return null
        }
        return variants.distinct().singleOrNull()
    }

    fun onsetCue(samples: ShortArray, trace: VoiceTrace): LocalContrast.Finding? {
        if (trace.clipping || !trace.timingReliable || trace.pauses != 0 || trace.millis !in 140..1600) return null
        return DrillSignal.extract(samples)?.let { WordLandmarks.initialFriction(samples, it) }
    }

    fun guidance(language: String, target: String, reading: String, samples: ShortArray, trace: VoiceTrace): Hint? {
        if (trace.clipping || !trace.timingReliable || trace.pauses != 0 || trace.millis !in 140..1600) return null
        val lang = language.substringBefore('-')
        if (lang == "zh") {
            val number = MandarinTone.number(target, reading) ?: return null
            if (number == 5) return null
            val observation = MandarinTone.guidance(number, trace)
            return Hint(observation ?: "Контур неясен. Повтори один слог без паузы.", observation != null)
        }
        if (lang != "en" || !word.matches(target)) return null
        val goal = target.lowercase()
        val pair = pairs.firstOrNull { it.a == goal || it.b == goal }
        if (pair != null) {
            if (!fitsPair(pair, goal, reading)) return null
            val cue = LocalContrast.assess(pair, samples, trace) ?: return null
            return Hint(cue.lines(pair, pair.b == goal).joinToString(" "), cue.closer != null)
        }
        val sound = initial(reading) ?: return null
        val cue = onsetCue(samples, trace) ?: return null
        val tip = when {
            cue.second == (sound == 's') -> "Сверь начало /$sound/ на слух."
            sound == 'θ' -> "Для /θ/ слегка высуни кончик языка между зубами и ослабь свист."
            else -> "Для /s/ держи кончик языка за зубами и направь воздух вперёд."
        }
        return Hint(cue.detail + " " + tip, true)
    }
}

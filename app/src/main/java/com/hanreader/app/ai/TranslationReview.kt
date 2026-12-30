package com.hanreader.app.ai

import java.text.Normalizer

data class AiTerm(val id: String, val original: String, val lemma: String, val base: String,
    val start: Int, val end: Int, val sentence: String, val reading: String? = null,
    val surfaceReading: String? = null, val checkFurigana: Boolean = false,
    /** What the key of a stored answer was made of before the local hint or reading was corrected. */
    val before: Before? = null) {
    data class Before(val base: String, val reading: String?, val surfaceReading: String?, val lemma: String? = null)
}

/** Offline rules shared by the independent translator and the synthetic language checks. */
internal object TranslationReview {
    private val spaces = Regex("""\s+""")
    fun normalized(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .lowercase().replace('ё', 'е').replace(spaces, " ").trim().trimEnd('.', '!', '?', '…').trimEnd()

    private val articleLeak = Regex("""(?:в|на|под|за|по|у|через|из|с|к|для|от)\s+.+""")
    private val predicate = Regex("""[а-яё]{2,}(?:л|ла|ли|ло|ет|ит|ют|ут|ать|ить)(?:ся|сь)?""")

    /** Retain a suspicious single-word translation as a suggestion. A whole quoted expression
     * can legitimately map to the same gloss and is deliberately handled separately. */
    fun suspectSingleWord(language: String, t: AiTerm, translation: String): Boolean {
        val word = t.original.lowercase()
        val gloss = normalized(translation)
        val base = t.base.lowercase()
        if (language == "zh-CN") {
            if (word == "了" && t.reading == "le" && base == "конечная частица" &&
                ("заверш" in gloss || "прошедш" in gloss)) return true
            return (word == "了" && t.reading == "le" || word == "着" && t.reading == "zhe") &&
                "частиц" in base && predicate.matches(gloss)
        }
        if (language == "es-ES") {
            if (word == "de" && "выше чего" in base && gloss == "ниже") return true
            if (word == "para" && base == "про (себя)" && gloss == "для") return true
            if (word == "se" && base == "показатель возвратности" && gloss == "себя") return true
            if (base == "действие в процессе" && gloss == "находиться") return true
        }
        if ("артикл" !in base || "артикл" in gloss || '(' in gloss) return false
        val article = when (language) {
            "en-US" -> word in setOf("the", "a", "an")
            "es-ES" -> word in setOf("el", "la", "los", "las", "un", "una", "unos", "unas")
            else -> false
        }
        return article && (articleLeak.matches(gloss) || gloss in setOf("на", "под", "через", "для", "из"))
    }

    private val enAmbiguous = setOf("get", "take", "make", "put", "give", "hold", "run", "turn",
        "break", "set", "look", "keep", "leave", "stand", "pass", "charge", "tie", "draw", "pick",
        "have", "do", "be", "will", "would", "can", "may", "might", "could", "should", "must")
    private val esAmbiguous = setOf("ser", "estar", "haber", "tener", "dar", "quedar", "poner",
        "pasar", "llevar", "hacer", "salir", "volver", "echar", "faltar", "irse", "tratar")
    private val enGrammar = setOf("a", "an", "the", "of", "with", "for", "by", "as", "to", "at", "in", "on")
    private val esGrammar = setOf("por", "para", "se", "un", "una", "unos", "unas", "con", "lo")
    private val zhFunction = setOf("的", "了", "着", "过", "得", "地", "没有", "个", "位", "只", "把", "被")
    private val nextParticle = Regex("""^\s+(?:in|on|up|out|away|off|over|through|with|down|back)\b""", RegexOption.IGNORE_CASE)

    /** Select only from valid Flash disagreements. Deciding locally must never trigger a third pass. */
    fun needsReview(language: String, text: String, t: AiTerm, gloss: String, proposed: Boolean, expanded: Boolean): Boolean {
        if (proposed || t.base.isBlank() || expanded ||
            t.original.any { it.isWhitespace() } || t.lemma.any { it.isWhitespace() }) return true
        val lemma = t.lemma.lowercase().ifBlank { t.original.lowercase() }
        return when (language) {
            "zh-CN" -> t.original in zhFunction || gloss.firstOrNull()?.isUpperCase() == true ||
                t.original.length >= 4
            "en-US" -> lemma in enAmbiguous || lemma in enGrammar || '’' in t.original ||
                '\'' in t.original || (t.original.length >= 4 && (' ' in gloss && ' ' !in t.base ||
                nextParticle.containsMatchIn(text.substring(t.end, minOf(text.length, t.end + 16)))))
            "es-ES" -> lemma in esAmbiguous || (' ' in gloss && ' ' !in t.base) ||
                lemma in esGrammar
            else -> false
        }
    }
}

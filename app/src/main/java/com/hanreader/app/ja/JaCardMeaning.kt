package com.hanreader.app.ja

/**
 * The meaning for a card made from one sentence. The card holds the dictionary form (動く), but DeepSeek translates the form of the
 * sentence: 足が動きません «не двигаются». The card gets the sense of the dictionary that the sentence uses: «двигаться».
 */
object JaCardMeaning {
    /** A shared prefix proves nothing: «передал» is not «передвигаться». Longest first. */
    private val PREFIXES = listOf("пере", "пред", "подо", "разо", "воз", "вос", "раз", "рас", "при", "про", "под", "обо", "изо", "ото",
        "вы", "за", "на", "от", "об", "по", "до", "из", "ис", "со")
    /** What an ending adds: «хочется», «нужно», «если» name no verb. */
    private val MODAL = setOf("если", "чтобы", "нужно", "надо", "можно", "нельзя", "хочу", "хочет", "хотел", "хотела", "хотеть", "хочется", "хотелось")

    private fun words(text: String) = text.lowercase().split(Regex("[^а-яё]+")).filter { it.length > 3 && it !in MODAL }

    private fun same(a: String, b: String): Boolean {
        if (a == b) return true
        val common = a.commonPrefixWith(b)
        if (common.length < maxOf(4, minOf(a.length, b.length) - 4)) return false
        val prefix = PREFIXES.firstOrNull(common::startsWith)?.length ?: 0
        return prefix == 0 || common.length - prefix >= if (prefix == 2) 2 else 3
    }

    /** The sense of [word] that [meaning] is a form of, null when the dictionary has none like it. */
    fun matched(engine: JaEngine, word: String, reading: String?, meaning: String): String? {
        val here = words(meaning)
        if (here.isEmpty()) return null
        fun near(sense: String) = words(sense).any { s -> here.any { same(s, it) } }
        val short = engine.cardTranslation(word, reading)
        if (short != null && near(short)) return short
        return engine.wholeMeaning(word, reading)?.let { JaGloss.items(listOf(it)) }?.firstOrNull(::near)
    }

    /**
     * [meaning] was chosen for [shown] in a sentence. Without a like sense in the dictionary it stays (においがする «пахнет» is no
     * «делать»), unless the ending changes it: «не», «хотеть», «нужно» belong to the form, not to the word.
     */
    fun of(engine: JaEngine, word: String, reading: String?, shown: String, meaning: String): String {
        if (shown == word || JaGrammar.isKey(word) || meaning.isBlank()) return meaning
        return matched(engine, word, reading, meaning)
            ?: if (JaText.meaningPrefix(engine.wordOf(shown)) != null) engine.cardTranslation(word, reading) ?: meaning else meaning
    }
}

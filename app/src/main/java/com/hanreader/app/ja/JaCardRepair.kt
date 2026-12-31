package com.hanreader.app.ja

import com.hanreader.app.WordCard

/**
 * Cards saved while 海へ 行った was taken for 行う (おこなう): the word and its reading become 行く (いく), the progress stays.
 * Only when every sentence of the card says so; a card with a real 会議を行った is not touched.
 */
internal object JaCardRepair {
    const val WORD = "行う"

    fun fix(card: WordCard, examples: List<String>, engine: JaEngine): WordCard? {
        if (card.word != WORD) return null
        val sentences = (examples + card.example).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (sentences.isEmpty()) return null
        for (s in sentences) {
            val here = engine.tokens(s).filter { it.pinyin == WORD || it.pinyin == "行く" && it.text.startsWith("行っ") }
            if (here.isEmpty() || here.any { it.pinyin == WORD }) return null
        }
        val wrong = setOfNotNull(engine.cardTranslation(WORD, "おこなう"), engine.glossShort(WORD, "おこなう")) + engine.articles(WORD, "おこなう")
        // «ездить», chosen by the reader or by DeepSeek from the sentence, is right already.
        val translation = if (card.translation.trim() in wrong) engine.cardTranslation("行く", "いく") ?: return null else card.translation
        return card.copy(word = "行く", reading = "いく", translation = translation)
    }

    /**
     * A card saved with a whole dictionary article for its meaning gets the short one. Only when the text is the article letter for
     * letter: a meaning the reader wrote or DeepSeek chose is never touched.
     */
    fun shorten(card: WordCard, engine: JaEngine): WordCard? {
        val old = card.translation.trim()
        if (old.length <= LONG) return null
        val reading = card.reading.substringBefore(" · ").takeIf { it.isNotBlank() }
        for (kana in listOf(reading, null).distinct()) {
            val short = engine.cardTranslation(card.word, kana) ?: continue
            if (old in engine.articles(card.word, kana) && short.length < old.length) return card.copy(translation = short)
        }
        return null
    }

    /** «не двигаются» for 動く: worth a look at the sentences of the card. */
    fun denied(card: WordCard): Boolean = card.translation.trim().startsWith("не ")

    /**
     * 動く saved as «не двигаются» from 足が動きません becomes «двигаться». Only when every sentence of the card denies the word and the
     * dictionary has the same verb without «не»: then the «не» cannot be the reader's own thought about the word.
     */
    fun affirm(card: WordCard, examples: List<String>, engine: JaEngine): WordCard? {
        if (!denied(card)) return null
        val sentences = (examples + card.example).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (sentences.isEmpty()) return null
        for (s in sentences) {
            val here = engine.tokens(s).filter { it.pinyin == card.word }
            if (here.isEmpty() || here.any { it.glossPrefix?.split(' ')?.contains("не") != true }) return null
        }
        val reading = card.reading.substringBefore(" · ").takeIf { it.isNotBlank() }
        val meaning = JaCardMeaning.matched(engine, card.word, reading, card.translation.trim().removePrefix("не ")) ?: return null
        return if (meaning.startsWith("не ")) null else card.copy(translation = meaning)
    }

    private const val LONG = 24
}

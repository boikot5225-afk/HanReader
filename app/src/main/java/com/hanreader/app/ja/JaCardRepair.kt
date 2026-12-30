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
        val wrong = setOfNotNull(engine.cardTranslation(WORD, "おこなう"), engine.glossShort(WORD, "おこなう"))
        // «ездить», chosen by the reader or by DeepSeek from the sentence, is right already.
        val translation = if (card.translation.trim() in wrong) engine.cardTranslation("行く", "いく") ?: return null else card.translation
        return card.copy(word = "行く", reading = "いく", translation = translation)
    }
}

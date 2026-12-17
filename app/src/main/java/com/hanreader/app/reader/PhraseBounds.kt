package com.hanreader.app.reader

import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.zh.TokenKind

/** The engine marks both ends of a separated verb with the same lemma. The intervening
 * pronoun is independently tappable, but the phrase still extends through its particle. */
internal fun phraseLastIndex(tokens: List<RToken>, start: Int): Int {
    val head = tokens[start]
    if (head.phraseLemma != null && start + 4 < tokens.size &&
        tokens[start + 1].kind == TokenKind.SPACE && tokens[start + 3].kind == TokenKind.SPACE &&
        tokens[start + 2].kind == TokenKind.HAN && tokens[start + 2].phraseLemma == null &&
        tokens[start + 4].pinyin == IN_PHRASE && tokens[start + 4].phraseLemma == head.phraseLemma)
        return start + 4
    var end = start
    for (i in start + 1 until tokens.size) {
        if (tokens[i].kind != TokenKind.HAN) continue
        if (tokens[i].pinyin != IN_PHRASE) break
        end = i
    }
    return end
}

package com.hanreader.app.reader

import com.hanreader.app.WordCard
import com.hanreader.app.lang.AlphabeticModule
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.LanguageModule

/** The caller counts only the head of a phrase and scopes history by language. */
internal fun adaptiveUnit(token: RToken, engine: LanguageModule): String {
    token.phraseLemma?.takeIf { it.isNotBlank() }?.let { return it }
    // AlphabeticModule includes Japanese, which stores the lexical key behind the furigana.
    // In particular, spaces between Chinese syllables do not signal a phrase.
    if (engine is AlphabeticModule && token.pinyin != IN_PHRASE) {
        val key = ContextRules.key(token.pinyin).substringBeforeLast('/')
        if (key.isNotBlank()) return key
    }
    return engine.lemma(token.text)
}

private fun senseText(value: String): String = value.trim().lowercase().replace('ё', 'е')

/**
 * Veto fading when lemma-level evidence cannot safely be applied to this occurrence.
 * [cards] belongs to this unit in the current language. Card mastery is evaluated separately.
 * Without a selected sense or cards the policy may try hiding a dictionary gloss briefly.
 */
internal fun protectAdaptiveSense(token: RToken, cards: List<WordCard>, gloss: String): Boolean {
    if (token.pinyin == IN_PHRASE || gloss.isBlank()) return true
    val selected = token.contextMeaning ?: ContextRules.chosen(token.pinyin)
    if (cards.isEmpty()) return selected != null
    val card = cards.singleOrNull() ?: return true
    // Exact agreement only. A substring or one matching item in a list of senses
    // cannot establish knowledge of the remaining meanings.
    val current = senseText(gloss)
    return current != senseText(card.translation) || selected != null && current != senseText(selected)
}

package com.hanreader.app.reader

import com.hanreader.app.WordCard
import com.hanreader.app.en.EnEngine
import com.hanreader.app.lang.AlphabeticModule
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.zh.ZhReadings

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

/**
 * In-memory key for a recall trial or the next requested hint. Keep the stored lemma, history
 * position ID and card lookup unchanged. Phrases are one unit, including their trailing particle.
 */
internal fun adaptiveKey(token: RToken, engine: LanguageModule, lemma: String = adaptiveUnit(token, engine)): String {
    val key = ContextRules.key(token.pinyin)
    val pos = key.substringAfterLast('/', "")
    val split = token.phraseLemma.isNullOrBlank() && engine is AlphabeticModule && pos.isNotBlank() &&
        (engine !is EnEngine || engine.dictionary.analyses(lemma).any {
            it.entry.word.equals(lemma, ignoreCase = true) && it.entry.pos != pos
        })
    // Homographs may differ only by reading. Do not join an alternate pronunciation to
    // the default character's history. Japanese dictionary keys are lemmas, not readings.
    val reading = when {
        // Furigana includes inflectional endings. Different endings do not
        // establish another sense of the verb. Keep author readings distinct.
        !token.jaReading.isNullOrBlank() && (token.authorRuby ||
            token.text == lemma && engine.reading(lemma) != token.jaReading) -> token.jaReading
        engine is ZhEngine && token.pinyin.isNotBlank() &&
            (engine.otherReadings(token.text, token.pinyin).isNotEmpty() ||
                engine.reading(token.text)?.let { it != token.pinyin } == true) -> token.pinyin
        else -> null
    }
    val unit = when {
        reading != null -> "$lemma~$reading"
        split -> "$lemma/$pos"
        else -> lemma
    }
    val sense = token.contextMeaning ?: ContextRules.chosen(token.pinyin)
    return if (sense.isNullOrBlank()) unit else "$unit#${senseText(sense)}"
}

internal fun senseText(value: String): String = value.trim().lowercase().replace('ё', 'е')

/** Equality with one explicitly selected local gloss. A dictionary default or a
 * concatenated list of alternatives cannot disambiguate multiple cards. */
internal fun exactLocalSense(token: RToken, gloss: String): Boolean {
    val selected = token.contextMeaning ?: ContextRules.chosen(token.pinyin) ?: return false
    return token.pinyin != IN_PHRASE && gloss.isNotBlank() && gloss.none { it in ",;/·；，\n" } &&
        senseText(selected) == senseText(gloss)
}

internal fun compatibleReading(token: RToken, card: WordCard): Boolean = when (card.language) {
    "zh-CN" -> card.reading.isBlank() || ZhReadings.current.same(card.word, card.reading, token.pinyin)
    "ja-JP" -> card.reading.isBlank() || card.reading == token.jaReading
    else -> true
}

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
    if (!compatibleReading(token, card)) return true
    // Exact agreement only. A substring or one matching item in a list of senses
    // cannot establish knowledge of the remaining meanings.
    val current = senseText(gloss)
    return current != senseText(card.translation) || selected != null && current != senseText(selected)
}

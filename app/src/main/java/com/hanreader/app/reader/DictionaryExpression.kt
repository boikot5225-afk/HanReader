package com.hanreader.app.reader

import com.hanreader.app.lang.AlphabeticModule
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.LexAnalysis

/** Only committed page groups can replace the tapped word. Other suggestions remain links. */
internal data class DictionaryExpression(
    val range: IntRange, val key: String, val meaning: String?, val analyses: List<LexAnalysis>, val grouped: Boolean
)

internal fun AlphabeticModule.dictionaryExpression(block: ReaderBlock.Text, index: Int): DictionaryExpression? {
    val tokens = block.tokens
    val head = historyHeadIndex(tokens, index)
    val token = tokens[head]
    val group = if (token.pinyin != IN_PHRASE && (token.phraseLemma != null || ' ' in ContextRules.key(token.pinyin))) {
        val end = phraseLastIndex(tokens, head)
        (head..end).takeIf { end > head && index in it }
    } else null
    val range = group ?: phraseAt(tokens, block.text, index) ?: return null
    val key = phraseKey(tokens, block.text, range.first, range.last)
        ?: block.text.substring(tokens[range.first].start, tokens[range.last].end)
    val analyses = cardAnalyses(tokens, block.text, range.first, range.last)
    val meaning = analyses.firstOrNull()?.entry?.let { senses(it).firstOrNull() } ?: cardTranslation(key)
    return DictionaryExpression(range, key, meaning, analyses, group != null && analyses.isNotEmpty())
}

/** A standalone request for «out» must not let the engine resolve «spread it out» again. */
internal fun AlphabeticModule.wordAlone(block: ReaderBlock.Text, index: Int): List<LexAnalysis> {
    val isolated = block.tokens[index].copy(pinyin = "", contextMeaning = null, phraseLemma = null)
    return cardAnalyses(listOf(isolated), block.text, 0, 0)
}

/** Resolve scopes against the expression, not the offset of the member the user tapped. */
internal fun dictionaryMeaningKeys(
    block: ReaderBlock.Text, selection: IntRange, expression: IntRange?, entryKey: String,
    meanings: Map<String, String>, key: (MeaningScope, String) -> String, hereAt: ((Int) -> String)?
): Map<MeaningScope, String> {
    val range = expression ?: selection
    val head = block.tokens[range.first]
    // English stores a part of speech in a dictionary entry ("elbow room/noun"), but
    // the page uses "elbow room". Honour existing edits made under the former key.
    val pageKey = ContextRules.key(head.pinyin).takeIf {
        range.first < range.last && (head.phraseLemma != null || ' ' in it) &&
            phraseLastIndex(block.tokens, range.first) == range.last
    }
    return MeaningScope.entries.associateWith { scope ->
        val original = key(scope, entryKey)
        when (scope) {
            MeaningScope.BOOK -> {
                val page = pageKey?.let { key(scope, it) }
                if (page == null || meanings[page].isNullOrBlank() && !meanings[original].isNullOrBlank()) original else page
            }
            MeaningScope.HERE -> if (expression == null) original else hereAt?.invoke(head.start) ?: original
            MeaningScope.EVERYWHERE -> if (expression == null) original
                else block.text.substring(head.start, block.tokens[range.last].end)
        }
    }
}

/** The current scope and the editor must address the same entry as the title and actions. */
internal data class DictionaryTarget(
    val expression: DictionaryExpression?,
    val keys: Map<MeaningScope, String>,
    val own: Pair<MeaningScope, String>?
)

internal fun dictionaryTarget(
    block: ReaderBlock.Text, selection: IntRange, entryKey: String, expression: DictionaryExpression?,
    acceptedRange: IntRange?, meanings: Map<String, String>,
    key: (MeaningScope, String) -> String, hereAt: ((Int) -> String)?
): DictionaryTarget {
    fun resolve(candidate: DictionaryExpression?): DictionaryTarget {
        val lookup = candidate?.analyses?.firstOrNull()?.entry?.key ?: entryKey
        val keys = dictionaryMeaningKeys(block, selection, candidate?.range, lookup, meanings, key, hereAt)
        val own = MeaningScope.entries.firstNotNullOfOrNull { scope ->
            meanings[keys.getValue(scope)]?.takeIf { it.isNotBlank() }?.let { scope to it }
        }
        return DictionaryTarget(candidate, keys, own)
    }
    val single = resolve(null)
    if (expression == null || !expression.grouped) return single
    // A local correction on the head belongs to the whole group. A correction on
    // a dependent word, or a separate entry for it, still belongs to that word.
    val head = block.tokens[expression.range.first]
    if (single.own != null && (single.own.first != MeaningScope.HERE || selection.first != expression.range.first)) {
        return single
    }
    val group = resolve(expression)
    if (acceptedRange == null) return group
    // An accepted AI alternative can have different boundaries. An explicit edit
    // to the same expression still wins, even when tapping its last word.
    val span = head.start until block.tokens[expression.range.last].end
    return if (group.own != null && acceptedRange == span) group else single
}

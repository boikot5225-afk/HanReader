package com.hanreader.app.reader

import com.hanreader.app.WordCard
import com.hanreader.app.ai.AiCheck
import com.hanreader.app.isLearned
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.zh.TokenKind

internal object ContextSenseHints {
    private val alternatives = Regex("[,;/·]")
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val annotation = Regex("\\([^)]*\\)")

    private fun senses(value: String): List<String> = value.replace(annotation, "").split(alternatives)
        .map { it.lowercase().replace('ё', 'е').replace(punctuation, " ").trim() }.filter(String::isNotEmpty)

    private fun different(value: String, knownSenses: List<String>): Boolean {
        val current = senses(value)
        return current.isNotEmpty() && knownSenses.isNotEmpty() && current.none(knownSenses::contains)
    }

    fun inBlock(
        block: ReaderBlock.Text,
        index: Int,
        engine: LanguageModule,
        matcher: KnownMatcher,
        cards: Map<String, List<WordCard>>,
        rows: List<AiCheck>,
        glosses: Map<String, String>,
        hasManualMeaning: (RToken) -> Boolean
    ): Map<Int, String> {
        val accepted = rows.asSequence().filter { it.state == "accepted" && !it.translation.isNullOrBlank() }
            .groupBy { it.start }
        return buildMap {
            for (token in block.tokens) {
                if (token.kind != TokenKind.HAN || token.phraseLemma != null || !matcher.isDirectlyKnown(token)) continue
                val positional = glosses["@$index:${token.start}"]
                val contextual = if (positional != null) {
                    accepted[token.start]?.firstOrNull {
                        it.end == token.end && positional.removeSuffix(" ·") == it.translation
                    }?.translation
                } else {
                    token.contextMeaning ?: ContextRules.chosen(token.pinyin) ?: if (engine is ZhEngine &&
                        token.pinyin.isNotEmpty() && engine.reading(token.text)?.let { it != token.pinyin } == true) {
                        engine.glossShort(token.text, token.pinyin)
                    } else null
                } ?: continue
                if (hasManualMeaning(token)) continue
                val lemma = engine.lemma(token.text)
                val relatedCards = cards[token.text].orEmpty() + if (lemma == token.text) emptyList() else cards[lemma].orEmpty()
                val learned = relatedCards
                    .filter { it.isLearned() }.flatMap { senses(it.translation) }
                val reference = learned.ifEmpty { engine.glossShort(token.text)?.let(::senses).orEmpty() }
                if (different(contextual, reference)) put(token.start, contextual)
            }
        }
    }
}

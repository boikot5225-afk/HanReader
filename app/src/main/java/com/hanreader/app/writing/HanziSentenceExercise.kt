package com.hanreader.app.writing

import com.hanreader.app.CardExample
import com.hanreader.app.ReadingExamples
import com.hanreader.app.WordCard
import com.hanreader.app.WordSource
import com.hanreader.app.WritingExercise

internal data class HanziSentenceExercise(
    val sentence: String,
    val gap: IntRange,
    val meaning: String,
    val source: WordSource?,
) {
    val masked: String get() = sentence.replaceRange(gap, "□")
    val bookTitle: String? get() = source?.bookTitle?.takeIf(String::isNotBlank)
}

internal class HanziSentenceExamples(
    examples: List<CardExample> = emptyList(),
    sources: List<WordSource> = emptyList(),
) {
    private val saved = examples.groupBy(CardExample::cardId)
    private val bookSources = sources.groupBy(WordSource::cardId).mapValues { (_, rows) ->
        rows.distinctBy { ReadingExamples.textKey(it.sentence) }.associateBy { ReadingExamples.textKey(it.sentence) }
    }

    fun hasText(card: WordCard) = card.example.isNotBlank() || saved[card.id]?.any { it.example.isNotBlank() } == true

    fun exercise(sign: String, card: WordCard, shortOnly: Boolean = false): HanziSentenceExercise? {
        val exercises = candidates(sign, card, shortOnly)
        val preferred = exercises.filter { it.source != null }.ifEmpty { exercises }
        if (preferred.isEmpty()) return null
        return preferred[Math.floorMod(card.writingSuccessfulReviews, preferred.size)]
    }

    /** The second sentence or an alternate example may still be new even when the first was shown. */
    fun candidates(sign: String, card: WordCard, shortOnly: Boolean): List<HanziSentenceExercise> {
        val script = WritingScript.forLanguage(card.language) ?: return emptyList()
        val word = card.word.trim()
        if (sign !in word || sign.studySigns().singleOrNull() != sign) return emptyList()
        val examples = saved[card.id].orEmpty() +
            CardExample(cardId = card.id, example = card.example, exampleTranslation = card.exampleTranslation)
        val sources = bookSources[card.id].orEmpty()
        val gloss = card.translation.trim().takeUnless { sign in it }.orEmpty()
        return examples.asSequence().distinctBy { ReadingExamples.textKey(it.example) }.flatMap { example ->
            val source = sources[ReadingExamples.textKey(example.example)]
            SENTENCES.findAll(example.example).mapNotNull { match ->
                val sentence = match.value.trim()
                if (shortOnly && sentence.length > SHORT_LIMIT) return@mapNotNull null
                val gap = findGap(sentence, word, sign, script) ?: return@mapNotNull null
                val meaning = example.exampleTranslation.trim().takeIf {
                    sentence == example.example.trim() && it.isNotBlank() && sign !in it
                } ?: gloss
                HanziSentenceExercise(sentence, gap, meaning, source)
            }
        }.sortedByDescending { it.source != null }.distinctBy { ReadingExamples.textKey(it.sentence) }.toList()
    }

    private fun findGap(sentence: String, word: String, sign: String, script: WritingScript): IntRange? {
        if (sentence.length > MAX_SENTENCE_LENGTH || '□' in sentence) return null
        val at = sentence.indexOf(sign)
        // A visible occurrence elsewhere in the prompt would give away the answer.
        if (at < 0 || sentence.indexOf(sign, at + sign.length) >= 0) return null
        val end = at + sign.length
        val occurrence = WritingExercise.occurrences(sentence, word, script.languageTag)
            .firstOrNull { at in it && end - 1 in it } ?: return null
        val surroundings = sentence.removeRange(occurrence)
        if (script.signsOf(surroundings).isEmpty()) return null
        return at until end
    }

    companion object {
        const val SHORT_LIMIT = 18
        const val MAX_SENTENCE_LENGTH = 140
        val SENTENCES = Regex("""[^\r\n。！？!?]+(?:[。！？!?]+[」』”’"]*)?""")
    }
}

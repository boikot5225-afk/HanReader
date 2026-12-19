package com.hanreader.app

import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.reader.RToken
import com.hanreader.app.reader.compatibleReading
import com.hanreader.app.reader.senseText
import java.text.Normalizer
import java.util.Locale

/** Separate from review intervals. A week starts with the first unassisted
 * success in a run. Another success does not push the check back every day.
 * Any graded transfer consumes that run, including HELPED and AGAIN. */
internal object DelayedPronunciation {
    const val WEEK = 7 * 86_400_000L
    private val delayed = WordPracticeSkill.DelayedPronunciation
    private val spoken = WordPracticeSkill.Pronunciation

    private fun anchor(answers: List<CardAnswer>, now: Long): Long? {
        var start: Long? = null
        for (a in answers) {
            if (a.skill == delayed.name) break
            if (a.skill != spoken.name) continue
            if (a.time > now || a.known || !a.correct || a.hints > 0 || a.grade != RecallGrade.GOOD) break
            start = a.time
        }
        return start?.takeIf { now - it >= WEEK }
    }

    private fun normalized(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)
        .lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun cjk(card: WordCard) = card.language.startsWith("zh") || card.language.startsWith("ja")

    // The stored examples already belong to the card's meaning. Exclude
    // approximate stems, contractions and repeated words in ambiguous roles.
    private fun exact(card: WordCard, text: String): Boolean {
        if (text.length !in 2..180 || card.word.isBlank() || card.word.length >= text.length) return false
        val word = Regex.escape(card.word)
        val boundary = """[\p{L}\p{M}\p{N}’'ʼ-]"""
        val pattern = if (cjk(card)) Regex(word)
            else Regex("(?<!$boundary)$word(?!$boundary)", RegexOption.IGNORE_CASE)
        val hit = pattern.findAll(text).singleOrNull() ?: return false
        return text.indices.any { it !in hit.range && text[it].isLetter() }
    }

    internal fun sameReading(card: WordCard, tokens: List<RToken>): Boolean {
        val token = tokens.singleOrNull { it.text == card.word } ?: return false
        if (card.reading.isBlank() || !compatibleReading(token, card)) return false
        return token.contextMeaning?.let { senseText(it) == senseText(card.translation) } ?: true
    }

    private fun candidates(card: WordCard, examples: List<CardExample>, answers: List<CardAnswer>): List<CardExample> {
        val rows = examples.filter { it.cardId == card.id && it.id > 0 }
        if (rows.size < 2 || card.translation.isBlank()) return emptyList()
        val used = answers.asSequence().filter { it.skill == spoken.name || it.skill == delayed.name }
            .map { it.exampleId }.filter { it > 0 }.toSet()
        val original = WordPractice.voiceExample(card, rows) ?: return emptyList()
        val seen = mutableSetOf(normalized(original))
        rows.filter { it.id in used }.forEach { seen.add(normalized(it.example)) }
        return rows.filter { it.id !in used && exact(card, it.example.trim()) && seen.add(normalized(it.example)) }
    }

    /** Each task refers to a live example ID. CJK requires a whole token
     * and the card's reading from the local dictionary in this sentence. */
    fun queue(cards: List<WordCard>, examples: List<CardExample>, now: Long,
              engine: LanguageModule? = null): List<SkillTask> {
        val byCard = examples.groupBy { it.cardId }
        return cards.asSequence().filter { spoken.name in it.practiceResults }
            .mapNotNull { card ->
                val answers = CardHistory.read(card.practiceResults)
                val at = anchor(answers, now) ?: return@mapNotNull null
                Triple(at, card, answers)
            }.sortedBy { it.first }.mapNotNull { (_, card, answers) ->
                val row = candidates(card, byCard[card.id].orEmpty(), answers).firstOrNull { row ->
                    if (!cjk(card)) return@firstOrNull true
                    if (engine == null || engine.info.tag != card.language) return@firstOrNull false
                    val text = row.example.trim()
                    sameReading(card, engine.chapter(listOf(text), TextOptions())(text).tokens)
                } ?: return@mapNotNull null
                SkillTask(card, delayed, sentence = row.example.trim(), exampleId = row.id)
            }.distinctBy { it.card.id }.take(SkillPractice.MAX_PER_SESSION).toList()
    }

    /** Recheck in the write transaction, guarding double taps, concurrent
     * sessions, deleted examples and edits made after the dialog opened. */
    fun current(task: SkillTask, card: WordCard, examples: List<CardExample>, now: Long): Boolean {
        if (task.skill != delayed || task.card.id != card.id || task.card.reading != card.reading ||
            task.card.word != card.word || task.card.language != card.language ||
            task.card.translation != card.translation) return false
        val answers = CardHistory.read(card.practiceResults)
        if (anchor(answers, now) == null) return false
        return candidates(card, examples, answers).any { it.id == task.exampleId && it.example.trim() == task.sentence }
    }
}

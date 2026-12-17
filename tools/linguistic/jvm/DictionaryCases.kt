package com.hanreader.app.reader

import com.hanreader.app.CardHistory
import com.hanreader.app.RecallGrade
import com.hanreader.app.WordCard

internal fun dictionaryCases(expect: (String, Boolean) -> Unit) {
    val card = WordCard(language = "en-US", word = "charge", reading = "", translation = "плата",
        example = "", exampleTranslation = "")
    val alternative = card.copy(translation = "обвинение")
    val cards = listOf(card, alternative)
    val senses = cards.map { it.translation }
    fun hint(own: String?, ai: String?, selected: Boolean) =
        dictionaryHint(own, ai, null, senses, selected) { error("unnecessary fallback") }

    expect("reader translation wins", hint("тариф", "цена", true).studyMeaning == "тариф")
    expect("accepted translation wins", hint(" ", "цена", true).studyMeaning == "цена")
    val uncertain = hint(null, null, false)
    expect("unresolved alternatives cannot grade", uncertain.text == "плата" &&
        readingCard(cards, uncertain.studyMeaning) == null)
    val exact = hint(null, null, true)
    expect("local meaning selects its own card", exact.contextual && readingCard(cards, exact.studyMeaning) == card)
    expect("duplicate meanings cannot select a card", readingCard(listOf(card, card.copy(id = 2)), "плата") == null)
    expect("substring cannot select a card", readingCard(cards, "плат") == null)
    expect("several meanings cannot select a card", readingCard(cards, "плата; обвинение") == null)
    expect("fallback does not identify a Russian card",
        dictionaryHint(null, null, null, listOf(" "), false) { "fee" }.studyMeaning.isBlank())
    expect("missing translation", dictionaryHint(null, null, null, emptyList(), false) { null }.text == null)

    val now = 1_700_000_000_000L
    val answer = ReadingAnswer.INDEPENDENT
    expect("visible hints disallow independent recall", answer !in readingChoices(card, now, false) &&
        readingReview(card, card, answer, now, false) == null)
    val independent = requireNotNull(readingReview(card, card, answer, now, true))
    expect("independent recall earns credit", independent.countsAsReview && independent.card.successfulReviews == 1)
    expect("second tap cannot reschedule", readingReview(card, independent.card, answer, now, true) == null)
    expect("stale translation cannot reschedule", readingReview(card, alternative, answer, now, true) == null)
    val assisted = requireNotNull(readingReview(card, card, ReadingAnswer.HELPED, now, false))
    val row = CardHistory.read(assisted.card.practiceResults).single()
    expect("assistance cannot earn independent credit", row.grade == RecallGrade.HELPED && row.hints > 0 &&
        !row.correct && assisted.card.successfulReviews == 0)
    val early = card.copy(successfulReviews = 2, nextReviewAt = now + 3 * 86_400_000L)
    expect("no early credit", readingReview(early, early, answer, now, true) == null)
    val sooner = requireNotNull(readingReview(early, early, ReadingAnswer.SOONER, now, false))
    expect("earlier reminder leaves progress untouched", !sooner.countsAsReview &&
        sooner.card == early.copy(nextReviewAt = now + 86_400_000L))
}

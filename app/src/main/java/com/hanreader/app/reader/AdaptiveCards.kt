package com.hanreader.app.reader

import com.hanreader.app.CardAnswer
import com.hanreader.app.CardHistory
import com.hanreader.app.RecallGrade
import com.hanreader.app.ReviewMode
import com.hanreader.app.WordCard
import com.hanreader.app.WordPracticeSkill
import java.time.Instant
import java.time.ZoneId

/** true allows fading, false keeps help, null leaves the channel to the reading policy. */
internal data class AdaptiveCardSignals(val meaning: Boolean? = null, val pronunciation: Boolean? = null)

/** Call with cards for the current language and sense. Never pool different cards' answers. */
internal fun adaptiveCardSignals(cards: List<WordCard>): AdaptiveCardSignals {
    if (cards.isEmpty()) return AdaptiveCardSignals()
    val card = cards.singleOrNull() ?: return AdaptiveCardSignals(meaning = false, pronunciation = false)
    val answers = CardHistory.read(card.practiceResults) // newest first
    return AdaptiveCardSignals(
        meaning = answers.signal { it.skill == WordPracticeSkill.Meaning.name || it.skill == ReviewMode.RECOGNITION.name },
        pronunciation = answers.signal { it.skill == WordPracticeSkill.Pronunciation.name }
    )
}

private fun List<CardAnswer>.signal(matches: (CardAnswer) -> Boolean): Boolean? {
    val recent = asSequence().filter(matches).take(2).toList()
    val latest = recent.firstOrNull() ?: return null
    if (latest.known) return true
    if (!latest.correct || latest.hints > 0 || latest.grade == RecallGrade.HELPED || latest.grade == RecallGrade.AGAIN) {
        return false
    }
    if (recent.size < 2 || !recent.all { it.independentAnswer() }) return null
    val zone = ZoneId.systemDefault()
    return true.takeIf {
        Instant.ofEpochMilli(latest.time).atZone(zone).toLocalDate() !=
            Instant.ofEpochMilli(recent.last().time).atZone(zone).toLocalDate()
    }
}

private fun CardAnswer.independentAnswer(): Boolean {
    if (!correct || hints > 0 || known) return false
    // WordPracticeDialog records direct self-ratings without grades. Old recognition results
    // without grades cannot tell us whether the reader used hints.
    return when (grade) {
        RecallGrade.GOOD, RecallGrade.EASY -> true
        null -> skill != ReviewMode.RECOGNITION.name
        else -> false
    }
}

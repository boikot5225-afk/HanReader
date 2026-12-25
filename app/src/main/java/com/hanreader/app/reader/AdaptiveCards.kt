package com.hanreader.app.reader

import com.hanreader.app.CardAnswer
import com.hanreader.app.CardHistory
import com.hanreader.app.RecallGrade
import com.hanreader.app.ReviewMode
import com.hanreader.app.WordCard
import com.hanreader.app.WordPracticeSkill
import com.hanreader.app.zh.ZhReadings
import java.time.Instant
import java.time.ZoneId

/** true allows fading, false keeps help, null leaves the channel to the reading policy. */
internal data class AdaptiveCardSignals(val meaning: Boolean? = null, val pronunciation: Boolean? = null)

/** A card saved before a dictionary correction keeps its old Chinese reading (衣服 yīfú, now yīfu). */
internal fun WordCard.reads(reading: String): Boolean = this.reading == reading ||
    language == "zh-CN" && ZhReadings.current.same(word, this.reading, reading)

/** A translation may be turned off, or a different sense may have the same sound.
 * Resolve pronunciation by the actual reading, without consulting the visible gloss. */
internal fun pronunciationCardFor(token: RToken, cards: List<WordCard>, language: String): WordCard? {
    val reading = when (language) {
        "ja-JP" -> token.jaReading
        "zh-CN" -> token.pinyin
        else -> null
    }
    if (reading.isNullOrBlank()) return null
    return cards.singleOrNull { it.language == language && it.reads(reading) }
}

/**
 * Only strong, local evidence can narrow multiple cards to one. Returning the
 * ambiguous set keeps both channels open. Card labels never resolve themselves.
 */
internal fun adaptiveCardsForSense(token: RToken, cards: List<WordCard>, gloss: String?,
                                  language: String): List<WordCard> {
    val candidates = if (cards.all { it.language == language }) cards else cards.filter { it.language == language }
    if (candidates.size < 2 || gloss.isNullOrBlank()) return candidates
    val local = exactLocalSense(token, gloss)
    val reading = when (language) {
        "zh-CN" -> token.pinyin
        "ja-JP" -> token.jaReading
        else -> null
    }
    // When no local meaning was chosen, one distinct matching reading can identify
    // the card. A missing or shared reading is not evidence for a particular sense.
    if (!local && (reading.isNullOrBlank() || candidates.any { it.reading.isBlank() } ||
            candidates.count { it.reads(reading) } != 1)) return candidates
    val match = candidates.singleOrNull { senseText(it.translation) == senseText(gloss) &&
        compatibleReading(token, it) } ?: return candidates
    return listOf(match)
}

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
    val zone = ZoneId.systemDefault()
    var latestDate: java.time.LocalDate? = null
    for (answer in this) {
        if (!matches(answer)) continue
        if (answer.known) return true
        if (!answer.correct || answer.hints > 0 || answer.grade == RecallGrade.HELPED ||
            answer.grade == RecallGrade.AGAIN) return false
        if (!answer.independentAnswer()) return null
        val date = Instant.ofEpochMilli(answer.time).atZone(zone).toLocalDate()
        // A third success today cannot erase yesterday's success. Conversely,
        // same-day repeats after a miss do not suffice to hide the gloss again.
        if (latestDate != null && date.isBefore(latestDate)) return true
        if (latestDate == null) latestDate = date
    }
    return null
}

private fun CardAnswer.independentAnswer(): Boolean {
    if (!correct || hints > 0 || known) return false
    // Legacy pronunciation and recognition ratings cannot distinguish recall
    // from copying a visible reading or a model that was already played.
    return when (grade) {
        RecallGrade.GOOD, RecallGrade.EASY -> true
        null -> skill != ReviewMode.RECOGNITION.name && skill != WordPracticeSkill.Pronunciation.name
        else -> false
    }
}

package com.hanreader.app

/** One independent SRS word can have multiple contextual examples. */
object ExampleSelection {
    fun choose(card: WordCard, mode: ReviewMode, all: List<CardExample>): CardExample {
        val choices = all.filter { it.cardId == card.id }.sortedBy { it.id }
        if (choices.isEmpty()) {
            return CardExample(
                cardId = card.id,
                example = card.example,
                exampleTranslation = card.exampleTranslation
            )
        }
        if (mode == ReviewMode.RECOGNITION) {
            val recent = CardLearning.recent(card)
            val last = recent.firstOrNull()?.exampleId
            val previous = choices.indexOfFirst { it.id > 0 && it.id == last }
            if (previous >= 0) return choices[(previous + 1) % choices.size]
            if (recent.isNotEmpty()) return choices[recent.size % choices.size]
        }
        return choices[ReviewSchedule.successCount(card, mode) % choices.size]
    }
}

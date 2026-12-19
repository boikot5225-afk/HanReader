package com.hanreader.app

internal enum class RecallGrade(val label: String) {
    AGAIN("Не помню"), HELPED("С подсказкой"), GOOD("Помню"), EASY("Легко");

    fun withHints(hints: Int) = if (hints > 0 && this != AGAIN) HELPED else this
}

internal data class ReviewOutcome(
    val grade: RecallGrade, val hints: Int, val days: Int, val retryGap: Int? = null
) {
    val interval: String get() = if (days == 0) "через 10 мин" else "через " + RussianText.days(days)
    val label: String get() = if (retryGap == null) interval else "через $retryGap " + RussianText.plural(retryGap, "карточку", "карточки", "карточек")
}

internal object CardLearning {
    private const val DAY = 86_400_000L
    private const val RETRY = 600_000L
    const val MAX_HINTS = 4

    fun recent(card: WordCard) = CardHistory.read(card.practiceResults)
        .filter { it.skill == ReviewMode.RECOGNITION.name }

    /** Only adapt after several spaced, explicit answers in this direction.
     * Neither repeated taps today nor merely seeing a word count as extra successful days. */
    fun calibratedDays(base: Int, answers: List<CardAnswer>, now: Long): Int {
        if (base < 7) return base
        val spaced = mutableListOf<CardAnswer>()
        for (a in answers) {
            if (a.known || a.time > now) break
            if (spaced.isEmpty() || spaced.last().time - a.time >= 20 * 3600_000L) spaced.add(a)
            if (spaced.size == 5) break
        }
        if (spaced.size < 3 || now - spaced.first().time < 20 * 3600_000L) return base
        val misses = spaced.count { !it.correct || it.hints > 0 || it.grade == RecallGrade.HELPED }
        return when {
            misses >= 2 -> maxOf(3, base / 2)
            spaced.size >= 4 && misses == 0 && now - spaced.first().time >= 3 * DAY &&
                spaced.first().time - spaced.last().time >= 7 * DAY -> minOf(75, base + base / 4)
            else -> base
        }
    }

    /** Short session retries are optional. Always persist a time-based fallback. */
    fun plan(card: WordCard, requested: RecallGrade, hints: Int, now: Long): ReviewOutcome {
        val grade = requested.withHints(hints)
        val recent = recent(card)
        val recovering = recent.firstOrNull()?.correct == false
        val failedRecently = recent.firstOrNull()?.let { !it.correct && now - it.time in 0 until DAY } == true
        val consecutive = recent.takeWhile { !it.correct && now - it.time in 0 until DAY }.size
        val base = ReviewSchedule.rate(card, true, now, ReviewMode.RECOGNITION).intervalDays
        val normal = calibratedDays(base, recent, now)
        val days = when (grade) {
            RecallGrade.AGAIN -> if (consecutive >= 2) 1 else 0
            RecallGrade.HELPED -> if (consecutive < 2 && (hints >= 3 || recovering || normal == 1)) 0 else 1
            RecallGrade.GOOD -> if (recovering) 1 else normal
            RecallGrade.EASY -> if (recovering) 3 else (normal * 2).coerceAtMost(90)
        }
        val gap = when {
            grade == RecallGrade.GOOD && failedRecently -> 5
            days > 0 -> null
            consecutive >= 2 -> null
            grade == RecallGrade.HELPED || consecutive == 1 -> 5
            else -> 2
        }
        return ReviewOutcome(grade, hints.coerceIn(0, MAX_HINTS), days, gap)
    }

    fun rate(card: WordCard, outcome: ReviewOutcome, now: Long, exampleId: Long): WordCard {
        val grade = outcome.grade
        val independent = grade == RecallGrade.GOOD || grade == RecallGrade.EASY
        val rated = ReviewSchedule.rate(card, independent, now, ReviewMode.RECOGNITION)
        val answers = WordPractice.recognize(card.practiceResults, independent)
        val answer = CardAnswer(now, ReviewMode.RECOGNITION.name, independent, grade = grade,
            hints = outcome.hints, exampleId = exampleId)
        return rated.copy(
            successfulReviews = when {
                grade == RecallGrade.HELPED -> (card.successfulReviews - 1).coerceAtLeast(0)
                independent && recent(card).firstOrNull()?.correct == false -> if (grade == RecallGrade.EASY) 2 else 1
                else -> rated.successfulReviews
            },
            recognitionLapses = if (grade == RecallGrade.HELPED) card.recognitionLapses else rated.recognitionLapses,
            intervalDays = outcome.days,
            nextReviewAt = now + if (outcome.days > 0) outcome.days * DAY else RETRY,
            practiceResults = CardHistory.add(answers, answer)
        )
    }

    /** Retry only after intervening cards. No extra new words are introduced to fill gaps. */
    fun queue(due: List<WordCard>, cards: List<WordCard>, retries: Map<Long, Int>, done: Int): List<WordCard> {
        if (retries.isEmpty()) return due
        val ready = cards.filter { (retries[it.id] ?: Int.MAX_VALUE) <= done }
            .sortedBy { retries[it.id] }
        return ready + due.filterNot { it.id in retries }
    }
}

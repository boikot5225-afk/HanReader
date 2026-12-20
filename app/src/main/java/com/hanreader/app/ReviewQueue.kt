package com.hanreader.app

import java.util.Calendar

/** Both directions share the daily quota for introducing new words, per language. */
data class ReviewPlan(
    val due: List<WordCard>,
    val introducedToday: Int,
    val unseenTotal: Int,
    val dailyLimit: Int
) {
    val remainingNew: Int get() = (dailyLimit - introducedToday).coerceAtLeast(0)
}

object ReviewQueue {
    const val DEFAULT_NEW_PER_DAY = 10

    fun localDayStart(now: Long): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun build(
        cards: List<WordCard>,
        mode: ReviewMode,
        now: Long,
        dayStart: Long = localDayStart(now),
        dailyLimit: Int = DEFAULT_NEW_PER_DAY,
        preferredNew: ((WordCard) -> Boolean)? = null,
        eligible: (WordCard) -> Boolean = { true },
    ): ReviewPlan {
        require(dailyLimit >= 0)
        // An introduction in either direction spends a slot, even if this direction now omits the card.
        val introducedToday = cards.count {
            it.introducedAt > 0 && it.introducedAt >= dayStart && it.introducedAt <= now
        }
        val remaining = (dailyLimit - introducedToday).coerceAtLeast(0)
        val dueOld = cards.asSequence()
            .filter { it.introducedAt != 0L && ReviewSchedule.dueAt(it, mode) <= now && eligible(it) }
            .sortedWith(compareBy<WordCard> { ReviewSchedule.dueAt(it, mode) }.thenBy { it.id })
            .toList()
        val unintroduced = cards.asSequence()
            .filter { it.introducedAt == 0L && eligible(it) }
            .sortedWith(compareBy<WordCard> { it.createdAt }.thenBy { it.id })
            .toList()
        // Keep creation order within each group and classify each new word only once.
        val next = if (preferredNew == null || remaining == 0) unintroduced.take(remaining) else {
            val (preferred, fallback) = unintroduced.partition(preferredNew)
            val first = preferred.take(remaining)
            first + fallback.take(remaining - first.size)
        }
        return ReviewPlan(
            due = dueOld + next,
            introducedToday = introducedToday,
            unseenTotal = unintroduced.size,
            dailyLimit = dailyLimit
        )
    }
}

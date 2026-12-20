package com.hanreader.app.writing

import com.hanreader.app.ReviewMode
import com.hanreader.app.ReviewQueue
import com.hanreader.app.WordCard

/**
 * The writing screen loads goals in the background, after the ordinary review plan is built.
 * Refill new slots occupied by recognition-only words. Unscored keyboard practice can use
 * spare slots but cannot block a new handwritten word on every visit. Explicit lesson
 * queues (e.g. a book) never draw from the library.
 */
internal fun HanziWordReview.writingDue(
    cards: List<WordCard>,
    script: WritingScript,
    profiles: Map<String, HanziProfile>,
    now: Long,
    graph: HanziComponents? = null,
): List<WordCard> {
    val limit = dailyNewLimit ?: return due
    if (script != WritingScript.CHINESE) return due
    fun drawable(card: WordCard): Boolean {
        if (graph == null) return true
        val signs = script.wordAnswer(card.word)?.first ?: return false
        return signs.all { profiles[it]?.goal == HanziGoal.Recognize || graph[it] != null }
    }
    // The initial plan already has the right cutoff unless a new slot needs replacing.
    if (due.none { it.introducedAt == 0L && (it.recognitionOnly(script, profiles) || !drawable(it)) }) return due
    return ReviewQueue.build(cards, ReviewMode.WRITING, now, dailyLimit = limit, preferredNew = ::drawable) {
        !it.recognitionOnly(script, profiles)
    }.due
}

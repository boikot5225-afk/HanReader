package com.hanreader.app

import org.json.JSONArray
import org.json.JSONObject

/** Stored in practiceResults so backup, restore and card deletion stay atomic. */
internal data class CardAnswer(val time: Long, val skill: String, val correct: Boolean, val known: Boolean = false,
    val grade: RecallGrade? = null, val hints: Int = 0, val exampleId: Long = 0) {
    val title: String get() = when (skill) {
        ReviewMode.RECOGNITION.name -> "Узнавание"
        ReviewMode.WRITING.name -> "Письмо"
        else -> WordPracticeSkill.entries.firstOrNull { it.name == skill }?.title ?: "Практика"
    }
}

internal object CardHistory {
    private const val KEY = "answers"
    private const val WINDOW = 5
    private const val RECOVERY = 2
    private const val MISSES = 2

    fun rate(card: WordCard, remembered: Boolean, now: Long, mode: ReviewMode): WordCard {
        val results = if (mode == ReviewMode.RECOGNITION)
            WordPractice.recognize(card.practiceResults, remembered) else card.practiceResults
        val rated = ReviewSchedule.rate(card, remembered, now, mode).copy(
            practiceResults = add(results, CardAnswer(now, mode.name, remembered)))
        if (!remembered || mode != ReviewMode.WRITING) return rated
        val days = CardLearning.calibratedDays(rated.writingIntervalDays,
            read(card.practiceResults).filter { it.skill == mode.name }, now)
        return rated.copy(writingIntervalDays = days, writingNextReviewAt = now + days * 86_400_000L)
    }

    fun add(value: String, answer: CardAnswer): String {
        val json = runCatching { JSONObject(value) }.getOrNull() ?: JSONObject()
        val rows = json.optJSONArray(KEY) ?: JSONArray()
        val row = JSONArray().put(answer.time).put(answer.skill)
            .put(if (answer.known) 2 else if (answer.correct) 1 else 0)
        if (answer.grade != null) row.put(answer.grade.name).put(answer.hints).put(answer.exampleId)
        rows.put(row)
        return json.put(KEY, rows).toString()
    }

    /** Keep history and all counters even when a deleted or legacy example cannot be identified. */
    fun retainExampleLinks(card: WordCard, owners: Map<Long, Long>): WordCard {
        if (KEY !in card.practiceResults) return card
        val json = runCatching { JSONObject(card.practiceResults) }.getOrNull() ?: return card
        val rows = json.optJSONArray(KEY) ?: return card
        var changed = false
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: continue
            val id = row.optLong(5)
            if (id != 0L && owners[id] != card.id) {
                row.put(5, 0L)
                changed = true
            }
        }
        return if (changed) card.copy(practiceResults = json.toString()) else card
    }

    fun read(value: String): List<CardAnswer> {
        if (KEY !in value) return emptyList()
        val rows = runCatching { JSONObject(value).optJSONArray(KEY) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in rows.length() - 1 downTo 0) {
                val row = rows.optJSONArray(i) ?: continue
                val time = row.optLong(0)
                val result = row.optInt(2, -1)
                if (time > 0 && result in 0..2) add(CardAnswer(time, row.optString(1), result > 0, result == 2,
                    RecallGrade.entries.firstOrNull { it.name == row.optString(3) },
                    row.optInt(4).coerceIn(0, CardLearning.MAX_HINTS), row.optLong(5)))
            }
        }
    }

    // Evaluate skills independently. Never infer a recent failure from lifetime counters.
    fun difficulties(value: String): Map<String, Int> = read(value)
        .filterNot { it.skill == WordPracticeSkill.DelayedPronunciation.name }.groupBy { it.skill }.mapValues { (_, rows) ->
        val recent = rows.takeWhile { !it.known }.take(WINDOW)
        val misses = recent.count { !it.correct && it.grade != RecallGrade.HELPED }
        if (recent.take(RECOVERY).all { it.correct }) 0 else misses
    }.filterValues { it >= MISSES }
}

internal fun WordCard.recentErrors(): Int = CardHistory.difficulties(practiceResults).values.sum()

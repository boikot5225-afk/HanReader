package com.hanreader.app.writing

internal enum class HanziSessionLength(val minutes: Int?, val label: String) {
    Quick(5, "5 мин"), Regular(10, "10 мин"), Extended(20, "20 мин"), Free(null, "Без лимита")
}

internal enum class HanziHintLevel {
    Structure, Meaning, Component, Stroke, Full
}

internal data class HanziHint(val level: HanziHintLevel, val text: String, val strokes: Set<Int> = emptySet())

internal fun nextHanziHint(
    previous: HanziHintLevel?,
    structure: String?,
    meaning: String?,
    component: Pair<String, Set<Int>>?,
    strokeCount: Int,
    check: HandwritingCheck?,
): HanziHint? {
    val nextStroke = (0 until strokeCount).firstOrNull { it !in check?.matching.orEmpty() }
    val available = listOfNotNull(
        structure?.let { HanziHint(HanziHintLevel.Structure, it) },
        meaning?.let { HanziHint(HanziHintLevel.Meaning, it) },
        component?.let { (name, strokes) -> HanziHint(HanziHintLevel.Component, "Компонент $name", strokes) },
        nextStroke?.let {
            val label = when {
                check?.matching.isNullOrEmpty() -> "Начало знака"
                check?.issue == HandwritingIssue.Missing -> "Одна из недостающих черт"
                else -> "Сверь эту черту"
            }
            HanziHint(HanziHintLevel.Stroke, label, setOf(it))
        },
        HanziHint(HanziHintLevel.Full, "Полный образец", (0 until strokeCount).toSet()),
    )
    return available.firstOrNull { previous == null || it.level > previous }
}

internal enum class HanziRetry { Early, Later, End }

internal data class HanziRetryIntervals(
    val early: IntRange = 1..2,
    val later: IntRange = 5..7,
    val maxConcurrent: Int = 2,
)

/**
 * A failed independent attempt starts a short sequence of independent checks. In-session
 * checks have distinct stages, so one hard sign cannot keep adding the same task indefinitely.
 */
internal fun scheduleHanziRetry(
    upcoming: List<HanziDrill>,
    attempt: HanziDrill,
    needsPractice: Boolean,
    difficult: Boolean,
    practice: List<HanziDrill> = emptyList(),
    intervals: HanziRetryIntervals = HanziRetryIntervals(),
): List<HanziDrill> {
    val next = practice + upcoming.filterNot { it in practice }
    if (!attempt.canUseHints) return next
    if (attempt.retry == null && upcoming.asSequence().filter { it.recheck }
            .map { it.card?.word ?: it.subject }.distinct().count() >= intervals.maxConcurrent) return next
    val remaining = next.size - practice.size
    val stage = when (attempt.retry) {
        null -> if (needsPractice) HanziRetry.Early else return next
        HanziRetry.Early -> if (remaining >= intervals.later.first) HanziRetry.Later else HanziRetry.End
        HanziRetry.Later -> HanziRetry.End
        HanziRetry.End -> return next
    }
    // When a short queue runs out, finish this session and leave the next review to the saved schedule.
    if (remaining <= 0 && attempt.retry != null) return next
    val delay = when (stage) {
        HanziRetry.Early -> if (difficult) intervals.early.first else intervals.early.last
        HanziRetry.Later -> if (needsPractice || difficult) intervals.later.first else intervals.later.last
        HanziRetry.End -> next.size
    }
    val retry = attempt.copy(retry = stage, modelWasShown = false)
    val index = (practice.size + delay).coerceAtMost(next.size)
    return next.toMutableList().apply { if (retry !in this) add(index, retry) }
}

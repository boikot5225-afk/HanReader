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

internal enum class Recovery { Feedback, Target, Relearn, Defer }
internal enum class SessionRecall(val label: String) {
    Independent("Самостоятельно"), Assisted("С помощью"), Pending("Требуют закрепления"), Deferred("Временно отложено")
}

/** Per-session only. A component success is not a successful recall of its parent. */
internal class HanziSession(private val targetAt: Int = 2, private val relearnAt: Int = 3) {
    private val misses = mutableMapOf<String, MutableList<String>>()
    private val results = mutableMapOf<String, SessionRecall>()
    private val studied = mutableSetOf<String>()
    private val recoveryPlanned = mutableSetOf<String>()

    fun count(state: SessionRecall) = results.values.count { it == state }
    fun firstStudy(sign: String, component: String) = studied.add("$sign/$component")
    fun deferred(sign: String) = results[sign] == SessionRecall.Deferred
    fun available(task: HanziDrill) = !deferred(task.subject) && task.parentSign?.let(::deferred) != true &&
        task.required.none { deferred(task.answer[it]) }

    fun defer(sign: String) { results[sign] = SessionRecall.Deferred }

    fun pending(sign: String) { results[sign] = SessionRecall.Pending }

    fun written(sign: String, assisted: Boolean) {
        if (!assisted) misses.remove(sign)
        results[sign] = if (assisted) SessionRecall.Assisted else SessionRecall.Independent
    }

    /** An edit belongs to the original turn. Only a failed, spaced check ends work on this sign. */
    fun chineseMiss(sign: String, mistake: HanziMistake, attempt: HanziDrill, practiceOnly: Boolean): Recovery {
        if (deferred(sign) || attempt.recheck && !practiceOnly) {
            defer(sign)
            return Recovery.Defer
        }
        pending(sign)
        return when {
            practiceOnly || attempt.modelWasShown || attempt.inPlace -> Recovery.Feedback
            mistake.issue == HandwritingIssue.Confusion || mistake.issue == HandwritingIssue.Recall ||
                mistake.issue == HandwritingIssue.Layout || mistake.component != null -> Recovery.Target
            else -> Recovery.Feedback
        }
    }

    /**
     * Chinese guided practice has one optional correction on the pad and at most one spaced
     * check per missed sign. A short queue leaves the review to the persisted schedule.
     * The retry flag also prevents a second grade on the underlying word card.
     */
    fun planChineseRetry(
        upcoming: List<HanziDrill>,
        attempt: HanziDrill,
        needsPractice: Boolean,
        difficult: Boolean,
        practice: List<HanziDrill>,
        affected: Set<String>,
    ): List<HanziDrill> {
        val pending = upcoming.filter(::available)
        if (attempt.recheck || !available(attempt)) return pending
        val requested = practice.filter(::available)
        if (!needsPractice || !attempt.canUseHints && !attempt.inPlace) {
            // A part exercise cannot turn a short session into an immediate whole-sign retry.
            val steps = requested.filterNot {
                attempt.inPlace && it.type == HanziDrillType.Memory && it.subject in recoveryPlanned
            }
            return steps + pending.filterNot { it in steps }
        }
        val targets = affected.ifEmpty { setOf(attempt.subject) }
        if (targets.any { it in recoveryPlanned }) return pending
        // Keep one targeted explanation. Do not immediately ask for the same handwriting again.
        val help = requested.filterNot { it.canUseHints || it == attempt }.take(1)
        if (help.isNotEmpty()) recoveryPlanned.addAll(targets)
        val rest = pending.filterNot { it in help }
        if (rest.count { it.recheck } >= 2) return help + rest
        fun related(task: HanziDrill) = task.subject in targets || task.parentSign in targets ||
            task.required.any { task.answer[it] in targets }
        if (rest.any { it.recheck && related(it) }) return help + rest
        val gap = if (difficult) 3 else 5
        val before = rest.indices.filterNot { related(rest[it]) }.take(gap)
        if (before.size < 3) return help + rest
        recoveryPlanned.addAll(targets)
        val retry = attempt.copy(retry = HanziRetry.End, modelWasShown = false, recoveryTargets = targets.toSet())
        return help + before.map { rest[it] } + retry + rest.filterIndexed { index, item ->
            index !in before && item != attempt
        }
    }

    fun miss(sign: String, mistake: HanziMistake, earlierHelp: Boolean = false): Recovery {
        val attempts = misses.getOrPut(sign) { mutableListOf() }
        val reason = mistake.component ?: mistake.issue.name
        attempts.add(reason)
        val limit = if (earlierHelp) (relearnAt - 1).coerceAtLeast(2) else relearnAt
        val response = when {
            attempts.size > limit -> Recovery.Defer
            attempts.size == limit -> Recovery.Relearn
            earlierHelp -> Recovery.Target
            mistake.issue == HandwritingIssue.Recall || mistake.issue == HandwritingIssue.Confusion ||
                mistake.issue == HandwritingIssue.Layout || attempts.count { it == reason } >= targetAt -> Recovery.Target
            else -> Recovery.Feedback
        }
        results[sign] = if (response == Recovery.Defer) SessionRecall.Deferred else SessionRecall.Pending
        return response
    }
}

/**
 * Retrieval a few tasks later helps practice but is not delayed retention. A successful recovery
 * schedules a fresh check tomorrow. A miss keeps the short review without debiting the skill twice.
 * Unaffected neighbours in a repeated word retain their original intervals.
 */
internal fun HanziProfile.afterRecovery(
    skill: HanziSkill,
    now: Long,
    mode: HanziPracticeMode?,
    target: Boolean,
    recovered: Boolean,
): HanziProfile {
    val seen = copy(practice = practice.expose(now, mode))
    if (!target) return seen
    if (!recovered) return seen.reviewSoon(skill, now)
    val current = skill(skill)
    return seen.copy(
        skills = skills + (skill to current.copy(due = now + 86_400_000L)),
        practice = seen.practice.copy(recallBeforeModel = skill == HanziSkill.Memory),
    )
}

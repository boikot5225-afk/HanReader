package com.hanreader.app.writing

import com.hanreader.app.WordCard
import com.hanreader.app.WordPractice
import org.json.JSONArray
import org.json.JSONObject

private const val DAY = 86_400_000L

internal fun RecallCount.label(): String = if (checks == 0) "нет проверок"
    else "${100L * correct / checks}% · $correct из $checks"

internal fun RecallCount.encodeCount() = JSONArray().put(checks).put(correct)
internal fun JSONArray?.readCount(): RecallCount {
    val n = this?.optInt(0)?.coerceAtLeast(0) ?: return RecallCount()
    return RecallCount(n, optInt(1).coerceIn(0, n))
}

/** Results of the first unaided check after practice. Only the most recent intervention
 * is credited. A useful association, not a causal comparison of teaching methods. */
internal data class HanziLearning(
    val memory: RecallCount = RecallCount(),
    val structure: RecallCount = RecallCount(),
    val pending: HanziDrillType? = null,
    val methods: Map<HanziDrillType, RecallCount> = emptyMap(),
    val byDay: Map<Int, RecallCount> = emptyMap(),
    val studyMillis: Long = 0,
    val masteredMillis: Long? = null,
    val startedHere: Boolean = false,
) {
    fun time(duration: Long, newSign: Boolean) = if (masteredMillis != null) this else
        copy(studyMillis = studyMillis + duration.coerceIn(0, 120_000L), startedHere = startedHere || newSign)

    fun taught(type: HanziDrillType) = copy(pending = type)

    fun recall(passed: Boolean, gapMillis: Long?, mastered: Boolean): HanziLearning {
        val day = gapMillis?.div(DAY)?.toInt()
        val nextDays = if (day == null || day !in checkpoints) byDay else
            byDay + (day to byDay.getOrDefault(day, RecallCount()).add(passed))
        val nextMethods = if (pending == null) methods else
            methods + (pending to methods.getOrDefault(pending, RecallCount()).add(passed))
        return copy(memory = memory.add(passed), pending = null, methods = nextMethods, byDay = nextDays,
            masteredMillis = masteredMillis ?: studyMillis.takeIf { startedHere && mastered && passed && it > 0 })
    }

    fun encode() = JSONObject().put("memory", memory.encodeCount()).put("structure", structure.encodeCount())
        .put("pending", pending?.name).put("ms", studyMillis).put("mastered", masteredMillis).put("new", startedHere)
        .put("methods", JSONObject().apply { methods.forEach { (type, result) -> put(type.name, result.encodeCount()) } })
        .put("days", JSONObject().apply { byDay.forEach { (day, result) -> put(day.toString(), result.encodeCount()) } })

    companion object {
        val checkpoints = listOf(1, 7, 30)
        fun decode(json: JSONObject?): HanziLearning {
            if (json == null) return HanziLearning()
            val methods = json.optJSONObject("methods")
            val days = json.optJSONObject("days")
            return HanziLearning(json.optJSONArray("memory").readCount(), json.optJSONArray("structure").readCount(),
                HanziDrillType.entries.firstOrNull { it.name == json.optString("pending") },
                HanziDrillType.entries.mapNotNull { type ->
                    methods?.optJSONArray(type.name)?.let { type to it.readCount() }
                }.toMap(), checkpoints.mapNotNull { d ->
                    days?.optJSONArray(d.toString())?.let { d to it.readCount() }
                }.toMap(), json.optLong("ms").coerceAtLeast(0), json.optLong("mastered").takeIf { it > 0 },
                json.optBoolean("new"))
        }
    }
}

internal fun recognitionCounts(sign: String, cards: List<WordCard>): RecallCount =
    cards.asSequence().filter { sign in it.word }.fold(RecallCount()) { total, card ->
        val result = WordPractice.recognition(card.practiceResults)
        total + RecallCount(result.attempts, result.remembered)
    }

internal fun HanziProfile.exposureGap(now: Long) = practice.lastExposure.takeIf { it in 1..now }?.let { now - it }

internal fun Collection<HanziProfile>.methodTotals(): Map<HanziDrillType, RecallCount> {
    val totals = mutableMapOf<HanziDrillType, RecallCount>()
    for (profile in this) for ((type, count) in profile.learning.methods) {
        totals[type] = totals.getOrDefault(type, RecallCount()) + count
    }
    return totals
}

/** Conservative adjustments. Keep the original schedule until there is evidence
 * from spaced checks. Never extend an early retry or a first overnight check. */
internal fun HanziProfile.adjustInterval(now: Long): HanziProfile {
    val memory = skill(HanziSkill.Memory)
    val delay = memory.due - now
    if (delay < 3 * DAY) return this
    val spaced = practice.modes[HanziPracticeMode.Adaptive]?.retention?.values?.fold(RecallCount(), RecallCount::plus)
        ?: return this
    if (spaced.checks < 3) return this
    val factor = when {
        spaced.correct * 3L < spaced.checks * 2L -> 0.7
        spaced.checks >= 5 && spaced.correct * 10L >= spaced.checks * 9L && !difficult -> 1.2
        else -> return this
    }
    val days = kotlin.math.round(delay.toDouble() / DAY * factor).toLong().coerceIn(1L, 60L)
    return copy(skills = skills + (HanziSkill.Memory to memory.copy(due = now + days * DAY)))
}

internal fun HanziProfile.needsEarlierHelp(): Boolean {
    val memory = learning.memory
    return difficult || memory.checks >= 4 && memory.correct * 2L < memory.checks
}

/** Only compare exercises that address the same gap and have several observations.
 * Prefer the sign's own evidence over the learner's aggregate. */
internal fun HanziProfile.preferred(options: List<HanziDrill>, totals: Map<HanziDrillType, RecallCount>): HanziDrill? {
    fun best(counts: Map<HanziDrillType, RecallCount>, minimum: Int): HanziDrill? {
        val scored = options.mapNotNull { drill ->
            val count = counts[drill.type]?.takeIf { it.checks >= minimum } ?: return@mapNotNull null
            drill to (count.correct + 1.0) / (count.checks + 2.0)
        }
        if (scored.size < 2) return null
        return scored.maxByOrNull { it.second }?.first
    }
    return best(learning.methods, 2) ?: best(totals, 4)
}

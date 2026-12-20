package com.hanreader.app.writing

import org.json.JSONArray
import org.json.JSONObject

internal enum class HanziPracticeMode(val title: String) {
    Adaptive("Адаптивное"), Plain("По памяти"),
}

/** A recall test is grouped by the actual gap since the last recorded exposure. */
internal enum class HanziRetentionGap(val days: Int, val label: String) {
    Day(1, "1–6 дней"), Week(7, "7–29 дней"), Month(30, "30+ дней");

    companion object {
        fun at(elapsed: Long) = entries.lastOrNull { elapsed >= it.days * 86_400_000L }
    }
}

internal data class RecallCount(val checks: Int = 0, val correct: Int = 0) {
    fun add(passed: Boolean) = RecallCount(checks + 1, correct + if (passed) 1 else 0)
    operator fun plus(other: RecallCount) = RecallCount(checks + other.checks, correct + other.correct)
}

internal data class HanziPracticeStats(
    val recall: RecallCount = RecallCount(),
    val retention: Map<HanziRetentionGap, RecallCount> = emptyMap(),
    val hints: Int = 0,
    val lapses: Int = 0,
    val millis: Long = 0,
    val advanced: Int = 0,
) {
    operator fun plus(other: HanziPracticeStats) = HanziPracticeStats(recall + other.recall,
        (retention.keys + other.retention.keys).associateWith { retention.getOrDefault(it, RecallCount()) +
            other.retention.getOrDefault(it, RecallCount()) }, hints + other.hints, lapses + other.lapses,
        millis + other.millis, advanced + other.advanced)
}

/** The same elapsed windows are used for components and whole signs. */
internal fun writingCheckpoint(previous: Long, now: Long): Int? {
    if (previous <= 0 || now < previous) return null
    val hour = 3_600_000L
    val day = 24 * hour
    return when (now - previous) {
        in 20 * hour..36 * hour -> 1
        in 6 * day..8 * day -> 7
        in 27 * day..33 * day -> 30
        else -> null
    }
}

internal data class WritingCheckpoint(val answers: RecallCount = RecallCount(), val withHint: Int = 0) {
    operator fun plus(other: WritingCheckpoint) = WritingCheckpoint(answers + other.answers, withHint + other.withHint)
}

internal data class HanziPracticeHistory(
    val lastExposure: Long = 0,
    val lastMode: HanziPracticeMode? = null,
    val modes: Map<HanziPracticeMode, HanziPracticeStats> = emptyMap(),
    // Legacy records cannot tell whether the last exposure was an independent success.
    val independent: Boolean = false,
    // A successful recovery asks for recall before any model, without counting as a clean baseline.
    val recallBeforeModel: Boolean = false,
    val afterWriting: Map<Int, WritingCheckpoint> = emptyMap(),
    val recentContexts: List<String> = emptyList(),
    val evidence: HanziWritingEvidence = HanziWritingEvidence(),
) {
    fun expose(now: Long, mode: HanziPracticeMode?) =
        copy(lastExposure = now, lastMode = mode, independent = false, recallBeforeModel = false)

    /** A result consumes the previous opportunity. Only a fresh unaided success starts another. */
    private fun observe(now: Long, mode: HanziPracticeMode?, passed: Boolean, hint: Boolean): HanziPracticeHistory {
        val day = if (independent) writingCheckpoint(lastExposure, now) else null
        val next = if (day == null) afterWriting else {
            val previous = afterWriting.getOrDefault(day, WritingCheckpoint())
            afterWriting + (day to WritingCheckpoint(previous.answers.add(passed), previous.withHint + if (hint) 1 else 0))
        }
        return copy(lastExposure = now, lastMode = mode, independent = passed, recallBeforeModel = false, afterWriting = next)
    }

    fun hint(now: Long, mode: HanziPracticeMode?, memoryCheck: Boolean = true): HanziPracticeHistory {
        val next = if (memoryCheck) observe(now, mode, passed = false, hint = true) else expose(now, mode)
        if (mode == null) return next
        val stats = modes[mode] ?: HanziPracticeStats()
        // A hint on a component, a dictation or a correction cannot measure recall of the whole sign.
        val gap = if (memoryCheck && lastExposure > 0 && lastMode == mode) HanziRetentionGap.at(now - lastExposure) else null
        val retention = if (gap == null) stats.retention else stats.retention +
            (gap to stats.retention.getOrDefault(gap, RecallCount()).add(false))
        return next.copy(modes = modes + (mode to stats.copy(hints = stats.hints + 1, retention = retention)))
    }

    fun check(now: Long, mode: HanziPracticeMode?, passed: Boolean, duration: Long, lapse: Boolean,
        advanced: Boolean, retry: Boolean = false): HanziPracticeHistory {
        val next = if (retry) expose(now, mode) else observe(now, mode, passed, hint = false)
        if (mode == null) return next
        val stats = modes[mode] ?: HanziPracticeStats()
        val gap = if (!retry && lastExposure > 0 && lastMode == mode) HanziRetentionGap.at(now - lastExposure) else null
        val retention = if (gap == null) stats.retention else stats.retention +
            (gap to stats.retention.getOrDefault(gap, RecallCount()).add(passed))
        val updated = stats.copy(recall = stats.recall.add(passed), retention = retention,
            lapses = stats.lapses + if (lapse) 1 else 0, millis = stats.millis + duration,
            advanced = stats.advanced + if (advanced) 1 else 0)
        return next.copy(modes = modes + (mode to updated))
    }

    fun encode(): JSONObject = JSONObject().put("at", lastExposure).put("mode", lastMode?.name).apply {
        if (recentContexts.isNotEmpty()) put("contexts", JSONArray(recentContexts.takeLast(5)))
        if (evidence != HanziWritingEvidence()) put("evidence", evidence.encode())
        if (independent) put("independent", true)
        if (recallBeforeModel) put("recallBeforeModel", true)
        if (afterWriting.isNotEmpty()) put("afterWriting", JSONObject().apply {
            for ((day, result) in afterWriting) put(day.toString(), result.answers.encodeCount().put(result.withHint))
        })
        for ((mode, stats) in modes) put(mode.name, JSONObject().put("checks", stats.recall.checks)
            .put("correct", stats.recall.correct).put("hints", stats.hints).put("lapses", stats.lapses)
            .put("millis", stats.millis).put("advanced", stats.advanced).apply {
                for ((gap, count) in stats.retention) put(gap.name, JSONArray().put(count.checks).put(count.correct))
            })
    }

    companion object {
        fun decode(value: JSONObject?) = if (value == null) HanziPracticeHistory() else HanziPracticeHistory(
            value.optLong("at"), HanziPracticeMode.entries.firstOrNull { it.name == value.optString("mode") },
            HanziPracticeMode.entries.mapNotNull { mode ->
                val stats = value.optJSONObject(mode.name) ?: return@mapNotNull null
                val counts = HanziRetentionGap.entries.mapNotNull { gap ->
                    stats.optJSONArray(gap.name)?.let { gap to RecallCount(it.optInt(0), it.optInt(1)) }
                }.toMap()
                mode to HanziPracticeStats(RecallCount(stats.optInt("checks"), stats.optInt("correct")), counts,
                    stats.optInt("hints"), stats.optInt("lapses"), stats.optLong("millis"), stats.optInt("advanced"))
            }.toMap(),
            evidence = HanziWritingEvidence.decode(value.optJSONObject("evidence")),
            recentContexts = value.optJSONArray("contexts")?.let { rows ->
                (0 until minOf(5, rows.length())).mapNotNull { i ->
                    rows.optString(i).takeIf { id -> id.length == 16 && id.all { it in '0'..'9' || it in 'a'..'f' } }
                }.distinct()
            }.orEmpty(),
            independent = value.optBoolean("independent") && value.optLong("at") > 0,
            recallBeforeModel = value.optBoolean("recallBeforeModel") && value.optLong("at") > 0,
            afterWriting = HanziLearning.checkpoints.mapNotNull { day ->
                value.optJSONObject("afterWriting")?.optJSONArray(day.toString())?.let { row ->
                    val answers = row.readCount()
                    day to WritingCheckpoint(answers, row.optInt(2).coerceIn(0, answers.checks - answers.correct))
                }
            }.toMap(),
        )
    }
}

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

internal data class HanziPracticeHistory(
    val lastExposure: Long = 0,
    val lastMode: HanziPracticeMode? = null,
    val modes: Map<HanziPracticeMode, HanziPracticeStats> = emptyMap(),
) {
    fun expose(now: Long, mode: HanziPracticeMode?) = copy(lastExposure = now, lastMode = mode)

    fun hint(now: Long, mode: HanziPracticeMode): HanziPracticeHistory {
        val stats = modes[mode] ?: HanziPracticeStats()
        // The first request after a long break is evidence of failed unaided recall.
        // Subsequent hints on this attempt do not add more retention checks.
        val gap = if (lastExposure > 0 && lastMode == mode) HanziRetentionGap.at(now - lastExposure) else null
        val retention = if (gap == null) stats.retention else stats.retention +
            (gap to stats.retention.getOrDefault(gap, RecallCount()).add(false))
        return expose(now, mode).copy(modes = modes + (mode to stats.copy(hints = stats.hints + 1, retention = retention)))
    }

    fun check(now: Long, mode: HanziPracticeMode, passed: Boolean, duration: Long, lapse: Boolean,
        advanced: Boolean): HanziPracticeHistory {
        val stats = modes[mode] ?: HanziPracticeStats()
        val gap = if (lastExposure > 0 && lastMode == mode) HanziRetentionGap.at(now - lastExposure) else null
        val retention = if (gap == null) stats.retention else stats.retention +
            (gap to stats.retention.getOrDefault(gap, RecallCount()).add(passed))
        val updated = stats.copy(recall = stats.recall.add(passed), retention = retention,
            lapses = stats.lapses + if (lapse) 1 else 0, millis = stats.millis + duration,
            advanced = stats.advanced + if (advanced) 1 else 0)
        return expose(now, mode).copy(modes = modes + (mode to updated))
    }

    fun encode(): JSONObject = JSONObject().put("at", lastExposure).put("mode", lastMode?.name).apply {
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
        )
    }
}

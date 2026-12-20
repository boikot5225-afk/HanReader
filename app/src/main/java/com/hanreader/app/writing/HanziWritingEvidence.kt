package com.hanreader.app.writing

import org.json.JSONObject

/**
 * Measurements introduced in 0.53. A drawn shape is observable even after looking
 * at a model. Recall needs an unseen prompt. Inconclusive ink measures neither.
 * Source phrases are never stored here.
 */
internal data class HanziWritingEvidence(
    val form: RecallCount = RecallCount(),
    val previewedAt: Long = 0,
    val afterPreview: Int = 0,
    val assisted: Int = 0,
    val uncertain: Int = 0,
    val dictation: RecallCount = RecallCount(),
    val transfer: Map<Int, RecallCount> = emptyMap(),
) {
    fun recentPreview(now: Long): Boolean =
        previewedAt > 0 && now - previewedAt in 0L until PREVIEW_GUARD_MS

    fun transfer(day: Int?, passed: Boolean): HanziWritingEvidence =
        if (day != 1 && day != 7) this else copy(transfer = transfer +
            (day to transfer.getOrDefault(day, RecallCount()).add(passed)))

    fun encode() = JSONObject().put("form", form.encodeCount()).put("seen", previewedAt)
        .put("preview", afterPreview).put("help", assisted).put("unclear", uncertain)
        .put("dictation", dictation.encodeCount()).apply {
            for ((day, result) in transfer) put("new$day", result.encodeCount())
        }

    companion object {
        // Protect a quick return to the queue, including after closing the profile.
        const val PREVIEW_GUARD_MS = 5 * 60_000L
        fun decode(data: JSONObject?): HanziWritingEvidence {
            if (data == null) return HanziWritingEvidence()
            return HanziWritingEvidence(
                data.optJSONArray("form").readCount(),
                data.optLong("seen").coerceAtLeast(0),
                data.optInt("preview").coerceAtLeast(0),
                data.optInt("help").coerceAtLeast(0),
                data.optInt("unclear").coerceAtLeast(0),
                data.optJSONArray("dictation").readCount(),
                listOf(1, 7).mapNotNull { day ->
                    data.optJSONArray("new$day")?.let { day to it.readCount() }
                }.toMap(),
            )
        }
    }
}

internal fun HanziPracticeHistory.preview(now: Long): HanziPracticeHistory =
    expose(now, null).copy(evidence = evidence.copy(previewedAt = now))

/** Record the first measurable drawing per sign and per task, including strict-order failures. */
internal fun HanziProfile.observeDrawing(
    skill: HanziSkill, correctForm: Boolean?, orderCorrect: Boolean?, preview: Boolean,
    assisted: Boolean, uncertain: Boolean, transferDay: Int?, previouslyHinted: Boolean,
): HanziProfile {
    if (skill == HanziSkill.Structure) return this
    val counts = practice.evidence
    if (uncertain) return copy(practice = practice.copy(evidence = counts.copy(uncertain = counts.uncertain + 1)))
    val blind = !preview && !assisted
    val measured = counts.copy(
        form = correctForm?.let { counts.form.add(it) } ?: counts.form,
        afterPreview = counts.afterPreview + if (preview) 1 else 0,
        assisted = counts.assisted + if (assisted && !preview && !previouslyHinted) 1 else 0,
        dictation = if (blind && skill == HanziSkill.Dictation) counts.dictation.add(correctForm == true)
            else counts.dictation,
    ).let { if (blind) it.transfer(transferDay, correctForm == true) else it }
    return copy(practice = practice.copy(evidence = measured),
        technique = if (orderCorrect != null && correctForm == true) technique.add(orderCorrect) else technique)
}

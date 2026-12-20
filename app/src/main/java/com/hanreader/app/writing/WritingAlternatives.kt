package com.hanreader.app.writing

/** Compare whole answers only. A missing component is not a separate character here. */
internal fun writingAlternatives(
    task: HanziDrill,
    sign: String,
    script: WritingScript,
    graph: HanziComponents,
    familiar: Set<String>,
    drawing: List<List<StrokePoint>>? = null,
): List<String> {
    val skill = task.type.skill
    if (skill != HanziSkill.Memory && !(script == WritingScript.CHINESE && skill == HanziSkill.Dictation)) {
        return emptyList()
    }
    // Start with the pair that caused the last error, then include its other confusables.
    val curated = if (script == WritingScript.CHINESE) {
        task.contrast?.signs.orEmpty() + script.contrasts.filter { sign in it.signs }.flatMap { it.signs }
    } else {
        (task.contrast ?: script.contrasts.firstOrNull { sign in it.signs })?.signs.orEmpty()
    }
    val standard = (curated + graph.similarCandidates(sign, familiar)).filterNot { it == sign }.distinct().take(14)
    if (script != WritingScript.CHINESE || sign !in familyExamples) return standard
    // Lesson partners may be outside the graphic search's ±1 stroke window (e.g. 妈 and 蚂).
    // A shared phonetic only proposes a comparison, never a mark. Once the ink is available,
    // make room for ordinary graphic neighbours by dropping impossible stroke counts first.
    val part = graph[sign]?.roles?.phonetic ?: return standard
    val partners = graph.phoneticFamily(part, familiar).map { it.sign }
        .filter { it != sign && it in familyExamples }.take(7)
    val ranked = (curated + partners + standard).filterNot { it == sign }.distinct()
    if (drawing == null || ranked.size <= 14) return ranked.take(14)
    val possible = WholeHanziMatcher.possibleStrokeCounts(drawing)
    return ranked.filter { candidate ->
        val count = graph[candidate]?.strokeComponents?.size ?: 0
        count == 0 || count in possible
    }.take(14)
}

internal fun writingConfusion(
    target: HanziCharacterData,
    drawing: List<List<StrokePoint>>,
    attempt: HandwritingCheck,
    alternatives: List<HanziCharacterData>,
    script: WritingScript,
): String? {
    // Larger alternatives cannot pass and would run the expensive missing-stroke search
    // for every character in a sentence. Raw stroke count is an upper bound after tap filtering.
    val possible = alternatives.filter { it.medians.size <= drawing.size }
    val other = WholeHanziMatcher.closerAlternative(drawing, attempt, possible) ?: return null
    if (script == WritingScript.CHINESE && attempt.passed &&
        (target.character == "天" && other == "夫" || target.character == "夫" && other == "天")) {
        // Do not turn a valid attempt into a mistake just because its proportions are closer
        // to another font model. A small overshoot at the top bar is inconclusive.
        if (topBarEvidence(drawing) != other) return null
    }
    return other
}

/** Order- and scale-independent check for a sweep rising above the upper horizontal in 夫. */
private fun topBarEvidence(strokes: List<List<StrokePoint>>): String? {
    if (strokes.size != 4 || strokes.any { it.size < 2 }) return null
    val bars = strokes.filter { stroke ->
        stroke.maxOf { it.x } - stroke.minOf { it.x } > 2.5f * (stroke.maxOf { it.y } - stroke.minOf { it.y })
    }
    if (bars.size != 2) return null
    val upper = bars.minBy { it.minOf { p -> p.y } }
    val tip = strokes.filterNot { it in bars }.minOf { line -> line.minOf { it.y } }
    val height = strokes.maxOf { line -> line.maxOf { it.y } } - strokes.minOf { line -> line.minOf { it.y } }
    if (height <= 0f) return null
    return when {
        upper.minOf { it.y } - tip > .08f * height -> "夫"
        upper.maxOf { it.y } - tip < .03f * height -> "天"
        else -> null
    }
}

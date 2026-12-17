package com.hanreader.app.reader

/**
 * Decide only whether to hide an available translation. This never grades a card or changes
 * pronunciation. The caller resolves the sense and any explicit actions before consulting history.
 *
 * [history] is frozen before the first occurrence counted by the one-based [ordinal].
 * Use a zero-count row for a new word and null when history is unavailable. For this policy
 * lookups count distinct positions where help was requested, not the number of taps.
 */
internal fun adaptiveHide(
    history: WordFamiliarity?,
    ordinal: Int,
    needsHelp: Boolean,
    mastered: Boolean
): Boolean {
    if (needsHelp) return false
    if (mastered) return true
    if (history == null || ordinal < 1 || history.level == FamiliarityLevel.LOOKED_UP) return false

    // Before familiarity, invite recall every fourth time. After it, restore the gloss
    // every fourth time for feedback. Neither outcome implies mastery.
    val fourth = (history.encounters + ordinal) % 4L == 0L
    return if (history.level == FamiliarityLevel.FAMILIAR) !fourth else fourth
}

package com.hanreader.app.reader

import com.hanreader.app.WordCard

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
    mastered: Boolean,
    resumeTrials: Boolean = false
): Boolean {
    if (needsHelp) return false
    if (mastered) return true
    if (history == null || ordinal < 1) return false
    if (history.level == FamiliarityLevel.LOOKED_UP && !resumeTrials) return false

    // Before familiarity, invite recall every fourth time. After it, restore the gloss
    // every fourth time for feedback. Neither outcome implies mastery.
    val fourth = (history.encounters + ordinal) % 4L == 0L
    return if (history.level == FamiliarityLevel.FAMILIAR) !fourth else fourth
}

internal data class AdaptiveDecision(val hide: Boolean, val hideReading: Boolean, val extra: String? = null,
    val failedReading: Boolean = false)
internal data class Exposure(val familiarity: WordFamiliarity?, val ordinal: Int,
    val resumeTrials: Boolean = false, val previouslySeen: Boolean = false)

internal fun decideAdaptive(token: RToken, gloss: String?, cards: List<WordCard>, signals: AdaptiveCardSignals,
    exposure: Exposure?, pinned: Boolean, needsHelp: Boolean, known: Boolean, marked: Boolean,
    knownReading: Boolean, automatic: String? = null, scoped: Boolean = false, markedHere: Boolean = false,
    pronunciationCard: WordCard? = cards.singleOrNull()): AdaptiveDecision {
    // A positional gloss is normally pinned. Only an independently verified card can
    // relax this for an automatic translation of exactly this word. Compare the raw
    // text, since the optional AI indicator is presentation, not part of the sense.
    val masteredCorrection = automatic?.takeIf {
        signals.meaning == true && token.phraseLemma == null && (gloss == it || gloss == "$it ·") &&
            it.none { c -> c in ",;/·；，" } &&
            cards.singleOrNull()?.let { card ->
                compatibleReading(token, card)
            } == true
    }
    val current = masteredCorrection ?: gloss
    // A local sense may get a recall trial only after three *registered* matching
    // positions. A new gloss or a different reading cannot inherit form-level mastery.
    val localEvidence = scoped && current != null && exactLocalSense(token, current) &&
        (markedHere || cards.isEmpty() && (exposure?.familiarity?.encounters ?: 0L) >= 3)
    val uncertain = current != null && !localEvidence && protectAdaptiveSense(token, cards, current)
    val explicit = markedHere || (marked && !scoped)
    val help = (pinned && masteredCorrection == null) || needsHelp || uncertain || (!explicit && signals.meaning == false)
    val mastered = explicit || (known && !scoped && cards.isEmpty()) || signals.meaning == true
    // Do not replay a recall trial on an old position. Its original ordinal is not
    // stored, and assigning the current grand total to every old position hides entire pages.
    // Saving a card cannot count as a successful review. When there is a card, its
    // actual answers (or an explicit mark) take precedence over passive encounters.
    val history = exposure?.takeUnless { it.previouslySeen || cards.isNotEmpty() }?.familiarity
    val hide = adaptiveHide(history, exposure?.ordinal ?: 1, help, mastered,
        resumeTrials = exposure?.resumeTrials == true)
    // Meaning, level marks and recognition intervals give no evidence of pronunciation.
    // Never use a Japanese dictionary key as if it were the reading of the printed form.
    val reading = when (pronunciationCard?.language) {
        "ja-JP" -> token.jaReading
        "zh-CN" -> token.pinyin
        else -> null
    }
    val sameReading = !reading.isNullOrBlank() && pronunciationCard?.reading == reading
    val hideReading = !needsHelp && (knownReading || sameReading && signals.pronunciation == true)
    return AdaptiveDecision(hide, hideReading, failedReading = sameReading && signals.pronunciation == false)
}

/** Final guard for adaptive “unknown only”. Explicit marks apply even while cached
 * decisions are being refreshed. A dictionary lookup cannot bypass “I know”. */
internal fun hideAdaptiveReading(decision: AdaptiveDecision?, marked: Boolean, unknown: Boolean,
    restoreFailedReading: Boolean): Boolean = when {
    unknown -> false
    marked -> !(restoreFailedReading && decision?.failedReading == true)
    else -> decision?.hideReading == true
}

/** Apply after all dictionary, card, manual and AI overlays, including positional ones.
 * A multiword gloss belongs to the expression, not to its first word. */
internal class UnknownGlossFilter(
    private val unknown: Set<String>,
    private val known: Set<String>,
    private val names: Set<String>
) {
    // Classic "unknown only" follows the vocabulary. Adaptive reading uses its own
    // pronunciation decision instead of passing through this meaning filter.
    fun hidePinyin(word: String, directlyKnown: Boolean, adaptiveHideReading: Boolean?): Boolean =
        excludes(word, null, directlyKnown) || adaptiveHideReading == true

    fun excludes(word: String, expression: String?, directlyKnown: Boolean): Boolean {
        if (expression != null) return expression in names || expression in known || directlyKnown
        return directlyKnown || word !in unknown || word in names || word in known
    }
}

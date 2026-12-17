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
    val needsMeaning: Boolean = false, val needsPronunciation: Boolean = false)
internal data class Exposure(val familiarity: WordFamiliarity?, val ordinal: Int,
    val resumeTrials: Boolean = false, val previouslySeen: Boolean = false)

internal fun decideAdaptive(token: RToken, gloss: String?, cards: List<WordCard>, signals: AdaptiveCardSignals,
    exposure: Exposure?, pinned: Boolean, needsHelp: Boolean, known: Boolean, marked: Boolean,
    knownReading: Boolean, automatic: String? = null, scoped: Boolean = false,
    markedHere: Boolean = false): AdaptiveDecision {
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
    val history = exposure?.takeUnless { it.previouslySeen }?.familiarity
    val hide = adaptiveHide(history, exposure?.ordinal ?: 1, help, mastered,
        resumeTrials = exposure?.resumeTrials == true)
    // A card for a different pronunciation must never suppress the reading of this token.
    val reading = token.jaReading ?: token.pinyin
    val sameReading = cards.singleOrNull()?.reading?.let { it.isNotBlank() && it == reading } == true
    val hideReading = when {
        signals.pronunciation == false -> false
        signals.pronunciation == true && sameReading -> true
        else -> knownReading && cards.isEmpty() && !needsHelp
    }
    // Only a failed attempt on one matching card can restore a saved word's hint.
    // Ambiguous card sets also return false signals and must not count as a failure.
    val matching = !known && !knownReading && !explicit && cards.singleOrNull()?.let {
        compatibleReading(token, it)
    } == true
    return AdaptiveDecision(hide, hideReading,
        needsMeaning = matching && signals.meaning == false,
        needsPronunciation = matching && sameReading && signals.pronunciation == false)
}

/** Apply after all dictionary, card, manual and AI overlays, including positional ones.
 * A multiword gloss belongs to the expression, not to its first word. */
internal class UnknownGlossFilter(
    private val unknown: Set<String>,
    private val known: Set<String>,
    private val names: Set<String>
) {
    // Pinyin belongs to the printed word even if a gloss spans several words.
    // A pronunciation trial can hide more hints, never restore one on a known word.
    fun hidePinyin(word: String, directlyKnown: Boolean, adaptiveHideReading: Boolean?,
        needsPronunciation: Boolean = false): Boolean =
        excludes(word, null, directlyKnown, needsPronunciation) || adaptiveHideReading == true

    fun excludes(word: String, expression: String?, directlyKnown: Boolean, needsMeaning: Boolean = false): Boolean {
        if (expression != null) return expression in names || expression in known || directlyKnown
        return directlyKnown || (!needsMeaning && word !in unknown) || word in names || word in known
    }
}

package com.hanreader.app.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveHintsTest {
    private val fresh = WordFamiliarity("犹豫", 0, 0, 0, 0)
    private val familiar = fresh.copy(encounters = 12, unassisted = 3, unassistedDays = 2)

    private fun hidden(history: WordFamiliarity?) = (1..8).filter { adaptiveHide(history, it, false, false) }

    @Test fun recallTrialsCrossChapterBoundaries() {
        assertEquals(listOf(4, 8), hidden(fresh))
        assertEquals(listOf(1, 5), hidden(fresh.copy(encounters = 3)))
        assertEquals(listOf(3, 7), hidden(fresh.copy(encounters = 101)))
    }

    @Test fun extraTrialsRequireThreeUnaidedPositionsAndTwoDays() {
        assertEquals(listOf(4, 8), hidden(familiar.copy(unassistedDays = 1)))
        assertEquals(listOf(4, 8), hidden(familiar.copy(unassisted = 2)))
        assertEquals(listOf(1, 2, 3, 5, 6, 7), hidden(familiar))
    }

    @Test fun frequentLookupsRestoreHelpEvenOnFamiliarWords() {
        assertTrue(hidden(familiar.copy(lookups = 6)).isEmpty())
        assertEquals(hidden(familiar), hidden(familiar.copy(lookups = 5)))
        assertTrue(hidden(fresh.copy(encounters = 3, lookups = 2)).isEmpty())
        assertEquals(listOf(2, 6), hidden(fresh.copy(encounters = 2, lookups = 1)))
    }

    @Test fun explicitHelpOverridesMasteryAndCanBeConsumedOnTheNextOccurrence() {
        assertFalse(adaptiveHide(familiar, 1, needsHelp = true, mastered = true))
        assertFalse(adaptiveHide(familiar, 1, needsHelp = true, mastered = false))
        assertTrue(adaptiveHide(familiar, 2, needsHelp = false, mastered = false))
        assertTrue(adaptiveHide(fresh, 1, needsHelp = false, mastered = true))
    }

    @Test fun unavailableHistoryCannotImplyLearning() {
        assertTrue(hidden(null).isEmpty())
        assertFalse(adaptiveHide(familiar, 0, false, false))
        assertTrue(adaptiveHide(null, 1, needsHelp = false, mastered = true))
    }

    @Test fun recoveryAllowsOnlyOccasionalTrialsRegardlessOfPreviousFamiliarity() {
        val often = familiar.copy(lookups = 8)
        assertEquals(listOf(4, 8), (1..8).filter {
            adaptiveHide(often, it, needsHelp = false, mastered = false, resumeTrials = true)
        })
        assertFalse(adaptiveHide(often, 4, needsHelp = true, mastered = false, resumeTrials = true))
    }

    @Test fun trialOfALocalMeaningNeedsRegisteredEvidenceAndAgreement() {
        val fee = RToken("charge", "charge/noun", com.hanreader.app.zh.TokenKind.HAN, 0, 6, true,
            contextMeaning = "плата")
        fun hidden(count: Long, ordinal: Int = 1, scoped: Boolean = true, gloss: String = "плата",
                   pinned: Boolean = false, previous: Boolean = false, help: Boolean = false) =
            decideAdaptive(fee, gloss, emptyList(), AdaptiveCardSignals(), Exposure(
                WordFamiliarity("charge/noun#плата", count, 0, 0, 0), ordinal, previouslySeen = previous),
                pinned = pinned, needsHelp = help, known = true, marked = true, knownReading = false,
                scoped = scoped).hide
        assertFalse(hidden(0))
        assertFalse(hidden(2, ordinal = 2))
        assertTrue(hidden(3))
        assertFalse(hidden(4))
        assertFalse(hidden(3, previous = true))
        assertFalse(hidden(3, scoped = false))
        assertFalse(hidden(3, gloss = "обвинение"))
        assertFalse(hidden(3, gloss = "плата; обвинение"))
        assertFalse(hidden(3, pinned = true))
        assertFalse(hidden(3, help = true))
    }
}

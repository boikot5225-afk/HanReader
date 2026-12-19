package com.hanreader.app.reader

import com.hanreader.app.CardAnswer
import com.hanreader.app.CardHistory
import com.hanreader.app.WordCard
import com.hanreader.app.WordPracticeSkill
import com.hanreader.app.en.EnEngineTest
import com.hanreader.app.zh.TokenKind
import org.junit.Assert.*
import org.junit.Test

/** Stable synthetic locations. No page requests evidence from outside the supplied snapshot. */
class AdaptivePageTest {
    private val engine = EnEngineTest.engine
    private val source = EncounterSource("book:42", "Test", 42)
    private val text = "motionless motionless motionless"
    private val tokens = (0..2).map { n ->
        RToken("motionless", "motionless/adj", TokenKind.HAN, n * 11, n * 11 + 10, true)
    }
    private val chapter = ChapterContent(0, "Test", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
    private val spans = listOf(WikiVisibleSpan(0, 0, text.length))
    private val batch = WordHistory.batch(source, chapter, spans, engine, adaptive = true)
    private val unit = adaptiveKey(tokens.first(), engine)
    private val shown = mapOf("motionless" to "неподвижный")
    private val requests = ReadingRequests()

    private fun page(
        visible: List<WikiVisibleSpan> = spans,
        glosses: Map<String, String>? = shown,
        manual: Map<String, String> = emptyMap(),
        seen: Set<Int> = emptySet(),
        known: Set<String> = setOf(unit),
        cards: List<WordCard> = emptyList(),
        activeChapter: ChapterContent = chapter,
        hints: Map<String, String> = emptyMap(),
        marks: Set<String> = setOf(unit)
    ): AdaptivePage {
        val exposures = batch.words.associate { word ->
            word.id to Exposure(WordFamiliarity(unit, 3, 0, 0, 0), 1, previouslySeen = word.start in seen)
        }
        val blocks = batch.fragments.associate { it.id to it.block }
        return adaptivePageForWords(source, activeChapter, engine, batch.words, blocks,
            adaptiveScopes(activeChapter, batch.words, blocks, engine), exposures, ReaderGlosses(glosses),
            cards.groupBy { it.word }, known, marks, setOf(unit), hints, requests, true, emptySet(),
            manual, visible)
    }

    @Test fun savingACardKeepsItsMeaningEvenAtTheFourthEncounter() {
        val saved = WordCard(language = "en-US", word = "motionless", translation = "неподвижный",
            reading = "", example = "", exampleTranslation = "")
        for (interval in listOf(0, 60)) {
            val result = page(glosses = emptyMap(), cards = listOf(saved.copy(intervalDays = interval)),
                marks = emptySet()).at(0, tokens.first())!!
            assertFalse(result.hide)
            assertEquals("неподвижный", result.extra)
        }
    }

    @Test fun explicitUnknownSurvivesClassicFadingAndInflection() {
        val old = fadingGlosses(chapter, shown, 1)
        assertEquals(setOf(0), old[0])
        val keep = fadingGlosses(chapter, shown, 1, explicitlyUnknown = setOf("motionless"))
        assertEquals(setOf(0, 1, 2), keep[0])
        val forms = tokens.map { it.copy(text = "walked", pinyin = "walk/verb") }
        val active = chapter.copy(blocks = listOf(ReaderBlock.Text(text, false, forms)))
        assertEquals(setOf(0, 1, 2), fadingGlosses(active, mapOf("walked" to "шёл"), 1,
            explicitlyUnknown = setOf("walk"))[0])
    }

    @Test fun lookupImmediatelyRestoresTheTappedAndNextHintOnly() {
        val first = ReadingPlace(0, 0, 0)
        val next = first.copy(start = 11)
        assertTrue(page().at(0, tokens[0])!!.hide)
        requests.request(unit, first)
        val help = page()
        assertFalse(help.at(0, tokens[0])!!.hide)
        assertFalse(help.at(0, tokens[1])!!.hide)
        assertTrue(help.at(0, tokens[2])!!.hide)
        assertEquals(mapOf(unit to next), help.grants)
        assertTrue(requests.wants(unit, next))
        requests.grant(unit, next)
        assertFalse(requests.hasPending())
        assertFalse(page().at(0, tokens[1])!!.hide)
        assertTrue(page().at(0, tokens[2])!!.hide)
    }

    @Test fun markingOneSenseClearsOnlyItsHelpAndAllowsANewRequest() {
        val labeled = tokens.mapIndexed { i, token -> token.copy(contextMeaning =
            if (i == 1) "без движения" else "неподвижный") }
        val selected = adaptiveKey(labeled.first(), engine)
        val other = adaptiveKey(labeled[1], engine)
        val active = chapter.copy(blocks = listOf(ReaderBlock.Text(text, false, labeled)))
        val meanings = labeled.associate { it.glossKey to it.contextMeaning!! }
        fun result(manual: Map<String, String> = emptyMap()) =
            page(glosses = meanings, activeChapter = active, seen = setOf(0, 11), manual = manual)
                .let { page -> labeled.map { page.at(0, it)!!.hide } }
        val first = ReadingPlace(0, 0, 0)
        val last = first.copy(start = 22)
        requests.request(selected, first)
        requests.grant(selected, last)
        requests.request(selected, first)
        requests.request(other, first.copy(start = 11))
        requests.markKnown(selected, true)
        assertFalse(requests.wants(selected, last))
        assertTrue(requests.wants(other, last))
        assertFalse(requests.restored(selected, first))
        assertFalse(requests.restored(selected, last))
        assertEquals(listOf(true, false, true), result())
        assertEquals(listOf(false, false, false), result(shown))
        requests.request(selected, first)
        assertEquals(listOf(false, false, false), result())
        requests.markKnown(selected, false)
        assertEquals(listOf(false, false, false), result())
        requests.markKnown(selected, null)
        assertNull(requests.markFor(selected))
        assertFalse(result().first())
    }

    @Test fun delayedOrClippedHintsAndOldPositionsDoNotSpendARequest() {
        val start = ReadingPlace(0, 0, 0)
        requests.request(unit, start)
        assertTrue(page(visible = listOf(WikiVisibleSpan(0, 0, 20))).grants.isEmpty())
        assertTrue(page(glosses = null).grants.isEmpty())
        assertEquals(start.copy(start = 22), page(seen = setOf(11)).grants[unit])
        assertTrue(requests.hasPending())
        // A stale timer may refer to an earlier page after a new lookup.
        requests.request(unit, start.copy(start = 22))
        requests.grant(unit, start.copy(start = 11))
        assertTrue(requests.hasPending())
    }

    @Test fun bookAndGlobalOverridesCannotBeHiddenByAHistoryTrial() {
        for (key in listOf(ContextMeanings.inBook(42, "motionless/adj"), "motionless")) {
            val manual = mapOf(key to "как вкопанный")
            val page = page(glosses = mapOf("motionless" to "как вкопанный"), manual = manual)
            assertTrue(key, tokens.none { page.at(0, it)!!.hide })
        }
    }

    @Test fun recoveryRequiresFourRegisteredLocationsOfOneMeaningAndRestartsOnLookup() {
        val difficult = Exposure(WordFamiliarity("fee", 18, 15, 0, 0), 1)
        val tracked = (1..5).associate { "p$it" to difficult }
        requests.watch(tracked)
        requests.watch(tracked)
        requests.watch(mapOf("other" to difficult.copy(familiarity = difficult.familiarity!!.copy(lemma = "row"))))
        val recent = requests.recentFor(setOf("fee", "row"))
        val rows = tracked.keys.map { AdaptiveEncounter(it, 0, null) }
        assertTrue(resumedTrials(recent, rows.take(3) + rows.take(2)).isEmpty())
        assertTrue(resumedTrials(recent, rows.take(3) + AdaptiveEncounter("other", 0, null)).isEmpty())
        assertTrue(resumedTrials(recent, rows.take(3) + rows.last().copy(lookups = 2)).isEmpty())
        assertEquals(setOf("fee"), resumedTrials(recent, rows.drop(1) + rows.first().copy(lookups = 1)))
        requests.request("fee", ReadingPlace(0, 0, 2))
        assertEquals(mapOf("other" to "row"), requests.recentFor(setOf("fee", "row")))
    }

    @Test fun aStudyHintForAnotherMeaningCannotReplaceTheSelectedSenseOrManualGloss() {
        val active = chapter.copy(blocks = listOf(ReaderBlock.Text(text, false,
            tokens.map { it.copy(contextMeaning = "недвижимый") })))
        fun atFirst(glosses: Map<String, String>, manual: Map<String, String> = emptyMap()) =
            page(glosses = glosses, activeChapter = active, hints = shown, manual = manual).at(0, tokens[0])!!
        assertEquals("недвижимый", atFirst(shown).extra)
        assertNull(atFirst(shown, manual = shown).extra)
        assertNull(atFirst(shown + ("@0:0" to "как вкопанный")).extra)
    }

    @Test fun explicitUnknownBringsBackAMasteredMeaningWithoutEditingItsCard() {
        val good = CardAnswer(1L, WordPracticeSkill.Meaning.name, true)
        val card = WordCard(language = "en-US", word = "motionless", translation = "неподвижный", reading = "",
            example = "", exampleTranslation = "", intervalDays = 60,
            practiceResults = CardHistory.add(CardHistory.add("", good), good.copy(time = 172_800_001L)))
        assertTrue(page(cards = listOf(card)).at(0, tokens.first())!!.hide)
        val hidden = page(glosses = emptyMap(), cards = listOf(card)).at(0, tokens.first())!!
        assertTrue(hidden.hide)
        assertEquals("неподвижный", hidden.extra)
        val restored = page(known = KnownWords(emptySet(), setOf("motionless")), cards = listOf(card))
        assertFalse(restored.at(0, tokens.first())!!.hide)
        assertEquals(60, card.intervalDays)
        assertEquals(2, CardHistory.read(card.practiceResults).size)
    }
}

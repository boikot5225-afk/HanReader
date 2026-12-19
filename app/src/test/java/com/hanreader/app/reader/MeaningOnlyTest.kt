package com.hanreader.app.reader

import com.hanreader.app.Appearance
import com.hanreader.app.GlossMode
import com.hanreader.app.ReadingProfile
import com.hanreader.app.WordCard
import com.hanreader.app.lang.Languages
import com.hanreader.app.zh.TokenKind
import org.junit.Assert.*
import org.junit.Test

class MeaningOnlyTest {
    private val zh = RToken("说", "shuō", TokenKind.HAN, 0, 1, true, display = "說")
    private val ja = RToken("食べた", "食べる", TokenKind.HAN, 0, 3, true,
        ruby = listOf(Ruby(0, 1, "た")), jaReading = "たべた")

    @Test fun aKnownMeaningHidesTheTranslationButKeepsThePrintedReading() {
        for ((token, key) in listOf(zh to "说", ja to "食べる")) {
            val marked = setOf(key)
            val known = KnownWords(marked, emptySet())
            val glosses = ReaderGlosses(mapOf(token.text to "подсказка"))
            assertTrue(glosses.hideTranslation(0, token, KnownMatcher(known, null), known, marked,
                emptySet(), emptyMap(), token.jaReading != null,
                UnknownGlossFilter(setOf(token.text), known, emptySet()), null, true))
            assertTrue(token.canKeepReading(key))
            assertTrue(token.meaningMarked(marked))
            assertFalse(token.meaningMarked(emptySet()))
            val block = ReaderBlock.Text(token.text, false, listOf(token))
            val chapter = ChapterContent(0, "", listOf(block), 0, token.text.length)
            assertEquals(setOf(token.text), meaningReadingForms(chapter, marked))
            assertTrue(meaningReadingForms(chapter, setOf("別")).isEmpty())
        }
        assertFalse(zh.meaningMarked(setOf("shuō")))
        assertFalse(zh.canKeepReading("说话"))
        assertFalse(ja.copy(ruby = emptyList()).canKeepReading("食べる"))
    }

    @Test fun theExplanationDescribesTheActualChannelsAndTemporaryOverride() {
        val a = Appearance(profile = ReadingProfile.ADAPTIVE, pinyinMode = PinyinMode.UNKNOWN,
            gloss = GlossMode.UNKNOWN)
        val help = dictionaryHelp(a, false, "фуригана", true, MEANING_ONLY, false)
        assertTrue(help.contains("Адаптивный"))
        assertTrue(help.contains("перевод скрыт"))
        assertTrue(help.contains("Знаю смысл"))
        assertTrue(dictionaryHelp(a, false, "пиньинь", true, "manual", false).contains("чтение скрыто"))
        val revealed = dictionaryHelp(a.withTemporaryHelp(), true, "пиньинь", true, "manual", false)
        assertTrue(revealed.contains("Временная помощь"))
        assertTrue(revealed.contains("для всех слов"))
        assertFalse(dictionaryHelp(a, false, null, false, null, false).contains("чтение"))
    }

    @Test fun focusUsesTheSelectedOccurrenceAndDisplayedScriptInsteadOfTheFirstMatch() {
        val block = ReaderBlock.Text("说说。", false, listOf(zh, zh.copy(start = 1, end = 2),
            RToken("。", "", TokenKind.PUNCT, 2, 3, false)), shown = "說說。")
        assertEquals(FocusPhrase("說說。", 1..1, "shuō shuō。"),
            focusPhrase(block, block.text, 1..1, Languages.CHINESE))
        assertNull(focusPhrase(block, "…说。", 1..1, Languages.CHINESE))
        assertNull(focusPhrase(block, block.text, 0..5, Languages.CHINESE))
        val japanese = ReaderBlock.Text(ja.text, false, listOf(ja))
        assertEquals("たべた", focusPhrase(japanese, ja.text, 0..2, Languages.JAPANESE)?.reading)
    }

    @Test fun comparisonRequiresTwoDifferentMeaningsAndExamplesOfThisEntry() {
        val card = WordCard(language = Languages.ENGLISH.tag, word = "bank", reading = "",
            translation = "берег", example = "He stood on the bank.", exampleTranslation = "")
        fun candidate(other: WordCard, kind: DictionaryHint.Source = DictionaryHint.Source.CONTEXT) =
            contrastCard(listOf(other), "bank", Languages.ENGLISH, "The bank was closed.",
                DictionaryHint("банк", kind))
        assertEquals(card, candidate(card))
        assertNull(candidate(card, DictionaryHint.Source.ALTERNATIVES))
        assertNull(candidate(card.copy(example = "The bank was closed!")))
        assertNull(candidate(card.copy(translation = "Банк.")))
        assertNull(candidate(card.copy(example = "It went bankrupt.")))
        assertNull(candidate(card.copy(language = Languages.SPANISH.tag)))
        assertNull(candidate(card.copy(word = "banker")))
    }
}

package com.hanreader.app.ai

import com.hanreader.app.reader.ChapterBuilder
import com.hanreader.app.reader.ChapterContent
import com.hanreader.app.reader.ReaderBlock
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExplanationFocusTest {
    @Test fun identicalWordsHaveDistinctTargetsEvenInTheSameSentence() {
        val text = "I saw a saw."
        fun at(start: Int) = AiExplain.payload("en-US", "ANY", text, text, "saw",
            focusRange = start until start + 3)!!
        val first = at(2)
        val last = at(8)
        assertEquals(1, first.getInt("focus_occurrence"))
        assertEquals(2, last.getInt("focus_occurrence"))
        assertNotEquals(AiExplain.key("model", first), AiExplain.key("model", last))
        assertFalse(at(1).has("focus_occurrence"))
        assertFalse(at(Int.MAX_VALUE).has("focus_occurrence"))
    }

    @Test fun uniqueWordKeepsTheOriginalCacheKey() {
        val line = "Then he left."
        val old = AiExplain.payload("en-US", "ANY", line, line, "he")!!
        val now = AiExplain.payload("en-US", "ANY", line, line, "he", focusRange = 5..6)!!
        assertEquals(AiExplain.key("model", old), AiExplain.key("model", now))
    }

    @Test fun targetBelongsToTheParagraphRatherThanTheSentence() {
        val line = "La casa está aquí."
        val paragraph = "🏠 Una casa. $line"
        val start = paragraph.lastIndexOf("casa")
        val payload = AiExplain.payload("es-ES", "ANY", line, paragraph, "casa",
            focusRange = start until start + 4)!!
        assertEquals(2, payload.getInt("focus_occurrence"))
        assertEquals(line, payload.getString("text"))
        val huge = "家".repeat(6100)
        val clipped = AiExplain.payload("zh-CN", "ANY", "家家", huge, "家", focusRange = 7..7)!!
        assertFalse(clipped.has("paragraph"))
        assertFalse(clipped.has("focus_occurrence"))
    }

    @Test fun fragmentsOfWordsAndContractionsAreNotQuotes() {
        val line = "They don’t stop."
        fun part(s: String) = JSONObject().put("text", s).put("meaning", "пример")
        val json = JSONObject().put("translation", "Они не останавливаются.").put("parts",
            JSONArray().put(part("he")).put(part("don")).put(part("t")).put(part("don’t")))
        assertEquals(listOf("don’t"), AiExplain.parse(json.toString(), line).parts.map { it.text })
        assertNull(AiExplain.occurrence("he", "the", 1..2))
        assertNull(AiExplain.occurrence("there", "therefore", 0..2))
        assertEquals(1..4, AiExplain.occurrence("word", "‘word’", 1..4))
        assertNull(AiExplain.occurrence("哈哈", "哈哈哈", 1..1))
        assertEquals(5..8, AiExplain.occurrence("别费劲了", "别费劲了。别费劲了。", 6..7))
    }

    @Test fun conflictingBareQuotesCannotBothBeAppliedAtTheTap() {
        val part = AiExplainPart("saw", null, "существительное", "пила")
        val verb = part.copy(gloss = "видел")
        val phrase = part.copy(text = "a saw")
        val result = AiExplanation("Я видел пилу.", listOf(part, verb, phrase), null)
        assertNull(AiExplain.applicableRange(verb, result, "I saw a saw.", 8..10))
        assertEquals(6..10, AiExplain.applicableRange(phrase, result, "I saw a saw.", 8..10))
    }

    @Test fun indentedSentenceKeepsTheSelectedPhraseAndSurrogatePairs() {
        val focus = "important ".repeat(9).trim()
        val line = " ".repeat(80) + "前".repeat(90) + focus + "后".repeat(210)
        val start = line.indexOf(focus)
        assertTrue(focus in ChapterBuilder.sentence(line, start, start + focus.length))
        val emoji = "🏠".repeat(100) + "A" + "🏠".repeat(100)
        val result = ChapterBuilder.sentence(emoji, 200, 201)
        assertTrue("A" in result)
        assertEquals(result, String(result.toByteArray()))
    }

    @Test fun adjacentParagraphClippingDoesNotSplitSurrogatePairs() {
        val source = listOf("🏠" + "x".repeat(699), "text", "y".repeat(699) + "🏠")
        val chapter = ChapterContent(0, "title", source.map { ReaderBlock.Text(it, false, emptyList()) }, 0, 1406)
        assertEquals("x".repeat(699), AiContext.neighbour(chapter, 1, -1))
        assertEquals("y".repeat(699), AiContext.neighbour(chapter, 1, 1))
    }

    @Test fun twoIdenticalPhraseSelectionsKeepTheirOwnOccurrence() {
        val phrase = "the bank"
        val line = "I left the bank and stood on the bank of the river."
        val start = line.lastIndexOf(phrase)
        val p = AiExplain.payload("en-US", "ANY", phrase, line, phrase,
            focusRange = start until start + phrase.length)!!
        assertEquals(2, p.getInt("focus_occurrence"))
    }
}

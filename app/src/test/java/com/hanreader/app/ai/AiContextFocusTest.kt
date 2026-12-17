package com.hanreader.app.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiContextFocusTest {
    private fun fragment(text: String, word: String): AiFragment {
        val words = Regex("[a-zA-Z]+").findAll(text).toList()
        val terms = words.filter { it.value == word }.map {
            AiTerm("t_${it.range.first}", word, word, "основа", it.range.first, it.range.last + 1, text)
        }
        return AiFragment(1, 0, 0, "test", text, "", "", "ANY", "", terms,
            words.flatMap { listOf(it.range.first, it.range.last + 1) }.toSet(), language = "en-US")
    }

    private fun reply(f: AiFragment, quote: String): AiParsed {
        // The quote may be reliable even if the model miscounts UTF-16 offsets.
        val span = JSONObject().put("text", quote).put("start", 0).put("end", quote.length)
        val row = JSONObject().put("term_id", f.terms.single().id).put("span", span)
            .put("needs_correction", true).put("suggested_translation", "простор для движения")
            .put("confidence", "high")
        return AiContext.read(JSONObject().put("results", JSONArray().put(row)).toString(), f, "mock")
    }

    @Test fun groupedPayloadMarksEachOccurrenceInTheSameSentence() {
        val f = fragment("🙂 I can paint a can.", "can")
        val terms = AiContext.groupJson(listOf(f)).getJSONArray("paragraphs")
            .getJSONObject(0).getJSONArray("terms")
        assertEquals("🙂 I ⟦can⟧ paint a can.", terms.getJSONObject(0).getString("focus"))
        assertEquals("🙂 I can paint a ⟦can⟧.", terms.getJSONObject(1).getString("focus"))
        assertEquals(f.text.lastIndexOf("can"), terms.getJSONObject(1).getInt("start"))
    }

    @Test fun focusBoundsUseUtf16AndDoNotSplitSurrogatePairs() {
        val left = "a".repeat(43) + " "
        val right = " " + "b".repeat(43)
        fun focus(text: String) = fragment(text, "room").json().getJSONArray("terms")
            .getJSONObject(0).getString("focus")
        assertEquals("x${left}⟦room⟧${right}y", focus("xx${left}room${right}yy"))
        assertEquals("${left}⟦room⟧${right}", focus("🙂${left}room${right}🙂"))
    }

    @Test fun exactRepeatedPhraseIsAnchoredToRequestedOccurrence() {
        val text = "More elbow room, more elbow room!"
        val all = fragment(text, "elbow")
        val f = all.copy(terms = all.terms.takeLast(1))
        val row = reply(f, "elbow room").rows.single()
        assertEquals("accepted", row.state)
        assertEquals("elbow room", row.original)
        assertEquals(text.lastIndexOf("elbow room"), row.start)
        assertEquals(text.lastIndexOf("room") + 4, row.end)
    }

    private fun assertOnlyProposal(f: AiFragment, quote: String) {
        val parsed = reply(f, quote)
        val row = parsed.rows.single()
        val term = f.terms.single()
        assertEquals(quote, "proposed", row.state)
        assertEquals(quote, "low", row.confidence)
        assertEquals(term.start, row.start)
        assertEquals(term.end, row.end)
        assertEquals(term.original, row.original)
        assertTrue(parsed.bookTerms.isEmpty())
    }

    @Test fun wrongOccurrenceAndPartialWordCannotBeAppliedAutomatically() {
        val all = fragment("My elbow hurts. More elbow room!", "elbow")
        assertOnlyProposal(all.copy(terms = all.terms.take(1)), "elbow room")
        val f = all.copy(terms = all.terms.takeLast(1))
        assertOnlyProposal(f, "elbo")
        assertOnlyProposal(f, "ore elbow room")
        assertOnlyProposal(f, "elbow roo")
        assertOnlyProposal(f, "hurts. More elbow room")
    }
}

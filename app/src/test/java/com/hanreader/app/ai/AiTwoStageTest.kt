package com.hanreader.app.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Model replies are fixtures. Both passes use the same paragraph and target occurrence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiTwoStageTest {
    private fun fragment(language: String, text: String, target: String): AiFragment {
        val start = text.lastIndexOf(target)
        require(start >= 0)
        val term = AiTerm("t", target, target, "словарь", start, start + target.length, text)
        val boundaries = if (language == "zh-CN") (0..text.length).toSet()
            else Regex("""\p{L}+""").findAll(text).flatMap { sequenceOf(it.range.first, it.range.last + 1) }.toSet()
        return AiFragment(1, 0, 0, "test", text, "", "", "ANY", "", listOf(term), boundaries, language = language)
    }

    private fun answer(f: AiFragment, span: String?, gloss: String?, unit: String? = null,
                       confidence: String = "high", correct: Boolean? = true): AiParsed {
        val row = JSONObject().put("term_id", f.terms.single().id)
            .put("suggested_translation", gloss ?: JSONObject.NULL).put("confidence", confidence)
        if (correct != null) row.put("needs_correction", correct)
        if (span != null) row.put("span", JSONObject().put("text", span))
        if (unit != null) row.put("unit", unit)
        val packet = JSONObject().put("results", JSONArray().put(row))
        return AiContext.read(packet.toString(), f, "mock")
    }

    private fun review(f: AiFragment, proposal: AiParsed): AiFragment {
        val row = proposal.rows.single()
        assertEquals("proposed", row.state)
        assertTrue(proposal.bookTerms.isEmpty())
        return f.copy(review = mapOf(f.terms.single().id to row))
    }

    private fun gloss(language: String, text: String, target: String, base: String): AiFragment {
        val f = fragment(language, text, target)
        return f.copy(terms = listOf(f.terms.single().copy(base = base)))
    }

    @Test fun hiddenRiskChecksTheSelectedOccurrenceWithoutInventingACorrection() {
        val f = gloss("en-US", "I see. I see the boat.", "I see", "понимаю")
        val first = answer(f, null, null, correct = false)
        val second = review(f, first)
        val proposal = second.json().getJSONArray("terms").getJSONObject(0).getJSONObject("review_proposal")
        assertTrue(proposal.isNull("translation"))
        assertTrue(proposal.isNull("reading"))
        assertTrue(proposal.getString("risk").isNotBlank())
        assertEquals("accepted", answer(second, "I see", "я вижу").rows.single().state)
        assertEquals("checked", answer(second, "I see", null, correct = false).rows.single().state)
        assertEquals("proposed", answer(second, null, "вижу").rows.single().state)
        assertEquals("accepted", answer(f, "I see", "я вижу").rows.single().state)
    }

    @Test fun uncertainDictionaryDecisionGetsOneReviewEvenWithoutALexicalRule() {
        val f = gloss("es-ES", "Una pista.", "pista", "дорожка")
        for (confidence in listOf("medium", "low")) {
            val check = review(f, answer(f, null, null, confidence = confidence, correct = false))
            val term = check.json().getJSONArray("terms").getJSONObject(0)
            assertTrue(term.getJSONObject("review_proposal").has("risk"))
            assertEquals("accepted", answer(check, "pista", "улика").rows.single().state)
        }
        assertEquals("checked", answer(f, null, null, correct = false).rows.single().state)
    }

    @Test fun reviewedPrepositionMustNotHideTheRecipientAndVerb() {
        val f = gloss("zh-CN", "给他写信。", "给", "давать")
        val second = review(f, answer(f, null, null, confidence = "medium", correct = false))
        assertEquals("proposed", answer(second, "给他写信", "для").rows.single().state)
        assertEquals("accepted", answer(second, "给他写信", "написать ему письмо").rows.single().state)
    }

    @Test fun hiddenRisksHaveLiteralAndGrammaticalCounterexamples() {
        val risky = listOf(
            gloss("en-US", "She spoke of that.", "that", "что"),
            gloss("en-US", "Give me more green ink.", "more", "зелёный"),
            gloss("en-US", "A soft pillow.", "soft", "easy to compress"),
            gloss("es-ES", "Volvió a leer.", "a", "в"),
            gloss("es-ES", "La cita de esta noche.", "de", "из"),
            gloss("zh-CN", "非常好的书", "的", "притяжательная частица"),
            gloss("zh-CN", "思路豁然开朗。", "豁然开朗", "открывается простор")
        )
        val normal = listOf(
            gloss("en-US", "I see that she left.", "I see", "понимаю"),
            gloss("en-US", "They say that he left.", "that", "что"),
            gloss("en-US", "We need more light.", "more", "более"),
            gloss("en-US", "In New York.", "New York", "New York"),
            gloss("es-ES", "Viaja a Madrid.", "a", "в"),
            gloss("es-ES", "Sale de la sala.", "de", "из"),
            gloss("zh-CN", "他的书", "的", "притяжательная частица"),
            gloss("zh-CN", "眼前豁然开朗。", "豁然开朗", "открывается простор")
        )
        for (f in risky) assertEquals(f.text, "proposed", answer(f, null, null, correct = false).rows.single().state)
        for (f in normal) assertEquals(f.text, "checked", answer(f, null, null, correct = false).rows.single().state)
    }

    @Test fun reviewCanNarrowAnOverextendedQuoteAtTheCorrectOccurrence() {
        val f = fragment("en-US", "I felt cold. I felt a coin.", "felt")
        val first = answer(f, "felt a coin", "нащупал")
        val second = review(f, first)
        val payload = second.json().getJSONArray("terms").getJSONObject(0)
        assertEquals("I felt cold. I ⟦felt⟧ a coin.", payload.getString("focus"))
        assertEquals("felt a coin", payload.getJSONObject("review_proposal").getString("text"))
        val fixed = answer(second, "felt", "нащупал").rows.single()
        assertEquals("accepted", fixed.state)
        assertEquals(f.text.lastIndexOf("felt"), fixed.start)
        assertEquals(f.terms.single().end, fixed.end)
        assertNotEquals(first.rows.single().cacheKey, fixed.cacheKey)
        assertEquals("proposed", answer(second, "felt a coin", "нащупал").rows.single().state)
    }

    @Test fun reviewRequiresAnExactQuoteAndExplicitConfidentCorrection() {
        val f = fragment("es-ES", "Eva abrió una ventana.", "abrió")
        val second = review(f, answer(f, "abrió una ventana", "открыла"))
        for (parsed in listOf(
            answer(second, null, "открыла"),
            answer(second, "abri", "открыла"),
            answer(second, "abrió", "открыла", confidence = "medium"),
            answer(second, "abrió", "открыла", correct = null),
            answer(second, "abrió", null, correct = null),
            answer(second, null, null, correct = false),
            answer(second, "abrió", null, confidence = "medium", correct = false),
            answer(second, "abrió", "открыла", correct = false)
        )) assertEquals("proposed", parsed.rows.single().state)
        val rejected = answer(second, "abrió", null, correct = false).rows.single()
        assertEquals("checked", rejected.state)
        assertEquals(null, rejected.translation)
        assertEquals("accepted", answer(second, "abrió una ventana", "открыла окно").rows.single().state)
    }

    @Test fun reviewCannotPromoteATruncatedNameByOmittingItsUnit() {
        val f = fragment("zh-CN", "王小林走了。", "林")
        val second = review(f, answer(f, "王小林", "Линь (часть имени)", unit = "name"))
        val repeated = answer(second, "王小林", "Линь (часть имени)")
        assertEquals("proposed", repeated.rows.single().state)
        assertTrue(repeated.bookTerms.isEmpty())
        assertEquals("proposed", answer(second, "林", "Линь").rows.single().state)
        val fixed = answer(second, "王小林", "Ван Сяолинь", unit = "name")
        assertEquals("accepted", fixed.rows.single().state)
        assertEquals(mapOf("王小林" to "Ван Сяолинь"), fixed.bookTerms)
    }

    @Test fun negationMustBeInsideTheTranslatedSpan() {
        val f = fragment("es-ES", "El plan no despertó dudas.", "despertó")
        val second = review(f, answer(f, null, "не вызвал"))
        assertEquals("proposed", answer(second, "despertó", "не вызвал").rows.single().state)
        assertEquals("accepted", answer(second, "despertó", "вызвал").rows.single().state)
        assertEquals("accepted", answer(second, "no despertó", "не вызвал").rows.single().state)
    }

    @Test fun personCanRemainOutsideTheCorrectedVerb() {
        val f = fragment("es-ES", "Ana coincidió con Marta.", "coincidió")
        val second = review(f, answer(f, "coincidió con Marta", "встретилась"))
        val fixed = answer(second, "coincidió", "встретилась").rows.single()
        assertEquals("accepted", fixed.state)
        assertEquals("coincidió", fixed.original)
    }

    @Test fun nameBeforeTheVerbCannotDisappearInASingleVerbGloss() {
        val f = fragment("en-US", "Then Oscar whispered.", "whispered")
        val second = review(f, answer(f, "Oscar whispered", "прошептал"))
        assertEquals("proposed", answer(second, "Oscar whispered", "прошептал").rows.single().state)
        assertEquals("accepted", answer(second, "whispered", "прошептал").rows.single().state)
    }

    @Test fun translationOfWholeConstructionCannotStayOnOneCharacter() {
        val f = fragment("zh-CN", "他说不下去。", "说")
        val gloss = "не мог продолжать говорить"
        val second = review(f, answer(f, null, gloss))
        assertEquals("proposed", answer(second, "说", gloss).rows.single().state)
        val fixed = answer(second, "说不下去", gloss).rows.single()
        assertEquals("accepted", fixed.state)
        assertEquals("说不下去", fixed.original)
    }

    @Test fun repeatedWordWithoutQuoteNeedsVerificationButSubstringDoesNot() {
        val f = fragment("en-US", "I can open a can.", "can")
        val second = review(f, answer(f, null, "банка"))
        assertEquals("accepted", answer(second, "can", "банка").rows.single().state)
        val single = fragment("en-US", "With candy I can help.", "can")
        assertEquals("accepted", answer(single, null, "мочь").rows.single().state)
    }

    @Test fun singleWordCannotAbsorbFollowingNegativeOrAnEntireClause() {
        val en = fragment("en-US", "She would not answer.", "would")
        assertEquals("proposed", answer(en, null, "не стала бы").rows.single().state)
        val zh = fragment("zh-CN", "我们找了起来。", "起")
        assertEquals("proposed", answer(zh, "我们找了起来", "начали").rows.single().state)
        val name = fragment("zh-CN", "陈雨来了。", "雨")
        assertEquals("proposed", answer(name, "陈雨", "Юй (часть имени)", unit = "name").rows.single().state)
    }
}

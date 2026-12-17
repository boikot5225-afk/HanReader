package com.hanreader.app.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiExpandedSpanTest {
    private fun check(language: String, quote: String, gloss: String, expected: String,
                      target: String = quote.substringBefore(' ')) {
        val term = AiTerm("t", target, target, "", 0, target.length, quote)
        val boundaries = Regex("""\p{L}+""").findAll(quote)
            .flatMap { sequenceOf(it.range.first, it.range.last + 1) }.toSet()
        val f = AiFragment(1, 0, 0, "test", quote, "", "", "ANY", "", listOf(term),
            boundaries, language = language)
        val result = JSONObject().put("term_id", term.id).put("confidence", "high")
            .put("suggested_translation", gloss).put("needs_correction", true)
            .put("span", JSONObject().put("text", quote))
        val packet = JSONObject().put("results", JSONArray().put(result))
        val row = AiContext.read(packet.toString(), f, "mock").rows.single()
        assertEquals(quote, expected, row.state)
        assertEquals(quote, row.original)
        assertEquals(0, row.start)
        assertEquals(quote.length, row.end)
    }

    @Test fun oneWordGlossMayDropAnObject() {
        check("en-US", "felt an envelope", "нащупал", "proposed")
        check("en-US", "pressed back against her teeth", "прижалась", "proposed")
        check("es-ES", "abrió una puerta", "открыл", "proposed")
        check("es-ES", "cerró sus ojos", "закрыл", "proposed")
        check("es-ES", "habló con Marta", "поговорил", "proposed")
    }

    @Test fun preserveWholePhraseAndCompleteTranslation() {
        check("en-US", "felt an envelope", "нащупал конверт", "accepted")
        check("en-US", "give a hand", "помочь", "accepted", target = "give a hand")
        check("es-ES", "sin embargo", "однако", "accepted")
    }

    @Test fun incompleteNamesAreNotAppliedThroughoutTheBook() {
        val term = AiTerm("t", "明", "明", "светлый", 2, 3, "李小明")
        val f = AiFragment(1, 0, 0, "test", "李小明", "", "", "ANY", "", listOf(term),
            setOf(0, 1, 2, 3), language = "zh-CN")
        fun parse(gloss: String): AiParsed {
            val row = JSONObject().put("term_id", "t").put("confidence", "high").put("unit", "name")
                .put("needs_correction", true).put("suggested_translation", gloss)
                .put("span", JSONObject().put("text", "李小明"))
            return AiContext.read(JSONObject().put("results", JSONArray().put(row)).toString(), f, "mock")
        }
        val short = parse("Мин (имя)")
        assertEquals("proposed", short.rows.single().state)
        assertEquals(emptyMap<String, String>(), short.bookTerms)
        assertEquals(mapOf("李小明" to "Ли Сяомин"), parse("Ли Сяомин").bookTerms)
    }
}

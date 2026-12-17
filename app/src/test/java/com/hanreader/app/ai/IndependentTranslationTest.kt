package com.hanreader.app.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IndependentTranslationTest {
    private val flash = AiConfig(independentFlash = true)
    private val pro = flash.copy(independentPro = true)
    private val text = "A light and a light."
    private val term = AiTerm("t", "light", "light", "лёгкий", 14, 19, text)
    private val original = AiFragment(1, 0, 0, "test", text, "", "", "ANY", "", listOf(term),
        setOf(0, 1, 2, 7, 8, 11, 12, 13, 14, 19), language = "en-US")
    private val f = original.withStrategy(flash)

    private fun reply(id: String = "t", span: String = "light", gloss: String = "свет") =
        JSONObject().put("term_id", id).put("span", span).put("translation", gloss)

    private fun parse(fragment: AiFragment, vararg rows: JSONObject): AiCheck {
        val packet = JSONObject().put("results", JSONArray(rows.toList()))
        return IndependentTranslation.read(packet.toString(), fragment, flash.model).rows.single()
    }

    @Test fun singleAndGroupedFlashInputsContainOnlySourceHints() {
        val empty = f.copy(block = 1, terms = listOf(term.copy(base = "")))
        for (parts in listOf(listOf(f), listOf(empty), listOf(f, empty))) {
            val packet = IndependentTranslation.payload(parts)
            assertEquals(IndependentTranslation.FLASH, packet.getString("task"))
            for (field in listOf("current_translation", "translation_missing", "review_proposal",
                    "response_template", "candidate", term.base)) {
                assertFalse(field, packet.toString().contains(field))
            }
            parts.indices.forEach { i ->
                val block = if (parts.size == 1) packet else packet.getJSONArray("paragraphs").getJSONObject(i)
                val target = block.getJSONArray("terms").getJSONObject(0)
                assertEquals(if (parts.size == 1) "t" else "p$i:t", target.getString("term_id"))
                assertEquals("A light and a ⟦light⟧.", target.getString("focus"))
            }
        }
    }

    @Test fun proGetsBothCandidatesAndCanRestoreDictionaryWithoutPinningGloss() {
        val current = original.withStrategy(pro)
        val first = parse(current, reply())
        val review = current.copy(review = mapOf("t" to first))
        val packet = IndependentTranslation.payload(listOf(review))
        assertEquals(IndependentTranslation.PRO, packet.getString("task"))
        val target = packet.getJSONArray("terms").getJSONObject(0)
        assertEquals(term.base, target.getString("current_translation"))
        assertEquals("свет", target.getJSONObject("candidate").getString("translation"))
        assertEquals("light", target.getJSONObject("candidate").getString("span"))
        for (fragment in listOf(current, review)) {
            val same = parse(fragment, reply(gloss = " ЛЕГКИЙ. "))
            assertEquals("checked", same.state)
            assertNull(same.translation)
        }
    }

    @Test fun quoteMustCoverTheSelectedOccurrenceAndRespectManualSpans() {
        val row = parse(f, reply())
        assertEquals("accepted", row.state)
        assertEquals(term.start, row.start)
        assertEquals(term.end, row.end)
        val protected = f.copy(protected = listOf(12 until 13))
        for (r in listOf(reply(id = "wrong"), reply(span = "A light"), reply(span = "ligh"),
                reply(gloss = "на\nсвет"), reply(gloss = "brightness"), reply(gloss = "然而"))) {
            assertTrue(runCatching { parse(f, r) }.exceptionOrNull() is AiResponseFailure)
        }
        assertTrue(runCatching { parse(f, reply(), reply()) }.exceptionOrNull() is AiResponseFailure)
        assertTrue(runCatching { parse(protected, reply(span = "a light")) }.exceptionOrNull() is AiResponseFailure)
    }

    @Test fun groupedIdsCanRepeatOnlyAcrossParagraphs() {
        val answer = JSONObject().put("results", JSONArray().put(reply("p1:t", gloss = "лампа"))
            .put(reply("p0:t"))).toString()
        val blocks = AiContext.splitGroup(answer, 2)
        val glosses = blocks.map { IndependentTranslation.read(it, f, flash.model).rows.single().translation }
        assertEquals(listOf("свет", "лампа"), glosses)
    }

    @Test fun cachedCorrectionsStayWithinTheirStrategyAndRespectReaderOverrides() {
        val fragments = listOf(original, f, original.withStrategy(pro))
        val rows = fragments.map { parse(it, reply()) }
        assertEquals(3, rows.map { it.cacheKey }.distinct().size)
        fragments.forEachIndexed { i, fragment ->
            assertEquals(listOf(rows[i]), AiContext.applicable(fragment, rows, flash.model))
            assertTrue(AiContext.applicable(fragment.copy(protected = listOf(14 until 19)), rows, flash.model).isEmpty())
        }
        assertEquals(f, f.withStrategy(flash))
        assertEquals(original, f.withStrategy(AiConfig()))
        val japanese = original.copy(language = "ja-JP")
        assertEquals(japanese, japanese.withStrategy(pro))
    }

    @Test fun pageContractListsEveryTargetAndDoesNotRepeatAdjacentParagraphs() {
        val one = f.copy(previous = "Opening", next = "Other paragraph")
        val two = f.copy(block = 1, previous = text, next = "Ending")
        val western = IndependentTranslation.payload(listOf(one, two))
        assertFalse(western.has("required_term_ids"))
        val packet = IndependentTranslation.payload(listOf(one, two).map { it.copy(language = "zh-CN") })
        val ids = packet.getJSONArray("required_term_ids")
        for (task in listOf(IndependentTranslation.FLASH, IndependentTranslation.PRO)) {
            assertTrue(IndependentTranslation.prompt(task, "zh-CN").contains("required_term_ids"))
            assertFalse(IndependentTranslation.prompt(task, "es-ES").contains("required_term_ids"))
        }
        assertEquals(listOf("p0:t", "p1:t"), (0 until ids.length()).map(ids::getString))
        assertTrue(packet.getString("output_language").contains("кириллица"))
        val page = packet.getJSONArray("paragraphs")
        assertEquals("Opening", page.getJSONObject(0).getString("previous_context"))
        assertFalse(page.getJSONObject(0).has("next_context"))
        assertFalse(page.getJSONObject(1).has("previous_context"))
        assertEquals("Ending", page.getJSONObject(1).getString("next_context"))
        val gap = IndependentTranslation.payload(listOf(one, two.copy(block = 2))).getJSONArray("paragraphs")
        assertEquals("Other paragraph", gap.getJSONObject(0).getString("next_context"))
        assertEquals(text, gap.getJSONObject(1).getString("previous_context"))
    }

    @Test fun mixedLanguagePageCannotOverwriteGoodGlossesWithSourceDefinitions() {
        val first = term.copy(id = "first", start = 2, end = 7)
        val both = f.copy(terms = listOf(first, term))
        val packet = JSONObject().put("results", JSONArray()
            .put(reply("first", gloss = "灯光")).put(reply(gloss = "свет")))
        val parsed = IndependentTranslation.read(packet.toString(), both, flash.model)
        assertEquals(listOf(first), parsed.rejected)
        assertEquals(term.start, parsed.rows.single().start)
        assertEquals("свет", parsed.rows.single().translation)
    }

    @Test fun copiedFocusIsRemovedOnlyForTheExactOccurrence() {
        val text = "李明华问李明华"
        val word = AiTerm("t", "明", "明", "ясный", 5, 6, text)
        val zh = f.copy(language = "zh-CN", text = text, terms = listOf(word), boundaries = (0..7).toSet())
        val name = parse(zh, reply(span = "李⟦明⟧华", gloss = "Ли Минхуа"))
        assertEquals("李明华", name.original)
        assertEquals(4, name.start)
        assertEquals(7, name.end)
        assertEquals("accepted", name.state)
        for (bad in listOf("李明⟦华⟧", "李⟦明⟧华问", "李⟦明⟧⟦华⟧", "李⟦明⟧明华", "李⟦明华")) {
            assertTrue(bad, runCatching { parse(zh, reply(span = bad)) }.exceptionOrNull() is AiResponseFailure)
        }
        val blocked = zh.copy(protected = listOf(4 until 5))
        assertTrue(runCatching { parse(blocked, reply(span = "李⟦明⟧华")) }.exceptionOrNull() is AiResponseFailure)
    }

    @Test fun completedAspectIsNotAPastTense() {
        val word = AiTerm("t", "了", "了", "частица завершённого действия", 1, 2, "吃了饭", reading = "le")
        val zh = f.copy(language = "zh-CN", text = word.sentence, terms = listOf(word), boundaries = (0..3).toSet())
        assertTrue(runCatching { parse(zh, reply(span = "了", gloss = "частица прошедшего времени")) }
            .exceptionOrNull() is AiResponseFailure)
        assertEquals("accepted", parse(zh, reply(span = "了", gloss = "показатель завершения")).state)
    }

    @Test fun selectiveModeRequiresBothOptInsAndUsesItsOwnCache() {
        val selected = pro.copy(selectivePro = true)
        val modes = listOf(flash, pro, selected).map { original.withStrategy(it).contextHash }
        assertEquals(3, modes.distinct().size)
        assertFalse(flash.copy(selectivePro = true).useSelectivePro)
        assertFalse(selected.copy(independentFlash = false).useSelectivePro)
        assertFalse(selected.copy(model = "custom").useSelectivePro)
        assertNull(original.copy(language = "ja-JP").withStrategy(selected).strategy)
        val input = original.withStrategy(selected)
        val payload = IndependentTranslation.payload(listOf(input))
        assertEquals(IndependentTranslation.FLASH, payload.getString("task"))
        assertFalse(payload.toString().contains("current_translation"))
    }

    @Test fun selectiveRiskUsesTheActualOccurrenceAndDoesNotSendAgreements() {
        val answer = parse(f, reply())
        fun risk(word: String, language: String, gloss: String, suffix: String = "", lemma: String = word): Boolean {
            val t = term.copy(original = word, lemma = lemma, start = 0, end = word.length)
            return IndependentTranslation.needsReview(f.copy(text = word + suffix, language = language), t,
                answer.copy(start = 0, end = word.length, translation = gloss))
        }
        assertFalse(risk("light", "en-US", "свет"))
        assertTrue(risk("the", "en-US", "под дождь"))
        assertTrue(risk("had", "en-US", "было", lemma = "have"))
        assertTrue(risk("walk", "en-US", "идти", " away"))
        assertFalse(risk("walk", "en-US", "идти", " somewhere"))
        assertTrue(risk("estaba", "es-ES", "был", lemma = "estar"))
        assertTrue(risk("en persona", "es-ES", "лично"))
        assertTrue(risk("个", "zh-CN", "один"))
        assertTrue(risk("张", "zh-CN", "Чжан"))
        assertFalse(risk("书", "zh-CN", "книга"))
        assertTrue(IndependentTranslation.needsReview(f, term, answer.copy(start = 0)))
        assertTrue(IndependentTranslation.needsReview(f, term.copy(base = ""), answer))
        assertFalse(IndependentTranslation.needsReview(f, term, answer.copy(translation = null)))
    }

    @Test fun failureOrPendingRequestInOneModeDoesNotMaskCachedAnswersInAnother() {
        val selective = AiWordLocation.book(1, 0, 0, 1, 7, flash.model, IndependentTranslation.SELECTIVE)
        val feedback = AiWordFeedback(listOf(selective), mapOf(selective to "timeout"))
        val inner = selective.copy(start = 2, end = 6)
        assertTrue(feedback.isChecking(inner))
        assertEquals("timeout", feedback.error(inner))
        for (other in listOf(null, IndependentTranslation.PRO, IndependentTranslation.FLASH)) {
            assertFalse(feedback.isChecking(inner.copy(strategy = other)))
            assertNull(feedback.error(selective.copy(strategy = other)))
            assertNull(feedback.error(inner.copy(strategy = other)))
        }
    }

    @Test fun grammarMarkersDoNotAutomaticallyInheritANeighboursMeaning() {
        fun state(language: String, target: String, base: String, gloss: String, reading: String? = null): String {
            val t = term.copy(original = target, lemma = target, base = base, start = 0, end = target.length,
                sentence = target, reading = reading)
            val part = f.copy(text = target, terms = listOf(t), language = language, boundaries = setOf(0, target.length))
            return parse(part, reply(span = target, gloss = gloss)).state
        }
        assertEquals("proposed", state("en-US", "the", "определённый артикль", "под крышу"))
        assertEquals("accepted", state("en-US", "a", "неопределённый артикль", "какой-то"))
        assertEquals("proposed", state("es-ES", "una", "неопределённый артикль", "на"))
        assertEquals("accepted", state("es-ES", "la", "её", "на"))
        assertEquals("proposed", state("es-ES", "se", "показатель возвратности", "себя"))
        assertEquals("proposed", state("zh-CN", "了", "частица завершённого действия", "прочитал", "le"))
        assertEquals("proposed", state("zh-CN", "了", "конечная частица", "частица завершения", "le"))
        assertEquals("accepted", state("zh-CN", "着", "аспектная частица", "длительность действия", "zhe"))
        assertEquals("accepted", state("zh-CN", "着", "достичь", "попал", "zháo"))
    }

    @Test fun cachedDigestMatchesOldKeysAndDoesNotCrossACopy() {
        fun legacy(text: String) = java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        for (source in listOf("", "…你好", "¿Qué?", "Привет!")) {
            assertEquals(legacy(source), AiContext.hash(source))
        }
        val input = f.copy(bookInfo = "作者", previous = "Идёт дождь.")
        val old = legacy(JSONArray(listOf(input.book, input.resource, input.chapter, input.block,
            input.text, input.previous, input.next, input.variant, input.manualHash, AiContext.rules(input.language),
            input.bookInfo, listOf("translation-strategy", input.strategy))).toString())
        assertEquals(old, input.contextHash)
        assertEquals(old, input.copy(terms = emptyList()).contextHash)
        assertNotEquals(old, input.copy(previous = "").contextHash)
        assertNotEquals(old, input.copy(bookInfo = null).contextHash)
        assertNotEquals(old, input.withStrategy(pro).contextHash)
    }
}

package com.hanreader.app.reader

import com.hanreader.app.en.EnBookContextAuditTest
import com.hanreader.app.es.EsEngineTest
import com.hanreader.app.lang.AlphabeticModule
import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

/** Use the same tokenization and dictionaries as a tap in the reader. */
class DictionaryExpressionTest {
    private fun AlphabeticModule.block(text: String): ReaderBlock.Text {
        val prepared = chapter(listOf(text), TextOptions())(text)
        return ReaderBlock.Text(prepared.text, false, prepared.tokens)
    }

    private fun ReaderBlock.Text.index(word: String) = tokens.indexOfFirst { it.text == word }.also { assertTrue(it >= 0) }

    @Test fun theNounInAnEnglishExpressionHasItsOwnEntryToo() {
        val engine = EnBookContextAuditTest.engine
        val block = engine.block("He needed elbow room.")
        val room = block.index("room")
        val expression = engine.dictionaryExpression(block, room)!!
        assertTrue(expression.grouped)
        assertEquals(engine.dictionaryExpression(block, block.index("elbow")), expression)
        assertEquals("elbow room", engine.cardLemma(expression.analyses))
        assertEquals("room", engine.cardLemma(engine.wordAlone(block, room)))
        assertTrue(expression.meaning!!.contains("простор"))
    }

    @Test fun interveningPronounKeepsItsOwnMeaning() {
        val engine = EnBookContextAuditTest.engine
        val block = engine.block("She took the map and spread it out flat.")
        val out = block.index("out")
        val expression = engine.dictionaryExpression(block, out)!!
        assertTrue(expression.grouped)
        assertEquals(block.index("spread")..out, expression.range)
        assertEquals("spread out", engine.cardLemma(expression.analyses))
        assertTrue(expression.meaning!!.contains("расправить"))
        assertNull(engine.dictionaryExpression(block, block.index("it")))
        assertEquals("out", engine.cardLemma(engine.wordAlone(block, out)))
        assertEquals("spread", engine.cardLemma(engine.wordAlone(block, block.index("spread"))))
    }

    @Test fun spanishGroupsWorkWithoutAnEnglishPhraseLemma() {
        val engine = EsEngineTest.load()
        val block = engine.block("Sin embargo, seguí.")
        val expression = engine.dictionaryExpression(block, block.index("embargo"))!!
        assertTrue(expression.grouped)
        assertEquals("sin embargo", expression.key)
        assertEquals("sin embargo", engine.cardLemma(expression.analyses))
        assertEquals("embargo", engine.cardLemma(engine.wordAlone(block, block.index("embargo"))))
    }

    @Test fun memberAndFullPhraseUseOneSetOfPersonalKeys() {
        val engine = EnBookContextAuditTest.engine
        val block = engine.block("He needed elbow room.")
        val room = block.index("room")
        val expression = engine.dictionaryExpression(block, room)!!
        fun keys(quick: Boolean, prior: Map<String, String> = emptyMap()): Map<MeaningScope, String> {
            val range = if (quick) room..room else expression.range
            val start = block.tokens[range.first].start
            return dictionaryMeaningKeys(block, range, expression.range.takeIf { quick },
                expression.analyses.first().entry.key, prior, { scope, key -> when (scope) {
                    MeaningScope.HERE -> "@$start"
                    MeaningScope.BOOK -> "book:$key"
                    MeaningScope.EVERYWHERE -> block.text.substring(start, block.tokens[range.last].end)
                } }, { "@$it" })
        }
        val quickKeys = keys(true)
        assertEquals(quickKeys, keys(false))
        assertEquals("@10", quickKeys[MeaningScope.HERE])
        assertEquals("book:elbow room", quickKeys[MeaningScope.BOOK])
        assertEquals("elbow room", quickKeys[MeaningScope.EVERYWHERE])
        val old = mapOf("book:elbow room/noun" to "свобода движений")
        assertEquals("book:elbow room/noun", keys(true, old)[MeaningScope.BOOK])
        assertEquals(keys(true, old), keys(false, old))
    }

    @Test fun acceptedAiRespectsManualEditsAtTheRightBoundaries() {
        val engine = EnBookContextAuditTest.engine
        val block = engine.block("He needed elbow room.")
        val room = block.index("room")
        val phrase = engine.dictionaryExpression(block, room)!!
        val memberSpan = block.tokens[room].start until block.tokens[room].end
        val groupSpan = block.tokens[phrase.range.first].start until block.tokens[room].end
        fun choose(span: IntRange?, edits: Map<String, String>) = dictionaryTarget(block, room..room,
            "room/noun", phrase, span, edits, { scope, key -> when (scope) {
                MeaningScope.HERE -> "@${memberSpan.first}"
                MeaningScope.BOOK -> "book:$key"
                MeaningScope.EVERYWHERE -> "room"
            } }, { "@$it" })
        val group = mapOf("book:elbow room" to "простор")
        val custom = choose(groupSpan, group)
        assertEquals(phrase, custom.expression)
        assertEquals(MeaningScope.BOOK to "простор", custom.own)
        assertNull(choose(memberSpan, group).expression)
        assertNull(choose(memberSpan, group).own)
        assertNull(choose(groupSpan, emptyMap()).expression)
        assertEquals(phrase, choose(null, emptyMap()).expression)
        val specific = choose(groupSpan, group + ("@${memberSpan.first}" to "комната"))
        assertNull(specific.expression)
        assertEquals(MeaningScope.HERE to "комната", specific.own)
    }

    @Test fun punctuationDoesNotJoinNeighbours() {
        val engine = EnBookContextAuditTest.engine
        val block = engine.block("An elbow. Room six.")
        assertNull(engine.dictionaryExpression(block, block.index("Room")))
    }
}

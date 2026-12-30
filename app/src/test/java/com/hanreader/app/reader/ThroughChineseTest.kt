package com.hanreader.app.reader

import com.hanreader.app.Appearance
import com.hanreader.app.GlossMode
import com.hanreader.app.ai.AiCheck
import com.hanreader.app.cjk.CjkBridgeTest
import com.hanreader.app.ja.JaEngineTest
import org.junit.Assert.*
import org.junit.Test

/** 電話 is clear to a reader who knows 电话: no translation over it, but its reading and underline stay. */
class ThroughChineseTest {
    private val engine = JaEngineTest.engine
    private val text = "電話で約束の時間を聞いた。電話は新しい。"
    private val tokens = engine.tokens(text)
    private val chapter = ChapterContent(0, "", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
    private val chinese = setOf("电话", "约束", "时间")
    private fun place(word: String, last: Boolean = false) =
        "0:" + (if (last) tokens.last { it.text == word } else tokens.first { it.text == word }).start

    private fun clear(unknown: Set<String> = emptySet(), studied: Set<String> = emptySet(), own: Set<String> = emptySet(),
                      places: Set<String> = emptySet(), glosses: ReaderGlosses = ReaderGlosses(emptyMap()), known: Set<String> = chinese,
                      proposals: List<AiCheck> = emptyList()) =
        throughChinese(chapter, engine, CjkBridgeTest.bridge, known, unknown, studied, own, places, glosses, proposals)

    @Test fun onlyWordsOfTheSameMeaningAreClear() {
        assertEquals(setOf(place("電話"), place("電話", true), place("時間")), clear())
        assertEquals(setOf(place("時間")), clear(known = setOf("时间", "约束")))
        assertTrue(clear(known = emptySet()).isEmpty())
    }

    @Test fun aVerbIsClearButNotAFalseFriend() {
        val known = setOf("新", "闻", "走", "笑")
        assertEquals(setOf(place("新しい")), clear(known = known)) // 聞く is «слушать; спрашивать», 闻 «нюхать»
        val line = "笑って走った。"
        val words = engine.tokens(line)
        val page = ChapterContent(0, "", listOf(ReaderBlock.Text(line, false, words)), 0, line.length)
        assertEquals(setOf("0:0"), throughChinese(page, engine, CjkBridgeTest.bridge, known, emptySet(), emptySet(), emptySet(),
            emptySet(), ReaderGlosses(emptyMap())))
    }

    @Test fun anythingTheReaderSaidWins() {
        val time = setOf(place("時間"))
        assertEquals(time, clear(unknown = setOf("電話")))
        assertEquals(time, clear(studied = setOf("電話")))
        assertEquals(time, clear(own = setOf("電話")))
        assertEquals(time + place("電話", true), clear(places = setOf(place("電話"))))
    }

    @Test fun anotherSenseInTheSentenceKeepsItsTranslation() {
        val at = place("電話")
        val rest = setOf(place("電話", true), place("時間"))
        assertEquals(rest + at, clear(glosses = ReaderGlosses(mapOf("@$at" to "телефонный звонок ·"))))
        assertEquals(rest, clear(glosses = ReaderGlosses(mapOf("@$at" to "вызов ·"))))
        assertEquals(rest, clear(glosses = ReaderGlosses(emptyMap(), units = mapOf(at to "電話で約束"))))
        val start = at.substringAfter(':').toInt()
        assertEquals(rest, clear(glosses = ReaderGlosses(emptyMap(), contextualSenses = mapOf(0 to mapOf(start to "вызов")))))
    }

    @Test fun aMereDoubtOfDeepSeekReturnsTheTranslation() {
        val phone = tokens.first { it.text == "電話" }
        fun row(translation: String?, state: String = "proposed") = AiCheck("k", 1L, 0, 0, "h", phone.start, phone.end,
            phone.start, phone.end, "電話", "телефон", translation, null, "medium", state)
        val rest = setOf(place("電話", true), place("時間"))
        assertEquals(rest, clear(proposals = listOf(row("вызов"))))
        assertEquals(rest + place("電話"), clear(proposals = listOf(row("телефонный разговор"))))
        assertEquals(rest + place("電話"), clear(proposals = listOf(row(null, "checked"))))
        // The proposal wins even when the applied translation agrees with the dictionary.
        assertEquals(rest, clear(glosses = ReaderGlosses(mapOf("@${place("電話")}" to "телефон ·")), proposals = listOf(row("вызов"))))
    }

    @Test fun theAdaptivePageHidesItUntilHelpIsRequested() {
        val source = EncounterSource("book:7", "Test", 7)
        val spans = listOf(WikiVisibleSpan(0, 0, text.length))
        val batch = WordHistory.batch(source, chapter, spans, engine, adaptive = true)
        val blocks = batch.fragments.associate { it.id to it.block }
        val requests = ReadingRequests()
        val phone = tokens.first { it.text == "電話" }
        val glosses = tokens.filter { it.jaReading != null }.mapNotNull { t -> engine.glossShort(t)?.let { t.glossKey to it } }.toMap()
        fun page(clear: Set<String>) = adaptivePageForWords(source, chapter, engine, batch.words, blocks,
            adaptiveScopes(chapter, batch.words, blocks, engine), emptyMap(), ReaderGlosses(glosses), emptyMap(),
            KnownWords(emptySet(), emptySet()), emptySet(), emptySet(), emptyMap(), requests, true, emptySet(), emptyMap(), spans, clear)
        assertFalse(page(emptySet()).at(0, phone)!!.hide)
        val decision = page(clear()).at(0, phone)!!
        assertTrue(decision.hide)
        assertFalse("the furigana is not known yet", decision.hideReading)
        requests.request(adaptiveRequestKey(tokens, tokens.indexOf(phone), engine)!!, ReadingPlace(0, 0, phone.start))
        assertFalse(page(clear()).at(0, phone)!!.hide)
    }

    @Test fun theCardExplainsWhyThereIsNoTranslation() {
        val a = Appearance(gloss = GlossMode.UNKNOWN, pinyinMode = PinyinMode.UNKNOWN)
        val help = dictionaryHelp(a, false, "фуригана", false, null, false, clear = true)
        assertTrue(help, "знаком по китайскому" in help && "Фуригана для незнакомых слов" in help)
        assertFalse("китайскому" in dictionaryHelp(a, false, "фуригана", false, ReaderViewModel.UNKNOWN, false))
    }

    @Test fun meaningsAreComparedByStem() {
        assertTrue(sharesMeaning("телефонный ·", listOf("телефон; разговор")))
        assertTrue(sharesMeaning("учёбой", listOf("учеба")))
        assertFalse(sharesMeaning("вызов", listOf("телефон")))
        assertFalse(sharesMeaning("", listOf("телефон")))
    }
}

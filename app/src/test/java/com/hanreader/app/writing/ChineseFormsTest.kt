package com.hanreader.app.writing

import com.hanreader.app.cjk.CjkBridgeTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ChineseFormsTest {
    private val lexicon = JaSignLexicon(KanjiTable.read(File("src/main/assets/ja/kanji.tsv").readLines().asSequence()))
    private val rows = formRows(CjkBridgeTest.bridge.forms) { lexicon.kanji[it]?.level }

    @Test fun signsGoByLevelAFewAtATime() {
        assertEquals(listOf("N5", "N4", "N3–N2", "N1"), rows.map { it.level }.distinct())
        assertTrue(rows.all { it.signs.size in 1..FORM_ROW })
        val signs = rows.flatMap { it.signs }
        assertEquals(signs.size, signs.map { it.first }.toSet().size)
        assertTrue("気" to "气" in rows.filter { it.level == "N5" }.flatMap { it.signs })
        assertTrue(signs.none { it.first == "山" })
    }

    @Test fun eachSignIsCopiedAndThenWrittenFromMemory() {
        val row = FormRow("N5", listOf("気" to "气", "図" to "图"))
        val drills = formDrills(row, lexicon::clue)
        assertEquals(listOf(HanziDrillType.Copy, HanziDrillType.Copy, HanziDrillType.Memory, HanziDrillType.Memory), drills.map { it.type })
        assertEquals(setOf("気", "図"), drills.drop(2).map { it.subject }.toSet())
        assertTrue(drills.first().clue.startsWith("кит. 气 · "))
        assertTrue(drills.all { it.answer == listOf(it.subject) })
    }
}

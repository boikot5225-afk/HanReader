package com.hanreader.app.writing

import com.hanreader.app.reader.ZhEngine
import com.hanreader.app.zh.ZhDictionary
import com.hanreader.app.zh.ZhScript
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class HanziFamilyLessonTest {
    private companion object {
        val root = File("src/main/assets")
        val graph = File(root, "hanzi/components.tsv").useLines { HanziComponents.read(it) }
        val engine = ZhEngine(
            ZhDictionary.map(File(root, "zh/lexicon.bin")), 0,
            script = File(root, "zh/script.tsv").inputStream().use { ZhScript.parse(it) },
            russianChars = File(root, "zh/ru_chars.tsv").useLines { ZhEngine.parseRussianChars(it) },
        )
        val resources = StudyResources(graph, ZhSignLexicon(engine), emptyMap(),
            File(root, "hanzi/radicals.tsv").useLines { HanziRadicals.read(it) })
    }

    @Test fun displayedReadingsRequireOneValidSyllableAndKeepUmlaut() {
        assertEquals(FamilySound.Same, familySound("QÍNG", "qi\u0301ng"))
        assertEquals(FamilySound.Tone, familySound("qīng", "qíng"))
        assertEquals(FamilySound.Tone, familySound("ma", "mā"))
        assertEquals(FamilySound.Different, familySound("lǜ", "lù"))
        assertEquals(FamilySound.Different, familySound("qǐng", "cāi"))
        for (value in listOf("", "qǐng / qìng", "qīng qíng", "??", "qing3")) {
            assertEquals(FamilySound.Unknown, familySound("qīng", value))
        }
    }

    @Test fun qingKeepsSoundExceptionsAndDifferentMeaningParts() {
        val family = hanziFamily("晴", resources, emptySet())!!
        assertEquals("青", family.component)
        val bySign = family.members.associateBy { it.sign }
        assertEquals("日 · солнце", family.focus.componentLabel)
        assertEquals("忄", bySign.getValue("情").semantic)
        assertEquals(FamilySound.Same, familySound(family.focus.reading, bySign.getValue("情").reading))
        assertEquals(FamilySound.Tone, familySound(family.focus.reading, bySign.getValue("请").reading))
        assertEquals(FamilySound.Different, familySound(family.focus.reading, bySign.getValue("猜").reading))
        val weather = family.questions(21).single { it.answer.sign == "晴" }
        assertEquals("天放□了。", weather.answer.example!!.gap)
        assertTrue(weather.choices.any { it.sign == "情" })
        assertEquals("青", hanziFamily("青", resources, emptySet())!!.focus.sign)
    }

    @Test fun scriptVariantsCannotCompeteAndAlternativeReadingsSurvive() {
        val lesson = hanziFamily("請", resources, setOf("请"))!!
        assertEquals("請", lesson.focus.sign)
        assertEquals("qǐng", lesson.focus.reading)
        assertTrue(lesson.members.none { it.sign == "请" })
        assertEquals("她的表□變了。", lesson.members.single { it.sign == "情" }.example!!.gap)
        val school = hanziFamily("校", resources, emptySet())!!.focus
        assertEquals("xiào", school.reading)
        assertTrue("jiào" in school.alternatives)
        assertTrue("школа" in school.gloss)
        val ground = hanziFamily("地", resources, emptySet())!!.focus
        assertEquals("dì", ground.reading)
        assertTrue("земля" in ground.gloss)
    }

    @Test fun eachExampleHasAUniqueHiddenTargetAndDifferentDistractors() {
        for ((key, example) in familyExamples) {
            assertEquals(key, 1, example.gap.count { it == '□' })
            assertFalse(key, key in example.gap)
            val family = hanziFamily(key, resources, emptySet())!!
            val question = family.questions(100).single { it.answer.sign == key }
            assertEquals(key, example, question.answer.example)
            assertTrue(key, question.choices.size in 2..4)
            assertEquals(key, 1, question.choices.count { it.sign == key })
            assertEquals(key, question.choices.size, question.choices.distinctBy { engine.searchForm(it.sign) }.size)
        }
    }

    @Test fun unfamiliarFamilyUsesOnlyDistinctSemanticHintsAndLeavesJapaneseAlone() {
        val lesson = hanziFamily("诗", resources, emptySet())!!
        val questions = lesson.questions(2)
        assertTrue(questions.any { it.answer.sign == "诗" && it.answer.semantic == "讠" })
        for (q in questions.filter { it.answer.example == null }) {
            assertEquals(1, q.choices.count { it.semantic == q.answer.semantic })
            assertTrue(q.choices.all { !it.semantic.isNullOrBlank() })
        }
        assertNull(hanziFamily("晴", resources.copy(lexicon = JaSignLexicon(KanjiTable(emptyMap()))), emptySet()))
        assertNull(hanziFamily("瘆", resources, emptySet()))
    }
}

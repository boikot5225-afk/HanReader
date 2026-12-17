package com.hanreader.app.zh

import com.hanreader.app.lang.TextOptions
import com.hanreader.app.reader.ZhEngine
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ZhActorTest {
    private val engine = ZhEngine(ZhDictionary.map(File("src/main/assets/zh/lexicon.bin")), 0)
    private fun tokens(text: String, options: TextOptions = TextOptions()) =
        engine.chapter(listOf(text), options)(text).tokens.also { result ->
            assertEquals(text, result.joinToString("") { it.text })
            result.forEach { assertEquals(it.text, text.substring(it.start, it.end)) }
        }

    @Test fun firstMentionUsesTheFullNameBeforeAnAction() {
        val text = "陈明章笑着说：“好。”刘明章摇头。"
        val result = tokens(text)
        val first = result.single { it.text == "陈明章" }
        assertEquals("Чэнь Минчжан", engine.glossShort(first))
        assertEquals("chénmíngzhāng", first.pinyin)
        assertEquals(listOf("chén", "míng", "zhāng"), first.syllables)
        assertEquals("Лю Минчжан", engine.glossShort(result.single { it.text == "刘明章" }))
        assertEquals("侯贵平", tokens("侯贵平问道：“几点了？”").first().text)
    }

    @Test fun shortNamesNeedAClauseBoundaryAndAStrongPredicate() {
        for (text in listOf("陈飞站在门口。", "但陈飞并没有走。")) {
            val name = tokens(text).single { it.text == "陈飞" }
            assertEquals("Чэнь Фэй", engine.glossShort(name))
            assertEquals(listOf("chén", "fēi"), name.syllables)
        }
        assertTrue(tokens("我看陈飞站在门口。").none { it.text == "陈飞" })
        assertTrue(tokens("陈飞站在门口。", TextOptions(blocked = setOf("陈飞"))).none { it.text == "陈飞" })
        assertTrue(tokens("陈飞行了很久。").any { it.text == "飞行" })
    }

    @Test fun conjunctionRequiresAnIndependentMention() {
        val text = "只要陈贵平和她同意，就请陈贵平来。"
        val result = tokens(text)
        assertEquals(2, result.count { it.text == "陈贵平" && engine.glossShort(it) == "Чэнь Гуйпин" })
        assertEquals("hé", result.single { it.text == "和" }.pinyin)
        assertTrue(tokens("只要陈贵平和她同意。").any { it.text == "平和" })
        assertTrue(tokens("陈贵平为人平和。").any { it.text == "平和" })
        for (options in listOf(TextOptions(extra = setOf("平和")), TextOptions(blocked = setOf("陈贵平")))) {
            assertTrue(tokens(text, options).any { it.text == "平和" })
        }
    }

    @Test fun ordinaryWordsAndSplitsSurvive() {
        val options = TextOptions(blocked = setOf("陈明章"))
        assertFalse(tokens("陈明章笑了。", options).any { it.text == "陈明章" })
        assertTrue(tokens("陈明天说话。").any { it.text == "明天" })
        assertTrue(tokens("请陈明章程。").any { it.text == "章程" })
        assertFalse(tokens("陈明章。").any { it.text == "陈明章" })
        assertFalse(tokens("陈明，章笑了。").any { it.text == "陈明章" })
        assertTrue(tokens("一张纸。").none { it.contextMeaning?.contains("Чжан") == true })
    }

    @Test fun alreadyRecognisedNameKeepsItsBoundaries() {
        val options = TextOptions(extra = setOf("陈明章"))
        val name = tokens("陈明章点头。", options).first()
        assertEquals("陈明章", name.text)
        assertEquals("Чэнь Минчжан", engine.glossShort(name))
    }

    @Test fun classifierNeedsACompatibleNounOrAnEllipticalDraw() {
        val hint = "счётное слово для плоских предметов"
        for (text in listOf("一张纸。", "三张照片。", "抽一张牌。", "你也抽一张，别看。")) {
            val counter = tokens(text).single { it.text == "张" }
            assertEquals(text, hint, engine.glossShort(counter))
        }
        for (text in listOf("张老师来了。", "张明章笑了。", "一张。", "一张，照片在这里。", "一张嘴就唱。")) {
            assertFalse(text, tokens(text).any { it.contextMeaning == hint })
        }
    }

    @Test fun neverRequiresAnAdjacentNegative() {
        for (text in listOf("我从来没去过。", "我们从来没有见过面。", "她从来未曾提起。")) {
            assertEquals(text, "никогда", tokens(text).single { it.text == "从来" }.contextMeaning)
        }
        for (text in listOf("他从来如此。", "从来，没说过。", "从来")) {
            assertFalse(text, tokens(text).any { it.contextMeaning == "никогда" })
        }
    }

    @Test fun finalLeAfterNegativeModalDoesNotMarkAPastAction() {
        for (text in listOf("他们不会再见了。", "他不会回来了！")) {
            assertEquals(text, "конечная частица", tokens(text).single { it.text == "了" }.contextMeaning)
        }
        for (text in listOf("见了朋友。", "他不会见了人就走。", "他不会，走了。", "买了。")) {
            assertFalse(text, tokens(text).any { it.contextMeaning == "конечная частица" })
        }
    }

    @Test fun adjacentModifierChangesOnlyTheGlossOfDe() {
        val previous = ZhRules.current
        try {
            ZhRules.current = ZhRules.load(File("src/main/assets/zh/context.tsv"))
            for (text in listOf("很大的箱子。", "非常漂亮的花。", "坐着的人。", "我见过的人。")) {
                val de = tokens(text).single { it.text == "的" }
                assertEquals(text, "de", de.pinyin)
                assertEquals(text, "частица определения", engine.glossShort(de))
            }
        } finally {
            ZhRules.current = previous
        }
    }

    @Test fun possessorsAndNonAttributiveUsesKeepTheirGloss() {
        for (text in listOf("他的书。", "爸爸的妈妈。", "白霏霏的照片。", "最高检的同事。",
            "很好的是这本书。", "挂着的却是画。", "这件事很难的。", "很大，的字很小。")) {
            val de = tokens(text).single { it.text == "的" }
            assertNotEquals(text, "частица определения", engine.glossShort(de))
        }
    }
}

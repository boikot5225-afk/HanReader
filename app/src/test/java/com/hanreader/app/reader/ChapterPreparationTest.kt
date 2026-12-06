package com.hanreader.app.reader

import com.hanreader.app.epub.TxtBook
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.zh.ZhSegmenterTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ChapterPreparationTest {
    private fun chapter(text: String, engine: LanguageModule) =
        ChapterBuilder.build(TxtBook(text.toByteArray(), "Preparation"), 0, engine)

    @Test fun chineseNamesIgnoredWordsAndKnownRepeatsMatchReaderCoverage() {
        val hsk = File("src/main/assets/zh/hsk.tsv").bufferedReader().useLines { HskLevels.parse(it) }
        val engine = ZhEngine(ZhSegmenterTest.dict, 0, hsk)
        val ch = chapter("他去图书馆。图书馆在北京。他终于来了。", engine)
        val known = setOf("他", "去", "在", "了")
        val names = setOf("北京", "终于")
        val plan = ChapterPreparation.of(ch, known, names, engine)
        val base = KnownCoverage.of(ch, KnownMatcher(known, engine), names, engine)
        assertEquals(base.total, plan.coverage.total)
        assertEquals(base.known, plan.coverage.known)
        assertEquals(2, plan.unknownOccurrences["图书馆"])
        assertFalse("北京" in plan.unknownOccurrences)
        assertFalse("终于" in plan.unknownOccurrences)
        assertEquals(base.known + 2, plan.afterLearning(listOf("图书馆", "他", "北京")).known)
        assertEquals(100, plan.afterLearning(plan.unknownOccurrences.keys).percent)
    }

    @Test fun emptyChapterIsHandled() {
        val engine = ZhEngine(ZhSegmenterTest.dict, 0)
        val empty = ChapterPreparation.of(ChapterContent(0, "", emptyList(), 0, 0), emptySet(), emptySet(), engine)
        assertEquals(0, empty.afterLearning(setOf("图书馆")).percent)
    }
}

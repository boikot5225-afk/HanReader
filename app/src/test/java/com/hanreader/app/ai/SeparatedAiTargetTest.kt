package com.hanreader.app.ai

import com.hanreader.app.en.EnBookContextAuditTest
import com.hanreader.app.lang.TextOptions
import com.hanreader.app.reader.ChapterContent
import com.hanreader.app.reader.ReaderBlock
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeparatedAiTargetTest {
    @Test fun oneAutomaticTargetAndAnIndependentObjectOnTap() {
        val sentence = "She took the map and spread it out flat."
        val engine = EnBookContextAuditTest.engine
        val prepared = engine.chapter(listOf(sentence), TextOptions())(sentence)
        val block = ReaderBlock.Text(sentence, false, prepared.tokens)
        val chapter = ChapterContent(0, "", listOf(block), 0, sentence.length)
        fun build(range: IntRange? = null, lookup: Boolean = false, own: Map<String, String> = emptyMap()) =
            AiContext.build(7L, chapter, 0, "book", engine, own, "ANY", range = range,
                includeMissing = true, includeNested = lookup)!!
        val head = sentence.indexOf("spread")
        val item = sentence.indexOf("it out")
        val target = item until item + 2
        val auto = build().terms
        assertEquals("spread it out", auto.single { it.start == head }.original)
        assertFalse(auto.any { it.start == item })
        assertEquals("it", build(target).terms.single().original)
        assertEquals("spread it out", build(head until head + 6).terms.single().original)
        assertTrue(build(lookup = true).terms.contains(build(target).terms.single()))
        assertFalse(build(own = mapOf("it" to "это")).terms.any { it.start == head })
    }
}

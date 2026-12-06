package com.hanreader.app.lang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Meanings chosen by the words around: the rule file format (assets/<language>/context.tsv). */
class ContextRulesTest {
    @Test
    fun conditionsOfTheRuleFile() {
        val r = ContextRules.parse(sequenceOf(
            "# a comment",
            "x\tnear:tren,vía\tA",
            "y\tafter:el ánimo\tB",
            "z\tbefore:mano de\tC",
            "w\tnext:a & after-verb\tD"
        ))
        fun s(vararg w: String, verbs: Set<Int> = emptySet()) = ContextRules.Sentence(w.toList(), { setOf(w[it]) }, { it in verbs })
        assertEquals("A", r.meaning(listOf("x"), s("x", "del", "tren"), 0))
        assertNull(r.meaning(listOf("x"), s("x", "del", "barco"), 0))
        assertEquals("B", r.meaning(listOf("y"), s("y", "su", "el", "ánimo"), 0))
        assertEquals("C", r.meaning(listOf("z"), s("echar", "mano", "de", "ciertos", "z"), 4))
        assertEquals("D", r.meaning(listOf("w"), s("v", "w", "a"), 1).let { null } ?: r.meaning(listOf("w"), s("v", "w", "a", verbs = setOf(0)), 1))
        assertNull(r.meaning(listOf("w"), s("v", "w", "de", verbs = setOf(0)), 1))
    }

    @Test fun callersCanRequirePunctuationFreeAdjacencyWithoutChangingDefaults() {
        val rules=ContextRules.parse(sequenceOf("x\tnext:y\tследующий","y\tprev:x\tпредыдущий"))
        val words=listOf("x","y")
        val ordinary=ContextRules.Sentence(words,{setOf(words[it])},{false})
        val separated=ContextRules.Sentence(words,{setOf(words[it])},{false},{_,_->false})
        assertEquals("следующий",rules.meaning(listOf("x"),ordinary,0))
        assertEquals("предыдущий",rules.meaning(listOf("y"),ordinary,1))
        assertNull(rules.meaning(listOf("x"),separated,0))
        assertNull(rules.meaning(listOf("y"),separated,1))
    }

}

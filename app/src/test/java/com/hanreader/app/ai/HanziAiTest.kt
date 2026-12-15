package com.hanreader.app.ai

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HanziAiTest {
    @Test fun aPersonalHintMustKeepTheVerifiedLayoutAndBeDifferent() {
        val parts = listOf(HanziAiPart("扌", "semantic", "рука"), HanziAiPart("斥", "phonetic", null))
        val input = HanziAi.explainPayload("拆", "chāi", "разбирать", "Лево — право", "扌", parts, emptyList(), true)
        fun payload(variant: Int, previous: String?) = HanziAi.personalize(input, listOf("Слева", "Справа"),
            "斥", listOf("诉", "诉"), variant, previous)
        val first = payload(0, null)
        assertEquals("斥", first.getString("focus"))
        assertEquals(1, first.getJSONArray("anchors").length())
        val valid = HanziAiExplanation("разбирать", emptyList(), null, "Слева 扌, Справа 斥. Рука убирает точку.")
        assertEquals(valid, HanziAi.checkedExplanation(first, valid))
        assertThrows(AiResponseFailure::class.java) { HanziAi.checkedExplanation(first, valid.copy(hint = "Слева 扌")) }
        val next = payload(1, valid.hint)
        assertThrows(AiResponseFailure::class.java) { HanziAi.checkedExplanation(next, valid) }
        assertNotEquals(HanziAi.key("m", first), HanziAi.key("m", next))
        assertEquals(HanziAi.key("m", next), HanziAi.key("m", payload(1, null)))
    }

    @Test fun anExplanationKeepsOnlyTheSentPartsAndAHintOnlyWhenAsked() {
        val reply = """{"meaning":"озеро","parts":[{"ids":"氵","note":"вода"},{"ids":"古","note":"выдумка"}],
            |"usage":"湖水","hint":"Для запоминания: вода у 胡"}""".trimMargin()
        val plain = HanziAi.parseExplain(reply, listOf("氵", "胡"), hint = false)
        assertEquals(listOf("氵" to "вода"), plain.parts)
        assertNull(plain.hint)
        assertEquals("Для запоминания: вода у 胡", HanziAi.parseExplain(reply, listOf("氵", "胡"), hint = true).hint)
        assertThrows(AiResponseFailure::class.java) { HanziAi.parseExplain("""{"parts":[]}""", listOf("氵"), false) }
        val payload = { words: List<String>, hint: Boolean -> HanziAi.explainPayload("湖", "hú", "озеро", null, "氵", emptyList(), words, hint) }
        assertEquals(HanziAi.key("m", payload(listOf("湖水"), false)), HanziAi.key("m", payload(listOf("湖水", "西湖"), false)))
        assertNotEquals(HanziAi.key("m", payload(emptyList(), false)), HanziAi.key("m", payload(emptyList(), true)))
    }

    @Test fun dictationSentencesUseTheUsersWordAndKnownSignsOnly() {
        val known = "我们明天去开会你有什么建议吗".map(Char::toString).toSet()
        val reply = """{"sentences":[
            |{"sentence":"我们明天去开会议。","word":"会议","translation":"Завтра идём на собрание."},
            |{"sentence":"你有什么建议吗？","word":"建议","translation":"Есть предложения?"},
            |{"sentence":"我们明天开会议。","word":"协议","translation":"чужое слово"},
            |{"sentence":"我们3点开会议。","word":"会议","translation":"цифра"},
            |{"sentence":"我们讨论会议。","word":"会议","translation":"незнакомые знаки"}]}""".trimMargin()
        val sentences = HanziAi.parseSentences(reply, "议", listOf("会议", "建议"), known)
        assertEquals(listOf("我们明天去开会议。", "你有什么建议吗？"), sentences.map { it.sentence })
        assertEquals(sentences, HanziAi.parseSentences(HanziAi.json(sentences).toString(), "议", listOf("会议", "建议"), known))
    }

    @Test fun japaneseDictationSentencesNeedFewerKanjiAndKeepTheirKana() {
        val reply = """{"sentences":[
            |{"sentence":"毎日パンを食べる。","word":"食べる","translation":"Каждый день ем хлеб."},
            |{"sentence":"パンを食べる。","word":"食べる","translation":"один иероглиф"},
            |{"sentence":"昨日パンを食べた。","word":"食べる","translation":"другая форма"}]}""".trimMargin()
        val known = setOf("毎", "日", "昨")
        val sentences = HanziAi.parseSentences(reply, "食", listOf("食べる"), known, japanese = true)
        assertEquals(listOf("毎日パンを食べる。"), sentences.map { it.sentence })
        assertTrue(HanziAi.parseSentences(reply, "食", listOf("食べる"), known).isEmpty())
        assertTrue(HanziAi.sentencesPayload("食", listOf("食べる" to "есть"), known, language = "ja").toString().contains("kanji_sentences"))
    }
}

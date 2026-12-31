package com.hanreader.app.ja

import com.hanreader.app.reader.*
import org.junit.Assert.*
import org.junit.Test

/** -て is told by its place in the sentence, and «не» is not lost under a meaning chosen for the place. */
class JaTeTest {
    private val engine = JaEngineTest.engine

    private fun note(text: String, word: String): String? {
        val tokens = engine.tokens(text)
        return JaTe.note(engine, tokens, tokens.indexOfFirst { it.text == word }.also { assertTrue("$text: ${tokens.map { t -> t.text }}", it >= 0) })
    }
    private fun has(text: String, word: String, vararg parts: String) =
        note(text, word).let { n -> for (p in parts) assertTrue("$text: $n", n != null && p in n) }

    @Test fun whatCameOfItIsNamedOnlyWhereItIsNoDeliberateAct() {
        // The page of the reader's own book.
        has("手がふるえて、火がつきません。", "ふるえて", "«…, и поэтому…»", "в конце фразы: つきません.")
        has("手が ふるえて、 火が つきません。", "ふるえて", "«…, и поэтому…»", "つきません.")
        has("寒くて、眠れなかった。", "寒くて", "часто «и поэтому…»", "眠れなかった.")
        has("分からなくて、先生に聞いた。", "分からなくて", "«…, и поэтому…»")
        has("目を閉じて、手を胸に置きました。", "閉じて", "следующее действие", "置きました.")
        has("朝ごはんを食べないで、学校へ行った。", "食べないで", "«без этого…»", "行った.")
        assertFalse(note("目を閉じて、手を胸に置きました。", "閉じて")!!.contains("«…, и поэтому…»"))
    }

    @Test fun atTheEndItAsks() {
        has("ちょっと待って。", "待って", "просьба «сделай»")
        has("「待って」と言った。", "待って", "просьба «сделай»")
        has("行かないで！", "行かないで", "просьба «не делай этого»")
        has("寒くて。", "寒くて", "причина названа")
        has("分からなくて。", "分からなくて", "причина названа")
    }

    @Test fun withTheNextWordItIsOneThing() {
        has("ご飯を食べてから、寝た。", "食べて", "после того как")
        has("雨が降っても行く。", "降って", "даже если")
        has("本を 読んで います。", "読んで", "нажми на います")
        has("入ってもいいですか。", "入って", "часть конструкции")
        has("傘を 持って 行った。", "持って", "унести с собой")
        has("駅まで 走って 来た。", "走って", "движение сюда")
        // A part of the verb, no -て at the end, or no verb: nothing to add.
        for ((text, word) in listOf("本を読んでいます。" to "読んでいます", "学校へ行った。" to "行った", "電車で行った。" to "で", "彼は学生で、若い。" to "で"))
            assertNull("$text: ${note(text, word)}", note(text, word))
    }

    @Test fun denialIsNotLost() {
        val none = { null }
        assertEquals("не зажигаться ·", withDenial("не", "зажигаться ·", none))
        assertEquals("не зажигается ·", withDenial("не", "не зажигается ·", none))
        assertEquals("не нести", withDenial("не", "нести", none))
        assertEquals("нет", withDenial("=нет", "быть ·", none))
        assertEquals("если не прийти", withDenial("если не", "прийти", none))
        // A refusal in other words, and what is neither the dictionary's word nor its bare form, stay as they are.
        for (s in listOf("молчать", "отсутствовать ·", "отказаться", "невозможно", "безопасный", "нет", "никто", "молчит ·", "лишь", "незачем идти"))
            assertEquals(s, withDenial("не", s, none))
        assertEquals("не холодно", withDenial("не", "холодно") { "холодный; прохладный" })
        assertEquals("тепло", withDenial("не", "тепло") { "холодный; прохладный" })
        // Without a denial in the word nothing is added.
        assertEquals("съесть", withDenial("хотеть", "съесть", none)); assertEquals("съесть", withDenial(null, "съесть", none))
    }

    @Test fun onlyThePlacesOfTheTextAreChanged() {
        val text = "手がふるえて、火がつきません。水しか飲みません。"
        val block = ReaderBlock.Text(text, false, engine.tokens(text))
        fun at(word: String) = "@0:${text.indexOf(word)}"
        val out = withDenials(mapOf(at("つきません") to "зажигаться ·", at("ふるえて") to "дрожать ·", at("飲みません") to "пью ·", "火" to "огонь"), listOf(block), engine)
        assertEquals("не зажигаться ·", out[at("つきません")])
        assertEquals("дрожать ·", out[at("ふるえて")])
        assertEquals("огонь", out["火"])
        assertEquals("кроме", engine.glossShort(block.tokens.single { it.text == "しか" }))
    }
}

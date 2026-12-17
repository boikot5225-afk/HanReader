package com.hanreader.app.zh

import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

class ZhGrammarContextTest {
    private val engine get() = ZhContextRegressionTest.engine
    private fun token(text: String, target: String) =
        engine.chapter(listOf(text), TextOptions())(text).tokens.single { it.text == target }

    @Test fun marksTheObjectOrPassiveWithoutTurningACounterIntoAVerb() {
        assertEquals("маркер объекта действия", token("我把书放在桌子上。", "把").contextMeaning)
        assertTrue(token("他拿着一把刀。", "把").contextMeaning.orEmpty().startsWith("счётное"))
        assertEquals("маркер страдательного залога", token("自行车被偷了。", "被").contextMeaning)
    }

    @Test fun changeOfStateAndCompletedAction() {
        assertEquals("уже · смена состояния", token("这都周末了。", "了").contextMeaning)
        assertEquals("частица изменения состояния", token("游戏开始了。", "了").contextMeaning)
        val completed = token("他们救了我。", "了")
        assertEquals("le", completed.pinyin)
        assertNull(completed.contextMeaning)
    }

    @Test fun browsingIsAnExperienceWhileTimePassesAndPeopleGoThroughSecurity() {
        val past = token("他浏览过那个网站。", "过")
        assertEquals("guo", past.pinyin)
        assertEquals("частица опыта · доводилось", past.contextMeaning)
        val elapsed = token("过了一会儿。", "过")
        assertEquals("guò", elapsed.pinyin)
        assertEquals("прошло (о времени)", elapsed.contextMeaning)
        assertEquals("пройти", token("你过安检了吗？", "过").contextMeaning)
    }

    @Test fun distinguishIntentionAndPurposeFromSurpriseAndActivity() {
        assertEquals("не хотеть", token("我不想拖累你。", "不想").contextMeaning)
        assertNull(token("不想他竟然来了。", "不想").contextMeaning)
        assertEquals("зачем?", token("你关门干什么？", "干什么").contextMeaning)
        assertEquals("чем занят?", token("你在干什么？", "干什么").contextMeaning)
    }
}

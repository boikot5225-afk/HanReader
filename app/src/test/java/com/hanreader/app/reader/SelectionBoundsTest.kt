package com.hanreader.app.reader

import com.hanreader.app.zh.ZhContextRegressionTest
import com.hanreader.app.lang.TextOptions
import org.junit.Assert.*
import org.junit.Test

class SelectionBoundsTest {
    @Test fun chineseDoesNotRequireSpaces() {
        val text="他走进银行。"
        val t=ZhContextRegressionTest.engine.chapter(listOf(text),TextOptions())(text).tokens
        val a=t.indexOfFirst { it.text=="他" }
        assertEquals(a+1,SelectionBounds.neighbour(t,a,1))
        assertNull(SelectionBounds.neighbour(t,a,-1))
    }
}

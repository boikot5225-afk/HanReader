package com.hanreader.app.zh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Cards, lookups and paid checks written before a dictionary correction still belong to the word. */
class ZhReadingsTest {
    private val script = File("src/main/assets/zh/script.tsv").inputStream().use { ZhScript.parse(it) }
    private val readings = File("src/main/assets/zh/readings_before.tsv").inputStream().use { ZhReadings.load(it, script) }

    @Test
    fun oldCardsMatchTheCorrectedDictionary() {
        assertTrue(readings.same("衣服", "yīfú", "yīfu"))
        assertTrue(readings.same("衣服", "yī fú", "yī fu"))
        assertTrue(readings.same("東西", "dōngxī", "dōngxi"))
        assertTrue(readings.same("哪个", "něigè", "nǎge"))
        assertEquals("yīfu", readings.current("衣服", "yīfú"))
    }

    @Test
    fun otherReadingsStayDifferent() {
        assertFalse(readings.same("还", "hái", "huán"))
        assertFalse(readings.same("兄弟", "xiōngdì", "xiōngdi"))
        assertFalse(readings.same("衣服", "yìfú", "yīfu"))
        assertEquals("zhīdào", readings.current("知道", "zhīdào"))
    }

    @Test
    fun keysOfStoredChecksKeepTheOldReading() {
        assertEquals("yīfú", readings.before("衣服", "yīfu"))
        assertEquals("dōngxī", readings.before("東西", "dōngxi"))
        assertEquals("piàoliàng de yīfú", readings.before("漂亮的衣服", "piàoliang de yīfu"))
        // The same sound in an unrelated word is not a corrected reading.
        assertEquals("yīfu", readings.before("医附", "yīfu"))
        assertEquals("yīfu", ZhReadings.EMPTY.before("衣服", "yīfu"))
    }

    @Test
    fun everyRowIsTheDictionarysReading() {
        File("src/main/assets/zh/readings_before.tsv").readLines().filter { !it.startsWith("#") }.forEach {
            val (word, before, now) = it.split('\t')
            assertEquals(word, now, ZhSegmenterTest.dict.lookup(word)!!.pinyin)
            assertTrue(word, before != now)
        }
    }
}

package com.hanreader.app.lang

import com.hanreader.app.Backup
import com.hanreader.app.BackupFormat
import com.hanreader.app.DailyActivity
import com.hanreader.app.epub.TxtBook
import org.junit.Assert.assertEquals
import org.junit.Test

class BookLanguagesTest {
    /** HanReader reads Chinese only: every book is Chinese, whatever its text. */
    @Test
    fun everyBookIsChinese() {
        assertEquals(Languages.CHINESE, BookLanguages.recognize(TxtBook("第一章 雨夜\n那天晚上一直在下雨。".toByteArray(), "x")))
        assertEquals(Languages.CHINESE, BookLanguages.recognize(TxtBook("他在 New York 住了三年，每天都去公园散步。".toByteArray(), "x")))
        assertEquals(Languages.CHINESE, BookLanguages.recognize(TxtBook("Chapter 1\nThe rain was falling.".toByteArray(), "x")))
    }

    @Test
    fun theAppReadsChineseOnly() {
        assertEquals(listOf(Languages.CHINESE), Languages.AVAILABLE)
        assertEquals(Languages.CHINESE, Languages.default)
        assertEquals(Languages.CHINESE, BookLanguages.detect(TxtBook("第一章 雨夜\n那天晚上一直在下雨。".toByteArray(), "x")))
    }

    /** The language of a restored book: the copy's record wins; without one the book is Chinese. */
    @Test
    fun restoredLanguage() {
        // The copy says it: the book is not even opened.
        assertEquals(Languages.CHINESE.tag, BookLanguages.restoredTag(Languages.CHINESE.tag) { error("the copy says it") })
        assertEquals("es-ES", BookLanguages.restoredTag("es-ES") { error("the copy says it") })
        assertEquals(Languages.CHINESE.tag, BookLanguages.restoredTag(null) { TxtBook("第一章 雨夜\n那天晚上一直在下雨。".toByteArray(), "x") })
        // A book that cannot be read is Chinese (every book from before languages existed).
        assertEquals(Languages.CHINESE.tag, BookLanguages.restoredTag(null) { null })
    }

    @Test
    fun chineseOwnsItsWords() {
        val zh = Languages.CHINESE.ownsWord
        assertEquals(true, zh("你好"))
        assertEquals(false, zh("hablar"))
        assertEquals(true, Languages.CHINESE.isWordChar('中'))
        assertEquals(false, Languages.CHINESE.isWordChar('é'))
        assertEquals(Languages.CHINESE.tag, Languages.legacyOf("你好"))
        assertEquals("es-ES", Languages.legacyOf("come"))
    }

    /** Days are kept under the plain date; rows of other languages from Amauta Reader backups are skipped. */
    @Test
    fun daysAreKeptUnderThePlainDate() {
        val rows = listOf(DailyActivity(20261109, readMillis = 1), DailyActivity(1_020_261_109, readMillis = 2),
            DailyActivity(2_020_261_109, readMillis = 3), DailyActivity(120_261_109, readMillis = 4))
        assertEquals(listOf(20261109 to 1L), LanguageDays.own(rows).map { it.day to it.readMillis })
        assertEquals(20261109, LanguageDays.key(20261109))
        assertEquals(true, LanguageDays.isValidKey(20261109))
        assertEquals(false, LanguageDays.isValidKey(1_020_261_109))
        assertEquals(false, LanguageDays.isValidKey(120_261_109))
    }

    @Test
    fun foreignDaysAreDroppedFromBackups() {
        val date = 20261130
        val own = DailyActivity(LanguageDays.key(date), readMillis = 15, readChars = 40, pages = 2, reviews = 1)
        val other = DailyActivity(2_020_261_130, readMillis = 90, pages = 5)
        val backup = Backup(1, emptyList(), emptyList(), emptyList(), activity = listOf(own, other))
        val restored = BackupFormat.decode(BackupFormat.encode(backup)).activity.orEmpty()
        assertEquals(listOf(own), LanguageDays.own(restored))
        assertEquals(listOf(own), restored)
    }
}

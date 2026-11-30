package com.hanreader.app.lang

import android.content.Context
import com.hanreader.app.epub.BookSource
import com.hanreader.app.epub.EpubBlock
import com.hanreader.app.zh.isHan

/**
 * The language of each book, kept in the app's settings (book id -> tag), so the database schema
 * stays as it is. A book without a record is Chinese: every book from before languages existed.
 * The library shows only the books of [Languages.current].
 */
object BookLanguages {
    private const val PREFS = "book_languages"

    /** Bumped on every change, so the library refilters (a book's language is saved after its row). */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun of(context: Context, bookId: Long): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(bookId.toString(), null) ?: Languages.CHINESE.tag

    fun set(context: Context, bookId: Long, tag: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(bookId.toString(), tag).apply()
        changes.value++
    }

    /** After restoring a backup: exactly these languages (book id -> tag); other books are Chinese. */
    fun replaceAll(context: Context, languages: Map<Long, String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply {
            languages.forEach { (id, tag) -> putString(id.toString(), tag) }
        }.apply()
        changes.value++
    }

    fun remove(context: Context, bookId: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(bookId.toString()).apply()
    }

    /**
     * The language of a book restored from a backup: the copy's record when it has one; copies
     * from before languages existed have none, so the book's own text decides ([open] reads it);
     * a book that cannot be read is Chinese (every book from before languages existed).
     */
    fun restoredTag(recorded: String?, open: () -> BookSource?): String =
        recorded ?: open()?.use { recognize(it).tag } ?: Languages.CHINESE.tag

    /** The language a new book is read in: the one of its text, if this app reads it; else the one being read. */
    fun detect(book: BookSource): LanguageInfo =
        recognize(book).takeIf { it in Languages.AVAILABLE || it == Languages.current } ?: Languages.current

    /**
     * Japanese when a fair share of the letters are kana; Chinese when a good share of the letters in the first chapters are Chinese characters; else the
     * language with an alphabet whose commonest words ([LanguageInfo.markers]) the text uses most.
     */
    fun recognize(book: BookSource): LanguageInfo {
        var han = 0
        var kana = 0
        var letters = 0
        val alphabetic = Languages.ALL.filter { it.markers.isNotEmpty() }
        val hits = IntArray(alphabetic.size)
        val word = StringBuilder()
        fun endWord() {
            if (word.isEmpty()) return
            val w = word.toString().lowercase()
            alphabetic.forEachIndexed { i, l -> if (w in l.markers) hits[i]++ }
            word.setLength(0)
        }
        for (c in book.chapters.take(10)) {
            for (b in book.blocks(c.index)) {
                val t = (b as? EpubBlock.Text)?.text ?: continue
                for (ch in t) {
                    if (ch.isLetter()) {
                        letters++
                        if (ch.isHan()) { han++; endWord() }
                        else if (com.hanreader.app.ja.JaScript.isKana(ch)) { kana++; endWord() }
                        else word.append(ch)
                    } else endWord()
                }
                endWord()
                if (letters > 20_000) break
            }
            if (letters > 20_000) break
        }
        // Japanese writes its endings and particles in kana: a fair share of kana is never Chinese.
        if (letters > 0 && kana * 5 >= letters) return Languages.JAPANESE
        if (letters > 0 && han * 3 >= letters) return Languages.CHINESE
        val best = hits.indices.maxByOrNull { hits[it] } ?: return Languages.SPANISH
        return alphabetic[best]
    }
}

/**
 * Reading time, pages and reviews by day are kept per language in the same table (no schema
 * change): Chinese days under the date itself (20261109, as before), another language's days under
 * the date plus its offset (Spanish: 1 020 261 109). Statistics show the current language's days.
 */
object LanguageDays {
    private const val OFFSET = 1_000_000_000

    private fun index(l: LanguageInfo = Languages.current): Int = Languages.ALL.indexOf(l).coerceAtLeast(0)

    /** Backup validation must allow the language offset, as well as old Chinese dates. */
    fun isValidKey(day: Int): Boolean = day >= 0 && day / OFFSET in Languages.ALL.indices &&
        day % OFFSET in 19_000_101..29_991_231

    /** The stored key of [day] for the current language. */
    fun key(day: Int): Int = day + index() * OFFSET

    /** The current language's rows, with plain dates. */
    fun own(rows: List<com.hanreader.app.DailyActivity>): List<com.hanreader.app.DailyActivity> {
        val i = index()
        return rows.filter { it.day / OFFSET == i }.map { it.copy(day = it.day - i * OFFSET) }
    }
}

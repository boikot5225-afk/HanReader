package com.hanreader.app.lang

import android.content.Context
import com.hanreader.app.epub.BookSource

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

    /** HanReader reads Chinese only: every book is a Chinese one. */
    @Suppress("UNUSED_PARAMETER")
    fun recognize(book: BookSource): LanguageInfo = Languages.CHINESE
}

/**
 * Reading time, pages and reviews by day, under the date itself (20261109). Amauta Reader kept other
 * languages' days under the date plus an offset; such rows are not HanReader's and are skipped.
 */
object LanguageDays {
    private val dates = 19_000_101..29_991_231

    /** Backup validation: a plain date (days of other languages from Amauta backups are dropped). */
    fun isValidKey(day: Int): Boolean = day in dates

    /** The stored key of [day]. */
    fun key(day: Int): Int = day

    /** The rows of Chinese reading, with plain dates. */
    fun own(rows: List<com.hanreader.app.DailyActivity>): List<com.hanreader.app.DailyActivity> =
        rows.filter { it.day in dates }
}

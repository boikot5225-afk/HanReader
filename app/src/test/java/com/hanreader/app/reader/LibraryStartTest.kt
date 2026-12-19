package com.hanreader.app.reader

import com.hanreader.app.BookEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryStartTest {
    private val book = BookEntity(
        id = 1, title = "Три фонаря", author = "", fileName = "one.txt", chapterCount = 5,
        addedAt = 10L, lastOpenedAt = 30L, chapterIndex = 2
    )

    @Test fun continuePrefersTheLastReadBookEvenWhenTheNewestImportOrAnOlderBookIsFirst() {
        val recentImport = book.copy(id = 2, addedAt = 100L, lastOpenedAt = 0L)
        val older = book.copy(id = 3, lastOpenedAt = 20L)
        val books = listOf(recentImport, older, book)
        assertEquals(book, startBook(books))
        assertEquals(book, startBook(books.reversed()))
        assertEquals(recentImport, startBook(listOf(book.copy(lastOpenedAt = 0L), recentImport)))
        assertNull(startBook(emptyList()))
    }

    @Test fun openingTheFirstOrLastSectionDoesNotReportItAsCompleted() {
        assertEquals(0f, sectionPosition(book.copy(chapterCount = 1, chapterIndex = 0)), 0f)
        assertEquals(0f, sectionPosition(book.copy(chapterIndex = 0)), 0f)
        assertEquals(0.4f, sectionPosition(book), 0f)
        assertEquals("Раздел 3 из 5", sectionLabel(book))
        assertEquals(0.8f, sectionPosition(book.copy(chapterIndex = 4)), 0f)
    }

    @Test fun missingOrStaleBookMetadataDoesNotGenerateInvalidProgress() {
        assertEquals(0f, sectionPosition(book.copy(lastOpenedAt = 0L)), 0f)
        assertEquals("Ещё не открыта", sectionLabel(book.copy(lastOpenedAt = 0L)))
        assertEquals(0f, sectionPosition(book.copy(chapterCount = 0)), 0f)
        assertEquals(0f, sectionPosition(book.copy(chapterIndex = -1)), 0f)
        assertEquals("Раздел 5 из 5", sectionLabel(book.copy(chapterIndex = Int.MAX_VALUE)))
    }
}

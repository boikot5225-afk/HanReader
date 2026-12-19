package com.hanreader.app.reader

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.Backup
import com.hanreader.app.BookWord
import com.hanreader.app.KnownWord
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.LexiconViewModel
import com.hanreader.app.ReaderSave
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The backup file carries the whole library: books, positions, bookmarks, highlights, marks, sources. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FullBackupTest {
    /** A whole Chinese book is read with the Chinese dictionaries, which only the Chinese app packs. */
    @org.junit.Before
    fun onlyInTheChineseApp() {
        org.junit.Assume.assumeTrue(com.hanreader.app.lang.Languages.CHINESE in com.hanreader.app.lang.Languages.AVAILABLE)
    }

    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun waitFor(timeoutMs: Long = 60_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(20)
        }
    }

    private fun sampleBook(): File {
        val file = File(app.cacheDir, "sample.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""")
            put("content.opf", """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>雨夜</dc:title></metadata><manifest>
                <item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>""")
            put("a.xhtml", "<html><body><h1>第一章</h1><p>那天晚上一直在下雨。他站在门口，等一个不会来的人。</p><p>门开了，老板看了他一眼。</p></body></html>")
        }
        return file
    }

    /** The database outlives a test in this JVM: leave it empty for the next test class. */
    @org.junit.After
    fun cleanUp() = runBlocking {
        val db = LexiconDatabase.get(app)
        db.knownWordDao().removeAll()
        db.bookDao().deleteAll()
        db.cardDao().replaceAll(emptyList(), emptyList())
        db.statsDao().clearDays()
        db.wordHistoryDao().clearAll()
        app.getSharedPreferences("word-history", 0).edit().clear().commit()
        Unit
    }

    @Test
    fun libraryRoundTrip() {
        // Cache tests can leave synthetic book rows without files in the shared Robolectric DB.
        cleanUp()
        val reader = ReaderViewModel(app)
        var imported: Result<Long>? = null
        reader.importBook(Uri.fromFile(sampleBook())) { imported = it }
        waitFor { imported != null }
        val bookId = imported!!.getOrThrow()
        reader.openBook(bookId)
        waitFor { reader.open.value?.chapter != null }
        val chapter = reader.open.value!!.chapter!!
        val db = LexiconDatabase.get(app)
        reader.savePosition(0, 2, 5)
        reader.addBookmark(chapter, 1)
        reader.addHighlight(chapter, 1, 0, 6, 2)
        reader.setKnown("下雨", false)
        var saved: Result<Boolean>? = null
        reader.saveWord(ReaderSave("老板", "lǎobǎn", "хозяин", "门开了，老板看了他一眼。", bookId, "雨夜", 0, "第一章"), { saved = it })
        waitFor { saved != null && runBlocking { db.highlightDao().all().size == 1 && db.bookmarkDao().all().size == 1 } }
        runBlocking { db.bookDao().insertWords(listOf(BookWord(bookId, "老板", 1, 0, ignored = true))) }
        waitFor { runBlocking { db.bookDao().get(bookId)!!.charOffset == 5 } }
        val highlight = runBlocking { db.highlightDao().all().single() }
        runBlocking {
            db.highlightDao().update(highlight.copy(entityName = "夜晚", contextQuote = "那天晚上一直在下雨。"))
            db.highlightDao().insert(com.hanreader.app.Highlight(bookId = bookId, chapterIndex = -1, blockIndex = 0,
                startChar = 0, endChar = 0, color = 2, note = "Вечер и ночь", text = "夜晚", chapterTitle = "Во всей книге"))
            db.statsDao().addReading(20261105, 600_000, 2_000)
            db.statsDao().putProgress(com.hanreader.app.BookProgress(bookId, 20261104, 54))
            db.statsDao().putProgress(com.hanreader.app.BookProgress(bookId, 20261105, 61))
        }

        // Export.
        val lexicon = LexiconViewModel(app)
        val historySpans = chapter.blocks.mapIndexedNotNull { index, b ->
            (b as? ReaderBlock.Text)?.let { WikiVisibleSpan(index, 0, it.text.length) }
        }
        val historyBatch = WordHistory.batch(EncounterSource("book:$bookId", "雨夜", bookId), chapter, historySpans, reader.engine.value!!)
        runBlocking {
            db.wordHistoryDao().record(historyBatch, lookup = true)
            db.wordHistoryDao().record(WordHistory.batch(EncounterSource("wiki:zh:42", "Статья"), chapter, historySpans, reader.engine.value!!))
        }
        app.getSharedPreferences("word-history", 0).edit().putBoolean("enabled", false).commit()
        val historyBefore = runBlocking { db.wordHistoryDao().snapshot() }
        assertTrue(historyBefore.words.isNotEmpty())
        val cardId = runBlocking { db.cardDao().allCards().first().id }
        val picture = com.hanreader.app.images.CardImageStore.get(app).file(cardId)
        picture.parentFile!!.mkdirs()
        val loopback = System.getenv("AMAUTA_TEST_LOOPBACK")
        // In the disposable cloud test, exercise both a full 2 MiB block and a short final block.
        val original = if (loopback == null) "original".toByteArray()
            else kotlin.random.Random(239).nextBytes(2 * 1024 * 1024 + 256 * 1024 + 91)
        picture.writeBytes(original)
        val out = File(app.cacheDir, "copy.zip")
        var exported: Result<Int>? = null
        lexicon.exportBackup(Uri.fromFile(out)) { exported = it }
        waitFor { exported != null }
        assertEquals(runBlocking { db.cardDao().allCards().size }, exported!!.getOrThrow())
        ZipFile(out).use { z -> assertTrue(z.entries().toList().map { it.name }.containsAll(listOf("backup.json", "books/" + runBlocking { db.bookDao().get(bookId)!!.fileName }))) }

        // Optional local-only integration test. Two fresh devices, one disposable PostgreSQL profile.
        val cloud = loopback?.let { endpoint ->
            require(endpoint.startsWith("http://127.0.0.1:"))
            val first = com.hanreader.app.CloudSync(app, System.getenv("AMAUTA_TEST_FIRST"), endpoint)
            val second = com.hanreader.app.CloudSync(app, System.getenv("AMAUTA_TEST_SECOND"), endpoint)
            runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                assertEquals(1L, first.push(0))
                assertEquals(1L, second.history().getLong("revision"))
                assertTrue(runCatching { second.push(0) }.isFailure)
                val appearance = app.getSharedPreferences("reader_appearance",0)
                val old = appearance.getString("ADAPTIVE.pinyin",null)
                appearance.edit().putString("ADAPTIVE.pinyin","OFF").commit()
                assertEquals(2L,second.push(1))
                // Simulate an independent handset by restoring its previous sync cursor.
                first.record(1)
                first.schedule(true,true)
                appearance.edit().putString("ADAPTIVE.pinyin","ALL").commit()
                assertTrue(runCatching { first.synchronize() }.isFailure)
                assertEquals("ALL",appearance.getString("ADAPTIVE.pinyin",null))
                assertEquals(1L,first.revision)
                appearance.edit().putString("ADAPTIVE.pinyin",old).commit()
                first.synchronize()
                assertEquals(2L,first.revision)
                assertEquals("OFF",appearance.getString("ADAPTIVE.pinyin",null))
                assertTrue(picture.readBytes().contentEquals(original))
                first.synchronize()
                assertEquals(2L, first.history().getLong("revision"))
                first.schedule(false)
                second.fetch(1)
            }
        }
        // Lose everything: the book (with its bookmarks and highlights), the marks.
        val fileName = runBlocking { db.bookDao().get(bookId)!!.fileName }
        runBlocking { db.bookDao().delete(bookId); db.knownWordDao().removeAll(); db.statsDao().clearDays() }
        runBlocking { db.wordHistoryDao().clearAll() }
        app.getSharedPreferences("word-history", 0).edit().putBoolean("enabled", true).commit()
        File(app.filesDir, "books/$fileName").delete()

        // Restore.
        picture.writeText("replacement")
        fun readFile(): Backup {
            var read: Result<Backup>? = null
            lexicon.readBackup(Uri.fromFile(out)) { read = it }
            waitFor { read != null }
            return read!!.getOrThrow()
        }
        val backup = cloud ?: readFile()
        assertEquals(1, backup.library!!.books.size)
        assertEquals(historyBefore.copy(enabled = false), backup.wordHistory)
        var restored: Result<Unit>? = null
        // Abort at the very end, after the filesystem swaps and preference writes.
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TABLE IF NOT EXISTS amauta_restore (id INTEGER PRIMARY KEY, token TEXT NOT NULL)")
        sql.execSQL("CREATE TRIGGER fail_restore BEFORE INSERT ON amauta_restore BEGIN SELECT RAISE(ABORT, 'forced'); END")
        try {
            lexicon.restoreBackup(backup) { restored = it }
            waitFor { restored != null }
            assertTrue(restored!!.isFailure)
            assertTrue(backup.stagingDir?.exists() == false)
            assertEquals("replacement", picture.readText())
            assertTrue(!File(app.filesDir, "books/$fileName").exists())
            assertEquals(null, runBlocking { db.bookDao().get(bookId) })
            assertTrue(app.getSharedPreferences("word-history", 0).getBoolean("enabled", false))
        } finally {
            sql.execSQL("DROP TRIGGER fail_restore")
        }
        restored = null
        // A failed attempt discards its extracted files. Retry from the unaffected archive.
        val retry = readFile()
        lexicon.restoreBackup(retry) { restored = it }
        waitFor { restored != null }
        restored!!.getOrThrow()
        assertTrue(retry.stagingDir?.exists() == false)
        assertTrue(picture.readBytes().contentEquals(original))
        assertEquals(historyBefore, runBlocking { db.wordHistoryDao().snapshot() })
        assertEquals(false, app.getSharedPreferences("word-history", 0).getBoolean("enabled", true))
        runBlocking { db.wordHistoryDao().record(historyBatch) }
        assertEquals(historyBefore, runBlocking { db.wordHistoryDao().snapshot() })

        val book = runBlocking { db.bookDao().get(bookId) }!!
        assertEquals(listOf(0, 2, 5), listOf(book.chapterIndex, book.blockIndex, book.charOffset))
        assertTrue(File(app.filesDir, "books/$fileName").isFile)
        assertEquals(1, runBlocking { db.bookmarkDao().observe(bookId).first() }.size)
        val restoredHighlights = runBlocking { db.highlightDao().observe(bookId).first() }
        val h = restoredHighlights.single { it.chapterIndex >= 0 }
        assertEquals(listOf(highlight.startChar, highlight.endChar, highlight.color, highlight.text), listOf(h.startChar, h.endChar, h.color, h.text))
        assertEquals("夜晚", h.entityName); assertEquals("那天晚上一直在下雨。", h.contextQuote)
        val knowledge = BookKnowledge.entries(bookId, restoredHighlights).single()
        assertEquals("夜晚", knowledge.record.text); assertEquals(h, knowledge.quotes.single())
        assertEquals(listOf("老板"), runBlocking { db.bookDao().ignoredWords(bookId) })
        assertEquals(KnownWord("下雨", ReaderViewModel.UNKNOWN).source, runBlocking { db.knownWordDao().all() }.single().source)
        val source = runBlocking { db.cardDao().allSources() }.single { it.sentence.contains("老板") }
        assertEquals("门开了，老板看了他一眼。", source.sentence)
        assertEquals(2_000, runBlocking { db.statsDao().allDays() }.single { it.day == 20261105 }.readChars)
        // Progress is daily. Background analysis may also have captured today's reading.
        val restoredDays = runBlocking { db.statsDao().allProgress() }.filter { it.bookId == bookId }
        assertEquals(54, restoredDays.single { it.day == 20261104 }.percent)
        assertEquals(61, restoredDays.single { it.day == 20261105 }.percent)
        assertEquals(backup.library!!.progress.filter { it.bookId == bookId }.sortedBy { it.day },
            restoredDays.sortedBy { it.day })
        // The restored book opens.
        val again = ReaderViewModel(app)
        again.openBook(bookId)
        waitFor { again.open.value?.chapter != null || again.open.value?.error != null }
        assertEquals(null, again.open.value!!.error)
    }
}

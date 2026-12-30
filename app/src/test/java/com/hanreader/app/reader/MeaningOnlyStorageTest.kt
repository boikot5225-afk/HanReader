package com.hanreader.app.reader

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.Backup
import com.hanreader.app.BackupArchive
import com.hanreader.app.KnownWord
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.lang.Languages
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeaningOnlyStorageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val dao = LexiconDatabase.get(app).knownWordDao()

    /** The database is one for all classes of a test worker: leave no marks for the next class. */
    @org.junit.After fun clearMarks() = runBlocking { dao.removeAll() }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < end) { "The mark did not reach the main thread" }
            Thread.sleep(10)
        }
    }

    @Test fun manualAndMeaningOnlyCanUndoBackToAnExplicitUnknown() {
        val before = Languages.current
        try {
            Languages.current = Languages.CHINESE
            val vm = ReaderViewModel(app)
            val unknown = KnownWord("行", ReaderViewModel.UNKNOWN, 123L, Languages.CHINESE.tag)
            runBlocking { dao.put(unknown) }
            var previous: KnownWord? = null
            var meaning: KnownWord? = null
            vm.markMeaningWithUndo("行") { old, next -> previous = old; meaning = next }
            waitFor { meaning != null }
            assertEquals(unknown, previous)
            assertEquals(MEANING_ONLY, meaning!!.source)
            assertTrue(runBlocking { dao.observeMeaningOnly(unknown.language).first().contains("行") })
            var previousMeaning: KnownWord? = null
            var manual: KnownWord? = null
            vm.markWithUndo("行") { old, next -> previousMeaning = old; manual = next }
            waitFor { manual != null }
            assertEquals(meaning, previousMeaning)
            assertEquals("manual", manual!!.source)
            assertFalse(runBlocking { dao.observeMeaningOnly(unknown.language).first().contains("行") })
            var restored = false
            vm.undoMark(previousMeaning, manual!!) { restored = true }
            waitFor { restored }
            assertEquals(meaning, runBlocking { dao.markForUndo(unknown.language, "行") })
            restored = false
            vm.undoMark(previous, meaning!!) { restored = true }
            waitFor { restored }
            assertEquals(unknown, runBlocking { dao.markForUndo(unknown.language, "行") })
        } finally {
            Languages.current = before
        }
    }

    @Test fun theArchiveUsedByCloudAndLocalBackupPreservesSourcesPerLanguage() = runBlocking {
        val zh = Languages.CHINESE.tag
        val ja = Languages.JAPANESE.tag
        val marks = listOf(KnownWord("生", MEANING_ONLY, 1L, ja), KnownWord("生", "manual", 2L, zh))
        dao.replaceAll(marks)
        dao.setLevelMarks(listOf(KnownWord("生", "ja-JP:3", 3L, ja)), "ja-JP:")
        assertEquals(listOf("生"), dao.observeWords(ja).first())
        assertEquals(listOf("生"), dao.observeMeaningOnly(ja).first())
        assertTrue(dao.observeMeaningOnly(zh).first().isEmpty())
        val staging = File(app.cacheDir, "meaning-only-restore")
        for (date in listOf(0L, 123L)) {
            val data = Backup(date, emptyList(), emptyList(), emptyList(), knownWords = dao.all())
            val out = ByteArrayOutputStream()
            BackupArchive.write(out, data, app.filesDir)
            val restored = BackupArchive.read(out.toByteArray().inputStream(), staging)
            assertEquals(marks.toSet(), restored.knownWords.orEmpty().toSet())
        }
    }
}

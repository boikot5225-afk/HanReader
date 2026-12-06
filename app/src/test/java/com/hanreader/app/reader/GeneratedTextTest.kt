package com.hanreader.app.reader

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.ai.AiClient
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.AiKeyVault
import com.hanreader.app.ai.AiReply
import com.hanreader.app.ai.AiSettings
import com.hanreader.app.ai.ContextAi
import com.hanreader.app.ai.GeneratedChapter
import com.hanreader.app.ai.GeneratedText
import com.hanreader.app.ai.TextGenre
import com.hanreader.app.ai.TextLength
import com.hanreader.app.ai.TextModel
import com.hanreader.app.ai.TextSpec
import com.hanreader.app.epub.EpubBook
import com.hanreader.app.lang.BookLanguages
import com.hanreader.app.lang.Languages
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeneratedTextTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val spec = TextSpec(Languages.CHINESE.tag, "HSK 3.0 4", TextGenre.DETECTIVE, TextLength.SHORT, "Ключ от станции")
    private val first = GeneratedChapter("车站的钥匙", listOf("我到了车站。", "长椅上有「A & B」<牌子>。"), "我找到了钥匙。")
    private val next = GeneratedChapter("盒子里", listOf("我用钥匙打开了小盒子。"), "我在车站找到钥匙，用它打开了盒子。")

    @Test fun savesGeneratedTextAsAReadableBookAndAppendsAChapterUsingStoredContext() = runBlocking {
        val oldLanguage = Languages.current
        val db = LexiconDatabase.get(app).bookDao()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val aiSettings = AiSettings(app, AiKeyVault(app) { key })
        aiSettings.vault.save("fake-api-key")
        aiSettings.refresh()
        aiSettings.update(aiSettings.config.value.copy(consent = true, enabled = true, limit = 4))
        val calls = ArrayList<Pair<String, JSONObject>>()
        var output = AiReply(GeneratedText.writeChapter(first).toString(), 100, true)
        val ai = ContextAi(app, aiSettings, AiClient { _, model, payload -> calls += model to payload; output })
        var savedId: Long? = null
        val files = File(app.filesDir, "books")
        try {
            Languages.current = Languages.CHINESE
            val vm = ReaderViewModel(app, ai)
            val (id, start) = vm.generateReading(spec, null, TextModel.PRO)
            savedId = id
            assertEquals(0, start)
            val row = checkNotNull(db.get(id))
            val firstFile = File(files, row.fileName)
            assertEquals(Languages.CHINESE.tag, BookLanguages.of(app, id))
            EpubBook(firstFile).use { book ->
                assertEquals(first.title, book.title)
                assertEquals(1, book.chapters.size)
                assertEquals(first.paragraphs, book.blocks(0).map { (it as com.hanreader.app.epub.EpubBlock.Text).text })
            }
            val original = GeneratedBook.read(firstFile)
            assertEquals(spec, original.spec)
            assertEquals(TextModel.PRO.id, calls.single().first)
            assertFalse(calls.single().second.has("previous_ending"))

            output = AiReply("{}", 20, false)
            val reopened = ReaderViewModel(app, ai)
            val failed = runCatching { reopened.generateReading(null, id, TextModel.FLASH) }
            assertTrue(failed.exceptionOrNull() is AiFailure)
            assertEquals(row.fileName, db.get(id)?.fileName)
            assertEquals(listOf(first), GeneratedBook.read(firstFile).chapters)

            output = AiReply(GeneratedText.writeChapter(next).toString(), 140, true)
            assertEquals(id to 1, reopened.generateReading(null, id, TextModel.FLASH))
            val updated = checkNotNull(db.get(id))
            assertEquals(2, updated.chapterCount)
            assertFalse(firstFile.exists())
            val updatedFile = File(files, updated.fileName)
            assertEquals(original.copy(chapters = listOf(first, next)), GeneratedBook.read(updatedFile))
            EpubBook(updatedFile).use { book ->
                assertEquals(listOf("OEBPS/chapter-1.xhtml", "OEBPS/chapter-2.xhtml"), book.chapters.map { it.path })
                assertEquals(listOf(first.title, next.title), book.toc.map { it.title })
            }
            val (model, payload) = calls.last()
            assertEquals(TextModel.FLASH.id, model)
            assertEquals(spec.level, payload.getString("level"))
            assertEquals(spec.genre.label, payload.getString("genre"))
            assertEquals(2, payload.getInt("chapter_number"))
            assertEquals(first.synopsis, payload.getString("synopsis_so_far"))
            assertEquals(first.paragraphs.joinToString("\n\n"), payload.getString("previous_ending"))
            assertEquals(3, ai.repository.usage.value.requests)
            assertEquals(260L, ai.repository.usage.value.tokens)
            aiSettings.update(aiSettings.config.value.copy(limit = 3))
            val limited = runCatching { reopened.generateReading(null, id, TextModel.PRO) }
            assertTrue(limited.exceptionOrNull() is AiFailure)
            assertEquals(3, calls.size)
            assertEquals(updated.fileName, db.get(id)?.fileName)
        } finally {
            savedId?.let { id ->
                db.get(id)?.let { File(files, it.fileName).delete() }
                db.delete(id)
                BookLanguages.remove(app, id)
            }
            aiSettings.vault.delete()
            Languages.current = oldLanguage
        }
        Unit
    }

    @Test fun usesTheHskScale() {
        assertEquals("HSK 3.0 7–9", GeneratedText.levels("zh-CN", HskSystem.HSK3).last())
        assertEquals("HSK 2.0 6", GeneratedText.levels("zh-CN", HskSystem.HSK2).last())
        assertTrue(spec.level in GeneratedText.levels(spec.language, HskSystem.HSK3))
    }

    @Test fun rejectsAChapterWithoutChineseCharacters() {
        val chapter = first.copy(paragraphs = listOf("Ana encontró una llave."))
        val reply = AiReply(GeneratedText.writeChapter(chapter).toString(), 100, true)
        assertThrows(AiFailure::class.java) { GeneratedText.parse(reply, spec) }
        assertEquals(first, GeneratedText.parse(AiReply(GeneratedText.writeChapter(first).toString(), 100, true), spec))
    }
}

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
    private val spec = TextSpec(Languages.JAPANESE.tag, "JLPT N4", TextGenre.DETECTIVE, TextLength.SHORT, "Ключ от станции")
    private val first = GeneratedChapter("駅の鍵", listOf("駅に着いた。", "ベンチに「A & B」<札>があった。"), "鍵を見つけた。")
    private val next = GeneratedChapter("箱の中", listOf("鍵で小さな箱を開けた。"), "駅で鍵を見つけ、それで箱を開けた。")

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
            Languages.current = Languages.JAPANESE
            val vm = ReaderViewModel(app, ai)
            val (id, start) = vm.generateReading(spec, null, TextModel.PRO)
            savedId = id
            assertEquals(0, start)
            val row = checkNotNull(db.get(id))
            val firstFile = File(files, row.fileName)
            assertEquals(Languages.JAPANESE.tag, BookLanguages.of(app, id))
            EpubBook(firstFile).use { book ->
                assertEquals(first.title, book.title)
                assertEquals(1, book.chapters.size)
                assertEquals(first.paragraphs, book.blocks(0).map { (it as com.hanreader.app.epub.EpubBlock.Text).text })
            }
            val original = GeneratedBook.read(firstFile)
            assertEquals(spec, original.spec)
            assertEquals(TextModel.PRO.id, calls.single().first)
            assertFalse(calls.single().second.has("previous_ending"))
            val writingGuide = calls.single().second.getString("writing_guide")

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
            assertEquals(writingGuide, payload.getString("writing_guide"))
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

    @Test fun usesTheReadingLevelScaleOfTheCurrentLanguage() {
        assertEquals(listOf("JLPT N5", "JLPT N4", "JLPT N3", "JLPT N2", "JLPT N1"), GeneratedText.levels("ja-JP", HskSystem.HSK3))
        assertEquals("HSK 3.0 7–9", GeneratedText.levels("zh-CN", HskSystem.HSK3).last())
        assertEquals("HSK 2.0 6", GeneratedText.levels("zh-CN", HskSystem.HSK2).last())
        assertEquals("A1", GeneratedText.levels("es-ES", HskSystem.HSK3).first())
        assertEquals("C2", GeneratedText.levels("en-US", HskSystem.HSK3).last())
    }

    @Test fun usesDifferentWritingGuidesAndAcceptsMixedJapaneseAtEveryJlptLevel() {
        val examples = mapOf(
            "JLPT N5" to "学校の前に男の人がいました。小さい犬と山へ行きました。",
            "JLPT N4" to "駅で友だちと待ち合わせをしてから、図書館に行くことにした。",
            "JLPT N3" to "大雨の影響で電車が遅れたため、到着が遅くなると連絡した。",
            "JLPT N2" to "現場の状況を考慮すると、方針を改めるという判断には妥当性がある。",
            "JLPT N1" to "古びた日記をひもとくうち、記憶にひそむ都合のよい脚色が露わになった。"
        )
        assertEquals(examples.keys.toList(), GeneratedText.levels(spec.language, HskSystem.HSK3))
        val guides = examples.map { (level, body) ->
            val levelSpec = spec.copy(level = level)
            // Some titles are naturally written entirely in kana.
            val chapter = first.copy(title = "さがしもの", paragraphs = listOf(body))
            assertEquals(chapter, GeneratedText.parse(AiReply(GeneratedText.writeChapter(chapter).toString(), 100, true), levelSpec))
            GeneratedText.payload(levelSpec).getString("writing_guide")
        }
        assertEquals(examples.size, guides.toSet().size)
        assertTrue(guides.first().contains("学校"))
        assertFalse(GeneratedText.payload(spec.copy(language = Languages.CHINESE.tag)).has("writing_guide"))
    }

    @Test fun rejectsKanaOnlyAndNearlyKanaOnlyProseEvenWithKanjiInTheTitle() {
        val n5 = spec.copy(level = "JLPT N5")
        val kanaSentence = "そこにおとこのひとがひとりすわっていました。"
        val paragraphs = listOf(kanaSentence, "男のひとがいました。" + kanaSentence.repeat(4))
        for (body in paragraphs) {
            val chapter = first.copy(title = "駅の鍵", paragraphs = listOf(body))
            val reply = AiReply(GeneratedText.writeChapter(chapter).toString(), 100, true)
            val failure = assertThrows(AiFailure::class.java) { GeneratedText.parse(reply, n5) }
            assertTrue(failure.message.orEmpty().contains("каной"))
        }
    }
}

package com.hanreader.app.ai

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.*
import com.hanreader.app.lang.*
import com.hanreader.app.reader.*
import com.hanreader.app.zh.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiLanguagesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: LexiconDatabase
    private val zh by lazy { ZhEngine(ZhSegmenterTest.dict, 0, russian = mapOf("银行" to "банк", "门口" to "вход", "回来" to "возвращаться"),
        script = ZhScript.parse(File("src/main/assets/zh/script.tsv").inputStream())) }
    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(app, LexiconDatabase::class.java).allowMainThreadQueries().build()
        db.bookDao().insert(BookEntity(id = 1, title = "Fixture", author = "", fileName = "test.epub", chapterCount = 1))
        Unit
    }
    @After fun cleanup() { db.close() }
    private fun chapter(text: String, engine: LanguageModule): ChapterContent {
        val p = engine.chapter(listOf(text), TextOptions())(text)
        return ChapterContent(0, "Test", listOf(ReaderBlock.Text(p.text, false, p.tokens, p.shown)), 0, p.text.length)
    }
    private fun fragment(text: String, engine: LanguageModule, variant: String = "ANY", manual: Map<String, String> = emptyMap()) =
        AiContext.build(1, chapter(text, engine), 0, "chapter.xhtml", engine, manual, variant)!!
    private fun response(f: AiFragment, target: String, translation: String, span: String? = null): String {
        val results = JSONArray()
        for (t in f.terms) {
            val correct = t.original == target
            val r = JSONObject().put("term_id", t.id).put("original", t.original).put("current_translation", t.base)
                .put("needs_correction", correct).put("suggested_translation", if (correct) translation else JSONObject.NULL)
                .put("explanation", JSONObject.NULL).put("confidence", "high")
            if (correct && span != null) {
                val start = f.text.indexOf(span)
                r.put("span", JSONObject().put("start", start).put("end", start + span.length).put("text", span))
            }
            results.put(r)
        }
        return JSONObject().put("results", results).toString()
    }

    @Test fun chinesePreservesTraditionalSourceAndPinyinAndDoesNotMistakeReadingsForPhrases() {
        val text = "他站在銀行門口。"
        val f = fragment(text, zh, "LATAM")
        assertEquals("zh-CN", f.language); assertEquals(text, f.json().getString("paragraph"))
        assertEquals("ANY", f.variant)
        val bank = f.terms.first { it.lemma == "银行" }
        assertEquals("銀行", bank.original)
        assertTrue(bank.reading!!.contains("háng"))
        assertEquals(2, bank.end - bank.start)
        val rows = AiContext.validate(response(f, "銀行", "банк"), f, "deepseek-flash")
        assertEquals(rows, AiContext.applicable(f, rows, "deepseek-flash"))
        val b = chapter(text, zh).blocks[0] as ReaderBlock.Text
        val originalTokens = b.tokens.toList()
        val glosses = hashMapOf<String, String>()
        AiContext.overlay(glosses, b, 0, rows, false)
        assertEquals("банк", glossOf(glosses, b.tokens.first { it.text == "银行" }, 0))
        assertEquals(originalTokens, b.tokens); assertEquals(text, b.shown)
    }

    @Test fun readingOnlyCorrectionUpdatesToneColorsAndCanBeUndoneWithoutReplacingTheGloss() = runBlocking {
        val text = "他站在銀行門口。"
        val sourceChapter = chapter(text, zh)
        val sourceBlock = sourceChapter.blocks.first() as ReaderBlock.Text
        val block = sourceBlock.copy(tokens = sourceBlock.tokens.map {
            if (it.text == "银行") it.copy(pinyin = "yínxíng", syllables = listOf("yín", "xíng")) else it
        })
        val original = sourceChapter.copy(blocks = listOf(block))
        val word = block.tokens.single { it.text == "银行" }
        val f = AiContext.build(1, original, 0, "chapter.xhtml", zh, emptyMap(), "ANY")!!
            .let { built -> built.copy(terms = built.terms.filter { it.original == "銀行" }) }
        val term = f.terms.single()
        val answer = JSONObject(response(f, "", "")).apply {
            getJSONArray("results").getJSONObject(0).put("suggested_pinyin", "yín háng").put("confidence", "medium")
        }
        val config = AiConfig(enabled = true, automatic = true, consent = true, hasKey = true)
        val repo = AiRepository(db, AiClient { _, _, _ -> AiReply(answer.toString(), 10, true) }, { config }, { "test-key" })
        val proposal = repo.check(f, false) { true }.single()
        assertNull(proposal.translation)
        assertEquals("proposed", proposal.state)
        assertEquals(original, AiPinyin.chapter(original, listOf(proposal)))
        repo.setState(proposal.cacheKey, "accepted")
        val accepted = db.aiCheckDao().all().single()
        val revised = (AiPinyin.chapter(original, listOf(accepted)).blocks.first() as ReaderBlock.Text)
            .tokens.single { it.text == word.text }
        assertEquals(listOf("yín", "háng"), revised.syllables)
        assertEquals("yínháng", revised.pinyin)
        assertEquals("банк", glossOf(mapOf(word.glossKey to "банк"), revised, 0))
        assertEquals(word.display, revised.display)
        assertEquals(word.start, revised.start)
        val backup = Backup(1, emptyList(), emptyList(), emptyList(),
            library = LibraryBackup(db.bookDao().all(), emptyList(), emptyList(), emptyList()), aiChecks = listOf(accepted))
        assertEquals(listOf(accepted), BackupFormat.decode(BackupFormat.encode(backup)).aiChecks)
        repo.setState(accepted.cacheKey, "rejected")
        assertEquals(original, AiPinyin.chapter(original, db.aiCheckDao().all()))
        assertEquals(term.original, accepted.original)
    }

    @Test fun aConstructionCorrectsTheReadingOfEachOfItsWords() {
        val text = "他借钱不还。"
        val sourceChapter = chapter(text, zh)
        val sourceBlock = sourceChapter.blocks.first() as ReaderBlock.Text
        assertTrue(sourceBlock.tokens.any { it.text == "不" } && sourceBlock.tokens.any { it.text == "还" })
        // The reading the dictionary would give 还 alone, before the context rule.
        val block = sourceBlock.copy(tokens = sourceBlock.tokens.map {
            if (it.text == "还") it.copy(pinyin = "hái", syllables = listOf("hái")) else it
        })
        val original = sourceChapter.copy(blocks = listOf(block))
        val f = AiContext.build(1, original, 0, "chapter.xhtml", zh, emptyMap(), "ANY")!!
            .let { built -> built.copy(terms = built.terms.filter { it.original == "不" }) }
        val answer = JSONObject(response(f, "不", "не возвращать", span = "不还")).apply {
            getJSONArray("results").getJSONObject(0).put("suggested_pinyin", "bù huán")
        }
        val row = AiContext.validate(answer.toString(), f, "deepseek-flash").single()
        assertEquals("不还", row.original); assertEquals("bù huán", row.pinyin); assertEquals("accepted", row.state)
        val tokens = (AiPinyin.chapter(original, listOf(row)).blocks.first() as ReaderBlock.Text).tokens
        assertEquals("huán", tokens.single { it.text == "还" }.pinyin)
        assertEquals("bù", tokens.single { it.text == "不" }.pinyin)
    }

    @Test fun chineseConstructionWithoutSpacesGetsOneHintAndCannotOverwriteManualPhrase() {
        val f = fragment("他终于回来了。", zh)
        val rows = AiContext.validate(response(f, "回来", "вернулся", "回来了"), f, "deepseek-flash")
        val b = chapter(f.text, zh).blocks[0] as ReaderBlock.Text
        val glosses = hashMapOf<String, String>()
        AiContext.overlay(glosses, b, 0, rows, false)
        assertEquals("вернулся", glossOf(glosses, b.tokens.first { it.text == "回来" }, 0))
        assertNull(glossOf(glosses, b.tokens.first { it.text == "了" }, 0))
        val manual = fragment(f.text, zh, manual = mapOf("回来了" to "ручное выражение"))
        assertFalse(manual.terms.any { it.original in setOf("回来", "了") })
        assertTrue(AiContext.applicable(manual, rows, "deepseek-flash").isEmpty())
    }

    @Test fun manuallySelectedChineseRangeKeepsItsReadingAndReappliesAfterReopening() {
        val text = "他终于回来了。"
        val ch = chapter(text, zh)
        val full = fragment(text, zh)
        val start = text.indexOf("回来")
        val end = text.indexOf("了") + 1
        val selected = AiContext.build(1, ch, 0, "chapter.xhtml", zh, emptyMap(), "ANY", range = start until end)!!
        assertEquals("回来了", selected.terms.single().original)
        assertTrue(selected.terms.single().reading!!.contains("huí"))
        val rows = AiContext.validate(response(selected, "回来了", "вернулся"), selected, "model")
        assertEquals(rows, AiContext.applicable(full, rows, "model"))
    }

    @Test fun languageAndChineseReadingArePartOfCacheIdentity() {
        val chinese = fragment("銀行", zh)
        assertNotEquals(chinese.contextHash, chinese.copy(language = "es-ES").contextHash)
        val t = chinese.terms.single()
        assertNotEquals(chinese.key(t, "model"), chinese.key(t.copy(reading = "wrong"), "model"))
    }

    @Test fun manualValuesProtectChineseAndChineseTokenCannotBeSplit() {
        assertNull(AiContext.build(1, chapter("銀行", zh), 0, "chapter.xhtml", zh, mapOf("银行" to "ручное"), "ANY"))
        val f = fragment("銀行", zh)
        val root = JSONObject(response(f, "銀行", "банк"))
        root.getJSONArray("results").getJSONObject(0).put("span", JSONObject().put("start", 0).put("end", 1).put("text", "銀"))
        // A quote of part of a word is widened to the whole word, never splits it.
        assertEquals("銀行", AiContext.validate(root.toString(), f, "model").single().original)
    }
}

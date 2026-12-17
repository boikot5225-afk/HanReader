package com.hanreader.app.ai

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.BookEntity
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.lang.*
import com.hanreader.app.reader.*
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Protocol variants, not a live model-quality test. All source sentences are fixtures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiResponseTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: LexiconDatabase
    private val fileName = "ai-response-test.db"
    private var calls = 0
    private val config = AiConfig(enabled = true, automatic = true, consent = true, hasKey = true)
    private object MissingDictionary : LanguageModule {
        override val info = Languages.SPANISH
        override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText = { error("unused") }
        override fun glossShort(word: String, reading: String?): String? = null
        override fun cardTranslation(word: String, reading: String?): String? = null
    }
    private fun openDb() = Room.databaseBuilder(app, LexiconDatabase::class.java, fileName)
        .addMigrations(*LexiconDatabase.MIGRATIONS).allowMainThreadQueries().build()
    @Before fun setup() = runBlocking {
        app.deleteDatabase(fileName); db = openDb()
        db.bookDao().insert(BookEntity(id = 7, title = "Fixture", author = "", fileName = "fixture.epub", chapterCount = 1))
        Unit
    }
    @After fun cleanup() { db.close(); app.deleteDatabase(fileName) }
    private fun fragment(text: String = "Su apodo es Mataamigos.", target: String = "Mataamigos", start: Int = text.indexOf(target)): AiFragment {
        val tokens = Regex("\\p{L}+|\\s+|[^\\p{L}\\s]").findAll(text).map {
            RToken(it.value, "", if (it.value.first().isLetter()) TokenKind.HAN else TokenKind.PUNCT,
                it.range.first, it.range.last + 1, true)
        }.toList()
        val chapter = ChapterContent(0, "Fixture", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
        return AiContext.build(7, chapter, 0, "chapter.xhtml", MissingDictionary, emptyMap(), "ANY",
            range = start until start + target.length)!!
    }
    private fun result(f: AiFragment, translation: String? = "Убийца друзей"): JSONObject {
        val t = f.terms.single()
        return JSONObject().put("term_id", t.id).put("original", t.original).put("current_translation", t.base)
            .put("needs_correction", translation != null).put("suggested_translation", translation ?: JSONObject.NULL)
            .put("explanation", JSONObject.NULL).put("confidence", "high")
    }
    private fun packet(row: JSONObject) = JSONObject().put("results", JSONArray().put(row)).toString()
    private fun parse(f: AiFragment, row: JSONObject) = AiContext.validate(packet(row), f, config.model)
    private fun repository(reply: () -> String) = AiRepository(db, AiClient { _, _, _ ->
        calls++; AiReply(reply(), 12, true)
    }, { config }, { "mock-key-no-account" })

    @Test fun nicknameWithNullEchoEmptyExplanationAndNullSpanPersistsWithoutAnotherPaidRequest() = runBlocking {
        val f = fragment()
        val template = f.json().getJSONObject("response_template").getJSONArray("results").getJSONObject(0)
        assertEquals(f.terms.single().id, template.getString("term_id"))
        assertFalse(template.has("original")); assertFalse(template.has("current_translation"))
        val row = result(f).put("current_translation", JSONObject.NULL).put("explanation", "").put("span", JSONObject.NULL)
        var repo = repository { packet(row) }
        val saved = repo.check(f, false) { true }
        assertEquals("Убийца друзей", saved.single().translation)
        assertEquals("", saved.single().base); assertNull(saved.single().explanation)
        db.close(); db = openDb(); repo = repository { error("cache was lost") }
        assertEquals(saved, repo.check(f, false) { true }); assertEquals(1, calls)
    }

    @Test fun numericModelOffsetsDoNotMoveTheRequestedNicknameOrRequireCountingEmoji() {
        val f = fragment("😀 Él dijo: Mataamigos.")
        for (span in listOf(
            JSONObject().put("text", "Mataamigos").put("start", 0).put("end", 10),
            JSONObject().put("text", "Mataamigos"),
            JSONObject().put("text", "Mataamigos").put("start", JSONObject.NULL).put("end", JSONObject.NULL))) {
            val saved = parse(f, result(f).put("span", span)).single()
            assertEquals(f.terms.single().start, saved.start)
            assertEquals(f.terms.single().end, saved.end)
            assertEquals("Mataamigos", saved.original)
        }
    }

    @Test fun expressionUsesExactSourceTextAndStillProtectsManualValues() {
        val f = fragment("Ellos se van identificando.", "identificando")
        val r = result(f, "постепенно отождествляются")
            .put("span", JSONObject().put("text", "se van identificando"))
        val saved = parse(f, r).single()
        assertEquals(f.text.indexOf("se van"), saved.start)
        assertEquals("se van identificando", saved.original)
        val protected = f.copy(protected = listOf(saved.start until saved.start + 2))
        val e = assertThrows(AiResponseFailure::class.java) { parse(protected, r) }
        assertEquals(AiResponseProblem.PROTECTED, e.problem)
    }

    @Test fun repeatedOverlappingPhrasesStayOnTheWordUnlessExactOldOffsetsDisambiguateThem() {
        val f = fragment("no no no", "no", 3)
        val r = result(f, "нет нет").put("span", JSONObject().put("text", "no no"))
        val kept = parse(f, r).single()
        assertEquals(3, kept.start); assertEquals(5, kept.end); assertEquals("proposed", kept.state)
        r.getJSONObject("span").put("start", 3).put("end", 8)
        val saved = parse(f, r).single()
        assertEquals(3, saved.start); assertEquals(8, saved.end)
    }

    @Test fun emptyUnusedSuggestionIsNotAnEmptyTranslationAndKnownBaseCannotBecomeNull() {
        val f = fragment()
        val checked = result(f, null).put("suggested_translation", "").put("explanation", "   ")
        assertNull(parse(f, checked).single().translation)
        assertEquals("checked", parse(f, checked).single().state)
        val blankCorrection = result(f).put("suggested_translation", " ")
        assertEquals(AiResponseProblem.VALUE,
            assertThrows(AiResponseFailure::class.java) { parse(f, blankCorrection) }.problem)
        val known = f.copy(terms = f.terms.map { it.copy(base = "старое значение") })
        assertFalse(known.json().has("response_template"))
        // The echo is not compared: a lost echo costs nothing.
        assertEquals("accepted", parse(known, result(known).put("current_translation", JSONObject.NULL)).single().state)
    }

    @Test fun aDefinitionForAnUnknownHyphenatedWordCanBeReviewedDespiteAFalseCorrectionFlag() = runBlocking {
        val f = fragment("She decided to self-publish her novel.", "self-publish").copy(language = Languages.ENGLISH.tag)
        val row = result(f, "издавать самостоятельно")
            .put("needs_correction", false).put("confidence", " High ")
        val repo = repository { packet(row) }
        val saved = repo.check(f, false) { true }.single()
        assertEquals("self-publish", saved.original)
        assertEquals("издавать самостоятельно", saved.translation)
        assertEquals("proposed", saved.state)
        assertEquals("high", saved.confidence)
        assertEquals(saved, repo.observe(7).first().single())

        val known = f.copy(terms = f.terms.map { it.copy(base = "издавать") })
        val contradictory = result(known, "издавать самостоятельно").put("needs_correction", false)
        assertEquals("proposed", parse(known, contradictory).single().state)
    }

    @Test fun formattingWhitespaceIsNormalizedButHiddenControlCharactersAreRejected() {
        val f = fragment()
        val r = result(f).put("suggested_translation", "Убийца\nдрузей")
            .put("explanation", "Прозвище\tпо контексту.\n")
        val saved = parse(f, r).single()
        assertEquals("Убийца друзей", saved.translation)
        assertEquals("Прозвище по контексту.", saved.explanation)
        r.put("suggested_translation", "\n\t")
        assertEquals(AiResponseProblem.VALUE,
            assertThrows(AiResponseFailure::class.java) { parse(f, r) }.problem)
        r.put("suggested_translation", "Убийца\u0000друзей")
        assertEquals(AiResponseProblem.VALUE,
            assertThrows(AiResponseFailure::class.java) { parse(f, r) }.problem)
    }

    @Test fun mismatchedIdentityAndEmptyCorrectionsNeverPersistOrLeakInDiagnostics() = runBlocking {
        val f = fragment()
        val bad = listOf(
            packet(result(f).put("term_id", "other-id")),
            packet(result(f).put("suggested_translation", "")),
            packet(result(f).put("suggested_translation", JSONArray())),
            "{\"error\":\"mock-key-no-account private-response-body\"}"
        )
        var response = bad.first()
        val repo = repository { response }
        for (body in bad) {
            response = body
            repo.check(f, false) { true }
            assertTrue(repo.observe(7).first().isEmpty())
            val message = repo.message.value!!
            assertTrue(message.contains("Переводы не сохранены"))
            assertFalse(message.contains("private-response-body")); assertFalse(message.contains("mock-key"))
        }
        assertEquals(bad.size * 2, calls) // Each unusable answer is asked again once.
        assertTrue(repo.message.value!!.contains("[FORMAT]"))
        assertEquals(bad.size * 2, repo.journal.entries().size)
    }

    @Test fun aQuoteThatDoesNotMatchTheWordsExactlyIsRepairedOrLeftOnTheWord() {
        val f = fragment("Él dijo: Mataamigos, otra vez.")
        fun span(text: String) = parse(f, result(f).put("span", JSONObject().put("text", text))).single()
        // Edge punctuation may differ, but the complete word must be present.
        for (text in listOf("Mataamigos，", " Mataamigos.")) {
            val row = span(text)
            assertEquals(text, "Mataamigos", row.original); assertEquals("accepted", row.state)
        }
        // A quote that isn't in the text, or doesn't contain the word: the answer stays on the word, for review.
        for (text in listOf("Mataamigo", "Mataperros", "otra vez", "")) {
            val row = span(text)
            assertEquals("Mataamigos", row.original); assertEquals("Убийца друзей", row.translation)
            assertEquals(text, "proposed", row.state)
            assertEquals(text, "low", row.confidence)
        }
        // String offsets, a missing flag or confidence do not cost the answer.
        val loose = result(f).put("span", JSONObject().put("text", "Mataamigos").put("start", "0"))
        loose.remove("needs_correction"); loose.remove("confidence"); loose.remove("original")
        val row = parse(f, loose).single()
        assertEquals("Убийца друзей", row.translation); assertEquals("proposed", row.state)
    }

    @Test fun anUnusableAnswerIsAskedAgainOnceWithTheReason() = runBlocking {
        val f = fragment()
        val sent = ArrayList<JSONObject>()
        val replies = ArrayDeque(listOf("{\"results\":[", packet(result(f))))
        val repo = AiRepository(db, AiClient { _, _, payload -> calls++; sent += payload; AiReply(replies.removeFirst(), 12, true) },
            { config }, { "mock-key-no-account" })
        assertEquals("Убийца друзей", repo.check(f, false) { true }.single().translation)
        assertEquals(2, calls)
        assertFalse(sent[0].has("retry_reason")); assertTrue(sent[1].getString("retry_reason").contains("JSON"))
        assertEquals(1, repo.journal.entries().size)
        assertTrue(repo.journal.entries().single().contains("FORMAT"))
        // The answer is saved: no third request.
        repo.check(f, false) { true }; assertEquals(2, calls)
    }

    /** Every Han character a word of its own, as the dictionary leaves an unknown name. */
    private fun pieces(text: String): ReaderBlock.Text = ReaderBlock.Text(text, false,
        text.mapIndexed { i, c -> RToken(c.toString(), "", if (c.isLetter()) TokenKind.HAN else TokenKind.PUNCT, i, i + 1, true) })

    @Test fun chinesePhraseQuotedWithSpacesCanApplyWithoutConfirmation() {
        val block = pieces("我再给你倒几天班吧。")
        val target = block.text.indexOf("倒")
        val chapter = ChapterContent(0, "Fixture", listOf(block), 0, block.text.length)
        val f = AiContext.build(7, chapter, 0, "chapter.xhtml", MissingDictionary, emptyMap(), "ANY", range = target until target + 1)!!
            .copy(language = "zh-CN")
        val response = result(f, "подменить на смене").put("span", JSONObject().put("text", "倒 几天 班"))
        val applied = parse(f, response).single()
        assertEquals("accepted", applied.state)
        assertEquals("倒几天班", applied.original)
        assertEquals("proposed", parse(f, response.put("confidence", "medium")).single().state)
        val protected = f.copy(protected = listOf(target + 3 until target + 4))
        assertEquals(AiResponseProblem.PROTECTED, assertThrows(AiResponseFailure::class.java) { parse(protected, response) }.problem)
    }

    @Test fun splitNameIsLearnedForTheBookAndShownWholeEverywhere() = runBlocking {
        val block = pieces("跟丽茹说。")
        val chapter = ChapterContent(0, "Fixture", listOf(block), 0, block.text.length)
        val f = AiContext.build(7, chapter, 0, "chapter.xhtml", MissingDictionary, emptyMap(), "ANY", range = 1 until 2)!!
        val fullName = AiContext.build(7, chapter, 0, "chapter.xhtml", MissingDictionary, emptyMap(), "ANY", range = 1 until 3)!!
        assertEquals("丽茹", fullName.terms.single().original)
        assertNotEquals(f.key(f.terms.single(), config.model), fullName.key(fullName.terms.single(), config.model))
        val row = result(f, "Лижу").put("span", JSONObject().put("text", "丽茹")).put("unit", "name").put("confidence", "medium")
        val parsed = AiContext.read(packet(row), f, config.model)
        assertEquals("accepted", parsed.rows.single().state)
        assertEquals(mapOf("丽茹" to "Лижу"), parsed.bookTerms)
        // Without unit a medium answer stays a proposal and is not applied to the book.
        val plain = AiContext.read(packet(result(f, "Лижу").put("span", JSONObject().put("text", "丽茹")).put("confidence", "medium")), f, config.model)
        assertEquals("proposed", plain.rows.single().state); assertTrue(plain.bookTerms.isEmpty())

        val repo = repository { packet(row) }
        repo.check(f, false) { true }
        assertEquals(mapOf("丽茹" to "Лижу"), repo.bookTerms.value[7L])

        val later = pieces("丽茹来了，丽说。")
        val glosses = HashMap<String, String>()
        val units = HashMap<String, String>()
        AiContext.overlayBook(glosses, later, 3, repo.bookTerms.value[7L]!!, indicators = false, units = units) { false }
        assertEquals(mapOf("@3:0" to "Лижу", "@3:1" to ""), glosses)
        val hints = ReaderGlosses(glosses, units)
        val known = setOf("丽", "茹")
        val matcher = KnownMatcher(known, MissingDictionary)
        assertFalse(hints.hideKnown(3, later.tokens[0], matcher, known, emptyMap()))
        assertTrue(hints.hideKnown(3, later.tokens[5], matcher, known, emptyMap()))
        assertTrue(hints.hideKnown(3, later.tokens[0], matcher, known + "丽茹", emptyMap()))
        // The reader's own meaning wins.
        glosses.clear()
        AiContext.overlayBook(glosses, later, 3, repo.bookTerms.value[7L]!!, indicators = false) { it.start == 1 }
        assertTrue(glosses.isEmpty())
    }

    @Test fun splitNameIsPrioritizedAndOptionalPinyinDoesNotDiscardItsTranslation() {
        val block = pieces("那车明天再说。跟丽茹说。")
        val chapter = ChapterContent(0, "Fixture", listOf(block), 0, block.text.length)
        val start = block.text.indexOf("丽茹")
        val fragment = AiContext.build(7, chapter, 0, "chapter.xhtml", MissingDictionary, emptyMap(), "ANY",
            includeMissing = true)!!.copy(language = Languages.CHINESE.tag)
        val name = start until start + 2
        val prioritized = AiContext.visibleTerms(fragment, block.text.indices,
            priority = AiContext.splitPieces(block)) { it.start in name || it.start == 0 }!!
        assertEquals(listOf("丽", "茹", "那"), prioritized.terms.map { it.original })

        val selected = fragment.copy(terms = fragment.terms.filter { it.start in name })
        fun reply(pinyin: String) = JSONObject().put("results", JSONArray().apply {
            selected.terms.forEachIndexed { index, term ->
                val row = result(selected.copy(terms = listOf(term)), "Лижу").put("unit", "name")
                    .put("span", JSONObject().put("text", "丽茹")).put("confidence", "medium")
                if (index == 0) row.put("suggested_pinyin", "lì rú")
                else if (pinyin.isNotEmpty()) row.put("suggested_pinyin", pinyin)
                put(row)
            }
        }).toString()
        val parsed = AiContext.read(reply(""), selected, config.model)
        assertEquals(2, parsed.rows.size)
        assertEquals("lì rú", parsed.rows.first().pinyin)
        assertEquals(mapOf("丽茹" to "Лижу"), parsed.bookTerms)
        assertEquals(AiResponseProblem.CONFLICT,
            assertThrows(AiResponseFailure::class.java) { AiContext.read(reply("lǐ rú"), selected, config.model) }.problem)
    }

    @Test fun neighbouringSingleCharactersAreSplitPiecesButParticlesAreNot() {
        // 我 and 的 stand alone; 板 and 筋 together are a word the dictionary did not find.
        val found = AiContext.splitPieces(pieces("我吃板筋的"))
        assertTrue(found.containsAll(listOf(2, 3))); assertFalse(0 in found); assertFalse(4 in found)
        assertTrue(AiContext.splitPieces(pieces("我的")).isEmpty())
    }
}

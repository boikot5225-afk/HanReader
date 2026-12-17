package com.hanreader.app.ai

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.*
import com.hanreader.app.lang.*
import com.hanreader.app.reader.*
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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
class ContextAiTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: LexiconDatabase
    private val fileName = "context-ai-test.db"
    private var calls = 0
    private var gate: CompletableDeferred<Unit>? = null
    private var config = AiConfig(enabled = true, automatic = true, consent = true, hasKey = true)
    private var reply: (JSONObject) -> AiReply = { fakeReply(it) }
    private lateinit var repo: AiRepository
    private val client = AiClient { _, _, payload -> calls++; gate?.await(); reply(payload) }
    private object Dictionary : LanguageModule {
        override val info = Languages.SPANISH
        override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText = { error("not needed") }
        override fun glossShort(word: String, reading: String?): String? = mapOf("pista" to "дорожка",
            "periódicos" to "газеты", "abusado" to "сообразительный", "se" to "себя", "van" to "идут",
            "identificando" to "отождествляя", "hermana" to "сестра")[word.lowercase()]
        override fun cardTranslation(word: String, reading: String?) = glossShort(word, reading)
    }
    private fun chapter(text: String): ChapterContent {
        val tokens = Regex("\\p{L}+|\\s+|[^\\p{L}\\s]").findAll(text).map {
            RToken(it.value, "", if (it.value.first().isLetter()) TokenKind.HAN else TokenKind.PUNCT,
                it.range.first, it.range.last + 1, true)
        }.toList()
        return ChapterContent(0, "Test", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
    }
    private fun fragment(text: String = "Buscaba una pista en los periódicos.", manual: Map<String, String> = emptyMap(), variant: String = "ANY") =
        AiContext.build(7, chapter(text), 0, "OEBPS/chapter.xhtml", Dictionary, manual, variant)!!

    private fun openDb() = Room.databaseBuilder(app, LexiconDatabase::class.java, fileName)
        .addMigrations(*LexiconDatabase.MIGRATIONS).allowMainThreadQueries().build()
    private fun repository() = AiRepository(db, client, { config }, { if (config.hasKey) "mock-key-no-account" else null })
    @Before fun setup() = runBlocking {
        app.deleteDatabase(fileName); db = openDb()
        db.bookDao().insert(BookEntity(id = 7, title = "Test", author = "", fileName = "test.epub", chapterCount = 1))
        repo = repository()
    }
    @After fun cleanup() { db.close(); app.deleteDatabase(fileName) }

    @Test fun wordLessonsAreExplicitCachedAndSpecificToOneMeaning() = runBlocking {
        val card = com.hanreader.app.WordCard(language = "es", word = "pista", reading = "",
            translation = "улика", example = "La pista.", exampleTranslation = "")
        reply = { payload ->
            assertEquals(LessonAi.TASK, payload.getString("task"))
            assertFalse(payload.has("sentence"))
            AiReply("""{"word":"pista","explanation":"Подсказка при расследовании.","examples":[{"text":"Encontré una pista.","translation":"Я нашёл улику."},{"text":"La policía busca una pista.","translation":"Полиция ищет улику."}],"combinations":[{"text":"una pista falsa","translation":"ложный след"}]}""", 20, true)
        }
        assertNull(repo.savedLesson(card))
        assertEquals(0, calls)
        val first = repo.lesson(card)
        assertEquals(first, repo.lesson(card))
        assertEquals(first, repo.savedLesson(card))
        assertNull(repo.savedLesson(card.copy(translation = "дорожка")))
        assertEquals(1, calls)
    }

    private fun fakeReply(payload: JSONObject): AiReply {
        val text = payload.getString("paragraph")
        val terms = payload.getJSONArray("terms")
        val results = JSONArray()
        for (i in 0 until terms.length()) {
            val term = terms.getJSONObject(i)
            val original = term.getString("original")
            var corrected: String? = when (original.lowercase()) {
                "pista" -> if ("periódicos" in text) "улика" else null
                "abusado" -> "осторожнее"
                "se", "van", "identificando" -> "постепенно отождествляются"
                else -> null
            }
            val r = JSONObject().put("term_id", term.getString("term_id")).put("original", original)
                .put("current_translation", term.getString("current_translation"))
                .put("needs_correction", corrected != null).put("suggested_translation", corrected ?: JSONObject.NULL)
                .put("explanation", if (original == "hermana") "Недостаточно контекста." else JSONObject.NULL)
                .put("confidence", if (original == "hermana") "low" else "high")
            if (original in setOf("se", "van", "identificando")) {
                val start = text.indexOf("se van identificando")
                r.put("span", JSONObject().put("start", start).put("end", start + "se van identificando".length)
                    .put("text", "se van identificando"))
            }
            results.put(r)
        }
        return AiReply(JSONObject().put("results", results).toString(), 50, true)
    }

    @Test fun detectiveMeaningChangesButNewspapersStayAndAnotherContextIsIndependent() = runBlocking {
        val f = fragment()
        val rows = repo.check(f, false) { true }
        assertEquals("улика", rows.single { it.original == "pista" }.translation)
        assertEquals("accepted", rows.single { it.original == "pista" }.state)
        assertNull(rows.single { it.original == "periódicos" }.translation)
        val airport = repo.check(fragment("La pista del aeropuerto."), false) { true }.single()
        assertEquals("checked", airport.state); assertNull(airport.translation)
        assertEquals(2, calls)
    }

    @Test fun constructionIsOneHintAndUndoRejectsAllDuplicateHeads() = runBlocking {
        val f = fragment("La presa y el hombre se van identificando.")
        val rows = repo.check(f, false) { true }
        assertEquals(3, rows.size)
        val glosses = hashMapOf<String, String>()
        val b = chapter(f.text).blocks[0] as ReaderBlock.Text
        AiContext.overlay(glosses, b, 0, rows, false)
        val start = f.text.indexOf("se van")
        assertEquals("постепенно отождествляются", glosses["@0:$start"])
        assertNull(glossOf(glosses, b.tokens.first { it.text == "van" }, 0))
        repo.setState(rows.first().cacheKey, "rejected")
        assertTrue(repo.observe(7).first().all { it.state == "rejected" })
        repo.check(f, true) { true }
        assertEquals(1, calls)
    }

    @Test fun regionalAndUncertainResultsKeepTheirScope() = runBlocking {
        val mexico = fragment("Abusado, güey, que me los pisa.", variant = "LATAM")
        assertEquals("осторожнее", repo.check(mexico, false) { true }.single().translation)
        assertNotEquals(mexico.contextHash, mexico.copy(variant = "SPAIN").contextHash)
        val uncertain = repo.check(fragment("Una hermana."), false) { true }.single()
        assertEquals("checked", uncertain.state); assertNull(uncertain.translation)
        assertNotNull(uncertain.explanation)
    }

    @Test fun allManualScopesWinAndInvalidateExistingAi() {
        val original = fragment()
        val row = AiContext.validate(fakeReply(original.json()).content, original, config.model)
        for (key in listOf("pista", ContextMeanings.inBook(7, "pista"), ContextMeanings.here(7, 0, 0, original.text.indexOf("pista")))) {
            val manual = mapOf(key to "ручное значение")
            val f = fragment(manual = manual)
            assertFalse(f.terms.any { it.original == "pista" })
            assertTrue(AiContext.applicable(f, row, config.model).isEmpty())
            val t = (chapter(f.text).blocks[0] as ReaderBlock.Text).tokens.first { it.text == "pista" }
            assertEquals("ручное значение", AiContext.manual(7, 0, 0, t, Dictionary, manual))
        }
    }

    @Test fun repeatedOpeningAndRepositoryRestartReuseDiskWithoutTokens() = runBlocking {
        val f = fragment()
        repo.check(f, false) { true }
        repo.check(f, true) { true }
        db.close(); db = openDb(); repo = repository()
        val saved = repo.check(f, false) { true }
        assertEquals(1, calls); assertEquals(2, saved.size)
        assertEquals(0, repo.usage.value.requests)
        assertEquals("улика", saved.single { it.original == "pista" }.translation)
    }

    @Test fun archiveRestoresCorrectionsAndPaidChecksOnFreshInstallation() = runBlocking {
        val f = fragment()
        val rows = repo.check(f, false) { true }
        val book = db.bookDao().all().single()
        val source = File(app.cacheDir, "ai-backup-source").apply { mkdirs() }
        File(source, book.fileName).writeText("test book bytes")
        val out = java.io.ByteArrayOutputStream()
        BackupArchive.write(out, Backup(42, emptyList(), emptyList(), emptyList(),
            library = LibraryBackup(listOf(book), emptyList(), emptyList(), emptyList(),
                languages = mapOf(book.id to "es-ES")), aiChecks = db.aiCheckDao().all()), source)
        val backup = BackupArchive.read(out.toByteArray().inputStream(), File(app.cacheDir, "ai-backup-restore"))
        assertEquals(rows.associateBy { it.cacheKey }, backup.aiChecks!!.associateBy { it.cacheKey })
        assertEquals("test book bytes", backup.bookFiles.getValue(book.fileName).readText())
        db.close(); app.deleteDatabase(fileName); db = openDb()
        db.bookDao().insertAllStrict(backup.library!!.books)
        db.aiCheckDao().restore(backup.aiChecks!!)
        db.close(); db = openDb(); repo = repository()
        val saved = repo.check(fragment(), false) { true }
        assertEquals(rows, saved)
        assertEquals(1, calls)
        assertEquals("улика", saved.single { it.original == "pista" }.translation)
        assertNull(saved.single { it.original == "periódicos" }.translation)
        source.deleteRecursively(); backup.bookFiles.values.forEach { it.delete() }
    }

    @Test fun fontAndPageAreNotPartOfIdentityButTextModelRulesAndTranslationAre() {
        val f = fragment()
        assertEquals(f.key(f.terms.first(), config.model), fragment().key(fragment().terms.first(), config.model))
        assertNotEquals(f.key(f.terms.first(), config.model), f.key(f.terms.first(), "other-model"))
        assertNotEquals(f.key(f.terms.first(), config.model), f.key(f.terms.first().copy(base = "улика"), config.model))
        assertNotEquals(f.contextHash, f.copy(text = f.text + " Más.").contextHash)
        assertNotEquals(f.contextHash, f.copy(resource = "other.xhtml").contextHash)
        assertEquals(f.contextHash, fragment(manual = mapOf(ContextMeanings.here(7, 9, 10, 0) to "другой абзац")).contextHash)
        assertEquals(f.contextHash, fragment(manual = mapOf("palabra_ausente" to "не встречается здесь")).contextHash)
    }

    @Test fun withoutKeyOrWhenDisabledDictionaryWorksWithoutNetwork() = runBlocking {
        config = config.copy(hasKey = false)
        assertTrue(repo.check(fragment(), false) { true }.isEmpty())
        config = config.copy(hasKey = true, enabled = false)
        assertTrue(repo.check(fragment(), true) { true }.isEmpty())
        assertEquals("дорожка", Dictionary.glossShort("pista")); assertEquals(0, calls)
    }

    @Test fun serverFailureDoesNotWriteOrAutomaticallyRetryAndCountsUnknownUsage() = runBlocking {
        reply = { throw AiFailure("Сервер недоступен") }
        repo.check(fragment(), true) { true }
        repo.check(fragment(), true) { true }
        assertTrue(repo.observe(7).first().isEmpty()); assertEquals(1, calls)
        assertEquals(1, repo.usage.value.unknown)
        assertEquals("дорожка", Dictionary.glossShort("pista"))
    }

    @Test fun truncatedMalformedAndUnknownTermResponsesNeverPersist() = runBlocking {
        val f = fragment()
        for (bad in listOf(AiReply("{", 10, true), AiReply(fakeReply(f.json()).content, 10, false),
            AiReply("{\"results\":[]}", 10, true))) {
            reply = { bad }; repo.check(f, false) { true }
            assertTrue(repo.observe(7).first().isEmpty())
        }
        // A malformed or empty answer is asked again once; a truncated one is not.
        assertEquals(50, repo.usage.value.tokens)
    }

    @Test fun wrongAnswerForOneWordKeepsTheOthers() = runBlocking {
        val f = fragment()
        reply = { AiReply(fakeReply(it).content.replace("t_12_17", "alien"), 10, true) }
        val rows = repo.check(f, false) { true }
        assertEquals(listOf("periódicos"), rows.map { it.original })
        assertEquals(listOf("periódicos"), repo.observe(7).first().map { it.original })
        assertTrue(repo.message.value!!.contains("DeepSeek не дал надёжного ответа") && repo.message.value!!.endsWith("Остальное сохранено."))
        val pista = f.terms.single { it.original == "pista" }
        assertTrue(repo.wordFeedback.value.failures.keys.any { it.start == pista.start })
    }

    @Test fun visibleParagraphsShareOneRequestWithoutRepeatingTheirContext() = runBlocking {
        val texts = listOf("Buscaba una pista en los periódicos.", "La pista del aeropuerto.")
        var offset = 0
        val blocks = texts.map { text ->
            val tokens = Regex("\\p{L}+|\\s+|[^\\p{L}\\s]").findAll(text).map {
                RToken(it.value, "", if (it.value.first().isLetter()) TokenKind.HAN else TokenKind.PUNCT,
                    it.range.first, it.range.last + 1, true)
            }.toList()
            ReaderBlock.Text(text, false, tokens).also { offset += text.length }
        }
        val chapter = ChapterContent(0, "Test", blocks, 0, offset)
        val fragments = (0..1).map { AiContext.build(7, chapter, it, "OEBPS/chapter.xhtml", Dictionary, emptyMap(), "ANY")!! }
        var sent: JSONObject? = null
        reply = { payload ->
            sent = payload
            val results = JSONArray()
            val paragraphs = payload.getJSONArray("paragraphs")
            for (i in 0 until paragraphs.length()) {
                val rows = JSONObject(fakeReply(paragraphs.getJSONObject(i)).content).getJSONArray("results")
                for (j in 0 until rows.length()) results.put(rows.get(j))
            }
            AiReply(JSONObject().put("results", results).toString(), 50, true)
        }
        repo.checkVisibleGroup(fragments.map { AiVisibleCheck(it, { true }) { true } })
        assertEquals(1, calls)
        val paragraphs = sent!!.getJSONArray("paragraphs")
        assertFalse(paragraphs.getJSONObject(0).has("next_context"))
        assertFalse(paragraphs.getJSONObject(1).has("previous_context"))
        val saved = repo.observe(7).first()
        assertEquals("улика", saved.single { it.original == "pista" && it.block == 0 }.translation)
        assertEquals("checked", saved.single { it.original == "pista" && it.block == 1 }.state)
        assertEquals(3, saved.size)
    }

    @Test fun chosenWordsAreCheckedWithAutomaticChecksOff() = runBlocking {
        config = config.copy(automatic = false)
        val text = "Buscaba una pista en los periódicos."
        val tokens = Regex("\\p{L}+|\\s+|[^\\p{L}\\s]").findAll(text).map {
            RToken(it.value, "", if (it.value.first().isLetter()) TokenKind.HAN else TokenKind.PUNCT, it.range.first, it.range.last + 1, true)
        }.toList()
        val chapter = ChapterContent(0, "Test", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
        val fragment = AiContext.build(7, chapter, 0, "OEBPS/chapter.xhtml", Dictionary, emptyMap(), "ANY")!!
        repo.checkVisibleGroup(listOf(AiVisibleCheck(fragment, { true }) { true }))
        assertEquals(0, calls) // automatic checks are off
        repo.checkGroup(listOf(AiVisibleCheck(fragment, { true }) { true }))
        assertEquals(1, calls)
        repo.checkGroup(listOf(AiVisibleCheck(fragment, { true }) { true }))
        assertEquals(1, calls) // saved answers are not paid for twice
    }

    @Test fun automaticCheckingContinuesPastTheFirstBatchOnTheSamePage() = runBlocking {
        val text = List(AiContext.BATCH + 4) { "pista" }.joinToString(" ") + " en los periódicos."
        val f = fragment(text)
        val late = f.terms.last { it.original == "pista" }
        // Repeated targets need exact offsets. A missing quote would test a separate review request.
        reply = { payload ->
            val response = fakeReply(payload)
            val json = JSONObject(response.content)
            val terms = payload.getJSONArray("terms")
            val results = json.getJSONArray("results")
            for (i in 0 until terms.length()) {
                val term = terms.getJSONObject(i)
                if (term.getString("original") == "pista") {
                    results.getJSONObject(i).put("span", JSONObject().put("text", "pista")
                        .put("start", term.getInt("start")).put("end", term.getInt("end")))
                }
            }
            response.copy(content = json.toString())
        }
        val check = AiVisibleCheck(f, { true }) { true }
        repo.checkVisibleGroup(listOf(check))
        assertEquals(2, calls)
        val saved = repo.observe(7).first()
        assertEquals(f.terms.size, saved.size)
        assertEquals("улика", saved.single { it.start == late.start }.translation)
        assertTrue(saved.filter { it.original == "pista" }.all { it.state == "accepted" })
        repo.checkVisibleGroup(listOf(check))
        assertEquals(2, calls)
    }

    @Test fun savedProposalIsConfirmedAutomaticallyAndSurvivesReopening() = runBlocking {
        val source = fragment()
        val f = source.copy(terms = source.terms.filter { it.original == "pista" })
        reply = { p ->
            val row = JSONObject(fakeReply(p).content).getJSONArray("results").getJSONObject(0)
            val term = p.getJSONArray("terms").getJSONObject(0)
            if (term.has("review_proposal")) {
                assertEquals("улика", term.getJSONObject("review_proposal").getString("translation"))
                row.put("span", JSONObject().put("text", "una pista"))
            } else row.put("confidence", "medium")
            AiReply(JSONObject().put("results", JSONArray().put(row)).toString(), 20, true)
        }
        repo.checkVisibleGroup(listOf(AiVisibleCheck(f, { true }) { true }))
        assertEquals(2, calls)
        db.close(); db = openDb(); repo = repository()
        repo.checkVisibleGroup(listOf(AiVisibleCheck(f, { true }) { true }))
        val accepted = repo.check(f, false) { true }.single()
        assertEquals("accepted", accepted.state)
        assertEquals("una pista", accepted.original)
        assertEquals("улика", accepted.translation)
        assertEquals(2, calls)
        repo.setState(accepted.cacheKey, "rejected")
        repo.checkVisibleGroup(listOf(AiVisibleCheck(f, { true }) { true }))
        assertEquals("rejected", db.aiCheckDao().get(accepted.cacheKey)?.state)
        assertEquals(2, calls)
    }

    @Test fun inconclusiveReviewIsPaidOnceAndLeavesTheProposalIntact() = runBlocking {
        val source = fragment()
        val f = source.copy(terms = source.terms.filter { it.original == "pista" })
        reply = { p ->
            val row = JSONObject(fakeReply(p).content).getJSONArray("results").getJSONObject(0)
            if (calls == 1) row.put("confidence", "medium") // A later high-confidence answer still needs an exact quote.
            AiReply(JSONObject().put("results", JSONArray().put(row)).toString(), 20, true)
        }
        val first = repo.check(f, false) { true }.single()
        assertEquals("proposed", first.state)
        repo.checkVisibleGroup(listOf(AiVisibleCheck(f, { false }) { true }))
        assertEquals(1, calls)
        repo.checkVisibleGroup(listOf(AiVisibleCheck(f, { true }) { true }))
        db.close(); db = openDb(); repo = repository()
        repo.checkVisibleGroup(listOf(AiVisibleCheck(f, { true }) { true }))
        assertEquals(first, repo.check(f, false) { true }.single())
        assertEquals(2, calls)
    }

    @Test fun nextBatchIsNotBilledAfterMovingAway() = runBlocking {
        val f = fragment(List(AiContext.BATCH + 4) { "pista" }.joinToString(" ") + ".")
        var visible = true
        reply = { payload -> visible = false; fakeReply(payload) }
        repo.checkVisibleGroup(listOf(AiVisibleCheck(f, { visible }) { true }))
        assertEquals(1, calls)
        assertEquals(AiContext.BATCH, repo.observe(7).first().size)
    }

    @Test fun recordingFocusGetsPriorityEvenBeforeItsPageIsLaidOut() {
        val focus = WikiVisibleSpan(3, 60, 82)
        val next = WikiVisibleSpan(3, 82, 90)
        val following = WikiVisibleSpan(4, 0, 20)
        assertEquals(listOf(WikiVisibleSpan(3, 60, 90), following),
            readerAiSpans(listOf(WikiVisibleSpan(3, 0, 24)), listOf(focus, next, following)))
        assertEquals(listOf(WikiVisibleSpan(3, 50, 90)), readerAiSpans(listOf(WikiVisibleSpan(3, 50, 85)), listOf(focus, next)))
        val f = fragment("Buscaba una pista en los periódicos.")
        val last = f.terms.last()
        val priority = AiContext.visibleTerms(f, f.text.indices, priority = setOf(f.terms.first().start),
            focus = last.start until last.end) { true }
        assertEquals(last, priority?.terms?.first())
    }

    @Test fun dailyLimitSurvivesRestartAndResetsAtMidnight() = runBlocking {
        val store = object : AiUsageStore {
            var value = AiUsage()
            override fun load() = value
            override fun save(usage: AiUsage) { value = usage }
        }
        var day = 100L
        config = config.copy(limit = 1)
        fun daily() = AiRepository(db, client, { config }, { "mock-key-no-account" }, store, { day })
        daily().check(fragment(), false) { true }
        repo = daily()
        assertEquals(1, repo.usage.value.requests)
        repo.check(fragment("La pista del aeropuerto."), false) { true }
        assertEquals(1, calls); assertTrue(repo.message.value!!.contains("дневной лимит"))
        day = 101
        repo.check(fragment("La pista del aeropuerto."), false) { true }
        assertEquals(2, calls); assertEquals(1, repo.usage.value.requests)
    }

    @Test fun selectedEnglishDialogueIncludesOnlyNearbyContext() {
        val line = "Tie that for me, pal."
        val blocks = listOf("Far away", "A".repeat(750), line, "What happened?", "Later")
            .map { ReaderBlock.Text(it, false, emptyList()) }
        val scene = ChapterContent(0, "Scene", blocks, 0, 850)
        val plain = AiExplain.payload("en-US", "ANY", line, line)!!
        val enriched = AiExplain.payload("en-US", "ANY", line, line, chapter = scene, blockIndex = 2)!!
        assertEquals(line, enriched.getString("text"))
        assertEquals("A".repeat(700), enriched.getString("previous_context"))
        assertEquals("What happened?", enriched.getString("next_context"))
        assertNotEquals(AiExplain.key("model", plain), AiExplain.key("model", enriched))
    }

    @Test fun explanationIsPaidOnceAndInventedQuotesAreDropped() = runBlocking {
        val text = "Buscaba una pista en los periódicos."
        val payload = AiExplain.payload("es-ES", "ANY", text, "Era tarde. $text", focus = "pista")!!
        var sent: JSONObject? = null
        reply = { p ->
            sent = p
            AiReply(JSONObject().put("translation", "Он искал улику в газетах.").put("grammar", "Imperfecto: длительное действие.")
                .put("parts", JSONArray().put(JSONObject().put("text", "una pista").put("meaning", "улику"))
                    .put(JSONObject().put("text", "el detective").put("meaning", "выдумано"))).toString(), 30, true)
        }
        val first = repo.explain(payload)
        assertEquals("explain", sent!!.getString("task")); assertEquals("pista", sent!!.getString("focus"))
        assertEquals(listOf("una pista"), first.parts.map { it.text })
        assertEquals(first, repo.explain(payload))
        assertEquals(first, repo.savedExplanation(payload))
        assertEquals(1, calls); assertEquals(30, repo.usage.value.tokens)
        repo.clear(false)
        assertNull(repo.savedExplanation(payload))
        assertNull(AiExplain.payload("es-ES", "ANY", "a".repeat(AiExplain.MAX_TEXT + 1), ""))
    }

    @Test fun malformedExplanationIsNotSaved() = runBlocking {
        val payload = AiExplain.payload("es-ES", "ANY", "La pista del aeropuerto.", "La pista del aeropuerto.")!!
        for (bad in listOf("{\"parts\":[]}", "{\"translation\":\"x\"} tail", "{\"translation\":5}")) {
            reply = { AiReply(bad, 10, true) }
            try { repo.explain(payload); fail("accepted $bad") } catch (e: AiFailure) { assertTrue(e.userMessage.startsWith("DeepSeek не дал понятного объяснения")) }
            assertNull(repo.savedExplanation(payload))
        }
        assertEquals(3, calls)
    }

    @Test fun aGlossFromTheExplanationCanReplaceACachedCheckWithoutBillingAgain() = runBlocking {
        val text = "La pista del aeropuerto."
        val start = text.indexOf("pista")
        val focus = start until start + "pista".length
        val f = AiContext.build(7, chapter(text), 0, "OEBPS/chapter.xhtml", Dictionary, emptyMap(), "ANY", range = focus)!!
        assertEquals("checked", repo.check(f, false) { true }.single().state)

        val payload = AiExplain.payload("es-ES", "ANY", text, text, focus = "pista")!!
        reply = { AiReply(JSONObject().put("translation", "Взлётная полоса аэропорта.")
            .put("parts", JSONArray().put(JSONObject().put("text", "pista")
                .put("meaning", "В этом контексте речь о взлётной полосе.").put("gloss", "взлётная полоса"))).toString(), 20, true) }
        val explained = repo.explain(payload).parts.single()
        assertEquals(focus, AiExplain.occurrence(explained.text, text, focus))
        val gloss = AiExplain.glossOf(explained)!!
        assertEquals("взлётная полоса", gloss)
        assertFalse(repo.useExplanationGloss(f.copy(protected = listOf(focus)), gloss, config.model) { true })
        assertFalse(repo.useExplanationGloss(f, gloss, config.model) { false })
        assertTrue(repo.useExplanationGloss(f, gloss, config.model) { true })

        db.close(); db = openDb(); repo = repository()
        val restored = repo.check(f, false) { true }.single()
        assertEquals(gloss, restored.translation)
        assertEquals("accepted", restored.state)
        assertEquals(2, calls)
        repo.setState(restored.cacheKey, "rejected")
        assertEquals("rejected", db.aiCheckDao().get(restored.cacheKey)?.state)
    }

    @Test fun cachedChineseExplanationCanApplyThePhraseAtTheSelectedOccurrence() = runBlocking {
        val text = "别费劲了。别费劲了，门瘪了。"
        val focus = text.lastIndexOf("费劲").let { it until it + 2 }
        val part = AiExplainPart("别费劲了", "bié fèi jìn le", "«Не напрягайся зря», «брось стараться» — здесь это бесполезно")
        val cached = AiExplain.parse(AiExplain.json(AiExplanation("Не старайся зря.", listOf(part), null)).toString(), text)
        val gloss = AiExplain.glossOf(cached.parts.single())!!
        assertEquals("Не напрягайся зря", gloss)
        val range = AiExplain.occurrence(part.text, text, focus)!!
        assertEquals(text.lastIndexOf(part.text) until text.lastIndexOf(part.text) + part.text.length, range)
        assertNull(AiExplain.occurrence("门瘪了", text, focus))
        assertNull(AiExplain.occurrence("哈哈", "哈哈哈", 1..1))

        val engine = com.hanreader.app.zh.ZhContextRegressionTest.engine
        val prepared = engine.chapter(listOf(text), TextOptions())(text)
        val block = ReaderBlock.Text(prepared.text, false, prepared.tokens, shown = prepared.shown)
        val chapter = ChapterContent(0, "Test", listOf(block), 0, text.length)
        val f = AiContext.build(7, chapter, 0, "chapter.xhtml", engine, emptyMap(), "ANY", range = range)!!
        assertEquals(part.text, f.terms.single().original)
        assertTrue(repo.useExplanationGloss(f, gloss, config.model) { true })
        val full = AiContext.build(7, chapter, 0, "chapter.xhtml", engine, emptyMap(), "ANY", includeMissing = true)!!
        val valid = AiContext.applicable(full, db.aiCheckDao().all(), config.model)
        val overlays = mutableMapOf<String, String>()
        AiContext.overlay(overlays, block, 0, valid, indicators = false)
        assertEquals(gloss, overlays["@0:${range.first}"])
        assertFalse("@0:0" in overlays)
        assertEquals(0, calls)
    }

    @Test fun sentenceIsSentOnlyForRepeatedWords() {
        fun term(f: AiFragment, word: String) = f.json().getJSONArray("terms").let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.first { it.getString("original") == word }
        }
        assertFalse(term(fragment(), "pista").has("sentence"))
        assertTrue(term(fragment("Una pista. Otra pista."), "pista").has("sentence"))
    }

    @Test fun invalidSpansWrongTypesDuplicateIdsAndTrailingGarbageAreRejected() {
        val f = fragment()
        fun rejects(content: String) {
            var rejected = false
            try { AiContext.validate(content, f, config.model) } catch (_: Exception) { rejected = true }
            assertTrue("accepted malformed response", rejected)
        }
        val good = fakeReply(f.json()).content
        rejects(good + " trailing")
        rejects(good.replace("\"results\"", "'results'"))
        val first = f.terms.single { it.id == JSONObject(good).getJSONArray("results").getJSONObject(0).getString("term_id") }
        // A bad row loses only its own word.
        fun rejectsFirstOnly(content: String) {
            val parsed = AiContext.read(content, f, config.model)
            assertTrue(parsed.problems.isNotEmpty())
            assertTrue(parsed.rows.none { it.termStart == first.start })
            assertEquals(1, parsed.rows.size)
        }
        val root = JSONObject(good)
        root.getJSONArray("results").getJSONObject(0).put("suggested_translation", JSONArray())
        rejectsFirstOnly(root.toString())
        // A quote that can't be placed is not a reason to lose the answer: it stays on the word.
        val span = JSONObject(good)
        span.getJSONArray("results").getJSONObject(0).put("span", JSONObject().put("start", 0).put("end", 99999).put("text", "bad"))
        val kept = AiContext.read(span.toString(), f, config.model).rows.single { it.termStart == first.start }
        assertEquals(first.start, kept.start); assertEquals(first.end, kept.end)
        val dup = JSONObject(good)
        dup.getJSONArray("results").put(1, dup.getJSONArray("results").getJSONObject(0))
        assertTrue(AiContext.read(dup.toString(), f, config.model).problems.contains(AiResponseProblem.TERMS))
    }

    @Test fun mediumConfidenceIsOnlyProposedAndCanBeExplicitlyAccepted() = runBlocking {
        reply = { fakeReply(it).let { r -> r.copy(content = r.content.replace("\"high\"", "\"medium\"")) } }
        val rows = repo.check(fragment(), false) { true }
        val correction = rows.single { it.translation != null }
        assertEquals("proposed", correction.state)
        repo.setState(correction.cacheKey, "accepted")
        assertEquals("accepted", repo.observe(7).first().first { it.translation != null }.state)
    }

    @Test fun concurrentChecksDeduplicateAndDailyLimitIncludesAllBatches() = runBlocking {
        coroutineScope { List(4) { async(Dispatchers.Default) { repo.check(fragment(), false) { true } } }.awaitAll() }
        assertEquals(1, calls)
        assertEquals(50, repo.usage.value.tokens)
        config = config.copy(limit = 1)
        repo.check(fragment("La pista del aeropuerto."), false) { true }
        assertEquals(1, calls); assertTrue(repo.message.value!!.contains("лимит"))
    }

    @Test fun connectionErrorBelongsOnlyToWordsInTheFailedCheck() = runBlocking {
        val f = fragment()
        val term = f.terms.first()
        val target = f.copy(terms = listOf(term))
        val selected = AiWordLocation.book(f.book, f.chapter, f.block, term.start, term.end, config.model)
        reply = { throw AiFailure("Нет связи с DeepSeek.") }
        assertTrue(repo.checkVisible(target, canStart = { true }) { true }.isEmpty())
        val feedback = repo.wordFeedback.value
        assertFalse(feedback.isChecking(selected))
        assertEquals("Нет связи с DeepSeek.", feedback.error(selected))
        assertNull(feedback.error(selected.copy(block = selected.block + 1)))
        assertNull(feedback.error(selected.copy(start = term.end, end = term.end + 1)))
        assertNull(feedback.error(selected.copy(model = "different")))
        reply = ::fakeReply
        assertTrue(repo.check(target, automatic = false) { true }.isNotEmpty())
        assertNull(repo.wordFeedback.value.error(selected))
    }

    @Test fun bookDeletionAndContextChangeWhileWaitingPreventSaving() = runBlocking {
        var valid = true
        reply = { payload -> valid = false; fakeReply(payload) }
        repo.check(fragment(), false) { valid }
        assertTrue(repo.observe(7).first().isEmpty())
        reply = { payload -> fakeReply(payload) }
        db.bookDao().delete(7)
        repo.check(fragment(), false) { true }
        assertTrue(repo.observe(7).first().isEmpty())
    }

    @Test fun cacheClearPreservesAcceptedCorrectionsAndRejectedAnswers() = runBlocking {
        val rows = repo.check(fragment(), false) { true }
        repo.clear(false)
        assertEquals(1, repo.observe(7).first().size)
        repo.setState(rows.single { it.translation != null }.cacheKey, "rejected")
        repo.clear(false); assertEquals("rejected", repo.observe(7).first().single().state)
        repo.clear(true); assertTrue(repo.observe(7).first().isEmpty())
    }

    @Test fun cancellationDoesNotSaveOrAutomaticallyResendUncertainPaidWork() = runBlocking {
        gate = CompletableDeferred()
        val job = launch { repo.check(fragment(), true) { true } }
        withTimeout(3000) { while (calls == 0) delay(1) }
        job.cancelAndJoin(); gate = null
        assertTrue(repo.observe(7).first().isEmpty())
        repo.check(fragment(), true) { true }
        assertEquals(1, calls); assertEquals(1, repo.usage.value.unknown)
    }

    @Test fun longParagraphIsBatchedInsteadOfOneRequestPerWord() = runBlocking {
        val f = fragment((1..45).joinToString(" ") { "pista" } + ".")
        assertEquals(45, repo.check(f, true) { true }.size)
        assertEquals(3, calls)
        repo.check(f, true) { true }; assertEquals(3, calls)
    }

    @Test fun constructionCannotCoverAManuallyCorrectedNeighbour() = runBlocking {
        val f = fragment("La presa y el hombre se van identificando.", manual = mapOf("van" to "ручное"))
        assertFalse(f.terms.any { it.original == "van" })
        repo.check(f, false) { true }
        assertTrue(repo.observe(7).first().isEmpty())
    }

    @Test fun explicitlyAcceptingAConflictingSuggestionReplacesOnlyTheChosenSpan() = runBlocking {
        val f = fragment("La presa y el hombre se van identificando.")
        repo.check(f.copy(terms = f.terms.take(1)), false) { true }
        reply = { fakeReply(it).let { r -> r.copy(content = r.content.replace("постепенно отождествляются", "становятся похожими")) } }
        val second = repo.check(f.copy(terms = f.terms.drop(1)), false) { true }
        assertTrue(second.all { it.state == "proposed" })
        repo.setState(second.first().cacheKey, "accepted")
        val accepted = repo.observe(7).first().filter { it.state == "accepted" }
        assertTrue(accepted.isNotEmpty())
        assertTrue(accepted.all { it.translation == "становятся похожими" })
    }

    @Test fun upgradingV14PreservesBooksAndManualMeanings() = runBlocking {
        db.close(); app.deleteDatabase(fileName)
        val file = app.getDatabasePath(fileName)
        val old = SQLiteDatabase.openOrCreateDatabase(file, null)
        val schema = JSONObject(File("schemas/com.hanreader.app.LexiconDatabase/14.json").readText()).getJSONObject("database")
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i); val name = e.getString("tableName")
            old.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", name))
            val indices = e.optJSONArray("indices") ?: JSONArray()
            for (j in 0 until indices.length()) old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", name))
        }
        old.execSQL("INSERT INTO books (id,title,author,fileName,chapterCount,addedAt,lastOpenedAt,chapterIndex,blockIndex,charOffset,analyzedTokens) VALUES (7,'Book','','x.epub',1,0,0,0,0,0,0)")
        old.execSQL("INSERT INTO user_meanings (language,word,meaning,updatedAt) VALUES ('es-ES','pista','ручное',1)")
        old.version = 14; old.close()
        db = openDb()
        assertEquals("Book", db.bookDao().get(7)!!.title)
        assertEquals("ручное", db.userMeaningDao().all().single().meaning)
        assertTrue(db.aiCheckDao().observe(7).first().isEmpty())
    }
}

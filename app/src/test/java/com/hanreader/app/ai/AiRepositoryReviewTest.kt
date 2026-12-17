package com.hanreader.app.ai

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.BookEntity
import com.hanreader.app.LexiconDatabase
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiRepositoryReviewTest {
    private lateinit var db: LexiconDatabase
    private var config = AiConfig(enabled = true, consent = true, hasKey = true)
    private val term = AiTerm("t", "pista", "pista", "дорожка", 4, 9, "Una pista.")
    private val fragment = AiFragment(7, 0, 0, "test", term.sentence, "", "", "ANY", "",
        listOf(term), setOf(0, 3, 4, 9))
    private val calls = mutableListOf<Boolean>()
    private val models = mutableListOf<String>()
    private var onReview: suspend () -> Unit = {}
    private var confirm = true
    private var firstConfidence = "medium"
    private val hiddenTerm = AiTerm("t", "I see", "I see", "понимаю", 0, 5, "I see the door.")
    private val hidden = fragment.copy(text = hiddenTerm.sentence, language = "en-US",
        terms = listOf(hiddenTerm), boundaries = setOf(0, 1, 2, 5, 6, 9, 10, 14))

    private fun repository() = AiRepository(db, AiClient { _, model, payload ->
        models += model
        val sent = payload.getJSONArray("terms")
        assertEquals(1, sent.length())
        val reviewing = sent.getJSONObject(0).has("review_proposal")
        calls += reviewing
        if (reviewing) onReview()
        val target = sent.getJSONObject(0)
        val risk = target.getString("original") == hiddenTerm.original
        if (risk && reviewing) {
            val proposal = target.getJSONObject("review_proposal")
            assertTrue(proposal.isNull("translation"))
            assertTrue(proposal.isNull("reading"))
            assertTrue(proposal.getString("risk").isNotBlank())
        }
        val change = if (reviewing) confirm else !risk
        val gloss = if (risk) "вижу" else "улика"
        val row = JSONObject().put("term_id", target.getString("term_id")).put("needs_correction", change)
            .put("suggested_translation", if (change) gloss else JSONObject.NULL)
            .put("confidence", if (reviewing || risk) "high" else firstConfidence)
            .put("span", JSONObject().put("text", target.getString("original")))
        AiReply(JSONObject().put("results", JSONArray().put(row)).toString(), 11, true)
    }, { config }, { "mock-key" })

    @Before fun setup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(app, LexiconDatabase::class.java).allowMainThreadQueries().build()
        runBlocking {
            db.bookDao().insert(BookEntity(id = 7, title = "Test", author = "", fileName = "test.epub", chapterCount = 1))
        }
    }

    @After fun close() = db.close()

    @Test fun hiddenRiskDoesNotExposeAnEmptyProposalAndCanBeReviewedLater() = runBlocking {
        val first = repository().check(hidden, false) { true }.single()
        assertEquals("checked", first.state)
        assertNull(first.translation)
        assertEquals(listOf(false), calls)
        config = config.copy(twoStage = true)
        val corrected = repository().check(hidden, false) { true }.single()
        assertEquals("accepted", corrected.state)
        assertEquals("вижу", corrected.translation)
        assertEquals(first.cacheKey, corrected.cacheKey)
        assertEquals(corrected, repository().check(hidden, false) { true }.single())
        assertEquals(listOf(false, true), calls)
    }

    @Test fun hiddenRiskRefusalKeepsDictionaryAndDoesNotBillAgain() = runBlocking {
        config = config.copy(automatic = true)
        confirm = false
        val item = AiVisibleCheck(hidden, { true }, { true })
        repeat(2) { repository().checkVisibleGroup(listOf(item)) }
        assertEquals(listOf(false, true), calls)
        val row = db.aiCheckDao().get(hidden.key(hiddenTerm, config.model))!!
        assertEquals("checked", row.state)
        assertNull(row.translation)
        assertTrue(db.aiCheckDao().all().all { it.state == "checked" })
    }

    @Test fun optInReusesCachedProposalAndReturnsTheFinalState() = runBlocking {
        val repo = repository()
        val proposal = repo.check(fragment, false) { true }.single()
        assertEquals("proposed", proposal.state)
        assertEquals(listOf(false), calls)
        config = config.copy(twoStage = true)
        val result = repo.check(fragment, false) { true }.single()
        assertEquals("accepted", result.state)
        assertEquals(proposal.cacheKey, result.cacheKey)
        assertEquals(result, repository().check(fragment, false) { true }.single())
        assertEquals(listOf(false, true), calls)
        assertEquals(listOf(config.model, config.model), models)
        assertEquals(22L, repo.usage.value.tokens)
    }

    @Test fun hybridUsesProOnlyForReviewAndKeepsFlashCacheAcrossModeChanges() = runBlocking {
        config = config.copy(twoStage = true, hybridReview = true)
        val repo = repository()
        val result = repo.check(fragment, false) { true }.single()
        assertEquals("accepted", result.state)
        assertEquals(fragment.key(term, "deepseek-flash"), result.cacheKey)
        assertNotNull(db.aiCheckDao().get(fragment.reviewKey(term, "deepseek-flash")))
        assertNull(db.aiCheckDao().get(fragment.reviewKey(term, "deepseek-v4-pro")))
        config = config.copy(hybridReview = false)
        assertEquals(result, repository().check(fragment, false) { true }.single())
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), models)
        assertEquals(2, repo.usage.value.requests)
        val usage = repo.usage.value
        assertEquals(22L, usage.tokens)
        assertEquals(11L, usage.flash)
        assertEquals(11L, usage.pro)
        assertEquals(0.000033, usage.estimate("0,5", "2.5")!!, 1e-10)
        assertNull(usage.estimate("0.5", ""))
    }

    @Test fun oldTokensAndMissingRepliesAreNeverPricedAsFlash() {
        val usage = AiUsage(tokens = 100).record("deepseek-v4-pro", null).record("custom", 20)
        assertEquals(120L, usage.unclassified)
        assertEquals(1, usage.unknown)
        assertNull(usage.estimate("1", "2"))
        val flash = usage.record("deepseek-v4-flash", 1000)
        assertEquals(0.001, flash.estimate("1", "")!!, 1e-10)
        assertNull(flash.estimate("NaN", "1"))
    }

    @Test fun hybridDoesNotEnableReviewOrReplaceACustomModel() = runBlocking {
        config = config.copy(hybridReview = true)
        val repo = repository()
        assertEquals("proposed", repo.check(fragment, false) { true }.single().state)
        assertEquals(listOf("deepseek-flash"), models)
        config = config.copy(twoStage = true, model = "custom")
        assertEquals("accepted", repo.check(fragment, false) { true }.single().state)
        assertEquals(listOf("deepseek-flash", "custom", "custom"), models)
    }

    @Test fun hybridDoesNotSpendProRequestOnConfidentFlashAnswer() = runBlocking {
        config = config.copy(twoStage = true, hybridReview = true)
        firstConfidence = "high"
        val repo = repository()
        assertEquals("accepted", repo.check(fragment, false) { true }.single().state)
        assertEquals(listOf("deepseek-flash"), models)
        assertEquals(1, repo.usage.value.requests)
        assertNull(db.aiCheckDao().get(fragment.reviewKey(term, config.model)))
    }

    @Test fun automaticReviewOnlySwitchesModelsWhenOptedIn() = runBlocking {
        config = config.copy(automatic = true, twoStage = true, hybridReview = true)
        val repo = repository()
        val item = AiVisibleCheck(fragment, { true }, { true })
        repo.checkVisibleGroup(listOf(item))
        repo.checkVisibleGroup(listOf(item))
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), models)
        assertEquals("accepted", db.aiCheckDao().get(fragment.key(term, config.model))?.state)
    }

    @Test fun refusalRemovesTheProposalAndKeepsTheDictionaryValue() = runBlocking {
        config = config.copy(twoStage = true)
        confirm = false
        val repo = repository()
        val result = repo.check(fragment, false) { true }.single()
        assertEquals("checked", result.state)
        assertEquals(term.base, result.base)
        assertNull(result.translation)
        assertTrue(db.aiCheckDao().all().none { it.state == "proposed" })
        assertEquals(result, repository().check(fragment, false) { true }.single())
        assertEquals(listOf(false, true), calls)
    }

    @Test fun quotaDefersOnlyTheReviewAndDuplicateInputsCostNothingExtra() = runBlocking {
        config = config.copy(twoStage = true, limit = 1, hybridReview = true)
        val repo = repository()
        val item = AiVisibleCheck(fragment, { true }, { true })
        repo.checkGroup(listOf(item, item))
        assertEquals(listOf(false), calls)
        assertNull(db.aiCheckDao().get(fragment.reviewKey(term, config.model)))
        config = config.copy(limit = 2)
        repo.checkGroup(listOf(item, item))
        assertEquals(listOf(false, true), calls)
        assertEquals(2, repo.usage.value.requests)
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), models)
        assertEquals("accepted", db.aiCheckDao().get(fragment.key(term, config.model))?.state)
    }

    @Test fun choiceMadeWhileReviewIsRunningWins() = runBlocking {
        config = config.copy(twoStage = true)
        val repo = repository()
        onReview = { repo.setState(fragment.key(term, config.model), "rejected") }
        assertEquals("rejected", repo.check(fragment, false) { true }.single().state)
        assertEquals("rejected", repository().check(fragment, false) { true }.single().state)
        assertEquals(listOf(false, true), calls)
    }

    @Test fun timeoutCountsOnceAndDoesNotTriggerAnotherPaidReview() = runBlocking {
        config = config.copy(twoStage = true, hybridReview = true)
        val repo = repository()
        onReview = { throw java.io.IOException("synthetic timeout") }
        val result = repo.check(fragment, false) { true }.single()
        assertEquals("proposed", result.state)
        assertEquals(1, repo.usage.value.unknown)
        assertEquals(result, repository().check(fragment, false) { true }.single())
        assertEquals(listOf(false, true), calls)
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), models)
    }

    private fun independentRepo(flash: String = "тропа", pro: String? = "улика") =
        AiRepository(db, AiClient { _, model, payload ->
            models += model
            val second = model == "deepseek-v4-pro"
            val target = payload.getJSONArray("terms").getJSONObject(0)
            assertEquals(second, target.has("current_translation"))
            assertEquals(second, target.has("candidate"))
            if (second) {
                assertEquals(flash, target.getJSONObject("candidate").getString("translation"))
                if (pro == null) throw java.io.IOException("timeout")
            }
            val row = JSONObject().put("term_id", term.id).put("span", term.original)
                .put("translation", if (second) pro else flash)
            AiReply(JSONObject().put("results", JSONArray().put(row)).toString(), 13, true)
        }, { config }, { "mock-key" })

    @Test fun independentModesKeepSeparateCachesAndReuseTheirOwnAnswers() = runBlocking {
        val repo = independentRepo()
        config = config.copy(independentFlash = true, twoStage = true, hybridReview = true)
        assertEquals("тропа", repo.check(fragment, false) { true }.single().translation)
        config = config.copy(independentPro = true)
        val corrected = repo.check(fragment, false) { true }.single()
        assertEquals("улика", corrected.translation)
        assertEquals(corrected, repo.check(fragment, false) { true }.single())
        config = config.copy(independentPro = false)
        assertEquals("тропа", repo.check(fragment, false) { true }.single().translation)
        assertEquals(listOf("deepseek-flash", "deepseek-flash", "deepseek-v4-pro"), models)
        assertEquals(39L, repo.usage.value.tokens)
    }

    @Test fun dictionaryAgreementNeedsNoPaidReview() = runBlocking {
        config = config.copy(independentFlash = true, independentPro = true)
        val row = independentRepo("ДОРОЖКА.").check(fragment, false) { true }.single()
        assertEquals("checked", row.state)
        assertEquals(listOf("deepseek-flash"), models)
    }

    @Test fun proTimeoutKeepsFlashWithoutRebilling() = runBlocking {
        config = config.copy(independentFlash = true, independentPro = true)
        val repo = independentRepo(pro = null)
        repeat(2) { assertEquals("тропа", repo.check(fragment, false) { true }.single().translation) }
        assertEquals(2, models.size)
        assertEquals(1, repo.usage.value.unknown)
    }

    @Test fun dailyLimitKeepsIndependentFlash() = runBlocking {
        config = config.copy(independentFlash = true, independentPro = true, limit = 1)
        val repo = independentRepo()
        assertEquals("тропа", repo.check(fragment, false) { true }.single().translation)
        assertEquals(listOf("deepseek-flash"), models)
    }

    @Test fun oneProBatchPerViewportEvenWhenFlashNeedsTwo() = runBlocking {
        config = config.copy(automatic = true, independentFlash = true, independentPro = true)
        val repo = AiRepository(db, AiClient { _, model, payload ->
            models += model
            val paragraphs = payload.optJSONArray("paragraphs") ?: JSONArray().put(payload)
            val reply = JSONArray()
            for (i in 0 until paragraphs.length()) {
                val t = paragraphs.getJSONObject(i).getJSONArray("terms").getJSONObject(0)
                val pro = model == "deepseek-v4-pro"
                assertEquals(pro, t.has("current_translation"))
                assertEquals(pro, t.has("candidate"))
                reply.put(JSONObject().put("term_id", t.getString("term_id"))
                    .put("span", "pista").put("translation", if (pro) "улика" else "тропа"))
            }
            AiReply(JSONObject().put("results", reply).toString(), 12, true)
        }, { config }, { "mock-key" })
        val batch = (0..AiContext.BATCH).map {
            AiVisibleCheck(fragment.copy(block = it), { true }, { true })
        }
        repeat(2) { repo.checkVisibleGroup(batch) }
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro", "deepseek-flash"), models)
        val rows = db.aiCheckDao().all()
        assertEquals(AiContext.BATCH, rows.count { it.translation == "улика" })
        assertEquals(1, rows.count { it.translation == "тропа" })
    }

    @Test fun selectiveProSkipsOrdinaryDisagreementAndKeepsModeCachesSeparate() = runBlocking {
        config = config.copy(independentFlash = true, independentPro = true, selectivePro = true)
        val repo = independentRepo()
        repeat(2) { assertEquals("тропа", repo.check(fragment, false) { true }.single().translation) }
        assertEquals(listOf("deepseek-flash"), models)
        config = config.copy(selectivePro = false)
        assertEquals("улика", repo.check(fragment, false) { true }.single().translation)
        config = config.copy(selectivePro = true)
        assertEquals("тропа", repo.check(fragment, false) { true }.single().translation)
        assertEquals(listOf("deepseek-flash", "deepseek-flash", "deepseek-v4-pro"), models)
    }

    @Test fun selectiveReviewKeepsTheOtherWordAndSendsOnlyTheExpression() = runBlocking {
        config = config.copy(independentFlash = true, independentPro = true, selectivePro = true)
        val text = "I see light."
        val items = listOf(hiddenTerm.copy(sentence = text), AiTerm("s", "light", "light", "лёгкий", 6, 11, text))
        val input = hidden.copy(text = text, terms = items, boundaries = setOf(0, 1, 2, 5, 6, 11))
        val repo = AiRepository(db, AiClient { _, model, payload ->
            models += model
            val pro = model == "deepseek-v4-pro"
            val terms = payload.getJSONArray("terms")
            assertEquals(if (pro) 1 else 2, terms.length())
            val reply = JSONArray()
            for (i in 0 until terms.length()) {
                val sent = terms.getJSONObject(i)
                val id = sent.getString("term_id")
                if (pro) assertEquals(hiddenTerm.id, id)
                val translation = if (id == "s") "свет" else if (pro) "я вижу" else "вижу"
                reply.put(JSONObject().put("term_id", id).put("span", sent.getString("original"))
                    .put("translation", translation))
            }
            AiReply(JSONObject().put("results", reply).toString(), 12, true)
        }, { config }, { "mock-key" })
        repeat(2) {
            assertEquals(setOf("я вижу", "свет"), repo.check(input, false) { true }.map { it.translation }.toSet())
        }
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), models)
    }

    @Test fun rejectingIndependentGlossLeavesTheClassicBookDictionaryAlone() = runBlocking {
        val store = object : AiBookTermStore {
            var data = mapOf(7L to mapOf("pista" to "след"))
            override fun load() = data
            override fun save(terms: Map<Long, Map<String, String>>) { data = terms }
        }
        config = config.copy(independentFlash = true, independentPro = true, selectivePro = true)
        val repo = AiRepository(db, AiClient { _, _, _ ->
            AiReply("""{"results":[{"term_id":"t","span":"pista","translation":"улика"}]}""", 10, true)
        }, { config }, { "mock" }, bookTermStore = store)
        val row = repo.check(fragment, false) { true }.single()
        repo.setState(row.cacheKey, "rejected", independent = true)
        assertEquals("rejected", db.aiCheckDao().get(row.cacheKey)?.state)
        assertEquals("след", store.data[7L]?.get("pista"))
    }

    @Test fun unansweredIndependentWordsWaitAcrossRestartButAllowManualChecks() = runBlocking {
        val file = java.io.File.createTempFile("misses", ".cache")
        var day = 50L
        var count = 0
        config = config.copy(automatic = true, independentFlash = true, independentPro = true, selectivePro = true)
        fun fresh() = AiRepository(db, AiClient { _, _, _ ->
            count++
            AiReply("""{"results":[]}""", 7, true)
        }, { config }, { "mock" }, today = { day }, missFile = file)
        try {
            fresh().check(fragment, true) { true }
            assertEquals(1, count)
            assertTrue(file.readLines().last().matches(Regex("[a-f0-9]{64}")))
            assertFalse(file.readText().contains(term.original))
            fresh().check(fragment, true) { true }
            assertEquals(1, count)
            fresh().check(fragment, false) { true }
            assertEquals(2, count)
            config = config.copy(selectivePro = false)
            fresh().check(fragment, true) { true }
            assertEquals(3, count)
            config = config.copy(selectivePro = true)
            day++
            fresh().check(fragment, true) { true }
            assertEquals(4, count)
            fresh().clear(false)
            fresh().check(fragment, true) { true }
            assertEquals(5, count)
        } finally { file.delete() }
    }

    @Test fun aMissingTermDoesNotBlockTheNextWordOrLeakIntoANewContext() = runBlocking {
        val file = java.io.File.createTempFile("partial", ".cache")
        config = config.copy(automatic = true, independentFlash = true)
        val sent = mutableListOf<List<String>>()
        fun fresh() = AiRepository(db, AiClient { _, _, data ->
            val terms = data.getJSONArray("terms")
            sent += (0 until terms.length()).map { terms.getJSONObject(it).getString("term_id") }
            AiReply("""{"results":[]}""", 13, true)
        }, { config }, { "mock" }, missFile = file)
        try {
            val another = term.copy(id = "u", original = "Una", lemma = "uno", start = 0, end = 3, base = "одна")
            fresh().check(fragment, true) { true }
            fresh().check(fragment.copy(terms = listOf(another, term)), true) { true }
            fresh().check(fragment.copy(text = "Una pista!"), true) { true }
            assertEquals(listOf(listOf("t"), listOf("u"), listOf("t")), sent)
        } finally { file.delete() }
    }

    @Test fun unansweredKeysAreBoundedAndOldOrDamagedDataIsIgnored() = runBlocking {
        val file = java.io.File.createTempFile("keys", ".cache")
        try {
            val hashes = (0..2050).map { AiContext.hash("synthetic-$it") }
            AiMissCache(file).remember(10, hashes)
            val kept = AiMissCache(file).forDay(10)
            assertEquals(hashes.takeLast(2048).toSet(), kept)
            assertTrue(AiMissCache(file).forDay(11).isEmpty())
            file.writeText("10\ninvalid\n" + hashes.first())
            assertEquals(setOf(hashes.first()), AiMissCache(file).forDay(10))
            file.writeText("unreadable")
            assertTrue(AiMissCache(file).forDay(10).isEmpty())
        } finally { file.delete() }
    }
}

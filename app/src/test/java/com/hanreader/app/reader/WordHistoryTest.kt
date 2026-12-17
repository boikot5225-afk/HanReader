package com.hanreader.app.reader

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hanreader.app.*
import com.hanreader.app.en.EnEngineTest
import com.hanreader.app.epub.TxtBook
import com.hanreader.app.es.EsEngineTest
import com.hanreader.app.zh.ZhSegmenterTest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.compose.ui.geometry.Rect

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WordHistoryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val engine by lazy { EsEngineTest.load() }
    private lateinit var db: LexiconDatabase
    private val source = EncounterSource("book:1", "Книга", 1)
    private fun chapter(text: String) = ChapterBuilder.build(TxtBook(text.toByteArray(), "Test"), 0, engine)
    private fun batch(text: String = "Hablo y hablamos.", source: EncounterSource = this.source): EncounterBatch {
        val ch = chapter(text)
        return WordHistory.batch(source, ch, listOf(WikiVisibleSpan(0, 0, text.length)), engine, 100)
    }
    @Before fun setup(): Unit = runBlocking {
        db = Room.inMemoryDatabaseBuilder(app, LexiconDatabase::class.java).build()
        db.bookDao().insert(BookEntity(1, "Книга", "", "test.epub", 1))
        Unit
    }
    @After fun close() { db.close() }

    @Test fun adaptiveSnapshotCountsDifferentPlacesAndDistinctLookupLocations() = runBlocking {
        val dao = db.wordHistoryDao()
        val batch = batch("Hablo y hablamos. Hablo y hablamos.")
        val words = batch.words.filter { it.lemma == "hablar" }
        dao.record(batch.copy(words = words.take(3)))
        val exposures = exposureSnapshot(dao, engine.info.tag, words)
        val next = exposures.getValue(words[3].id)
        assertTrue(adaptiveHide(next.familiarity, next.ordinal, false, false))
        assertEquals(2L, exposures.getValue(words.first().id).familiarity!!.encounters)
        repeat(3) { dao.record(batch.copy(words = words.take(1)), lookup = true) }
        val after = exposureSnapshot(dao, engine.info.tag, words).getValue(words[3].id)
        assertEquals(1L, after.familiarity!!.lookups)
    }

    @Test fun differentPartsOfSpeechUseOnlyTheirOwnRegisteredLocations() = runBlocking {
        val dao = db.wordHistoryDao()
        val en = EnEngineTest.engine
        val text = "A block. A block. A block. They block. A block."
        val chapter = ChapterBuilder.build(TxtBook(text.toByteArray(), "Test"), 0, en)
        val batch = WordHistory.batch(source, chapter, listOf(WikiVisibleSpan(0, 0, text.length)), en, adaptive = true)
        val words = batch.words.filter { it.lemma == "block" }
        assertEquals(5, words.size)
        val requests = ReadingRequests()
        val noun = "block/noun"
        val verb = "block/verb"
        val blocks = batch.fragments.associate { it.id to it.block }
        val keys = adaptiveScopes(chapter, words, blocks, en)
        assertEquals(listOf(noun, noun, noun, verb, noun), words.map { keys[it.id] })
        requests.places(words.take(3).associate { it.id to keys.getValue(it.id) })
        dao.record(batch.copy(words = words.take(3)))
        repeat(2) { dao.record(batch.copy(words = words.take(1)), lookup = true) }
        val fresh = words.takeLast(2)
        val scopes = requests.places(fresh.associate { it.id to keys.getValue(it.id) })
        val history = exposureSnapshot(dao, en.info.tag, fresh, scopes)
        assertEquals(Exposure(WordFamiliarity(verb, 0, 0, 0, 0), 1), history[fresh.first().id])
        assertEquals(Exposure(WordFamiliarity(noun, 3, 1, 0, 0), 1), history[fresh.last().id])
        assertEquals(WordHistoryStats(3, 2, 1), dao.stats(en.info.tag, "block").first())
        requests.request(noun, ReadingPlace(0, 0, 1))
        val next = ReadingPlace(0, 0, 10)
        assertFalse(requests.wants(verb, next))
        assertTrue(requests.wants(noun, next))
        dao.clearWord(en.info.tag, "block")
        assertEquals(0L, exposureSnapshot(dao, en.info.tag, fresh, scopes)
            .getValue(fresh.last().id).familiarity!!.encounters)
    }

    @Test fun dictionaryRequestCanCrossChaptersAndBeRenewed() {
        val requests = ReadingRequests()
        val first = ReadingPlace(0, 0, 0)
        val next = ReadingPlace(1, 0, 0)
        requests.request("charge", first)
        assertFalse(requests.wants("charge", first))
        assertTrue(requests.wants("charge", next))
        requests.grant("charge", next)
        requests.request("charge", next)
        assertTrue(requests.restored("charge", next))
        assertFalse(requests.wants("charge", next))
        assertTrue(requests.wants("charge", next.copy(start = 10)))
    }

    @Test fun repeatedPagesAndOverlappingSpansDoNotInflateEncounters() = runBlocking {
        val dao = db.wordHistoryDao()
        val first = batch()
        dao.record(first); dao.record(first)
        val ch = chapter("Hablo y hablamos.")
        val overlapping = WordHistory.batch(source, ch, listOf(WikiVisibleSpan(0, 0, 16), WikiVisibleSpan(0, 0, 5)), engine, 999)
        dao.record(overlapping)
        assertEquals(WordHistoryStats(2, 0, 1), dao.stats(engine.info.tag, "hablar").first())
        assertTrue(dao.contexts(engine.info.tag, "hablar").first().all { it.firstSeen == 100L })
    }

    @Test fun familiarityJoinsWordFormsAcrossDaysAndRespondsToDictionaryLookups() = runBlocking {
        val dao = db.wordHistoryDao()
        val words = batch("Hablo y hablamos. Hablo y hablamos. Hablo y hablamos. Hablo y hablamos.")
        val occurrences = words.words.filter { it.lemma == "hablar" }
        assertEquals(8, occurrences.size)
        suspend fun stats() = dao.familiarity(engine.info.tag, listOf("hablar")).first().single()

        dao.record(words.copy(words = occurrences.take(2)))
        assertEquals(FamiliarityLevel.NEW, stats().level)
        dao.record(words.copy(words = occurrences.take(7)))
        assertEquals(FamiliarityLevel.REPEATED, stats().level)
        dao.record(words.copy(words = listOf(occurrences.last().copy(firstSeen = 2 * 86_400_000L))))
        assertEquals(WordFamiliarity("hablar", 8, 0, 0, 0), stats())
        assertEquals(FamiliarityLevel.REPEATED, stats().level)
        dao.record(words.copy(words = occurrences.take(3).map { it.copy(firstWithoutHint = 100L) }))
        assertEquals(FamiliarityLevel.REPEATED, stats().level)
        dao.record(words.copy(words = listOf(occurrences.last().copy(firstWithoutHint = 2 * 86_400_000L))))
        assertEquals(WordFamiliarity("hablar", 8, 0, 4, 2), stats())
        assertEquals(FamiliarityLevel.FAMILIAR, stats().level)
        dao.record(words.copy(words = listOf(occurrences.last())), lookup = true)
        assertEquals(WordFamiliarity("hablar", 8, 1, 3, 1), stats())
        assertEquals(FamiliarityLevel.REPEATED, stats().level)
        repeat(4) { dao.record(words.copy(words = listOf(occurrences.first())), lookup = true) }
        assertEquals(8L, stats().encounters)
        assertEquals(5L, stats().lookups)
        assertEquals(FamiliarityLevel.LOOKED_UP, stats().level)
        assertTrue(dao.familiarity("en-US", listOf("hablar")).first().isEmpty())
    }

    @Test fun fadedHintCanQualifyTheSamePlaceOnce() = runBlocking {
        val text = "Hablo y hablamos."
        val ch = chapter(text)
        val dao = db.wordHistoryDao()
        val session = WordHistorySession(source, ch, engine)
        val span = listOf(WikiVisibleSpan(0, 0, text.length))
        val block = ch.blocks.first() as ReaderBlock.Text
        val target = block.tokens.indexOfFirst { it.text == "Hablo" }
        assertTrue(target >= 0)
        val token = block.tokens[target]
        val hints = mapOf("Hablo" to "говорю")
        assertFalse(HistoryHints(hints).isUnassisted(0, target, token))
        assertFalse(HistoryHints(hints + ("@0:${token.start}" to "говорю"), emptyMap()).isUnassisted(0, target, token))
        assertFalse(HistoryHints(hints + ("@0:${token.start}" to ""), emptyMap()).isUnassisted(0, target, token))
        session.record(span, dao)
        val faded = HistoryHints(hints, emptyMap())
        assertEquals(1, session.record(span, dao) { bi, ti -> ti == target && faded.isUnassisted(bi, ti, token) })
        assertEquals(0, session.record(span, dao) { _, ti -> ti == target })
        val stats = dao.familiarity(engine.info.tag, listOf("hablar")).first().single()
        assertEquals(2L, stats.encounters)
        assertEquals(1L, stats.unassisted)
    }
    @Test fun lookupsAreIndependentAndAtomicAcrossConcurrentRequests() = runBlocking {
        val ch = chapter("Hablo y hablamos.")
        val lookup = WordHistory.batch(source, ch, listOf(WikiVisibleSpan(0, 0, 5)), engine, selection = true)
        coroutineScope { repeat(10) { launch(Dispatchers.Default) { db.wordHistoryDao().record(lookup, true) } } }
        assertEquals(WordHistoryStats(1, 10, 1), db.wordHistoryDao().stats(engine.info.tag, "hablar").first())
    }
    @Test fun differentSourcesAndChangedTextStaySeparate() = runBlocking {
        val dao = db.wordHistoryDao()
        dao.record(batch())
        dao.record(batch(source = EncounterSource("wiki:es:42", "Статья")))
        dao.record(batch("Hablo y hablamos mucho."))
        assertEquals(WordHistoryStats(6, 0, 2), dao.stats(engine.info.tag, "hablar").first())
        assertEquals(setOf("Книга", "Статья"), dao.contexts(engine.info.tag, "hablar").first().map { it.title }.toSet())
    }
    @Test fun deletionCascadesAndLateBookWriteDoesNotResurrectHistory() = runBlocking {
        val dao = db.wordHistoryDao()
        dao.record(batch()); dao.record(batch(source = EncounterSource("wiki:es:42", "Статья")))
        db.bookDao().delete(1)
        assertEquals(2, dao.stats(engine.info.tag, "hablar").first().encounters)
        assertTrue(runCatching { dao.record(batch()) }.isFailure)
        assertEquals(2, dao.stats(engine.info.tag, "hablar").first().encounters)
    }
    @Test fun clearingOneWordDoesNotChangeOtherWordsOrLearningMarks() = runBlocking {
        val dao = db.wordHistoryDao()
        dao.record(batch())
        dao.clearWord(engine.info.tag, "hablar")
        assertEquals(0, dao.stats(engine.info.tag, "hablar").first().encounters)
        assertEquals(1, dao.stats(engine.info.tag, "y").first().encounters)
        assertTrue(db.knownWordDao().observeWords(engine.info.tag).first().isEmpty())
    }
    @Test fun historySurvivesDatabaseReopen() = runBlocking {
        val name = "word-history-restart"
        app.deleteDatabase(name)
        fun open() = Room.databaseBuilder(app, LexiconDatabase::class.java, name).build()
        val initial = open()
        initial.wordHistoryDao().record(batch(source = EncounterSource("wiki:es:42", "Статья")), true)
        initial.close()
        val reopened = open()
        try { assertEquals(WordHistoryStats(2, 2, 1), reopened.wordHistoryDao().stats(engine.info.tag, "hablar").first()) }
        finally { reopened.close(); app.deleteDatabase(name) }
    }
    @Test fun chineseAndEnglishUseTheirOwnLemmasAndLanguageNamespaces() {
        val en = EnEngineTest.engine
        val text = "A teacher and teachers."
        val ch = ChapterBuilder.build(TxtBook(text.toByteArray(), "Test"), 0, en)
        val result = WordHistory.batch(EncounterSource("wiki:en:1", "English"), ch, listOf(WikiVisibleSpan(0, 0, text.length)), en)
        assertEquals(2, result.words.count { it.lemma == "teacher" })
        assertTrue(result.words.all { it.language == en.info.tag })
        val zh = ZhEngine(ZhSegmenterTest.dict, 0)
        val chinese = "他去图书馆。图书馆有书。"
        val zhChapter = ChapterBuilder.build(TxtBook(chinese.toByteArray(), "Test"), 0, zh)
        val words = WordHistory.batch(EncounterSource("wiki:zh:1", "中文"), zhChapter,
            listOf(WikiVisibleSpan(0, 0, chinese.length)), zh).words
        assertEquals(2, words.count { it.lemma == "图书馆" })
        assertTrue(words.all { it.language == zh.info.tag })
    }
    @Test fun onlyFullyVisibleWordsAndBoundedContextsAreRecorded() {
        val ch = chapter("Hablo y hablamos.")
        assertTrue(WordHistory.batch(source, ch, listOf(WikiVisibleSpan(0, 1, 4)), engine).words.isEmpty())
        assertTrue(WordHistory.batch(source, ch, listOf(WikiVisibleSpan(0, 0, 17)), engine, selection = true).words.isEmpty())
        val long = "hablamos ".repeat(1500)
        val result = WordHistory.batch(source, chapter(long), listOf(WikiVisibleSpan(0, 12000, 12050)), engine)
        assertTrue(result.words.isNotEmpty())
        assertTrue(result.fragments.all { it.text.length <= 8200 })
        result.words.forEach { word ->
            val fragment = result.fragments.first { it.id == word.fragmentId }
            assertEquals(word.original, fragment.text.substring(word.start - fragment.textStart, word.end - fragment.textStart))
        }
    }
    @Test fun viewportExcludesPrefetchedPagesAndOffscreenLines() {
        val viewport = EncounterViewport()
        viewport.viewport = Rect(0f, 0f, 300f, 200f)
        viewport.bounds["active"] = 0 to Rect(0f, -100f, 300f, 300f)
        viewport.lines["active"] = listOf(ReaderLineRange(0, 5, 0f, 20f), ReaderLineRange(6, 12, 100f, 120f), ReaderLineRange(13, 20, 350f, 370f))
        viewport.bounds["prefetch"] = 1 to Rect(300f, 0f, 600f, 200f)
        viewport.lines["prefetch"] = listOf(ReaderLineRange(0, 10, 0f, 20f))
        assertEquals(listOf(WikiVisibleSpan(0, 6, 12)), viewport.visible())
    }
    @Test fun failedHistoryReplacementRollsBackOldContextsAndCounters() = runBlocking {
        val dao = db.wordHistoryDao()
        dao.record(batch(), lookup = true)
        val saved = dao.snapshot()
        val broken = saved.copy(words = saved.words + saved.words.first().copy(id = "c".repeat(64), fragmentId = "missing"))
        assertTrue(runCatching { dao.replaceAll(broken) }.isFailure)
        assertEquals(saved, dao.snapshot())
        dao.replaceAll(com.hanreader.app.WordHistoryBackup(emptyList(), emptyList()))
        assertTrue(dao.allWords().isEmpty())
        assertTrue(dao.allFragments().isEmpty())
    }
    @Test fun revisitingSessionDoesNoLemmatizationAndDoesNotTouchTheDatabase() = runBlocking {
        var lemmas = 0
        val counting = object : com.hanreader.app.lang.LanguageModule by engine {
            override fun lemma(word: String): String { lemmas++; return engine.lemma(word) }
        }
        val ch = chapter("Hablo y hablamos.")
        val session = WordHistorySession(source, ch, counting)
        val spans = listOf(WikiVisibleSpan(0, 0, 17))
        assertTrue(session.record(spans, db.wordHistoryDao()) > 0)
        val before = lemmas
        val snapshot = db.wordHistoryDao().snapshot()
        repeat(100) { assertEquals(0, session.record(spans, db.wordHistoryDao())) }
        assertEquals(before, lemmas)
        assertEquals(snapshot, db.wordHistoryDao().snapshot())
    }
    @Test fun hugeParagraphWorkIsBoundedByVisibleWordsRatherThanChapterLength() = runBlocking {
        var reads = 0
        var lemmas = 0
        val tokens = object : AbstractList<RToken>() {
            override val size = 100_000
            override fun get(index: Int): RToken {
                reads++
                return RToken("hablamos", "hablar", com.hanreader.app.zh.TokenKind.HAN, index * 9, index * 9 + 8, true)
            }
        }
        val text = "hablamos ".repeat(100_000)
        val ch = ChapterContent(0, "Long", listOf(ReaderBlock.Text(text, false, tokens)), 0, text.length)
        val counting = object : com.hanreader.app.lang.LanguageModule by engine {
            override fun lemma(word: String): String { lemmas++; return engine.lemma(word) }
        }
        val session = WordHistorySession(source, ch, counting)
        val spans = listOf(WikiVisibleSpan(0, 99_900 * 9, 99_930 * 9))
        assertEquals(30, session.record(spans, db.wordHistoryDao()))
        assertTrue("Only binary search and the visible 30 tokens should be read: $reads", reads < 80)
        assertEquals(30, lemmas)
        repeat(100) { assertEquals(0, session.record(spans, db.wordHistoryDao())) }
        assertEquals(30, lemmas)
        assertEquals(30, db.wordHistoryDao().allWords().size)
    }

    @Test fun exposureEvidenceDistinguishesPlacesDaysAndRepeatTaps() = runBlocking {
        val dao = db.wordHistoryDao()
        val rows = batch("Hablo y hablamos. Hablo y hablamos.")
        val four = rows.words.filter { it.lemma == "hablar" }
        assertEquals(4, four.size)
        val evidence = dao.evidence(engine.info.tag, "hablar")
        assertEquals(WordHistoryEvidence(0, 0, 0, 0, 0, 0), evidence.first())
        dao.record(rows.copy(words = four.take(2).map { it.copy(firstWithoutHint = 100) }))
        dao.record(rows.copy(words = listOf(four[2].copy(firstWithoutHint = 172_800_000))))
        dao.record(rows.copy(words = four.takeLast(1)))
        assertEquals(WordHistoryEvidence(4, 0, 1, 0, 3, 2), evidence.first())
        repeat(3) { dao.record(rows.copy(words = listOf(four[2])), lookup = true) }
        assertEquals(WordHistoryEvidence(4, 3, 1, 1, 2, 1), evidence.first())
        dao.record(batch("Hablo.", EncounterSource("wiki:es:42", "Artículo")), lookup = true)
        assertEquals(WordHistoryEvidence(5, 4, 2, 2, 2, 1), evidence.first())
        assertEquals(WordHistoryEvidence(0, 0, 0, 0, 0, 0), dao.evidence("en-US", "hablar").first())
    }

    @Test fun absentHintsDoNotCountAsRecallTrials() {
        val text = "Hablo y hablamos."
        val token = (chapter(text).blocks.first() as ReaderBlock.Text).tokens.first { it.text == "Hablo" }
        assertFalse(HistoryHints(null).isUnassisted(0, 0, token))
        assertFalse(HistoryHints(emptyMap(), hidden = { _, _ -> true }).isUnassisted(0, 0, token))
        assertFalse(HistoryHints(mapOf("@0:0" to ""), hidden = { _, _ -> true }).isUnassisted(0, 0, token))
        assertTrue(HistoryHints(mapOf("Hablo" to "говорю"), hidden = { _, _ -> true }).isUnassisted(0, 0, token))
        val extra = HistoryHints(emptyMap(), hiddenExtra = { _, _ -> true })
        assertTrue(extra.isUnassisted(0, 0, token))
        assertFalse(HistoryHints(null, hiddenExtra = { _, _ -> true }).isUnassisted(0, 0, token))
        val dependent = token.copy(pinyin = com.hanreader.app.lang.IN_PHRASE)
        assertFalse(extra.isUnassisted(0, 0, dependent))
        assertFalse(HistoryHints(mapOf("Hablo" to "говорю"), hidden = { _, _ -> true }).isUnassisted(0, 0, dependent))
    }

    @Test fun strictExposureAreaPreservesOriginalAutomaticRequestArea() {
        val viewport = EncounterViewport()
        viewport.viewport = Rect(0f, 0f, 300f, 200f)
        viewport.bounds["edge"] = 1 to Rect(299f, 0f, 599f, 200f)
        viewport.lines["edge"] = listOf(ReaderLineRange(0, 14, 0f, 20f))
        viewport.bounds["partial"] = 0 to Rect(0f, -9f, 300f, 200f)
        viewport.lines["partial"] = listOf(ReaderLineRange(0, 6, 0f, 20f), ReaderLineRange(7, 14, 20f, 40f))
        assertEquals(listOf(WikiVisibleSpan(0, 0, 14), WikiVisibleSpan(1, 0, 14)), viewport.visible())
        assertEquals(viewport.visible(), viewport.visible(article = true))
        assertEquals(listOf(WikiVisibleSpan(0, 7, 14)), viewport.stableVisible())
    }

    @Test fun phraseAndParticleOpeningsShareOnePositionButNotTheObject() = runBlocking {
        val en = EnEngineTest.engine
        val text = "She took the map and spread it out flat."
        val ch = ChapterBuilder.build(TxtBook(text.toByteArray(), "Test"), 0, en)
        val block = ch.blocks.first() as ReaderBlock.Text
        val first = block.tokens.indexOfFirst { it.text == "spread" }
        val last = block.tokens.indexOfFirst { it.text == "out" }
        val pronoun = block.tokens.indexOfFirst { it.text == "it" }
        fun span(a: Int, b: Int = a) = WikiVisibleSpan(0, block.tokens[a].start, block.tokens[b].end)
        assertEquals(span(first), historyLookupSpan(block, span(last), true))
        assertEquals(span(first), historyLookupSpan(block, span(first, last), true))
        assertEquals(span(pronoun), historyLookupSpan(block, span(pronoun), true))
        assertEquals(span(first, pronoun), historyLookupSpan(block, span(first, pronoun), true))
        assertEquals(span(last), historyLookupSpan(block, span(last), false))
        assertEquals(first, historyHeadIndex(block.tokens, last))
        assertEquals(pronoun, historyHeadIndex(block.tokens, pronoun))
        assertEquals("spread out", historySelectionLemma(block, first, last, en, adaptive = true))
        assertEquals("spread it out", historySelectionLemma(block, first, last, en, adaptive = false))
        val passive = WordHistory.batch(source, ch, listOf(WikiVisibleSpan(0, 0, text.length)), en,
            adaptive = true, withoutHint = { _, _ -> true })
        val head = passive.words.single { it.lemma == "spread out" }
        fun select(a: Int, b: Int) = WordHistory.batch(source, ch, listOf(WikiVisibleSpan(0, block.tokens[a].start,
            block.tokens[b].end)), en, selection = true, adaptive = true)
        assertEquals(head.id, select(first, last).words.single().id)
        assertEquals(head.id, select(last, last).words.single().id)
        assertNotEquals(head.id, select(pronoun, pronoun).words.single().id)
        val dao = db.wordHistoryDao()
        dao.record(passive)
        dao.record(select(first, last), true)
        dao.record(select(last, last), true)
        assertEquals(WordHistoryEvidence(1, 2, 1, 1, 0, 0), dao.evidence(en.info.tag, "spread out").first())
    }

    @Test fun adaptiveColoursDoNotTransferAHistoryAcrossAmbiguousSpellings() {
        val original = chapter("Ella vino con vino.")
        val paragraph = original.blocks.first() as ReaderBlock.Text
        val first = paragraph.tokens.first { it.text == "vino" }
        val last = paragraph.tokens.last { it.text == "vino" }
        val ch = original.copy(blocks = listOf(paragraph.copy(tokens = paragraph.tokens.map {
            when (it) {
                first -> it.copy(pinyin = "venir", contextMeaning = null, phraseLemma = null)
                last -> it.copy(pinyin = "vino", contextMeaning = null, phraseLemma = null)
                else -> it
            }
        })))
        fun colors(start: Int, end: Int, adaptive: Boolean = true) =
            visibleHistoryLemmas(ch, engine, listOf(WikiVisibleSpan(0, start, end)), setOf("vino"), adaptive)
        assertEquals("venir", colors(first.start, first.end)["vino"])
        assertEquals("vino", colors(last.start, last.end)["vino"])
        assertTrue(colors(first.start, last.end).isEmpty())
        assertEquals(engine.lemma("vino"), colors(first.start, last.end, false)["vino"])
    }

    @Test fun visibilityNearTheEndOfALongBlockUsesOnlyNearbyLines() {
        val area = EncounterViewport()
        area.viewport = Rect(0f, 0f, 300f, 200f)
        area.bounds["long"] = 3 to Rect(0f, -1_999_800f, 300f, 200f)
        var reads = 0
        area.lines["long"] = object : AbstractList<ReaderLineRange>() {
            override val size = 100_000
            override fun get(index: Int): ReaderLineRange {
                reads++
                return ReaderLineRange(index * 5, index * 5 + 4, index * 20f, index * 20f + 20f)
            }
        }
        val expected = listOf(WikiVisibleSpan(3, 499_950, 499_999))
        assertEquals(expected, area.stableVisible())
        assertEquals(expected, area.visible())
        assertEquals(expected, area.visible(article = true))
        assertTrue("Only binary search and visible lines should be read ($reads)", reads < 100)
    }
}

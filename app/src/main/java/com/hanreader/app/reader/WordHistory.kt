package com.hanreader.app.reader

import androidx.room.*
import com.hanreader.app.BookEntity
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One shared text fragment, rather than a sentence copied for every word. */
@Entity(tableName = "reading_fragments", foreignKeys = [ForeignKey(entity = BookEntity::class,
    parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)], indices = [Index("bookId")])
data class ReadingFragment(@PrimaryKey val id: String, val sourceKey: String, val bookId: Long?,
    val title: String, val chapterTitle: String, val chapter: Int, val block: Int, val textStart: Int, val text: String)

@Entity(tableName = "word_encounters", foreignKeys = [ForeignKey(entity = ReadingFragment::class,
    parentColumns = ["id"], childColumns = ["fragmentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("fragmentId"), Index(value = ["language", "lemma"])])
data class WordEncounter(@PrimaryKey val id: String, val fragmentId: String, val language: String,
    val lemma: String, val original: String, val start: Int, val end: Int, val firstSeen: Long, val lookups: Int = 0,
    val firstWithoutHint: Long? = null,
    val lookupWord: String? = null, val lookupReading: String? = null, val lookupMeaning: String? = null)

data class AdaptiveEncounter(val id: String, val lookups: Int, val unassistedDay: String?)

data class WordHistoryStats(val encounters: Int, val lookups: Int, val sources: Int)
data class WordHistoryEvidence(val encounters: Int, val lookups: Int, val sources: Int, val lookupPlaces: Int,
    val unassisted: Int, val unassistedDays: Int)
data class WordHistoryContext(val original: String, val start: Int, val end: Int, val firstSeen: Long,
    val lookups: Int, val title: String, val chapterTitle: String, val textStart: Int, val text: String,
    val firstWithoutHint: Long? = null)

data class RecentExample(@Embedded val encounter: WordEncounter, val bookId: Long?, val title: String,
    val chapter: Int, val chapterTitle: String, val textStart: Int, val text: String)
data class RecentWord(val lemma: String, val todayPlaces: Int, val firstSeen: Long, val assistedPlaces: Int)

@Dao
abstract class WordHistoryDao {
    // Limit both the lookup and the payload. A long paragraph is stored once per fragment,
    // so avoid returning it again for every word. Use source offsets, not the book analysis
    // (which also includes unread chapters).
    @Query("""
        SELECT w.* FROM (
            SELECT id, chapter, block FROM reading_fragments
            WHERE bookId = :bookId AND sourceKey = 'book:' || :bookId
              AND (chapter < :chapter OR (chapter = :chapter AND
                    (block < :block OR (block = :block AND textStart < :endOffset))))
            ORDER BY chapter DESC, block DESC, textStart DESC, id
            LIMIT 96
        ) f JOIN word_encounters w ON w.fragmentId = f.id
        WHERE w.language = :language AND
              (f.chapter < :chapter OR f.block < :block OR w.`end` <= :endOffset)
        ORDER BY f.chapter DESC, f.block DESC, w.start DESC, w.id
        LIMIT 384
    """)
    abstract suspend fun writingEncounters(bookId: Long, language: String, chapter: Int, block: Int, endOffset: Int): List<WordEncounter>

    @Query("SELECT * FROM reading_fragments WHERE bookId = :bookId AND id IN (:ids)")
    abstract suspend fun writingFragments(bookId: Long, ids: List<String>): List<ReadingFragment>

    @Transaction
    open suspend fun writingFromBook(bookId: Long, language: String, chapter: Int, block: Int, endOffset: Int): EncounterBatch {
        val words = writingEncounters(bookId, language, chapter, block, endOffset)
        val ids = words.map { it.fragmentId }.distinct()
        return EncounterBatch(if (ids.isEmpty()) emptyList() else writingFragments(bookId, ids), words)
    }

    // Lookups have no timestamp. Attribute assisted positions to their first exposure, never to a tap date.
    @Query("""
        SELECT COALESCE(w.lookupWord, w.lemma) AS lemma, SUM(CASE WHEN w.firstSeen >= :midnight THEN 1 ELSE 0 END) AS todayPlaces,
            MIN(w.firstSeen) AS firstSeen,
            SUM(CASE WHEN w.firstSeen >= :since AND w.lookups > 0 THEN 1 ELSE 0 END) AS assistedPlaces
        FROM word_encounters w
        JOIN reading_fragments f ON f.id = w.fragmentId
        WHERE w.language = :language AND w.firstSeen < :tomorrow AND f.bookId IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM book_words b
              WHERE b.bookId = f.bookId AND b.word IN (w.lemma, COALESCE(w.lookupWord, w.lemma)) AND b.ignored = 1)
        GROUP BY COALESCE(w.lookupWord, w.lemma)
        HAVING MAX(w.firstSeen) >= :midnight OR SUM(CASE WHEN w.firstSeen >= :since AND w.lookups > 0 THEN 1 ELSE 0 END) >= 2
    """)
    abstract suspend fun recentWords(language: String, since: Long, midnight: Long, tomorrow: Long): List<RecentWord>

    @Query("""
        SELECT w.*, f.bookId, f.title, f.chapter, f.chapterTitle, f.textStart, f.text
        FROM word_encounters w JOIN reading_fragments f ON f.id = w.fragmentId
        WHERE w.language = :language AND COALESCE(w.lookupWord, w.lemma) = :lemma AND w.lookups > 0
          AND w.firstSeen >= :since AND w.firstSeen < :tomorrow AND f.bookId IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM book_words b
              WHERE b.bookId = f.bookId AND b.word IN (w.lemma, COALESCE(w.lookupWord, w.lemma)) AND b.ignored = 1)
        ORDER BY w.lookupWord IS NOT NULL DESC, w.firstSeen DESC, w.id LIMIT 1
    """)
    abstract suspend fun recentExample(language: String, lemma: String, since: Long, tomorrow: Long): RecentExample?


    // Count source locations, even when the reader taps the same word many times.
    @Query("""
        SELECT lemma, COUNT(*) AS encounters, SUM(CASE WHEN lookups > 0 THEN 1 ELSE 0 END) AS lookups,
            COUNT(CASE WHEN lookups = 0 THEN firstWithoutHint END) AS unassisted,
            COUNT(DISTINCT CASE WHEN lookups = 0 THEN date(firstWithoutHint / 1000, 'unixepoch', 'localtime') END) AS unassistedDays
        FROM word_encounters WHERE language = :language AND lemma IN (:lemmas) GROUP BY lemma
    """)
    abstract suspend fun adaptiveHistory(language: String, lemmas: List<String>): List<WordFamiliarity>

    // Only previously registered positions can contribute to the scoped adaptive count.
    @Query("""
        SELECT id, lookups, CASE WHEN lookups = 0
            THEN date(firstWithoutHint / 1000, 'unixepoch', 'localtime') END AS unassistedDay
        FROM word_encounters WHERE language = :language AND id IN (:ids)
    """)
    abstract suspend fun adaptivePlaces(language: String, ids: List<String>): List<AdaptiveEncounter>

    @Query("SELECT id FROM word_encounters WHERE id IN (:ids)")
    abstract suspend fun registered(ids: List<String>): List<String>


    @Query("""
        SELECT lemma, COUNT(*) AS encounters, COALESCE(SUM(lookups), 0) AS lookups,
            COUNT(CASE WHEN lookups = 0 THEN firstWithoutHint END) AS unassisted,
            COUNT(DISTINCT CASE WHEN lookups = 0 THEN date(firstWithoutHint / 1000, 'unixepoch', 'localtime') END) AS unassistedDays
        FROM word_encounters
        WHERE language = :language AND lemma IN (:lemmas)
        GROUP BY lemma
    """)
    abstract fun familiarity(language: String, lemmas: List<String>): Flow<List<WordFamiliarity>>

    @Query("SELECT w.*, f.title, f.chapterTitle, f.sourceKey, f.textStart, f.text FROM word_encounters w JOIN reading_fragments f ON f.id = w.fragmentId WHERE w.language = :language AND w.lemma IN (:lemmas) ORDER BY w.firstSeen DESC, w.id LIMIT 60")
    abstract fun studyContexts(language: String, lemmas: List<String>): Flow<List<com.hanreader.app.StudyEncounter>>
    @Query("SELECT w.*, f.title, f.chapterTitle, f.sourceKey, f.textStart, f.text FROM word_encounters w JOIN reading_fragments f ON f.id = w.fragmentId WHERE w.id = :id")
    abstract suspend fun studyContext(id: String): com.hanreader.app.StudyEncounter?
    @Query("SELECT * FROM reading_fragments ORDER BY id") abstract suspend fun allFragments(): List<ReadingFragment>
    @Query("SELECT * FROM word_encounters ORDER BY id") abstract suspend fun allWords(): List<WordEncounter>
    @Query("DELETE FROM reading_fragments") abstract suspend fun clearAll()
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun restoreFragments(rows: List<ReadingFragment>)
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun restoreWords(rows: List<WordEncounter>)
    @Transaction open suspend fun snapshot(): com.hanreader.app.WordHistoryBackup =
        com.hanreader.app.WordHistoryBackup(allFragments(), allWords())
    @Transaction open suspend fun replaceAll(history: com.hanreader.app.WordHistoryBackup) {
        clearAll()
        history.fragments.chunked(1000).forEach { restoreFragments(it) }
        history.words.chunked(2000).forEach { restoreWords(it) }
    }
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertFragments(rows: List<ReadingFragment>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertEncounters(rows: List<WordEncounter>): List<Long>
    // A correction while the sheet is open updates the same occurrence without another tap.
    @Query("""UPDATE word_encounters SET lookups = lookups + :increment,
        lookupWord = :word, lookupReading = :reading, lookupMeaning = :meaning
        WHERE id = :id AND (lookups > 0 OR :increment = 1)""")
    abstract suspend fun updateLookup(id: String, increment: Int, word: String?, reading: String?, meaning: String?)
    @Query("UPDATE word_encounters SET firstWithoutHint = :at WHERE id = :id AND firstWithoutHint IS NULL AND lookups = 0")
    abstract suspend fun markWithoutHint(id: String, at: Long)
    @Transaction open suspend fun record(batch: EncounterBatch, lookup: Boolean = false) {
        insertFragments(batch.fragments)
        val inserted = insertEncounters(batch.words)
        if (lookup) batch.words.forEach { updateLookup(it.id, 1, it.lookupWord, it.lookupReading, it.lookupMeaning) }
        else batch.words.forEachIndexed { index, word ->
            if (inserted[index] == -1L) word.firstWithoutHint?.let { markWithoutHint(word.id, it) }
        }
    }
    @Query("SELECT COUNT(*) AS encounters, COALESCE(SUM(w.lookups), 0) AS lookups, COUNT(DISTINCT f.sourceKey) AS sources FROM word_encounters w JOIN reading_fragments f ON f.id = w.fragmentId WHERE w.language = :language AND w.lemma = :lemma")
    abstract fun stats(language: String, lemma: String): Flow<WordHistoryStats>
    // Keep lookup frequency (taps) separate from the number of distinct assisted positions.
    @Query("""
        SELECT COUNT(*) AS encounters, COALESCE(SUM(w.lookups), 0) AS lookups, COUNT(DISTINCT f.sourceKey) AS sources,
            COUNT(CASE WHEN w.lookups > 0 THEN 1 END) AS lookupPlaces,
            COUNT(CASE WHEN w.lookups = 0 THEN w.firstWithoutHint END) AS unassisted,
            COUNT(DISTINCT CASE WHEN w.lookups = 0 THEN date(w.firstWithoutHint / 1000, 'unixepoch', 'localtime') END) AS unassistedDays
        FROM word_encounters w JOIN reading_fragments f ON f.id = w.fragmentId
        WHERE w.language = :language AND w.lemma = :lemma
    """)
    abstract fun evidence(language: String, lemma: String): Flow<WordHistoryEvidence>
    @Query("SELECT w.original, w.start, w.end, w.firstSeen, w.lookups, w.firstWithoutHint, f.title, f.chapterTitle, f.textStart, f.text FROM word_encounters w JOIN reading_fragments f ON f.id = w.fragmentId WHERE w.language = :language AND w.lemma = :lemma ORDER BY w.firstSeen DESC, w.id LIMIT 30")
    abstract fun contexts(language: String, lemma: String): Flow<List<WordHistoryContext>>
    @Query("DELETE FROM word_encounters WHERE language = :language AND lemma = :lemma") abstract suspend fun deleteWord(language: String, lemma: String)
    @Query("DELETE FROM reading_fragments WHERE id NOT IN (SELECT fragmentId FROM word_encounters)") abstract suspend fun pruneFragments()
    @Transaction open suspend fun clearWord(language: String, lemma: String) { deleteWord(language, lemma); pruneFragments() }
}

data class EncounterSource(val key: String, val title: String, val bookId: Long? = null)
data class EncounterBatch(val fragments: List<ReadingFragment>, val words: List<WordEncounter>)

private fun RToken.isHistoryPhraseHead() = kind == TokenKind.HAN && pinyin != IN_PHRASE &&
    (phraseLemma != null || ' ' in ContextRules.key(pinyin))

/** The intervening object of a separated verb remains a separate, tappable word. */
internal fun historyHeadIndex(tokens: List<RToken>, first: Int, last: Int = first): Int {
    val member = tokens.getOrNull(first) ?: return first
    if (first != last || member.pinyin != IN_PHRASE) return first
    for (index in first - 1 downTo 0) {
        val candidate = tokens[index]
        if (member.end - candidate.start > 180) break
        if (candidate.isHistoryPhraseHead() && phraseLastIndex(tokens, index) >= first) return index
    }
    return first
}

/** Expanding a tapped particle to its full phrase is still the same dictionary opening.
 * Resolve the effect key without calling a dictionary or scanning the chapter. */
internal fun historyLookupSpan(block: ReaderBlock.Text?, span: WikiVisibleSpan, adaptive: Boolean): WikiVisibleSpan {
    if (!adaptive || block == null || span.end - span.start !in 1..180) return span
    val tokens = block.tokens
    val first = tokens.binarySearchBy(span.start) { it.start }
    if (first < 0) return span
    val token = tokens[first]
    val index = when {
        token.end == span.end -> historyHeadIndex(tokens, first)
        token.isHistoryPhraseHead() && tokens[phraseLastIndex(tokens, first)].end == span.end -> first
        else -> return span
    }
    val head = tokens[index]
    return WikiVisibleSpan(span.block, head.start, head.end)
}

/** A lookup and the history panel must resolve to the same lemma as an adaptive page. */
internal fun historySelectionLemma(block: ReaderBlock.Text, first: Int, last: Int, engine: LanguageModule,
    adaptive: Boolean): String {
    val tokens = block.tokens
    if (adaptive && (first == last || tokens[first].isHistoryPhraseHead() && phraseLastIndex(tokens, first) == last)) {
        return adaptiveUnit(tokens[historyHeadIndex(tokens, first, last)], engine)
    }
    val text = block.text.substring(tokens[first].start, tokens[last].end)
    return if (first == last) engine.lemma(text) else text.lowercase()
}

internal object WordHistory {
    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    fun wordId(fragmentId: String, start: Int, end: Int, lemma: String) = hash("$fragmentId\u0000$start\u0000$end\u0000$lemma")

    /** Stable source offsets and hashes; pages, fonts, hints and images are not part of the key. */
    fun batch(source: EncounterSource, chapter: ChapterContent, spans: List<WikiVisibleSpan>,
        engine: LanguageModule, now: Long = System.currentTimeMillis(), selection: Boolean = false,
        textHashes: MutableMap<Int, String>? = null, adaptive: Boolean = false,
        withoutHint: (Int, Int) -> Boolean = { _, _ -> false },
        skip: (Int, Int, Int, Boolean) -> Boolean = { _, _, _, _ -> false }): EncounterBatch {
        val fragments = LinkedHashMap<String, ReadingFragment>()
        val words = LinkedHashMap<String, WordEncounter>()
        for (span in spans) {
            val block = chapter.blocks.getOrNull(span.block) as? ReaderBlock.Text ?: continue
            if (block.heading) continue
            if (selection && (span.start < 0 || span.end > block.text.length || span.end <= span.start || span.end - span.start > 180)) continue
            // Tokens are in source order. A screenful near the end of a huge paragraph must not
            // scan/lemmatise every preceding token on each page turn.
            var lo = 0
            var hi = block.tokens.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (block.tokens[mid].end <= span.start) lo = mid + 1 else hi = mid
            }
            val candidates = ArrayList<Int>()
            var index = lo
            while (index < block.tokens.size) {
                val tokenIndex = index++
                val token = block.tokens[tokenIndex]
                if (token.start >= span.end) break
                if (token.kind == TokenKind.HAN && token.start >= span.start && token.end <= span.end &&
                    (selection || !skip(span.block, token.start, token.end, withoutHint(span.block, tokenIndex)))) candidates += tokenIndex
            }
            if (candidates.isEmpty()) continue
            val textHash = textHashes?.getOrPut(span.block) { hash(block.text) } ?: hash(block.text)
            val fragmentKeys = HashMap<Int, String>()
            fun add(original: String, lemma: String, start: Int, end: Int, firstWithoutHint: Long? = null) {
                if (lemma.isBlank() || lemma.length > 180 || original.isBlank() || original.length > 180 || end <= start) return
                val chunk = start / 8000 * 8000
                val id = fragmentKeys.getOrPut(chunk) { hash("v1\u0000${source.key}\u0000${engine.info.tag}\u0000${chapter.index}\u0000${span.block}\u0000$textHash\u0000$chunk") }
                fragments.getOrPut(id) { ReadingFragment(id, source.key, source.bookId, source.title,
                    chapter.title, chapter.index, span.block, chunk,
                    block.text.substring(chunk, minOf(block.text.length, maxOf(chunk + 8200, end)))) }
                val wordId = wordId(id, start, end, lemma)
                words[wordId] = WordEncounter(wordId, id, engine.info.tag, lemma, original, start, end, now,
                    firstWithoutHint = firstWithoutHint)
            }
            if (selection) {
                val first = candidates.first()
                val last = candidates.last()
                val tokens = block.tokens
                if (tokens[first].start != span.start || tokens[last].end != span.end) continue
                val phrase = adaptive && tokens[first].isHistoryPhraseHead() && phraseLastIndex(tokens, first) == last
                if (candidates.size > 6 && !phrase) continue
                val lemma = historySelectionLemma(block, first, last, engine, adaptive)
                if (adaptive && (first == last || phrase)) {
                    // Adaptive exposures use the head's source range. Reuse its existing ID
                    // so opening the whole expression excludes that same place from recall.
                    val head = tokens[historyHeadIndex(tokens, first, last)]
                    add(head.text, lemma, head.start, head.end)
                } else add(block.text.substring(span.start, span.end), lemma, span.start, span.end)
            } else for (tokenIndex in candidates) {
                val token = block.tokens[tokenIndex]
                val firstWithoutHint = now.takeIf { withoutHint(span.block, tokenIndex) }
                if (adaptive && token.pinyin == IN_PHRASE) continue
                val lemma = if (adaptive) adaptiveUnit(token, engine) else engine.lemma(token.text)
                add(token.text, lemma, token.start, token.end, firstWithoutHint)
            }
        }
        return EncounterBatch(fragments.values.toList(), words.values.toList())
    }
}

/** A chapter-local cache of source positions. Revisited words require no hashes, lemmas or SQL. */
internal class WordHistorySession(private val source: EncounterSource, private val chapter: ChapterContent,
    private val engine: LanguageModule, private val adaptive: Boolean = false) {
    private val mutex = Mutex()
    private val hashes = HashMap<Int, String>()
    private val seen = HashMap<Int, MutableMap<Long, Boolean>>()
    private fun position(start: Int, end: Int) = (start.toLong() shl 32) or (end.toLong() and 0xffffffffL)
    suspend fun record(spans: List<WikiVisibleSpan>, dao: WordHistoryDao,
        withoutHint: (Int, Int) -> Boolean = { _, _ -> false }): Int = mutex.withLock {
        val batch = WordHistory.batch(source, chapter, spans, engine, textHashes = hashes, adaptive = adaptive, withoutHint = withoutHint,
            skip = { block, start, end, unassisted ->
                val recorded = seen[block]?.get(position(start, end))
                recorded == true || (recorded == false && !unassisted)
            })
        if (batch.words.isEmpty()) return@withLock 0
        dao.record(batch)
        val blocks = batch.fragments.associate { it.id to it.block }
        for (word in batch.words) seen.getOrPut(blocks.getValue(word.fragmentId)) { HashMap() }[
            position(word.start, word.end)] = word.firstWithoutHint != null
        batch.words.size
    }
}

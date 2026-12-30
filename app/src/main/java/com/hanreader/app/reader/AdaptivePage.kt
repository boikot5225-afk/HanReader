package com.hanreader.app.reader

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.WordCard
import com.hanreader.app.lang.ContextRules
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class ReadingPlace(val chapter: Int, val block: Int, val start: Int)

/** A tap on a dependent particle refers to the whole expression. */
internal fun adaptiveRequestKey(tokens: List<RToken>, index: Int, engine: LanguageModule): String? {
    val head = tokens.getOrNull(historyHeadIndex(tokens, index)) ?: return null
    if (head.kind != TokenKind.HAN || head.pinyin == IN_PHRASE) return null
    return adaptiveKey(head, engine).takeIf { it.isNotBlank() }
}

/** A dictionary lookup asks for help at one more location, even across a chapter boundary. */
internal class ReadingRequests {
    // Legacy history does not store POS or sense. Only classify locations actually analysed
    // in this book session. The DAO still decides whether a location was read or looked up.
    private val scoped = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 4096
    }

    @Synchronized fun places(keys: Map<String, String>): Map<String, String> {
        if (keys.isEmpty()) return emptyMap()
        scoped.putAll(keys)
        val units = keys.values.toSet()
        return scoped.filterValues { it in units }
    }

    // Only monitor new locations when old lookup density is high. A later batch
    // verifies these IDs in Room. A preloaded or quickly skipped page cannot qualify.
    private val recent = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 512
    }

    @Synchronized fun watch(exposures: Map<String, Exposure>) {
        for ((id, exposure) in exposures) {
            val row = exposure.familiarity ?: continue
            if (!exposure.previouslySeen && row.level == FamiliarityLevel.LOOKED_UP) recent[id] = row.lemma
        }
    }

    @Synchronized fun recentFor(units: Set<String>) = recent.filterValues { it in units }

    private val marks = mutableMapOf<String, Boolean>()
    private val pending = mutableMapOf<String, ReadingPlace>()
    private val granted = object : LinkedHashMap<ReadingPlace, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ReadingPlace, String>?) = size > 4096
    }
    var revision by mutableIntStateOf(0)
        private set

    // The persistent mark is spelling-wide. Only this book session knows precisely
    // which meaning was on screen when the reader made that choice.
    @Synchronized fun markKnown(unit: String, value: Boolean?) {
        if (value == null) marks.remove(unit) else marks[unit] = value
        pending.remove(unit)
        granted.entries.removeAll { it.value == unit }
        recent.entries.removeAll { it.value == unit }
        revision++
    }

    @Synchronized fun markFor(unit: String): Boolean? = marks[unit]

    @Synchronized fun request(unit: String, at: ReadingPlace) {
        recent.entries.removeAll { it.value == unit }
        granted[at] = unit
        pending[unit] = at
        revision++
    }

    @Synchronized fun hasPending() = pending.isNotEmpty()

    @Synchronized fun restored(unit: String, at: ReadingPlace) = granted[at] == unit

    @Synchronized fun wants(unit: String, at: ReadingPlace): Boolean {
        val from = pending[unit] ?: return false
        return at.chapter > from.chapter || at.chapter == from.chapter &&
            (at.block > from.block || at.block == from.block && at.start > from.start)
    }

    @Synchronized fun grant(unit: String, at: ReadingPlace) {
        if (!wants(unit, at)) return
        pending.remove(unit)
        granted[at] = unit
    }
}

internal data class AdaptivePage(val decisions: Map<Int, Map<Int, AdaptiveDecision>> = emptyMap(),
    val grants: Map<String, ReadingPlace> = emptyMap()) {
    fun at(block: Int, token: RToken) = decisions[block]?.get(token.start)
}

internal fun adaptiveScopes(chapter: ChapterContent, words: List<WordEncounter>, blocks: Map<String, Int>,
    engine: LanguageModule): Map<String, String> = buildMap {
    for (word in words) {
        val tokens = (chapter.blocks[blocks.getValue(word.fragmentId)] as ReaderBlock.Text).tokens
        val token = tokens.getOrNull(tokens.binarySearchBy(word.start) { it.start }) ?: continue
        val key = adaptiveKey(token, engine, word.lemma)
        if (key != word.lemma) put(word.id, key)
    }
}


/** The last four distinct registered places, in session order, without a lookup.
 * This only resumes the sparse trial schedule. It cannot confer mastery or familiarity.
 */
internal fun resumedTrials(recent: Map<String, String>, rows: List<AdaptiveEncounter>): Set<String> {
    if (recent.size < 4) return emptySet()
    val byId = rows.associateBy { it.id }
    val last = recent.entries.filter { it.key in byId }.groupBy { it.value }
    return last.filterValues { positions ->
        positions.size >= 4 && positions.takeLast(4).all { byId.getValue(it.key).lookups == 0 }
    }.keys
}

/** Snapshot taken before logging this viewport. A previously recorded location never counts twice. */
internal suspend fun exposureSnapshot(dao: WordHistoryDao?, language: String,
    words: List<WordEncounter>, scoped: Map<String, String> = emptyMap(),
    recent: Map<String, String> = emptyMap()): Map<String, Exposure> {
    if (dao == null || words.isEmpty()) return emptyMap()
    return try {
        val history = words.filterNot { it.id in scoped }.map { it.lemma }.distinct().chunked(500)
            .flatMap { dao.adaptiveHistory(language, it) }.associateBy { it.lemma }
        val places = (scoped.keys + recent.keys).chunked(500).flatMap { dao.adaptivePlaces(language, it) }
        val recovered = resumedTrials(recent, places)
        val scopedHistory = places.filter { it.id in scoped }.groupBy { scoped.getValue(it.id) }.mapValues { (key, rows) ->
                val days = rows.mapNotNull { it.unassistedDay }
                WordFamiliarity(key, rows.size.toLong(), rows.count { it.lookups > 0 }.toLong(),
                    days.size.toLong(), days.distinct().size)
            }
        val seen = words.map { it.id }.chunked(500).flatMap { dao.registered(it) }.toSet()
        val count = mutableMapOf<String, Int>()
        words.associate { word ->
            val unit = scoped[word.id] ?: word.lemma
            val row = scopedHistory[unit] ?: history[unit] ?: WordFamiliarity(unit, 0, 0, 0, 0)
            word.id to if (word.id in seen) Exposure(row.copy(
                encounters = (row.encounters - 1).coerceAtLeast(0)), 1, previouslySeen = true)
            else Exposure(row, count.merge(unit, 1, Int::plus)!!, resumeTrials = unit in recovered)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: android.database.SQLException) {
        emptyMap()
    }
}

/** A request is spent only on a real, fully visible hint. Selection and credit are separate. */
internal fun ReadingPlace.isVisible(end: Int, spans: List<WikiVisibleSpan>) =
    spans.any { it.block == block && it.start <= start && it.end >= end }

@Composable
internal fun rememberAdaptivePage(
    source: EncounterSource, chapter: ChapterContent?, engine: LanguageModule?, visible: List<WikiVisibleSpan>,
    ready: ReaderGlosses, cards: Map<String, List<WordCard>>, known: Set<String>, marked: Set<String>,
    knownHere: Set<String>, hints: Map<String, String>, requests: ReadingRequests, includeUnknown: Boolean,
    names: Set<String>, history: Boolean, canGrant: Boolean = true,
    manualMeanings: Map<String, String> = emptyMap(), grantSpans: List<WikiVisibleSpan> = visible,
    clear: Set<String> = emptySet()
): AdaptivePage {
    if (chapter == null || engine == null) return AdaptivePage()
    val context = LocalContext.current
    return key(source, chapter, engine, history, wordHistoryRevision) {
        val hashes = remember { java.util.concurrent.ConcurrentHashMap<Int, String>() }
        val snapshot = remember { HashMap<String, Exposure>() }
        val revision = requests.revision
        val eligible = if (requests.hasPending()) grantSpans else emptyList()
        val page by produceState(AdaptivePage(), visible, ready, cards, known, marked, knownHere, hints,
            revision, includeUnknown, names, manualMeanings, eligible, clear) {
            if (visible.isEmpty()) {
                value = AdaptivePage()
                return@produceState
            }
            if (!requests.hasPending()) delay(80)
            val batch = withContext(Dispatchers.Default) {
                WordHistory.batch(source, chapter, encounterRanges(visible), engine, textHashes = hashes, adaptive = true)
            }
            val blocks = batch.fragments.associate { it.id to it.block }
            val keys = withContext(Dispatchers.Default) {
                adaptiveScopes(chapter, batch.words, blocks, engine)
            }
            if (history) {
                val fresh = batch.words.filterNot { it.id in snapshot }
                if (fresh.isNotEmpty()) {
                    val next = withContext(Dispatchers.Default) {
                        val units = fresh.mapTo(HashSet()) { keys[it.id] ?: it.lemma }
                        exposureSnapshot(LexiconDatabase.get(context).wordHistoryDao(), engine.info.tag, fresh,
                            requests.places(keys), requests.recentFor(units))
                    }
                    snapshot.putAll(next)
                    requests.watch(next)
                }
            }
            val exposures = batch.words.associate { it.id to snapshot[it.id] }
            value = withContext(Dispatchers.Default) {
                adaptivePageForWords(source, chapter, engine, batch.words, blocks, keys, exposures,
                    ready, cards, known, marked, knownHere, hints, requests, includeUnknown, names,
                    manualMeanings, eligible, clear)
            }
        }
        // Keep a separate timer for each pending help request. Irrelevant scrolling
        // cannot reset it. Opening a sheet or losing the line cancels it immediately.
        if (canGrant && ready.values != null) for ((unit, at) in page.grants) {
            val tokens = (chapter.blocks.getOrNull(at.block) as? ReaderBlock.Text)?.tokens ?: continue
            val token = tokens.getOrNull(tokens.binarySearchBy(at.start) { it.start }) ?: continue
            if (!at.isVisible(token.end, grantSpans) || !requests.wants(unit, at)) continue
            key(unit, at) {
                LaunchedEffect(requests, revision) {
                    delay(WORD_ENCOUNTER_DWELL_MS)
                    if (requests.revision == revision) requests.grant(unit, at)
                }
            }
        }
        page
    }
}

/** Compute off the UI thread, keeping one immutable answer per position for this viewport. */
internal fun adaptivePageForWords(
    source: EncounterSource, chapter: ChapterContent, engine: LanguageModule, words: List<WordEncounter>,
    blocks: Map<String, Int>, keys: Map<String, String>, exposures: Map<String, Exposure?>,
    ready: ReaderGlosses, cards: Map<String, List<WordCard>>, known: Set<String>, marked: Set<String>,
    knownHere: Set<String>, hints: Map<String, String>, requests: ReadingRequests, includeUnknown: Boolean,
    names: Set<String>, manualMeanings: Map<String, String>, eligible: List<WikiVisibleSpan>,
    /** Places «block:start» whose meaning is clear without a translation ([throughChinese]); help on request still returns it. */
    clear: Set<String> = emptySet()
): AdaptivePage {
    val unknown = (known as? KnownWords)?.unknown.orEmpty()
    val grants = mutableMapOf<String, ReadingPlace>()
    val out = mutableMapOf<Int, MutableMap<Int, AdaptiveDecision>>()
    val signals = java.util.IdentityHashMap<WordCard, AdaptiveCardSignals>()
    val matcher = KnownMatcher(known, engine)
    val values = ready.values.orEmpty()
    for (word in words) {
        val bi = blocks.getValue(word.fragmentId)
        val tokens = (chapter.blocks[bi] as ReaderBlock.Text).tokens
        val t = tokens.getOrNull(tokens.binarySearchBy(word.start) { it.start }) ?: continue
        val lemma = word.lemma
        val unit = keys[word.id] ?: lemma
        val at = ReadingPlace(chapter.index, bi, t.start)
        val address = "@$bi:${t.start}"
        if (lemma in names || t.text in names || engine.isName(t.text)) continue
        // A suppressed translation (e.g. the tail of an AI span) has no bearing
        // on the pronunciation of the printed word.
        val suppressed = values[address] == ""
        val phrase = t.phraseLemma != null || ' ' in lemma
        // "look" and "look up" may have completely different cards and knowledge.
        val candidates = (cards[lemma] ?: cards[t.text]?.takeUnless { phrase }).orEmpty()
        val exposure = exposures[word.id]
        val requested = unit !in grants && exposure?.previouslySeen != true && requests.wants(unit, at)
        val mark = requests.markFor(unit)
        val explicit = lemma in marked || (!phrase && t.text in marked)
        val unknownHere = mark == false || (!phrase && t.text in unknown) || lemma in unknown
        val need = requested || requests.restored(unit, at) || unknownHere
        val original = glossOf(values, t, bi)
        val manual = if (manualMeanings.isEmpty()) null else {
            val key = ContextMeanings.keyOf(t, engine)
            source.bookId?.let { book ->
                manualMeanings[ContextMeanings.here(book, chapter.index, bi, t.start)]
                    ?: manualMeanings[ContextMeanings.inBook(book, key)]
            } ?: manualMeanings[t.text]?.takeUnless { phrase } ?: manualMeanings[key] ?: manualMeanings[lemma]
        }
        // A study hint is keyed by surface form. Do not let a card for "обвинение"
        // overwrite a locally selected "плата". Explicit edits and positional overlays win.
        val study = hints[t.text]
        val local = if (study != null && study == original && manual == null && address !in values) {
            val chosen = t.contextMeaning ?: ContextRules.chosen(t.pinyin)
            chosen?.takeIf { exactLocalSense(t, it) && senseText(it) != senseText(study) }
        } else null
        val extra = when {
            suppressed -> null
            manual != null && manual != original && (includeUnknown || original != null) -> manual
            local != null -> local
            original == null && includeUnknown && (unit != lemma || need || candidates.isNotEmpty() || phrase) ->
                engine.glossShort(t)?.takeIf { it.isNotBlank() }
            else -> null
        }
        val gloss = if (suppressed) null else extra ?: original
        val related = adaptiveCardsForSense(t, candidates, gloss, engine.info.tag)
        val pronunciation = pronunciationCardFor(t, candidates, engine.info.tag)
        fun evidence(card: WordCard) = signals.getOrPut(card) { adaptiveCardSignals(listOf(card)) }
        val meaning = related.singleOrNull()?.let { evidence(it).meaning } ?: if (related.size > 1) false else null
        val signal = AdaptiveCardSignals(meaning, pronunciation?.let { evidence(it).pronunciation })
        if (requested && !gloss.isNullOrBlank() && ready.values != null && at.isVisible(t.end, eligible))
            grants[unit] = at
        val pinned = manual != null || (study != null && local == null && mark != true &&
            !explicit && signal.meaning != true)
        val automatic = ready.adaptiveCorrections[address]?.takeUnless {
            pinned || "$bi:${t.start}" in ready.units ||
                (t.text != lemma && t.text in cards && lemma in cards) ||
                ready.contextualSenses[bi]?.containsKey(t.start) == true
        }
        val clearHere = "$bi:${t.start}" in clear
        val decision = decideAdaptive(t, gloss, related, signal, exposure,
            address in values && !clearHere || pinned, need, matcher.isDirectlyKnown(t) || clearHere, explicit,
            knownReading = explicit && t.text in knownHere, automatic = automatic,
            scoped = unit != lemma, markedHere = mark == true, pronunciationCard = pronunciation)
        out.getOrPut(bi) { mutableMapOf() }[t.start] = decision.copy(extra = extra)
    }
    return AdaptivePage(out, grants)
}

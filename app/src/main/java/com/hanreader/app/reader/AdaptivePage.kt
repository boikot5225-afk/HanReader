package com.hanreader.app.reader

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.WordCard
import com.hanreader.app.lang.LanguageModule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class ReadingPlace(val chapter: Int, val block: Int, val start: Int)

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

    private val pending = mutableMapOf<String, ReadingPlace>()
    private val granted = mutableMapOf<ReadingPlace, String>()
    var revision by mutableIntStateOf(0)
        private set

    @Synchronized fun request(unit: String, at: ReadingPlace) {
        pending[unit] = at
        revision++
    }

    @Synchronized fun restored(unit: String, at: ReadingPlace) = granted[at] == unit

    @Synchronized fun wants(unit: String, at: ReadingPlace): Boolean {
        val from = pending[unit] ?: return false
        return at.chapter > from.chapter || at.chapter == from.chapter &&
            (at.block > from.block || at.block == from.block && at.start > from.start)
    }

    @Synchronized fun grant(unit: String, at: ReadingPlace) {
        if (pending.remove(unit) != null) granted[at] = unit
    }
}

internal data class AdaptiveDecision(val hide: Boolean, val hideReading: Boolean, val extra: String? = null)
internal data class AdaptivePage(val decisions: Map<Int, Map<Int, AdaptiveDecision>> = emptyMap()) {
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

internal data class Exposure(val familiarity: WordFamiliarity?, val ordinal: Int)

/** Snapshot taken before logging this viewport. A previously recorded location never counts twice. */
internal suspend fun exposureSnapshot(dao: WordHistoryDao?, language: String,
    words: List<WordEncounter>, scoped: Map<String, String> = emptyMap()): Map<String, Exposure> {
    if (dao == null || words.isEmpty()) return emptyMap()
    return try {
        val history = words.filterNot { it.id in scoped }.map { it.lemma }.distinct().chunked(500)
            .flatMap { dao.adaptiveHistory(language, it) }.associateBy { it.lemma }
        val scopedHistory = scoped.keys.chunked(500).flatMap { dao.adaptivePlaces(language, it) }
            .groupBy { scoped.getValue(it.id) }.mapValues { (key, rows) ->
                val days = rows.mapNotNull { it.unassistedDay }
                WordFamiliarity(key, rows.size.toLong(), rows.count { it.lookups > 0 }.toLong(),
                    days.size.toLong(), days.distinct().size)
            }
        val seen = words.map { it.id }.chunked(500).flatMap { dao.registered(it) }.toSet()
        val count = mutableMapOf<String, Int>()
        words.associate { word ->
            val unit = scoped[word.id] ?: word.lemma
            val row = scopedHistory[unit] ?: history[unit] ?: WordFamiliarity(unit, 0, 0, 0, 0)
            word.id to if (word.id in seen) Exposure(row.copy(encounters = (row.encounters - 1).coerceAtLeast(0)), 1)
            else Exposure(row, count.merge(unit, 1, Int::plus)!!)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: android.database.SQLException) {
        emptyMap()
    }
}

internal fun decideAdaptive(token: RToken, gloss: String?, cards: List<WordCard>, signals: AdaptiveCardSignals,
    exposure: Exposure?, pinned: Boolean, needsHelp: Boolean, known: Boolean, marked: Boolean,
    knownReading: Boolean, automatic: String? = null): AdaptiveDecision {
    // A positional gloss is normally pinned. Only an independently verified card can
    // relax this for an automatic translation of exactly this word. Compare the raw
    // text, since the optional AI indicator is presentation, not part of the sense.
    val masteredCorrection = automatic?.takeIf {
        signals.meaning == true && token.phraseLemma == null && (gloss == it || gloss == "$it ·") &&
            it.none { c -> c in ",;/·；，" } &&
            cards.singleOrNull()?.let { card ->
                card.language != "zh-CN" || card.reading.isBlank() || card.reading == token.pinyin
            } == true
    }
    val current = masteredCorrection ?: gloss
    val uncertain = current != null && protectAdaptiveSense(token, cards, current)
    val help = (pinned && masteredCorrection == null) || needsHelp || uncertain || (!marked && signals.meaning == false)
    val hide = adaptiveHide(exposure?.familiarity, exposure?.ordinal ?: 1, help,
        marked || known || signals.meaning == true)
    // A card for a different pronunciation must never suppress the reading of this token.
    val reading = token.jaReading ?: token.pinyin
    val sameReading = cards.singleOrNull()?.reading?.let { it.isNotBlank() && it == reading } == true
    val hideReading = when {
        signals.pronunciation == false -> false
        signals.pronunciation == true && sameReading -> true
        else -> knownReading && cards.isEmpty()
    }
    return AdaptiveDecision(hide, hideReading)
}

@Composable
internal fun rememberAdaptivePage(
    source: EncounterSource, chapter: ChapterContent?, engine: LanguageModule?, visible: List<WikiVisibleSpan>,
    ready: ReaderGlosses, cards: Map<String, List<WordCard>>, known: Set<String>, marked: Set<String>,
    knownHere: Set<String>, hints: Map<String, String>, requests: ReadingRequests, includeUnknown: Boolean,
    names: Set<String>, history: Boolean
): AdaptivePage {
    if (chapter == null || engine == null) return AdaptivePage()
    val context = LocalContext.current
    return key(source, chapter, engine, history) {
        val hashes = remember { HashMap<Int, String>() }
        val snapshot = remember { HashMap<String, Exposure>() }
        val page by produceState(AdaptivePage(), visible, ready, cards, known, marked, knownHere, hints,
            requests.revision, includeUnknown, names) {
            if (visible.isEmpty()) return@produceState
            delay(80)
            val batch = withContext(Dispatchers.Default) {
                WordHistory.batch(source, chapter, visible, engine, textHashes = hashes, adaptive = true)
            }
            val blocks = batch.fragments.associate { it.id to it.block }
            val keys = withContext(Dispatchers.Default) {
                adaptiveScopes(chapter, batch.words, blocks, engine)
            }
            if (history) {
                val fresh = batch.words.filterNot { it.id in snapshot }
                if (fresh.isNotEmpty()) snapshot.putAll(exposureSnapshot(LexiconDatabase.get(context).wordHistoryDao(),
                    engine.info.tag, fresh, requests.places(keys)))
            }
            val unknown = (known as? KnownWords)?.unknown.orEmpty()
            val grants = mutableMapOf<String, ReadingPlace>()
            val result = withContext(Dispatchers.Default) {
                val out = mutableMapOf<Int, MutableMap<Int, AdaptiveDecision>>()
                val signals = mutableMapOf<String, AdaptiveCardSignals>()
                val matcher = KnownMatcher(known, engine)
                for (word in batch.words) {
                    val bi = blocks.getValue(word.fragmentId)
                    val tokens = (chapter.blocks[bi] as ReaderBlock.Text).tokens
                    val t = tokens.getOrNull(tokens.binarySearchBy(word.start) { it.start }) ?: continue
                    val lemma = word.lemma
                    val unit = keys[word.id] ?: lemma
                    val at = ReadingPlace(chapter.index, bi, t.start)
                    val address = "@$bi:${t.start}"
                    val values = ready.values.orEmpty()
                    if (values[address] == "" || lemma in names || t.text in names) continue
                    val cardKey = if (lemma in cards) lemma else t.text
                    val related = cards[cardKey].orEmpty()
                    val signal = signals.getOrPut(cardKey) { adaptiveCardSignals(related) }
                    val requested = unit !in grants && requests.wants(unit, at)
                    val explicit = t.text in marked || lemma in marked
                    val need = requested || requests.restored(unit, at) || t.text in unknown || lemma in unknown
                    val original = glossOf(values, t, bi)
                    val extra = if (original == null && includeUnknown && !engine.isName(t.text) &&
                        (unit != lemma || need || related.isNotEmpty() || t.contextMeaning != null || t.phraseLemma != null))
                        engine.glossShort(t)?.takeIf { it.isNotBlank() } else null
                    val gloss = original ?: extra
                    if (requested && gloss != null && ready.values != null) grants[unit] = at
                    val decision = decideAdaptive(t, gloss, related, signal, snapshot[word.id],
                        address in values || t.text in hints, need, unit == lemma && matcher.isDirectlyKnown(t),
                        explicit, t.text in knownHere, ready.adaptiveCorrections[address]?.takeUnless {
                            t.text in hints || "$bi:${t.start}" in ready.units ||
                                (t.text != lemma && t.text in cards && lemma in cards) ||
                                ready.contextualSenses[bi]?.containsKey(t.start) == true
                        })
                    out.getOrPut(bi) { mutableMapOf() }[t.start] = decision.copy(extra = extra?.takeUnless { decision.hide })
                }
                AdaptivePage(out)
            }
            value = result
            if (grants.isNotEmpty()) {
                delay(700)
                grants.forEach { (unit, at) -> requests.grant(unit, at) }
            }
        }
        page
    }
}

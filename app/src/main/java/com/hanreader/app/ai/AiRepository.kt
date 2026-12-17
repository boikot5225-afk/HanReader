package com.hanreader.app.ai

import android.content.Context
import androidx.room.withTransaction
import com.hanreader.app.LexiconDatabase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Requests and tokens of one day ([day]: epoch day); the limit is per day. */
data class AiUsage(val requests: Int = 0, val tokens: Long = 0, val unknown: Int = 0, val day: Long = 0,
    val flash: Long = 0, val pro: Long = 0) {
    // Previous builds stored only the total. Never attribute those tokens to today's selected model.
    val unclassified: Long get() = tokens - flash - pro

    internal fun record(model: String, count: Long?): AiUsage {
        if (count == null) return copy(unknown = unknown + 1)
        return copy(tokens = tokens + count,
            flash = flash + if (model == "deepseek-flash" || model == "deepseek-v4-flash") count else 0L,
            pro = pro + if (model == "deepseek-v4-pro") count else 0L)
    }

    /** User-supplied blended USD rates per million. The gateway reports no input/output split. */
    internal fun estimate(flashRate: String, proRate: String): Double? {
        fun price(count: Long, rate: String): Double? {
            if (count == 0L) return 0.0
            val usd = rate.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it <= 1000000 } ?: return null
            return usd * count / 1000000
        }
        if (flash + pro == 0L) return null
        return (price(flash, flashRate) ?: return null) + (price(pro, proRate) ?: return null)
    }
}

/** Where the day's usage lives between launches of the app. */
interface AiUsageStore { fun load(): AiUsage; fun save(usage: AiUsage) }

private class MemoryUsage : AiUsageStore {
    private var value = AiUsage()
    override fun load() = value
    override fun save(usage: AiUsage) { value = usage }
}

private class PrefsUsage(context: Context) : AiUsageStore {
    private val prefs = context.getSharedPreferences("context_ai_usage", Context.MODE_PRIVATE)
    override fun load() = AiUsage(prefs.getInt("requests", 0), prefs.getLong("tokens", 0), prefs.getInt("unknown", 0), prefs.getLong("day", 0),
        prefs.getLong("flash_tokens", 0), prefs.getLong("pro_tokens", 0))
    override fun save(usage: AiUsage) {
        prefs.edit().putInt("requests", usage.requests).putLong("tokens", usage.tokens)
            .putLong("flash_tokens", usage.flash).putLong("pro_tokens", usage.pro)
            .putInt("unknown", usage.unknown).putLong("day", usage.day).apply()
    }
}

private const val MAX_BOOK_TERMS = 3000

/** Names and words DeepSeek found per book (book id -> original -> meaning), kept between launches. */
interface AiBookTermStore { fun load(): Map<Long, Map<String, String>>; fun save(terms: Map<Long, Map<String, String>>) }

private class MemoryBookTerms : AiBookTermStore {
    private var value = emptyMap<Long, Map<String, String>>()
    override fun load() = value
    override fun save(terms: Map<Long, Map<String, String>>) { value = terms }
}

private class FileBookTerms(context: Context) : AiBookTermStore {
    private val file = android.util.AtomicFile(java.io.File(context.filesDir, "ai_book_terms.json"))
    override fun load(): Map<Long, Map<String, String>> = try {
        if (!file.baseFile.exists()) emptyMap() else {
            val root = JSONObject(String(file.readFully(), Charsets.UTF_8))
            root.keys().asSequence().mapNotNull { id ->
                val book = id.toLongOrNull() ?: return@mapNotNull null
                val terms = root.getJSONObject(id)
                book to terms.keys().asSequence().associateWith { terms.getString(it) }
            }.toMap()
        }
    } catch (_: Exception) { emptyMap() }
    override fun save(terms: Map<Long, Map<String, String>>) {
        val root = JSONObject()
        for ((book, map) in terms) root.put(book.toString(), JSONObject(map))
        val stream = file.startWrite()
        try { stream.write(root.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
        catch (e: Exception) { file.failWrite(stream); throw e }
    }
}

private const val AUTO_MISSING = 4
private const val AUTO_BATCHES = 3

/** A paragraph of an automatic check: may it start (still on screen), may its answer be kept. */
class AiVisibleCheck(val fragment: AiFragment, val canStart: suspend () -> Boolean, val stillValid: suspend () -> Boolean)

internal data class AiWordLocation(
    val source: String, val block: Int, val start: Int, val end: Int, val model: String,
    val strategy: String? = null
) {
    fun covers(word: AiWordLocation): Boolean =
        source == word.source && block == word.block && model == word.model &&
            strategy == word.strategy && start <= word.start && end >= word.end

    companion object {
        fun book(id: Long, chapter: Int, block: Int, start: Int, end: Int, model: String, strategy: String? = null) =
            AiWordLocation("book:$id:$chapter", block, start, end, model, strategy)
    }
}

private fun AiFragment.wordLocations(model: String) = terms.map { term ->
    val article = articleKey
    if (article != null) AiWordLocation(article, block, term.start, term.end, model, strategy)
    else AiWordLocation.book(book, chapter, block, term.start, term.end, model, strategy)
}

internal data class AiWordFeedback(
    val checking: List<AiWordLocation> = emptyList(),
    val failures: Map<AiWordLocation, String> = emptyMap()
) {
    fun isChecking(word: AiWordLocation) = checking.any { it.covers(word) }
    fun error(word: AiWordLocation) = failures[word] ?: failures.entries.lastOrNull { it.key.covers(word) }?.value
}

/** One paid request at a time, also shared by connection tests; a daily limit of requests. */
class AiRepository(
    private val db: LexiconDatabase,
    private val client: AiClient,
    private val config: () -> AiConfig,
    private val key: () -> String?,
    private val usageStore: AiUsageStore = MemoryUsage(),
    private val today: () -> Long = { java.time.LocalDate.now().toEpochDay() },
    private val explanations: AiExplainCache = MemoryExplainCache(),
    val journal: AiJournal = MemoryJournal(),
    private val bookTermStore: AiBookTermStore = MemoryBookTerms(),
    missFile: java.io.File? = null
) {
    private val _bookTerms = MutableStateFlow(bookTermStore.load())
    /** Per book: names and split words DeepSeek identified once, shown everywhere in the book for free. */
    val bookTerms = _bookTerms.asStateFlow()
    private fun learn(book: Long, terms: Map<String, String>) {
        if (terms.isEmpty()) return
        val current = _bookTerms.value[book].orEmpty()
        if (terms.all { current[it.key] == it.value }) return
        if (current.size >= MAX_BOOK_TERMS) return
        _bookTerms.value = _bookTerms.value + (book to current + terms)
        try { bookTermStore.save(_bookTerms.value) } catch (_: Exception) { }
    }
    private fun forget(book: Long?, original: String) {
        val current = _bookTerms.value[book ?: return] ?: return
        if (original !in current) return
        _bookTerms.value = _bookTerms.value + (book to current - original)
        try { bookTermStore.save(_bookTerms.value) } catch (_: Exception) { }
    }
    private val mutex = Mutex()
    private val attempts = HashSet<String>()
    private val unanswered = AiMissCache(missFile)
    private val _usage = MutableStateFlow(usageStore.load().let { if (it.day == today()) it else AiUsage(day = today()) })
    val usage = _usage.asStateFlow()
    private fun setUsage(value: AiUsage) { _usage.value = value; usageStore.save(value) }
    /** A new day starts with an empty counter. */
    fun refreshUsage() { if (_usage.value.day != today()) setUsage(AiUsage(day = today())) }
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _wordFeedback = MutableStateFlow(AiWordFeedback())
    internal val wordFeedback = _wordFeedback.asStateFlow()
    fun notice(message: String) { _message.value = message }
    internal fun noticeWord(word: AiWordLocation, message: String) = noticeWords(listOf(word), message)
    private fun noticeWords(words: List<AiWordLocation>, message: String) {
        _wordFeedback.update { current ->
            val failures = LinkedHashMap(current.failures)
            for (word in words) {
                failures.remove(word)
                failures[word] = message
            }
            current.copy(failures = failures.entries.toList().takeLast(200).associate { it.key to it.value })
        }
        notice(message)
    }
    private val dao = db.aiCheckDao()
    fun observeArticle(key: String) = dao.observeArticle(key)
    suspend fun attachArticle(key: String) {
        require(key.matches(Regex("v1:(es|en|zh):[1-9][0-9]*:[1-9][0-9]*")))
        dao.attachArticle(AiArticle(key))
    }
    private suspend fun exists(fragment: AiFragment): Boolean = fragment.articleKey?.let { dao.hasArticle(it) }
        ?: (db.bookDao().get(fragment.book) != null)
    fun observe(book: Long) = dao.observe(book)
    fun observeChapter(book: Long, chapter: Int) = dao.observeChapter(book, chapter)

    private suspend fun request(payload: JSONObject, expected: AiConfig, model: String = expected.model,
        beforeCharge: suspend () -> Unit = {}): AiReply {
        val c = config()
        if (payload.has("book_info") && !c.shareBookInfo) throw AiFailure("Изменились настройки передачи данных книги.")
        if (c != expected || !c.enabled || !c.consent || !c.hasKey) throw AiFailure("Подключи устройство к серверу Amauta и включи Контекстный ИИ.")
        refreshUsage()
        if (_usage.value.requests >= c.limit) throw AiFailure(AI_LIMIT_MESSAGE)
        val secret = withContext(Dispatchers.IO) { key() } ?: throw AiFailure("Подключи устройство к серверу Amauta.")
        beforeCharge()
        currentCoroutineContext().ensureActive()
        if (config() != c) throw AiFailure("Настройки ИИ изменились.")
        setUsage(_usage.value.copy(requests = _usage.value.requests + 1))
        _busy.value = true
        var accounted = false
        try {
            val reply = client.complete(secret, model, payload)
            setUsage(_usage.value.record(model, reply.tokens))
            accounted = true
            return reply
        } finally {
            if (!accounted) setUsage(_usage.value.copy(unknown = _usage.value.unknown + 1))
            _busy.value = false
        }
    }

    internal suspend fun savedLesson(card: com.hanreader.app.WordCard) = withContext(Dispatchers.IO) {
        runCatching { explanations.get(LessonAi.key(card))?.let { LessonAi.parse(card, it) } }.getOrNull()
    }

    internal suspend fun lesson(card: com.hanreader.app.WordCard) = mutex.withLock {
        savedLesson(card)?.let { return@withLock it }
        if (!LessonAi.supported(card)) throw AiFailure("Слишком длинная карточка для разбора.")
        val reply = request(LessonAi.payload(card), config())
        val lesson = try {
            require(reply.finished)
            LessonAi.parse(card, reply.content)
        } catch (_: Exception) {
            throw AiFailure("DeepSeek не дал надёжного разбора. Карточка не изменилась.")
        }
        withContext(Dispatchers.IO) { explanations.put(LessonAi.key(card), reply.content) }
        lesson
    }

    internal suspend fun checkCards(items: List<com.hanreader.app.SenseItem>) = mutex.withLock {
        CardSenseAi.parse(request(CardSenseAi.payload(items), config()), items)
    }

    internal suspend fun generateReading(spec: TextSpec, model: TextModel, previous: GeneratedChapter?, number: Int): GeneratedChapter = mutex.withLock {
        val payload = GeneratedText.payload(spec, previous, number).put("output_limit", spec.length.maxTokens)
        val reply = request(payload, config(), model.id)
        withContext(Dispatchers.Default) { GeneratedText.parse(reply, spec) }
    }

    internal suspend fun diaryRequest(task: String, language: String, nativeLanguage: com.hanreader.app.diary.DiaryLanguage,
                                      text: String): AiReply = mutex.withLock {
        request(com.hanreader.app.diary.DiaryAi.payload(task, language, nativeLanguage, text), config())
    }

    suspend fun check(fragment: AiFragment, automatic: Boolean, stillValid: suspend () -> Boolean): List<AiCheck> =
        checkInternal(fragment, automatic, stillValid, stillValid)

    /** Recheck viewport eligibility after waiting for another paid request, before billing. */
    suspend fun checkVisible(fragment: AiFragment, canStart: suspend () -> Boolean, allowMissing: Boolean = false,
        stillValid: suspend () -> Boolean): List<AiCheck> =
        checkInternal(fragment, true, canStart, stillValid, allowMissing)

    private suspend fun checkInternal(input: AiFragment, automatic: Boolean, canStart: suspend () -> Boolean,
        stillValid: suspend () -> Boolean, allowMissing: Boolean = false): List<AiCheck> = mutex.withLock {
        val c = config()
        val fragment = input.withStrategy(c)
        val budget = ProBudget(c.useIndependentPro)
        if (!allowed(fragment, c, automatic)) return@withLock emptyList()
        val (existing, pending) = pending(fragment, c, automatic, allowMissing)
        if (pending.isEmpty() && existing.isNotEmpty() && !automatic) _message.value = "Показан сохранённый результат. Новый запрос не нужен."
        if (pending.isNotEmpty()) _message.value = null
        val out = existing.toMutableList()
        for (batch in batches(pending, automatic)) {
            currentCoroutineContext().ensureActive()
            if (!exists(fragment) || !canStart() || !stillValid()) break
            out += send(listOf(AiVisibleCheck(fragment.copy(terms = batch), canStart, stillValid)), c, budget) ?: return@withLock out
        }
        if (fragment.strategy == null && (automatic || c.twoStage) && out.any { it.state == "proposed" || it.state == "checked" }) {
            val item = AiVisibleCheck(fragment, canStart, stillValid)
            // Reload only the reviewed keys. The reader may have changed a choice in flight.
            val reviewed = reviewProposals(listOf(item), c, automatic)
            if (reviewed.isNotEmpty()) return@withLock out.mapNotNull {
                if (it.cacheKey in reviewed) dao.get(it.cacheKey) else it
            }
        }
        out
    }

    /**
     * Automatic check of the paragraphs on screen: their words go together, up to
     * [AiContext.BATCH] per request, so a page usually costs one request instead of one per paragraph.
     */
    suspend fun checkVisibleGroup(items: List<AiVisibleCheck>): Unit = group(items, automatic = true)

    /** The reader's request for words of several paragraphs (chapter preparation): grouped as [checkVisibleGroup]. */
    suspend fun checkGroup(items: List<AiVisibleCheck>): Unit = group(items, automatic = false)

    private suspend fun group(input: List<AiVisibleCheck>, automatic: Boolean): Unit = mutex.withLock {
        val c = config()
        val items = input.map { AiVisibleCheck(it.fragment.withStrategy(c), it.canStart, it.stillValid) }
        val budget = ProBudget(c.useIndependentPro)
        var allowedAny = false
        val seen = HashSet<String>()
        val parts = items.flatMap { item ->
            if (!allowed(item.fragment, c, automatic) || !item.canStart()) return@flatMap emptyList()
            allowedAny = true
            val fresh = pending(item.fragment, c, automatic, allowMissing = true).second
                .filter { seen.add(item.fragment.key(it, c.model)) }
            batches(fresh, automatic)
                .map { AiVisibleCheck(item.fragment.copy(terms = it), item.canStart, item.stillValid) }
        }
        if (parts.isNotEmpty()) _message.value = null
        else if (!automatic && allowedAny) _message.value = "Показан сохранённый результат. Новый запрос не нужен."
        val groups = ArrayList<MutableList<AiVisibleCheck>>()
        var size = 0
        var missing = 0
        for (part in parts) {
            val partMissing = if (automatic) part.fragment.terms.count { it.base.isBlank() } else 0
            if (groups.isEmpty() || groups.last().first().fragment.language != part.fragment.language || size + part.fragment.terms.size > AiContext.BATCH || missing + partMissing > AUTO_MISSING) {
                groups += ArrayList<AiVisibleCheck>()
                size = 0
                missing = 0
            }
            groups.last() += part; size += part.fragment.terms.size
            missing += partMissing
        }
        var sent = 0
        for (group in groups) {
            currentCoroutineContext().ensureActive()
            val ready = group.filter { exists(it.fragment) && it.canStart() && it.stillValid() }
            if (ready.isEmpty()) continue
            if (automatic && sent >= AUTO_BATCHES) break
            sent++
            if (send(ready, c, budget) == null) return@withLock
        }
        if (automatic || c.twoStage) reviewProposals(items.filter { it.fragment.strategy == null }, c, automatic)
    }

    /** One extra packet for this viewport or manual action. Never retry the review itself. */
    private suspend fun reviewProposals(items: List<AiVisibleCheck>, c: AiConfig, automatic: Boolean): Set<String> {
        if (config() != c) return emptySet()
        val selected = ArrayList<AiVisibleCheck>()
        var remaining = AiContext.BATCH
        val seen = HashSet<String>()
        for (item in items) {
            if (remaining == 0) break
            val f = item.fragment
            if (!item.canStart() || !item.stillValid() || !allowed(f, c, automatic)) continue
            val proposals = LinkedHashMap<String, AiCheck>()
            for (term in f.terms) {
                if (remaining == 0) break
                val key = f.reviewKey(term, c.model)
                if (!seen.add(key) || dao.get(key) != null) continue
                val row = dao.get(f.key(term, c.model)) ?: dao.get(f.key(term, c.model, legacy = true)) ?: continue
                // A risky "no change" is a second opinion on the dictionary, not an
                // actionable proposal. Re-evaluate the original term, never a review receipt.
                val needsReview = when (row.state) {
                    "proposed" -> row.translation != null || row.pinyin != null
                    "checked" -> row.translation == null && row.pinyin == null && AiContext.needsGlossReview(f, term, row.confidence)
                    else -> false
                }
                if (!needsReview) continue
                proposals[term.id] = row
                remaining--
            }
            if (proposals.isNotEmpty()) selected += AiVisibleCheck(
                f.copy(terms = f.terms.filter { it.id in proposals }, review = proposals), item.canStart, item.stillValid)
        }
        val ready = selected.filter { it.canStart() && it.stillValid() }
        if (ready.isEmpty() || config() != c) return emptySet()
        refreshUsage()
        if (_usage.value.requests >= c.limit) {
            if (!automatic) notice("Перепроверка отложена. $AI_LIMIT_MESSAGE")
            return emptySet()
        }
        if (!automatic) notice("Перепроверяю сомнительные подсказки…")
        val locations = ready.flatMap { it.fragment.wordLocations(c.model) }
        _wordFeedback.update { it.copy(checking = locations) }
        try {
            // A hybrid review replaces only the model of this already budgeted request.
            // Keep the original model for parsing, cache identity and the one-shot review marker.
            val reviewer = if (c.hybridReview && c.canUseHybridReview) TextModel.PRO.id else c.model
            val result = round(ready, c, null, requestModel = reviewer) {
                // Reserve only after consent, key and quota checks. A timeout may still be billed.
                db.withTransaction {
                    val markers = ready.flatMap { item ->
                        check(item.canStart() && item.stillValid() && exists(item.fragment))
                        item.fragment.terms.map { term ->
                            val row = item.fragment.review.getValue(term.id)
                            val key = item.fragment.reviewKey(term, c.model)
                            check(dao.get(row.cacheKey) == row && dao.get(key) == null)
                            row.copy(cacheKey = key, translation = null, explanation = null, pinyin = null, state = "checked")
                        }
                    }
                    dao.put(markers)
                }
            }
            if (!automatic) notice(when {
                result.out.size < locations.size -> "Перепроверка завершена. Не все предложения удалось подтвердить."
                result.out.any { it.state == "accepted" } -> "Перепроверка завершена. Подтверждённые исправления сохранены."
                else -> "После перепроверки оставлены исходные подсказки."
            })
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            if (!automatic) notice("Перепроверка не удалась. Сохранены прежние результаты.")
        } finally {
            _wordFeedback.update { it.copy(checking = emptyList()) }
        }
        return ready.flatMap { it.fragment.review.values }.mapTo(HashSet()) { it.cacheKey }
    }

    private fun batches(terms: List<AiTerm>, automatic: Boolean): List<List<AiTerm>> {
        if (!automatic) return terms.chunked(AiContext.BATCH)
        val (missing, defined) = terms.partition { it.base.isBlank() }
        val unknown = missing.iterator()
        val known = defined.iterator()
        return buildList {
            while (unknown.hasNext() || known.hasNext()) {
                val batch = ArrayList<AiTerm>(AiContext.BATCH)
                repeat(AUTO_MISSING) { if (unknown.hasNext()) batch += unknown.next() }
                while (batch.size < AiContext.BATCH && known.hasNext()) batch += known.next()
                add(batch)
            }
        }
    }

    private suspend fun allowed(fragment: AiFragment, c: AiConfig, automatic: Boolean): Boolean {
        fragment.articleKey?.let {
            require(fragment.book == 0L && it.split(':').getOrNull(1) == fragment.language.substringBefore('-') && fragment.resource.startsWith("wikipedia:$it:"))
        }
        return exists(fragment) && c.enabled && c.consent && c.hasKey && (!automatic || c.automatic)
    }

    /** Saved answers for [fragment], and the words still to send. */
    private suspend fun pending(fragment: AiFragment, c: AiConfig, automatic: Boolean, allowMissing: Boolean): Pair<List<AiCheck>, List<AiTerm>> {
        val cached = fragment.terms.mapNotNull { term ->
            val key = fragment.key(term, c.model)
            val legacy = fragment.key(term, c.model, legacy = true)
            val row = dao.get(key) ?: if (legacy != key) dao.get(legacy)?.takeIf {
                it.state != "checked" && (!term.checkFurigana || automatic || it.state == "rejected")
            } else null
            row?.let { key to it }
        }.toMap()
        val misses = if (automatic && fragment.strategy != null) unanswered.forDay(today()) else emptySet()
        val uncached = fragment.terms.filter {
            val key = fragment.key(it, c.model)
            key !in cached && (!automatic || (key !in attempts && key !in misses))
        }
        val pending = if (automatic && !allowMissing) uncached.filter { it.base.isNotBlank() } else uncached
        return cached.values.toList() to pending
    }

    /** A single budget is shared by every batch of a viewport or manual action. */
    private class ProBudget(var available: Boolean, var partial: Boolean = false)

    private suspend fun independentRound(parts: List<AiVisibleCheck>, c: AiConfig, budget: ProBudget): Round {
        suspend fun translate(fragments: List<AiFragment>, model: String): List<AiParsed?> {
            if (!c.shareBookInfo && fragments.any { it.bookInfo != null }) throw AiFailure("Проверь настройки передачи данных книги.")
            val reply = request(IndependentTranslation.payload(fragments), c, model)
            if (!reply.finished) throw AiFailure("Ответ DeepSeek обрезан.")
            val contents = if (fragments.size == 1) listOf(reply.content) else AiContext.splitGroup(reply.content, fragments.size)
            return withContext(Dispatchers.Default) {
                fragments.mapIndexed { i, fragment ->
                    try { IndependentTranslation.read(contents[i], fragment, c.model) }
                    catch (_: AiResponseFailure) { null }
                }
            }
        }
        val requestDay = today()
        val first = translate(parts.map { it.fragment }, c.model)
        // Record only missing or rejected Flash targets, never Pro decisions or transport failures.
        unanswered.remember(requestDay, parts.flatMapIndexed { i, item ->
            val f = item.fragment
            (first[i]?.rejected ?: f.terms).map { f.key(it, c.model) }
        })
        val review = linkedMapOf<Int, AiFragment>()
        if (budget.available) for ((i, item) in parts.withIndex()) {
            val f = item.fragment
            val rows = first[i]?.rows ?: continue
            val candidates = f.terms.mapNotNull { t ->
                val row = rows.singleOrNull { it.termStart == t.start && it.termEnd == t.end && it.translation != null }
                row?.takeIf { !c.useSelectivePro || IndependentTranslation.needsReview(f, t, it) }
                    ?.let { t.id to it }
            }.toMap()
            if (candidates.isNotEmpty() && item.canStart() && item.stillValid() && exists(f)) {
                review[i] = f.copy(terms = f.terms.filter { it.id in candidates }, review = candidates)
            }
        }
        val verified = if (review.isEmpty()) emptyMap() else {
            budget.available = false
            try {
                val answers = translate(review.values.toList(), TextModel.PRO.id)
                if (answers.any { it == null || it.rejected.isNotEmpty() }) budget.partial = true
                review.keys.zip(answers).toMap()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                // The daily cap, an invalid response or a timeout must not discard valid Flash results.
                budget.partial = true
                emptyMap()
            }
        }
        val out = mutableListOf<AiCheck>()
        val rejected = mutableListOf<AiVisibleCheck>()
        for ((i, item) in parts.withIndex()) {
            if (config() != c || !item.stillValid()) continue
            val f = item.fragment
            val flash = first[i]
            val missed = flash?.rejected ?: f.terms
            if (missed.isNotEmpty()) rejected += AiVisibleCheck(f.copy(terms = missed), item.canStart, item.stillValid)
            if (flash == null) continue
            val merged = IndependentTranslation.merge(flash.rows, verified[i]?.rows.orEmpty())
            out += save(f, merged, item.stillValid) ?: continue
        }
        return Round(out, emptyList(), rejected)
    }

    /** What one request gave: the saved rows, what was wrong, and the words worth asking again. */
    private class Round(val out: List<AiCheck>, val problems: List<AiResponseProblem>, val again: List<AiVisibleCheck>)

    /** One paid request for [parts]; [reason] tells the model what was wrong with its previous answer. */
    private suspend fun round(parts: List<AiVisibleCheck>, c: AiConfig, reason: AiResponseProblem?,
        requestModel: String = c.model, beforeCharge: suspend () -> Unit = {}): Round {
        if (!c.shareBookInfo && parts.any { it.fragment.bookInfo != null }) throw AiFailure("Изменились настройки передачи данных книги.")
        val payload = (if (parts.size == 1) parts[0].fragment.json() else AiContext.groupJson(parts.map { it.fragment }))
            .apply { reason?.let { put("retry_reason", "Предыдущий ответ не принят: ${it.description}. Ответь строго по формату.") } }
        val reply = request(payload, c, model = requestModel, beforeCharge = beforeCharge)
        if (!reply.finished) throw AiFailure("Ответ DeepSeek обрезан. Переводы не сохранены.")
        val problems = ArrayList<AiResponseProblem>()
        val again = ArrayList<AiVisibleCheck>()
        val out = ArrayList<AiCheck>()
        val contents = try {
            if (parts.size == 1) listOf(reply.content) else AiContext.splitGroup(reply.content, parts.size)
        } catch (e: AiResponseFailure) {
            journal.record(requestModel, listOf(e.problem), payload.toString(), reply.content)
            return Round(emptyList(), listOf(e.problem), parts)
        }
        for ((i, part) in parts.withIndex()) {
            val parsed = try { withContext(Dispatchers.Default) { AiContext.read(contents[i], part.fragment, c.model) } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    problems += (e as? AiResponseFailure)?.problem ?: AiResponseProblem.FORMAT
                    again += part; continue
                }
            problems += parsed.problems
            if (parsed.rejected.isNotEmpty()) again += AiVisibleCheck(part.fragment.copy(terms = parsed.rejected), part.canStart, part.stillValid)
            currentCoroutineContext().ensureActive()
            if (config() != c || !part.stillValid()) continue
            out += save(part.fragment, parsed.rows, part.stillValid) ?: continue
            if (part.fragment.articleKey == null && part.fragment.review.isEmpty()) learn(part.fragment.book, parsed.bookTerms)
        }
        if (problems.isNotEmpty()) journal.record(requestModel, problems, payload.toString(), reply.content)
        return Round(out, problems, again)
    }

    /**
     * Kept: every valid answer of a paragraph still in place; a wrong answer for some words does not
     * throw away the others. Words whose answer was unusable are asked once more, with the reason —
     * at most one extra request, within the daily limit. Network failures are never repeated.
     * Null: nothing was kept (failure, or the text changed), and the caller stops.
     */
    private suspend fun send(parts: List<AiVisibleCheck>, c: AiConfig, budget: ProBudget): List<AiCheck>? {
        for (part in parts) attempts += part.fragment.terms.map { part.fragment.key(it, c.model) }
        val locations = parts.flatMap { it.fragment.wordLocations(c.model) }
        _wordFeedback.update { it.copy(checking = locations, failures = it.failures - locations.toSet()) }
        try {
            val independent = parts.first().fragment.strategy != null
            val first = if (independent) independentRound(parts, c, budget) else round(parts, c, null)
            val out = first.out.toMutableList()
            var problems = first.problems
            var again = first.again
            if (!independent && again.isNotEmpty()) {
                val ready = again.filter { exists(it.fragment) && it.canStart() && it.stillValid() }
                if (ready.isNotEmpty() && config() == c) try {
                    val second = round(ready, c, problems.firstOrNull() ?: AiResponseProblem.TERMS)
                    out += second.out; problems = second.problems; again = second.again
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* The first answer stays; the rest keeps its dictionary value. */ }
            }
            val rejected = again.flatMap { it.fragment.wordLocations(c.model) }
            if (out.isEmpty()) {
                if (problems.isNotEmpty() || rejected.isNotEmpty()) throw rejectedReply(problems.firstOrNull() ?: AiResponseProblem.TERMS)
                return null
            }
            if (rejected.isNotEmpty()) noticeWords(rejected, unclearWord(problems.firstOrNull() ?: AiResponseProblem.TERMS))
            _message.value = if (rejected.isNotEmpty()) "Для ${rejected.size} из ${locations.size} слов DeepSeek не дал " +
                    "надёжного ответа — у них оставлен словарь. Остальное сохранено."
                else if (budget.partial) "Pro проверил не все подсказки. Для остальных сохранён результат Flash."
                else if (out.any { it.state == "accepted" && it.pinyin != null }) "Контекстное чтение сохранено."
                else if (out.any { it.state == "accepted" }) "Контекстные значения сохранены."
                else if (out.any { it.state == "proposed" }) "Есть предложение ИИ — открой карточку слова."
                else if (out.any { it.base.isEmpty() }) AI_UNKNOWN_CHECKED_MESSAGE
                else AI_UNCHANGED_MESSAGE
            return out
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            noticeWords(locations, (e as? AiFailure)?.userMessage
                ?: "Не удалось проверить или сохранить значения. Исходный словарь сохранён.")
            return null // No automatic retry after network failures, including uncertain ones.
        } finally {
            _wordFeedback.update { it.copy(checking = emptyList()) }
        }
    }

    private fun unclearWord(p: AiResponseProblem) = "DeepSeek не дал надёжного ответа — оставлен словарь. Можно уточнить ещё раз. [${p.name}]"
    private fun rejectedReply(p: AiResponseProblem) = AiFailure("DeepSeek не дал надёжного ответа — оставлен словарь. " +
        "Переводы не сохранены, можно уточнить ещё раз. [${p.name}]")

    /** Stores [rows] unless the text changed meanwhile; earlier choices of the reader win. */
    private suspend fun save(fragment: AiFragment, rows: List<AiCheck>, stillValid: suspend () -> Boolean): List<AiCheck>? {
        var kept = rows
        val saved = db.withTransaction {
            if (exists(fragment) && stillValid()) {
                val prior = dao.context(fragment.book.takeIf { fragment.articleKey == null }, fragment.contextHash, fragment.articleKey)
                kept = rows.map { incoming ->
                    val kana = fragment.language == "ja-JP" && incoming.pinyin != null
                    val previous = if (kana) prior.firstOrNull {
                        it.state == "accepted" && it.translation != null && it.pinyin == null &&
                            it.start == incoming.start && it.end == incoming.end && it.cacheKey != incoming.cacheKey
                    } else null
                    val row = if (previous != null && incoming.translation == null)
                        incoming.copy(translation = previous.translation) else incoming
                    if (row.translation == null && row.pinyin == null) {
                        // A null proposal breaks backup validation and would offer an empty
                        // correction in the reader. Only normalize the FIRST pass here.
                        // An uncertain second answer must never become an explicit refusal.
                        if (fragment.review.isEmpty() && row.state == "proposed") row.copy(state = "checked") else row
                    } else {
                        val overlaps = prior.filter { it.start < row.end && it.end > row.start }
                        when {
                            overlaps.any { it.state == "rejected" } -> row.copy(state = "rejected")
                            overlaps.any { it.state == "accepted" && (it.start != row.start || it.end != row.end ||
                                it.translation != row.translation || (it.pinyin != row.pinyin && it != previous)) } -> row.copy(state = "proposed")
                            else -> row
                        }
                    }
                }
                if (fragment.review.isEmpty()) dao.put(kept)
                else {
                    // A verified refusal clears the proposal without recording a user rejection.
                    kept = kept.filter { it.state == "accepted" || it.state == "checked" }.mapNotNull { correction ->
                        val proposal = fragment.review.values.firstOrNull {
                            it.termStart == correction.termStart && it.termEnd == correction.termEnd
                        } ?: return@mapNotNull null
                        val original = prior.firstOrNull { it == proposal && (it.state == "proposed" || it.state == "checked") }
                        original?.let { correction.copy(cacheKey = it.cacheKey) }
                    }
                    kept.forEach { dao.putChosen(it) }
                }
                true
            } else false
        }
        return if (saved) kept else null
    }

    /** A saved explanation for [payload] (see [AiExplain.payload]); free, no request. */
    suspend fun savedExplanation(payload: JSONObject): AiExplanation? = withContext(Dispatchers.IO) {
        explanations.get(AiExplain.key(config().model, payload))?.let {
            try { AiExplain.parse(it, payload.getString("text")) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }

    /** One paid request, once per fragment: the answer is kept and shown again for free. */
    suspend fun explain(payload: JSONObject): AiExplanation = mutex.withLock {
        val c = config()
        savedExplanation(payload)?.let { return@withLock it }
        val reply = request(payload, c)
        if (!reply.finished) throw AiFailure("Ответ DeepSeek обрезан. Выдели фрагмент короче.")
        val explanation = try { withContext(Dispatchers.Default) { AiExplain.parse(reply.content, payload.getString("text")) } }
            catch (e: AiResponseFailure) {
                journal.record(c.model, listOf(e.problem), payload.toString(), reply.content)
                throw AiFailure("DeepSeek не дал понятного объяснения. Попробуй ещё раз. [${e.problem.name}]")
            }
        withContext(Dispatchers.IO) { explanations.put(AiExplain.key(c.model, payload), AiExplain.json(explanation).toString()) }
        explanation
    }

    /** The reader explicitly chose a short meaning from an explanation already shown on screen. */
    internal suspend fun useExplanationGloss(input: AiFragment, gloss: String, model: String,
        stillValid: suspend () -> Boolean): Boolean = mutex.withLock {
        val fragment = input.withStrategy(config())
        val term = fragment.terms.singleOrNull() ?: return@withLock false
        if (fragment.articleKey != null || !AiExplain.shortGloss(gloss) || config().model != model || !config().enabled ||
            term.start !in fragment.boundaries || term.end !in fragment.boundaries ||
            fragment.protected.any { it.first < term.end && it.last >= term.start }) return@withLock false
        db.withTransaction {
            if (!exists(fragment) || !stillValid()) return@withTransaction false
            val pinyin = dao.context(fragment.book, fragment.contextHash).firstOrNull {
                it.start == term.start && it.end == term.end && it.state == "accepted" && it.pinyin != null
            }?.pinyin
            val row = AiCheck(fragment.key(term, model), fragment.book, fragment.chapter, fragment.block, fragment.contextHash,
                term.start, term.end, term.start, term.end, term.original, term.base, gloss, null, "low", "accepted", pinyin = pinyin)
            dao.rejectOverlaps(fragment.book, fragment.contextHash, term.start, term.end)
            dao.putChosen(row)
            dao.acceptSpan(fragment.book, fragment.contextHash, term.start, term.end, gloss, pinyin = pinyin)
            true
        }
    }

    /** A saved analysis of a sign; free, no request. */
    suspend fun savedHanziExplanation(payload: JSONObject, parts: Collection<String>): HanziAiExplanation? = withContext(Dispatchers.IO) {
        explanations.get(HanziAi.key(config().model, payload))?.let {
            try { HanziAi.checkedExplanation(payload, HanziAi.parseExplain(it, parts, payload.optBoolean("want_hint"))) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }

    /** One paid request per sign and kind of answer; it is kept and shown again for free. */
    suspend fun explainHanzi(payload: JSONObject, parts: Collection<String>): HanziAiExplanation = mutex.withLock {
        val c = config()
        savedHanziExplanation(payload, parts)?.let { return@withLock it }
        val reply = request(payload, c)
        if (!reply.finished) throw AiFailure("Ответ DeepSeek обрезан. Попробуй ещё раз.")
        val result = try { HanziAi.checkedExplanation(payload,
            HanziAi.parseExplain(reply.content, parts, payload.optBoolean("want_hint"))) }
            catch (e: AiResponseFailure) {
                journal.record(c.model, listOf(e.problem), payload.toString(), reply.content)
                throw AiFailure("DeepSeek не дал понятного разбора. Попробуй ещё раз. [${e.problem.name}]")
            }
        withContext(Dispatchers.IO) { explanations.put(HanziAi.key(c.model, payload), HanziAi.json(result).toString()) }
        result
    }

    /** Dictation sentences from the user's words and known signs; kept like explanations. */
    suspend fun hanziSentences(payload: JSONObject, sign: String, words: Collection<String>, known: Set<String>): List<HanziAiSentence> =
        mutex.withLock {
            val c = config()
            val japanese = payload.optString("task") == HanziAi.KANJI_SENTENCES
            // The answer is checked against the current words and known signs each time it is shown.
            val key = HanziAi.key(c.model, payload)
            withContext(Dispatchers.IO) { explanations.get(key) }?.let { saved ->
                runCatching { HanziAi.parseSentences(saved, sign, words, known, japanese) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return@withLock it }
            }
            val reply = request(payload, c)
            if (!reply.finished) throw AiFailure("Ответ DeepSeek обрезан. Попробуй ещё раз.")
            val result = try { HanziAi.parseSentences(reply.content, sign, words, known, japanese) }
                catch (e: AiResponseFailure) {
                    journal.record(c.model, listOf(e.problem), payload.toString(), reply.content)
                    throw AiFailure("DeepSeek не дал понятного ответа. Попробуй ещё раз. [${e.problem.name}]")
                }
            if (result.isEmpty()) throw AiFailure("DeepSeek не составил предложений только из знакомых знаков. Сохрани больше слов с этим знаком.")
            withContext(Dispatchers.IO) { explanations.put(key, HanziAi.json(result).toString()) }
            result
        }

    /** One paid request: an English scene for a card picture (see [com.hanreader.app.images.CardImagePrompt]). */
    suspend fun imagePrompt(payload: JSONObject): String = mutex.withLock {
        val reply = request(payload, config())
        com.hanreader.app.images.CardImagePrompt.parse(reply.content)
            ?: throw AiFailure("DeepSeek не дал описания картинки.")
    }

    suspend fun probe() = mutex.withLock {
        try {
            val reply = request(JSONObject().put("task", "Connection check. Return JSON {\"results\":[]}")
                .put("terms", JSONArray()), config())
            if (!reply.finished || JSONObject(reply.content).getJSONArray("results").length() != 0)
                throw AiFailure("Подключение отвечает, но JSON проверки некорректен.")
            _message.value = "Подключение к DeepSeek работает."
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { _message.value = (e as? AiFailure)?.userMessage ?: "Не удалось проверить подключение." }
    }
    suspend fun setState(key: String, state: String, independent: Boolean = false) {
        require(state in setOf("accepted", "rejected"))
        try { db.withTransaction { dao.get(key)?.let {
            if (state == "accepted" && (it.translation != null || it.pinyin != null)) {
                dao.rejectOverlaps(it.bookId, it.contextHash, it.start, it.end, it.articleKey)
                dao.acceptSpan(it.bookId, it.contextHash, it.start, it.end, it.translation, it.articleKey, it.pinyin)
            } else {
                dao.stateSpan(it.bookId, it.contextHash, it.start, it.end, state, it.articleKey)
                // A rejected name stops being applied to the rest of the book.
                if (state == "rejected" && !independent) forget(it.bookId, it.original)
            }
        } } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { _message.value = "Не удалось сохранить изменение ИИ." }
    }
    suspend fun clear(all: Boolean) = mutex.withLock {
        if (all) dao.clearAll() else dao.clearCache()
        if (all) { _bookTerms.value = emptyMap(); try { bookTermStore.save(emptyMap()) } catch (_: Exception) { } }
        withContext(Dispatchers.IO) { explanations.clear() }
        attempts.clear()
        unanswered.clear()
        _wordFeedback.value = AiWordFeedback()
    }
}

/** App-lifetime settings and counters; a new process starts a new bounded session. */
class ContextAi internal constructor(context: Context, val settings: AiSettings = AiSettings(context), client: AiClient = DeepSeekClient()) {
    val repository = AiRepository(LexiconDatabase.get(context), client,
        { settings.config.value }, { settings.vault.read() }, PrefsUsage(context),
        explanations = FileExplainCache(context), journal = FileJournal(context), bookTermStore = FileBookTerms(context),
        missFile = java.io.File(context.noBackupFilesDir, "ai_unanswered"))
    companion object {
        @Volatile private var instance: ContextAi? = null
        fun get(context: Context): ContextAi = instance ?: synchronized(this) {
            instance ?: ContextAi(context.applicationContext).also { instance = it }
        }
    }
}

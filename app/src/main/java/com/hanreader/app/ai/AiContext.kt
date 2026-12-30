package com.hanreader.app.ai

import com.hanreader.app.lang.ContextRules
import com.hanreader.app.ja.JaEngine
import com.hanreader.app.ja.JaGrammar
import com.hanreader.app.ja.JaScript
import com.hanreader.app.ja.JaText
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.IN_PHRASE
import com.hanreader.app.lang.SentenceBoundary
import com.hanreader.app.reader.*
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.ZhReadings
import com.hanreader.app.zh.isHan
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal fun bookContext(book: com.hanreader.app.BookEntity, config: AiConfig): String? =
    if (!config.shareBookInfo) null else listOf(book.title, book.author)
        .map { it.trim().take(160).dropLastWhile(Char::isHighSurrogate) }
        .filter { it.isNotBlank() }.joinToString(" — ").ifBlank { null }

data class AiFragment(val book: Long, val chapter: Int, val block: Int, val resource: String,
    val text: String, val previous: String, val next: String, val variant: String,
    val manualHash: String, val terms: List<AiTerm>, val boundaries: Set<Int>,
    val protected: List<IntRange> = emptyList(), val language: String = "es-ES",
    val readings: Map<Int, String> = emptyMap(), val articleKey: String? = null,
    val review: Map<String, AiCheck> = emptyMap(), val bookInfo: String? = null, val strategy: String? = null) {
    // Only immutable constructor fields contribute. A copy with a different strategy or
    // context gets its own digest. All words in the same fragment share this computation.
    val contextHash: String by lazy {
        val fields = listOf(book, resource, chapter, block, text, previous, next, variant, manualHash,
            AiContext.rules(language)) + listOfNotNull(bookInfo) +
            listOfNotNull(strategy?.let { listOf("translation-strategy", it) })
        AiContext.hash(JSONArray(fields).toString())
    }
    fun key(term: AiTerm, model: String, legacy: Boolean = false): String {
        // A corrected local hint or reading must not re-bill an old check either.
        val old = term.before ?: AiTerm.Before(term.base, term.reading, term.surfaceReading)
        val parts = mutableListOf<Any>(contextHash, model, term.start, term.end, term.original, old.lemma ?: term.lemma, old.base)
        // A corrected dictionary reading must not re-bill an old check: the key keeps the earlier one.
        old.reading?.let { parts += if (language == "zh-CN") ZhReadings.current.before(term.original, it) else it }
        if (language == "zh-CN" && !legacy && term.original.all { it.isHan() }) parts += "pinyin-v1"
        if (language == "ja-JP" && !legacy && term.checkFurigana) {
            parts += "furigana-v1"
            parts += old.surfaceReading.orEmpty()
        }
        return AiContext.hash(JSONArray(parts).toString())
    }
    internal fun reviewKey(term: AiTerm, model: String) = AiContext.hash("proposal-review-v1:${key(term, model)}")
    /** Only text already in this paragraph. Trim the outer window inward at UTF-16 pair boundaries. */
    private fun focus(term: AiTerm): String {
        var left = maxOf(0, term.start - 45)
        var right = minOf(text.length, term.end + 45)
        if (left > 0 && text[left].isLowSurrogate()) left++
        if (right < text.length && text[right].isLowSurrogate()) right--
        return text.substring(left, term.start) + "⟦" + text.substring(term.start, term.end) + "⟧" +
            text.substring(term.end, right)
    }

    /**
     * The request for this paragraph. Only what the model needs: the lemma when it differs from the
     * word, the sentence only when the word repeats in the paragraph (the paragraph is already sent).
     * In a request for several paragraphs [prefix] keeps term ids apart, and a neighbour that is
     * itself in the request is not repeated as context.
     */
    fun json(prefix: String = "", previous: Boolean = true, next: Boolean = true): JSONObject = JSONObject()
        .put("language", language).put("target_language", "ru").put("regional_variant", variant)
        .put("paragraph", text)
        .apply {
            bookInfo?.let { put("book_info", it) }
            if (previous && this@AiFragment.previous.isNotEmpty()) put("previous_context", this@AiFragment.previous)
            if (next && this@AiFragment.next.isNotEmpty()) put("next_context", this@AiFragment.next)
            if (protected.isNotEmpty()) put("protected_spans", JSONArray().apply { protected.forEach {
                put(JSONObject().put("start", it.first).put("end", it.last + 1))
            } })
        }
        .put("offsets", "UTF-16 code units, end exclusive, in paragraph")
        .put("terms", JSONArray().apply { terms.forEach { t -> put(JSONObject()
            .put("term_id", prefix + t.id).put("original", t.original).put("focus", focus(t))
            .put("current_translation", t.base).put("start", t.start).put("end", t.end).apply {
                if (!t.lemma.equals(t.original, ignoreCase = true)) put("lemma", t.lemma)
                if (text.indexOf(t.original) != text.lastIndexOf(t.original)) put("sentence", t.sentence)
                if (t.base.isBlank()) put("translation_missing", true)
                t.reading?.let { put("reading", it) }
                t.surfaceReading?.let { put("surface_reading", it) }
                if (t.checkFurigana) put("check_furigana", true)
                review[t.id]?.let { proposal ->
                    put("review_proposal", JSONObject().put("text", proposal.original)
                        .put("translation", proposal.translation ?: JSONObject.NULL)
                        .put("reading", proposal.pinyin ?: JSONObject.NULL)
                        .apply {
                            if (proposal.translation == null && proposal.pinyin == null) {
                                AiContext.glossRisk(this@AiFragment, t, proposal.confidence)?.let { hint ->
                                    put("risk", "Независимо проверь current_translation. $hint Если подходит, сохрани.")
                                }
                            }
                        }
                        .put("decision_format", "В каждом результате перепроверки обязателен span с полем text, " +
                            "даже для одного слова и при отказе. Скопируй точную цитату из paragraph для выбранных " +
                            "границ. При уверенном решении confidence=high, при сомнении confidence=low."))
                }
            }) } }).apply {
            // One unknown word has no prior translation to echo. Give the model an exact
            // occurrence-specific skeleton instead of relying on the generic example.
            terms.singleOrNull()?.takeIf { it.base.isEmpty() }?.let { t ->
                put("response_template", JSONObject().put("results", JSONArray().put(JSONObject()
                    .put("term_id", prefix + t.id).put("needs_correction", false).put("suggested_translation", JSONObject.NULL)
                    .put("explanation", JSONObject.NULL).put("confidence", "low"))))
            }
        }
}

/** A response read word by word: the kept [rows], what was wrong with the rest, and the words left without an answer. */
data class AiParsed(val rows: List<AiCheck>, val problems: List<AiResponseProblem>, val rejected: List<AiTerm>,
    /** Accepted answers that name a whole word the reader had split (a name, an unknown word): original -> meaning. */
    val bookTerms: Map<String, String> = emptyMap())

/** Source positions, never page coordinates. Existing ContextMeanings keys retain their semantics. */
object AiContext {
    const val RULES = "es-context-1"
    /** Keep existing Spanish cache keys: enabling another language must not re-bill old checks. */
    fun rules(language: String) = if (language == "es-ES") RULES else "$language-context-1"
    fun supports(language: String) = language in setOf("es-ES", "en-US", "zh-CN", "ja-JP")
    const val BATCH = 20
    const val MAX_PARAGRAPH = 6000
    private const val HEX = "0123456789abcdef"
    fun hash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xff
                append(HEX[value ushr 4])
                append(HEX[value and 15])
            }
        }
    }

    fun manual(book: Long, chapter: Int, block: Int, token: RToken, engine: LanguageModule,
               meanings: Map<String, String>): String? =
        meanings[ContextMeanings.here(book, chapter, block, token.start)]
            ?: meanings[ContextMeanings.inBook(book, ContextMeanings.keyOf(token, engine))]
            ?: meanings[token.text] ?: meanings[ContextMeanings.keyOf(token, engine)] ?: meanings[engine.lemma(token.text)]

    fun build(book: Long, chapter: ChapterContent, blockIndex: Int, resource: String, engine: LanguageModule,
              meanings: Map<String, String>, variant: String,
              glosses: Map<String, String>? = null, range: IntRange? = null,
              includeMissing: Boolean = false, bookInfo: String? = null, includeNested: Boolean = false): AiFragment? {
        val block = chapter.blocks.getOrNull(blockIndex) as? ReaderBlock.Text ?: return null
        if (!supports(engine.info.tag)) return null
        if (block.heading || block.text.length > MAX_PARAGRAPH) return null
        val chinese = engine is ZhEngine
        val text = block.shown
        require(text.length == block.text.length)
        val words = block.tokens.filter { it.kind == TokenKind.HAN }
        val manualValues = sortedMapOf<String, String>()
        val protected = ArrayList<IntRange>()
        for (token in words) {
            val keys = listOf(ContextMeanings.here(book, chapter.index, blockIndex, token.start),
                ContextMeanings.inBook(book, ContextMeanings.keyOf(token, engine)), token.text,
                ContextMeanings.keyOf(token, engine), engine.lemma(token.text))
            for (key in keys) meanings[key]?.let { manualValues[key] = it }
            if ((chinese && token.text in fixedChineseGlosses) ||
                manual(book, chapter.index, blockIndex, token, engine, meanings) != null) protected += token.start until token.end
        }
        // Preserve manually selected expressions even if the local engine has not grouped them.
        for ((key, value) in meanings) {
            val raw = when {
                key.startsWith("@$book|b|") -> key.substringAfter("|b|")
                !key.startsWith("@") -> key
                else -> continue
            }
            if (raw.isBlank() || key in manualValues) continue
            for (match in Regex(Regex.escape(raw), RegexOption.IGNORE_CASE).findAll(block.text)) {
                if (words.any { it.start == match.range.first } && words.any { it.end == match.range.last + 1 }) {
                    manualValues[key] = value; protected += match.range
                }
            }
        }
        val manualHash = hash(JSONArray(manualValues.map { JSONArray(listOf(it.key, it.value)) }).toString())
        val terms = ArrayList<AiTerm>()
        for ((ti, token) in block.tokens.withIndex()) {
            if (token.kind != TokenKind.HAN || token.pinyin == IN_PHRASE) continue
            // Japanese particles and auxiliaries alone (は, が, です) are not worth a paid check unless chosen.
            if (range == null && engine is JaEngine && engine.isFunctionWord(token.text)) continue
            // A construction (ほうがいい) has a meaning written by hand: never a paid check of its own accord.
            // With [includeNested] stored answers are matched, the one the reader asked for too.
            if (range == null && !includeNested && engine is JaEngine && JaGrammar.isKey(token.pinyin)) continue
            // A grouped request must not contain overlapping targets. Cache validation also
            // needs the inner pronoun because the reader can tap it on its own.
            if (!includeNested && terms.lastOrNull()?.let { it.end > token.start } == true) continue
            val last = if (!chinese && ' ' in ContextRules.key(token.pinyin))
                phraseLastIndex(block.tokens, ti) else ti
            if (range != null && last > ti && range.first >= token.end && range.last < block.tokens[last].start)
                continue
            var end = block.tokens[last].end
            if (range != null && (end <= range.first || token.start > range.last)) continue
            if (range != null) end = maxOf(end, range.last + 1)
            if (protected.any { it.first < end && it.last >= token.start }) continue
            // Include missing hints for explicit selections, saved overlays and eligible book checks.
            val base = engine.glossShort(token)?.takeIf { it.isNotBlank() }
                ?: if (range != null || includeMissing) "" else continue
            if (glosses != null && glossOf(glosses, token, blockIndex).isNullOrBlank()) continue
            val original = text.substring(token.start, end)
            val key = ContextMeanings.keyOf(token, engine)
            // English token keys include /part-of-speech. Send the selected entry's actual lemma.
            val lemma = if (engine.info.tag == "en-US" && ' ' !in key && engine is com.hanreader.app.lang.AlphabeticModule)
                engine.cardAnalyses(block.tokens, block.text, ti, ti).firstOrNull()?.entry?.lemma ?: engine.lemma(token.text)
                else key
            val reading = if (chinese) words.filter { it.start >= token.start && it.end <= end }
                .map { it.pinyin }.filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() }
                // Japanese: the kana reading of the dictionary form (上: うえ or かみ), when it is written with kanji.
                else if (engine is JaEngine) engine.lemmaReading(token)?.takeIf { it != lemma }
                else null
            val japaneseWord = engine is JaEngine && end == token.end && original.all(JaScript::isJapanese) && original.any(JaScript::isKanji)
            terms += AiTerm("t_${token.start}_$end", original, lemma,
                base, token.start, end, ChapterBuilder.sentence(text, token.start, end), reading,
                surfaceReading = token.jaReading.takeIf { japaneseWord }, checkFurigana = japaneseWord && !token.authorRuby,
                before = if (engine is JaEngine) engine.before(token).let { b ->
                    AiTerm.Before(b.base, b.lemmaReading?.takeIf { it != lemma }, b.reading.takeIf { japaneseWord }, b.lemma)
                }.takeIf { it.lemma != null || it.base != base || it.reading != reading || it.surfaceReading != token.jaReading.takeIf { japaneseWord } }
                else if (engine is com.hanreader.app.en.EnEngine) engine.before(token).let { b ->
                    AiTerm.Before(b.base, reading, null, b.lemma?.takeIf { ' ' !in key } ?: lemma)
                }.takeIf { it.base != base || it.lemma != lemma } else null)
            if (range != null) break
        }
        if (terms.isEmpty()) return null
        return AiFragment(book, chapter.index, blockIndex, resource, text, neighbour(chapter, blockIndex, -1), neighbour(chapter, blockIndex, 1),
            if (engine.info.tag == "es-ES") variant else "ANY", manualHash, terms,
            words.flatMap { listOf(it.start, it.end) }.toSet(), protected, engine.info.tag,
            if (chinese) words.associate { it.start to it.pinyin } else emptyMap(), bookInfo = bookInfo)
    }

    internal fun neighbour(chapter: ChapterContent, blockIndex: Int, step: Int): String {
        var i = blockIndex + step
        while (i in chapter.blocks.indices) {
            val b = chapter.blocks[i] as? ReaderBlock.Text
            if (b != null && b.shown.isNotBlank()) {
                return if (step < 0) b.shown.takeLast(700).dropWhile(Char::isLowSurrogate)
                else b.shown.take(700).dropLastWhile(Char::isHighSurrogate)
            }
            i += step
        }
        return ""
    }

    internal fun canShiftChineseSense(token: RToken, engine: ZhEngine): Boolean =
        token.kind == TokenKind.HAN && token.text.singleOrNull()?.let { it.isHan() && it !in ALONE } == true &&
            (engine.otherReadings(token.text, token.pinyin).isNotEmpty() || engine.russianSenses(token.text, token.pinyin).size > 1)

    internal fun visibleTerms(fragment: AiFragment, visible: IntRange, priority: Set<Int> = emptySet(), focus: IntRange? = null,
                              eligible: (AiTerm) -> Boolean): AiFragment? {
        val terms = fragment.terms.filter { it.start <= visible.last && it.end > visible.first && eligible(it) }
        return if (terms.isEmpty()) null else fragment.copy(terms = terms.sortedWith(compareByDescending<AiTerm> {
            focus != null && it.start <= focus.last && it.end > focus.first
        }.thenByDescending { it.start in priority || ' ' in it.lemma }))
    }

    /** The usable rows of a response; throws when none of the words got a valid answer. */
    fun validate(content: String, fragment: AiFragment, model: String): List<AiCheck> = read(content, fragment, model).rows

    /**
     * A malformed packet is rejected whole. Inside a valid packet each word is checked on its own:
     * a wrong answer for one word (or a word without an answer) is dropped and reported, the
     * others are kept, since the request has already been paid for. Nothing usable: an error.
     */
    fun read(content: String, fragment: AiFragment, model: String): AiParsed {
        val results = try { strictObject(content).getJSONArray("results") }
            catch (e: AiResponseFailure) { throw e }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { throw AiResponseFailure(AiResponseProblem.FORMAT) }
        val terms = fragment.terms.associateBy { it.id }
        val answered = HashSet<String>()
        val problems = ArrayList<AiResponseProblem>()
        val rows = ArrayList<AiCheck>()
        val units = HashMap<String, String>()
        for (i in 0 until results.length()) {
            try {
                rows += parseRow(results.get(i), fragment, model, terms, answered, units)
            } catch (e: AiResponseFailure) { problems += e.problem }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { problems += AiResponseProblem.FORMAT }
        }
        if (fragment.terms.any { it.id !in answered }) problems += AiResponseProblem.TERMS
        // Multiple terms can identify the same construction. Keep consistent answers once, drop conflicts.
        val conflicting = HashSet<AiCheck>()
        val accepted = rows.filter { it.translation != null || it.pinyin != null }.sortedBy { it.start }
        for ((i, a) in accepted.withIndex()) for (b in accepted.drop(i + 1)) {
            if (b.start >= a.end) break
            val sameTranslation = a.translation == b.translation
            val compatibleReadings = a.pinyin == b.pinyin || sameTranslation && a.translation != null &&
                ((a.pinyin == null) != (b.pinyin == null))
            if (!(a.start == b.start && a.end == b.end && sameTranslation && compatibleReadings)) {
                conflicting += a; conflicting += b
            }
        }
        if (conflicting.isNotEmpty()) {
            problems += AiResponseProblem.CONFLICT
            val places = conflicting.mapTo(HashSet()) { it.start to it.end }
            rows.removeAll { (it.start to it.end) in places && (it.translation != null || it.pinyin != null) }
        }
        if (rows.isEmpty() && fragment.terms.isNotEmpty()) throw AiResponseFailure(problems.firstOrNull() ?: AiResponseProblem.TERMS)
        val kept = rows.mapTo(HashSet()) { it.termStart to it.termEnd }
        val bookTerms = if (fragment.articleKey != null) emptyMap() else rows
            .filter { it.cacheKey in units && it.state == "accepted" && it.translation != null && bookTerm(it.original) }
            .associate { it.original to it.translation!! }
        return AiParsed(rows, problems, fragment.terms.filter { (it.start to it.end) !in kept }, bookTerms)
    }

    /** Exactly one JSON object and nothing after it. */
    internal fun strictObject(content: String): JSONObject = try {
        require(content.length in 2..100_000)
        android.util.JsonReader(java.io.StringReader(content)).use { reader ->
            reader.isLenient = false
            reader.skipValue()
            require(reader.peek() == android.util.JsonToken.END_DOCUMENT)
        }
        val parser = org.json.JSONTokener(content)
        val root = parser.nextValue() as? JSONObject ?: error("JSON object required")
        require(parser.nextClean() == '\u0000')
        root
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (_: Exception) { throw AiResponseFailure(AiResponseProblem.FORMAT) }

    /** One request for several paragraphs ([AiFragment]s of one text, in reading order). */
    fun groupJson(fragments: List<AiFragment>): JSONObject {
        fun near(a: AiFragment?, b: AiFragment) = a != null && a.book == b.book && a.articleKey == b.articleKey &&
            a.resource == b.resource && a.chapter == b.chapter && kotlin.math.abs(a.block - b.block) == 1
        val first = fragments.first()
        return JSONObject().put("language", first.language).put("target_language", "ru").put("regional_variant", first.variant)
            .put("paragraphs", JSONArray().apply { fragments.forEachIndexed { i, f ->
                put(f.json("p$i:", previous = !near(fragments.getOrNull(i - 1), f), next = !near(fragments.getOrNull(i + 1), f)).apply {
                    remove("language"); remove("target_language"); remove("regional_variant")
                    put("paragraph_id", "p$i")
                })
            } })
    }

    /** The answer to [groupJson] split back into one {"results":[…]} per paragraph. */
    fun splitGroup(content: String, count: Int): List<String> {
        val results = try { strictObject(content).getJSONArray("results") }
            catch (e: AiResponseFailure) { throw e }
            catch (_: Exception) { throw AiResponseFailure(AiResponseProblem.FORMAT) }
        val parts = List(count) { JSONArray() }
        val id = Regex("p([0-9]{1,3}):(.+)")
        for (i in 0 until results.length()) {
            val r = results.opt(i) as? JSONObject ?: continue
            val m = id.matchEntire(r.opt("term_id") as? String ?: continue) ?: continue
            parts.getOrNull(m.groupValues[1].toInt())?.put(r.put("term_id", m.groupValues[2]))
        }
        return parts.map { JSONObject().put("results", it).toString() }
    }

    private fun responseRequire(valid: Boolean, problem: AiResponseProblem) {
        if (!valid) throw AiResponseFailure(problem)
    }

    /**
     * One answer row. Only what matters is checked strictly (whose answer it is, the values
     * themselves); bookkeeping the model gets slightly wrong is repaired instead of costing the
     * paid answer: an echo is not compared, a missing flag or confidence is derived, a quote that
     * can't be placed leaves the answer on the word itself, as a proposal.
     */
    private fun parseRow(value: Any?, fragment: AiFragment, model: String, terms: Map<String, AiTerm>,
                         answered: MutableSet<String>, units: MutableMap<String, String> = HashMap()): AiCheck {
        val r = value as? JSONObject ?: throw AiResponseFailure(AiResponseProblem.FORMAT)
        val id = r.opt("term_id") as? String ?: throw AiResponseFailure(AiResponseProblem.TERMS)
        val t = terms[id] ?: throw AiResponseFailure(AiResponseProblem.TERMS)
        responseRequire(answered.add(id), AiResponseProblem.TERMS)
        // An echo of another word of the request means the ids were mixed up.
        val echo = (r.opt("original") as? String)?.trim()
        responseRequire(echo == null || echo == t.original || terms.values.none { it.original == echo && it.id != id },
            AiResponseProblem.SOURCE)
        fun optional(name: String, limit: Int): String? {
            if (!r.has(name) || r.isNull(name)) return null
            val s = r.get(name) as? String ?: throw AiResponseFailure(AiResponseProblem.VALUE)
            responseRequire(s.length <= limit, AiResponseProblem.VALUE)
            val normalized = s.replace(Regex("[\\r\\n\\t]+"), " ").trim()
            responseRequire(normalized.none { it.isISOControl() }, AiResponseProblem.VALUE)
            return normalized.takeIf { it.isNotBlank() }
        }
        val suggested = optional("suggested_translation", 100)
        val explanation = try { optional("explanation", 600) } catch (_: AiResponseFailure) { null }
        val flag = when (val v = r.opt("needs_correction")) {
            is Boolean -> v
            is String -> v.trim().lowercase(java.util.Locale.ROOT).toBooleanStrictOrNull()
            else -> null
        }
        // The dictionary value repeated without a correction asked for is no proposal.
        val translation = suggested?.takeIf { flag == true || it != t.base }
        val confidence = (r.opt("confidence") as? String)?.trim()?.lowercase(java.util.Locale.ROOT)
            ?.takeIf { it in setOf("high", "medium", "low") } ?: "low"
        var start = t.start
        var end = t.end
        var spanLost = false
        if (r.has("span") && !r.isNull("span")) {
            val range = (r.opt("span") as? JSONObject)?.let { sourceRange(it, t, fragment) }
            if (range != null) { start = range.first; end = range.last + 1 } else spanLost = true
        }
        responseRequire(fragment.protected.none { it.first < end && it.last >= start }, AiResponseProblem.PROTECTED)
        val pinyin = when {
            fragment.language == "ja-JP" && t.checkFurigana && start == t.start && end == t.end && !spanLost ->
                optional("suggested_furigana", 100)?.let {
                    val kana = JaText.checkedReading(t.original, it)
                    responseRequire(kana != null || translation != null, AiResponseProblem.VALUE)
                    kana?.takeUnless { it == t.surfaceReading }
                }
            fragment.language != "zh-CN" -> null
            else -> optional("suggested_pinyin", 100)?.let { suggested ->
                // One syllable per character of the whole span (不还 → "bù huán"); the reader splits them by words.
                val text = fragment.text.substring(start, end)
                val parts = AiPinyin.parse(suggested, text)
                val current = if (start == t.start && end == t.end) t.reading
                    else fragment.readings.filterKeys { it in start until end }.toSortedMap().values.joinToString("")
                if (parts == null) null
                else parts.joinToString(" ").takeIf { parts.joinToString("") != current?.replace(" ", "") }
            }
        }
        // A name or a word the reader cut into pieces (丽茹, 板筋): one fixed meaning for the whole book.
        val unit = (r.opt("unit") as? String)?.trim()?.lowercase(java.util.Locale.ROOT)
            ?.takeIf { it in setOf("name", "word") && translation != null && flag == true && !spanLost }
        // «Needs correction» with nothing to correct is a broken answer, worth asking again.
        responseRequire(flag != true || suggested != null || pinyin != null,
            AiResponseProblem.VALUE)
        val proposal = fragment.review[t.id]
        val reviewing = proposal != null
        val source = fragment.text.substring(start, end)
        val state = when {
            // A review may narrow a phrase back to the requested word. Never infer a decision
            // from omitted fields or reuse offsets from a proposal whose quote did not match.
            reviewing && (confidence != "high" || spanLost || r.optJSONObject("span") == null ||
                flag == null) -> "proposed"
            reviewing && flag == false -> if (r.has("suggested_translation") &&
                r.isNull("suggested_translation") && pinyin == null) "checked" else "proposed"
            !reviewing && translation == null && pinyin == null && needsGlossReview(fragment, t, confidence) -> "proposed"
            translation == null && pinyin == null -> "checked"
            translation != null && flag == false -> "proposed"
            spanLost -> "proposed"
            // A term id alone cannot prove which of several identical words the model read.
            !reviewing && translation != null && r.optJSONObject("span") == null &&
                repeatedTarget(fragment, t) -> "proposed"
            translation != null && needsSpanReview(fragment, t, start, source, translation, unit, proposal) -> "proposed"
            confidence == "high" -> "accepted"
            // A whole name the dictionary splits is shown at once; only a guess stays a proposal.
            unit != null && confidence == "medium" -> "accepted"
            else -> "proposed"
        }
        val key = if (reviewing) fragment.reviewKey(t, model) else fragment.key(t, model)
        if (unit != null) units[key] = unit
        return AiCheck(key, fragment.book.takeIf { fragment.articleKey == null }, fragment.chapter, fragment.block,
            fragment.contextHash, t.start, t.end, start, end, source, t.base,
            translation, explanation, if (spanLost) "low" else confidence, state, articleKey = fragment.articleKey, pinyin = pinyin)
    }

    // Whole dictionary phrases already requested as one term are not expansions.
    // Even a plausible idiom stays available for confirmation with its exact source range.
    private val EN_DETERMINER = Regex("""\p{L}\s+(?:a|an|the|my|your|his|her|its|our|their)\s+\p{L}""", RegexOption.IGNORE_CASE)
    private val ES_DETERMINER = Regex("""\p{L}\s+(?:el|la|los|las|al|del|un|una|unos|unas|mis?|tus?|sus?|nuestr[oa]s?|vuestr[oa]s?)\s+\p{L}""", RegexOption.IGNORE_CASE)

    private val NAME = Regex("""(?<!\p{L})\p{Lu}\p{Ll}+""")
    private val NEGATION = Regex("""(?i)(?:^|\s)(?:no|not|never|nunca|jamás|\p{L}+n['’]t)\s+$""")
    private val NEGATIVE_GLOSS = Regex("""(?i)^(?:не|нет|ни|никогда)(?:\s|$)""")
    private val WORDS = Regex("""\p{L}+""")

    /** A routing hint only. Never write the heuristic itself as a translation or change a reading. */
    internal fun needsGlossReview(f: AiFragment, t: AiTerm, confidence: String) = glossRisk(f, t, confidence) != null

    private val LATIN_WORD = Regex("""[a-zA-ZáéíóúüñÁÉÍÓÚÜÑ]{2,}""")
    private val RU_ADJECTIVE = Regex("""[а-яё]+(?:ый|ий|ая|ые|ие|ое)""")
    private val EN_OBJECT = Regex("""^(?:a|an|the|another|my|your|our|his|her|their|this|some|two|several)\s+\p{L}""")
    private val EN_PREPOSITION = Regex("""(?:^|\s)(?:of|about|for|with|at|to|from|by|on|like)$""")
    private val ES_INFINITIVE = Regex("""^\p{L}+(?:ar|er|ir)(?:me|te|se|nos|os|les?|l[ao]s?)?\b""")
    private val ES_TIME = Regex("""^est[ae]\s+(?:mañana|tarde|noche|semana|mes|año)\b""")
    private val ZH_MODIFIER = Regex("""(?:[很更最挺极太较]|非常|特别)[一-鿿]{1,3}$|(?:合适|合適|美丽|漂亮|重要|必要|清楚|简单|不同|相同|奇怪)$""")
    private val ZH_THOUGHT = Regex("""困惑|疑惑|疑问|疑問|谜团|问题|問題|思路|心情|心中|明白|理解|解释|解釋|想通""")

    /** Examine only neighbours of the selected occurrence. Another sentence must not trigger a review. */
    internal fun glossRisk(f: AiFragment, t: AiTerm, confidence: String): String? {
        if (f.language !in setOf("en-US", "es-ES", "zh-CN") || t.base.isBlank()) return null
        if (confidence == "medium" || confidence == "low")
            return "Сопоставь словарное значение с ролью слова в отмеченном месте. Если контекста мало, не угадывай."
        val gloss = t.base.trim().lowercase()
        if (gloss.none { it in 'а'..'я' || it == 'ё' } &&
            LATIN_WORD.findAll(t.base).filter { it.value.first().isLowerCase() }.take(2).count() == 2)
            return "Возможно, осталась иноязычная дефиниция вместо русской подсказки."
        val left = f.text.substring(maxOf(0, t.start - 36), t.start).trimEnd().lowercase()
        val right = f.text.substring(t.end, minOf(f.text.length, t.end + 36)).trimStart().lowercase()
        val word = t.original.lowercase()
        val grammar = "Проверь роль служебного слова именно в отмеченной конструкции."
        return when (f.language) {
            "en-US" -> when {
                word == "i see" && "понима" in gloss && EN_OBJECT.containsMatchIn(right) ->
                    "Проверь, есть ли у глагола прямое дополнение и буквальный смысл."
                word == "that" && gloss == "что" && EN_PREPOSITION.containsMatchIn(left) &&
                    (right.isEmpty() || !right.first().isLetter()) -> grammar
                word == "who" && gloss == "кто?" && left.lastOrNull()?.isLetter() == true -> grammar
                word == "i" && gloss == "ай" && right.firstOrNull()?.isLetter() == true -> grammar
                word == "it" && (gloss == "вода" || gloss == "этот" && EN_PREPOSITION.containsMatchIn(left)) -> grammar
                word in setOf("more", "less", "most", "least") && RU_ADJECTIVE.matches(gloss) &&
                    right.firstOrNull()?.isLetter() == true ->
                    "Проверь, не приписано ли количественному слову значение соседнего прилагательного."
                word in setOf("would", "could", "should", "might", "must") &&
                    WORDS.findAll(gloss).take(3).count() == 3 && gloss.last() in ".?!" ->
                    "Проверь, не попал ли в подсказку словарный пример целиком."
                word in setOf("been", "be", "was", "were", "is", "are") &&
                    gloss in setOf("есть", "быть") && right.substringBefore(' ').endsWith("ing") -> grammar
                else -> null
            }
            "es-ES" -> when {
                word == "a" && gloss in setOf("в", "к", "на") && ES_INFINITIVE.containsMatchIn(right) -> grammar
                word == "de" && gloss == "из" && (right.startsWith("que ") || ES_TIME.containsMatchIn(right) ||
                    ES_INFINITIVE.containsMatchIn(right)) -> grammar
                word == "que" && gloss == "что" && left.endsWith(',') ->
                    "Проверь, вводит ли союз причину, пояснение или придаточное дополнение."
                else -> null
            }
            else -> when {
                word == "的" && gloss.startsWith("притяжательн") && ZH_MODIFIER.containsMatchIn(left) ->
                    "Проверь, выражено ли здесь качество или принадлежность."
                word == "起" && gloss == "вставать" && '来' in right.take(5) -> grammar
                word == "都" && gloss == "все" && right.startsWith("不") && "怎么" in left.takeLast(8) -> grammar
                word == "和" && gloss == "и" && "配合" in right.take(10) -> grammar
                word == "豁然开朗" && ("простор" in gloss || "вид" in gloss) &&
                    ZH_THOUGHT.containsMatchIn(left.substringAfterLast('。').substringAfterLast('，')) ->
                    "Сопоставь буквальное описание пространства с переносным смыслом в контексте мысли."
                else -> null
            }
        }
    }

    private fun repeatedTarget(fragment: AiFragment, term: AiTerm): Boolean {
        val word = term.original
        if (word.isBlank()) return false
        var at = fragment.text.indexOf(word, ignoreCase = true)
        while (at >= 0) {
            if (at != term.start && at in fragment.boundaries && at + word.length in fragment.boundaries)
                return true
            at = fragment.text.indexOf(word, at + 1, ignoreCase = true)
        }
        return false
    }

    private fun needsSpanReview(fragment: AiFragment, term: AiTerm, start: Int, source: String,
                                translation: String, unit: String?, proposal: AiCheck?): Boolean {
        val gloss = translation.substringBefore('(').trim()
        val expanded = start < term.start || source.length > term.end - term.start
        if (!expanded && fragment.strategy != null &&
            TranslationReview.suspectSingleWord(fragment.language, term, translation)) return true
        if (fragment.language == "zh-CN") {
            // When the model re-checks a dictionary entry, a preposition alone cannot
            // replace both the recipient pronoun and the predicate in 给 + pronoun + verb.
            if (expanded && proposal != null && source.length >= 3 && source.first() in "给給向对對替为為" &&
                source[1] in "你我他她它您" && gloss.lowercase() in setOf("для", "к", "за", "по", "от")) return true
            if (expanded && translation.contains("часть имени", ignoreCase = true)) return true
            if (expanded && source.length >= 5 && source.all { it.isHan() } && unit == null &&
                gloss.none { it.isWhitespace() }) return true
            // Unit metadata is not persisted. A second answer cannot bypass the incomplete-name
            // guard by omitting the label or narrowing a three-character name to its last character.
            val priorName = proposal?.takeIf { row ->
                val previous = row.translation.orEmpty().substringBefore('(').trim()
                row.original.length >= 3 && row.original.all { it.isHan() } &&
                    previous.firstOrNull()?.isUpperCase() == true && previous.all { it.isLetter() }
            }
            if (priorName != null && !source.contains(priorName.original)) return true
            if (source.length >= 3 && source.all { it.isHan() } &&
                (unit == "name" || priorName != null || translation.contains("(имя", ignoreCase = true)) &&
                gloss.none { it.isWhitespace() || it == '-' }) return true
            // A clause-sized translation attached to a single character can duplicate its neighbours.
            if (source.length == 1 && WORDS.findAll(gloss).take(4).count() == 4) return true
            if (NEGATIVE_GLOSS.containsMatchIn(gloss) && source.none { it in "不没無无未别非" } &&
                listOfNotNull(fragment.text.getOrNull(start - 1), fragment.text.getOrNull(start + source.length))
                    .any { it in "不没無无未别非" }) return true
            if (!expanded) return false
            if (source.length > 2 && source.endsWith("等人") &&
                gloss.lowercase().trimEnd('.') in setOf("и др", "и другие", "и прочие")) return true
            return source.any { it in "“”「」『』" } && gloss.none { it.isWhitespace() }
        }
        val determiner = when (fragment.language) {
            "en-US" -> EN_DETERMINER
            "es-ES" -> ES_DETERMINER
            else -> return false
        }
        if (NEGATIVE_GLOSS.containsMatchIn(gloss) &&
            NEGATION.containsMatchIn(fragment.text.substring(maxOf(0, start - 32), start))) return true
        if (fragment.language == "en-US" && NEGATIVE_GLOSS.containsMatchIn(gloss) &&
            fragment.text.substring(start + source.length).trimStart().startsWith("not ", ignoreCase = true)) return true
        if (!expanded || gloss.any { it.isWhitespace() }) return false
        return determiner.containsMatchIn(source) || NAME.findAll(source).any {
            start + it.range.first < term.start || start + it.range.last >= term.end
        }
    }

    private val EDGE = Regex("^[\\s\\p{P}\\p{S}]+|[\\s\\p{P}\\p{S}]+$")
    private const val HALF = ",.!?:;()\"'"
    private const val FULL = "，。！？：；（）“‘"

    /**
     * Recover offsets only from an exact whole-token quote containing this entire occurrence.
     * Never round a partial quote to a nearby boundary: that can silently include a different word.
     */
    internal fun sourceRange(span: JSONObject, term: AiTerm, fragment: AiFragment): IntRange? {
        val raw = (span.opt("text") as? String)?.replace(EDGE, "") ?: return null
        if (raw.isBlank() || raw.length > 180) return null
        val variants = linkedSetOf(raw,
            raw.map { c -> HALF.indexOf(c).let { if (it >= 0) FULL[it] else c } }.joinToString(""),
            raw.map { c -> FULL.indexOf(c).let { if (it >= 0) HALF[it] else c } }.joinToString(""))
        // The model sometimes pastes Chinese with spaces between characters. Only look for
        // the compact quote verbatim in the source; repeated matches still require disambiguation.
        if (fragment.language == "zh-CN" && raw.all { it.isHan() || it.isWhitespace() }) {
            variants += raw.filterNot(Char::isWhitespace)
        }
        val candidates = LinkedHashSet<IntRange>()
        for (needle in variants) {
            var from = 0
            while (true) {
                val at = fragment.text.indexOf(needle, from)
                if (at < 0 || at > term.start) break
                from = at + 1 // Include overlapping occurrences; never silently choose one.
                val end = at + needle.length
                if (end < term.end || at !in fragment.boundaries || end !in fragment.boundaries) continue
                if ((at until end).any { i ->
                        fragment.text[i] in ".!?…。！？;；\n\r" && SentenceBoundary.ends(fragment.text, i)
                    }) continue
                candidates += at until end
            }
        }
        if (candidates.size == 1) return candidates.single()
        // Old clients/models can disambiguate repeated identical phrases with exact offsets.
        return candidates.singleOrNull { it.first == span.opt("start") && it.last + 1 == span.opt("end") }
    }

    /**
     * Only automatic, single-term corrections may follow mastery of a matching card.
     * Call after [applicable]. A manually chosen explanation has low confidence, and
     * accepting a guarded proposal does not remove the original reason to protect it.
     */
    internal fun adaptiveCorrection(fragment: AiFragment, row: AiCheck): String? {
        val gloss = row.translation?.takeIf { it.isNotBlank() } ?: return null
        if (fragment.strategy == null || row.state != "accepted" || row.confidence != "high" ||
            row.start != row.termStart || row.end != row.termEnd ||
            fragment.protected.any { it.first < row.end && it.last >= row.start }) return null
        val term = fragment.terms.singleOrNull { it.start == row.start && it.end == row.end } ?: return null
        return gloss.takeUnless { needsSpanReview(fragment, term, row.start, row.original, it, null, null) }
    }

    /** Keep only rows whose context, base value and model still match; manual values always win. */
    fun applicable(fragment: AiFragment, rows: List<AiCheck>, model: String): List<AiCheck> {
        val applicable = rows.filter { row ->
            if (fragment.protected.any { it.first < row.end && it.last >= row.start }) return@filter false
            val term = fragment.terms.firstOrNull { it.start == row.termStart }
            val reading = if (fragment.language == "zh-CN" && term?.reading != null && row.termEnd != term.end) fragment.readings
                .filterKeys { it >= row.termStart && it < row.termEnd }.toSortedMap().values.filter { it.isNotBlank() }.joinToString(" ")
                else term?.reading
            term != null && row.articleKey == fragment.articleKey && row.bookId == fragment.book.takeIf { fragment.articleKey == null } && row.contextHash == fragment.contextHash && row.start in fragment.boundaries && row.end in fragment.boundaries && row.termEnd in term.end..fragment.text.length &&
                term.copy(end = row.termEnd, original = fragment.text.substring(term.start, row.termEnd), reading = reading,
                    surfaceReading = term.surfaceReading.takeIf { term.end == row.termEnd },
                    checkFurigana = term.checkFurigana && term.end == row.termEnd).let {
                    row.cacheKey == fragment.key(it, model) || row.cacheKey == fragment.key(it, model, legacy = true)
                }
        }
        return if (fragment.language == "ja-JP") applicable.sortedByDescending { it.pinyin != null } else applicable
    }

    /** Short, without spaces or punctuation: a name or a word, safe to apply everywhere in the book. */
    fun bookTerm(original: String) = original.length in 2..12 && original.none { it.isWhitespace() || !it.isLetter() }

    // These dictionary compounds name a specific political alignment; the object is part of the word.
    private val fixedChineseGlosses = setOf("亲西方", "亲俄", "亲中")

    /** Characters that are words of their own: never the start of a split name (的, 了, 我, 说 …). */
    private const val ALONE = "的了吗呢吧啊呀哦嘛哈啦是在和就都也不没我你他她它们这那哪谁个有很把被给让对说着过地得还又才再要会能去来到从向跟与及或而且但却之其所为以于"

    /**
     * Starts of single-character words next to another single-character word: where the dictionary
     * failed to find a word, usually a name (丽茹, 林木华) or a dish, slang, a rare word (板筋).
     * Worth a check even when each character is known on its own.
     */
    fun splitPieces(block: ReaderBlock.Text): Set<Int> {
        val tokens = block.tokens
        fun piece(i: Int) = tokens.getOrNull(i)?.let { t ->
            t.kind == TokenKind.HAN && t.end - t.start == 1 && t.text.single().isHan() && t.text.single() !in ALONE
        } == true
        val out = HashSet<Int>()
        for (i in tokens.indices) if (piece(i)) {
            if ((piece(i - 1) && tokens[i - 1].end == tokens[i].start) || (piece(i + 1) && tokens[i + 1].start == tokens[i].end))
                out += tokens[i].start
        }
        return out
    }

    /** Places of the book's known names and words in [block], on whole-word boundaries; longer ones first. */
    fun bookTermSpans(block: ReaderBlock.Text, terms: Map<String, String>): List<Pair<IntRange, String>> {
        if (terms.isEmpty()) return emptyList()
        val starts = block.tokens.filter { it.kind == TokenKind.HAN }.mapTo(HashSet()) { it.start }
        val ends = block.tokens.filter { it.kind == TokenKind.HAN }.mapTo(HashSet()) { it.end }
        val fixed = block.tokens.filter { it.text in fixedChineseGlosses }
        val out = ArrayList<Pair<IntRange, String>>()
        for (original in terms.keys.sortedByDescending { it.length }) {
            var from = 0
            while (true) {
                val at = block.shown.indexOf(original, from)
                if (at < 0) break
                from = at + 1
                val range = at until at + original.length
                if (at in starts && range.last + 1 in ends && fixed.none { it.start <= range.last && it.end > at } &&
                    out.none { it.first.first <= range.last && it.first.last >= at })
                    out += range to original
            }
        }
        return out.sortedBy { it.first.first }
    }

    /** The book's names and words over every place they occur, except where the reader set a meaning. */
    fun overlayBook(glosses: MutableMap<String, String>, block: ReaderBlock.Text, blockIndex: Int,
                    terms: Map<String, String>, indicators: Boolean, units: MutableMap<String, String>? = null,
                    manual: (RToken) -> Boolean) {
        for ((range, original) in bookTermSpans(block, terms)) {
            val tokens = block.tokens.filter { it.kind == TokenKind.HAN && it.start >= range.first && it.end <= range.last + 1 }
            if (tokens.isEmpty() || tokens.any(manual)) continue
            val meaning = terms[original] ?: continue
            tokens.forEachIndexed { i, t -> glosses["@$blockIndex:${t.start}"] =
                if (i == 0) meaning + if (indicators) " ·" else "" else "" }
            if (tokens.size > 1) units?.put("$blockIndex:${tokens.first().start}", original)
        }
    }

    fun overlay(glosses: MutableMap<String, String>, block: ReaderBlock.Text, blockIndex: Int,
                rows: List<AiCheck>, indicators: Boolean, units: MutableMap<String, String>? = null) {
        rows.filter { it.state == "accepted" && it.translation != null }
            .distinctBy { it.start to it.end }.forEach { row ->
                val tokens = block.tokens.filter { it.kind == TokenKind.HAN && it.start >= row.start && it.end <= row.end }
                tokens.forEachIndexed { i, t -> glosses["@$blockIndex:${t.start}"] =
                    if (i == 0) row.translation!! + if (indicators) " ·" else "" else "" }
                if (tokens.size > 1) units?.put("$blockIndex:${tokens.first().start}", row.original)
            }
    }
}

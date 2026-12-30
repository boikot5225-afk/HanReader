package com.hanreader.app.en

import android.content.Context
import com.hanreader.app.BookWord
import com.hanreader.app.epub.BookSource
import com.hanreader.app.epub.EpubBlock
import com.hanreader.app.lang.*
import com.hanreader.app.reader.BookAnalysis
import com.hanreader.app.reader.RToken
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.*

/** First offline English reader module. Context rules are local and intentionally conservative. */
class EnEngine(val dictionary: EnDictionary, override val loadMs: Long = 0, private val rules: ContextRules = ContextRules.EMPTY,
    private val hints: EnHints = EnHints.EMPTY, private val usage: ContextRules = ContextRules.EMPTY) : AlphabeticModule {
    override val info get() = Languages.ENGLISH
    private val posNames = mapOf("noun" to "сущ.", "verb" to "гл.", "adj" to "прил.", "adv" to "нар.",
        "pron" to "мест.", "det" to "опред.", "article" to "артикль", "prep" to "предл.", "conj" to "союз",
        "intj" to "межд.", "num" to "числ.", "phrase" to "выраж.", "proverb" to "пословица",
        "particle" to "частица", "contraction" to "сокр.", "name" to "имя")
    private val cache = object : LinkedHashMap<String, List<LexAnalysis>>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<LexAnalysis>>?) = size > 2_000
    }

    private fun convert(a: EnAnalysis, possessive: Boolean = false, canonical: EnAnalysis? = null): LexAnalysis {
        val e = a.entry
        val entry = LexEntry(canonical?.entry?.word ?: e.word, posNames[e.pos] ?: e.pos, e.russian.sortedBy { if (LOW_PRIORITY.containsMatchIn(it)) 1 else 0 }, e.english, rank = canonical?.entry?.rank ?: e.rank,
            key = (canonical?.entry?.word ?: e.word) + "/" + e.pos,
            pronunciation = (canonical?.entry ?: e).pronunciations.map { it.ipa.trim() }
                .distinctBy { it.removeSurrounding("[", "]").removeSurrounding("/").trim() }
                .take(2).joinToString(" · "),
            source = e.russianSource)
        val description = buildList {
            if (possessive) add("притяжательная форма")
            if (("plural" in a.tags || canonical != null) && e.pos != "verb") add("мн. ч.")
            if ("participle" in a.tags) add(if ("past" in a.tags) "причастие прошедшего времени" else "-ing форма")
            else if ("past" in a.tags) add("Past Simple")
            else if ("third-person" in a.tags) add("3-е лицо ед. ч., настоящее время")
            if ("gerund" in a.tags) add("-ing форма")
            if ("comparative" in a.tags) add("сравнительная степень")
            if ("superlative" in a.tags) add("превосходная степень")
            if ("alternative" in a.tags) add("вариант написания")
        }.distinct().joinToString(" · ")
        return LexAnalysis(a.form, entry, description)
    }

    private fun lexical(word: String): List<LexAnalysis> {
        if (word.equals(RUN_OUT_OF.lemma, ignoreCase = true)) return listOf(LexAnalysis(word, RUN_OUT_OF, ""))
        synchronized(cache) { cache[word] }?.let { return it }
        val raw = dictionary.analyses(word)
        val nounBases = raw.filter { it.entry.pos == "noun" && "plural" in it.tags && EnForms.key(it.entry.word) != EnForms.key(word) }
            .distinctBy { it.entry.word }
        val base = nounBases.singleOrNull()
        // Preserve the plural article's Russian meaning while using its attested singular for study.
        val decoded = raw.map { a -> convert(a, canonical=base?.takeIf { a.entry.pos == "noun" && a.tags.isEmpty() && EnForms.key(a.entry.word)==EnForms.key(word) }) }
            .distinctBy { it.entry.key to it.grammar }
        return synchronized(cache) { cache.getOrPut(word) { decoded } }
    }

    private fun nextWord(tokens: List<RToken>, index: Int, direction: Int): Int? {
        val space = tokens.getOrNull(index + direction) ?: return null
        if (space.kind != TokenKind.SPACE || space.text.any { it == '\n' || it == '\r' }) return null
        return (index + 2 * direction).takeIf { tokens.getOrNull(it)?.kind == TokenKind.HAN }
    }

    private fun baseVerb(word: String) = dictionary.analyses(word).any {
        it.entry.pos == "verb" && EnForms.key(it.entry.word) == EnForms.key(word)
    }

    private fun contraction(word: String, next: String?, afterNext: String?, lookup: EnLookup): LexAnalysis? {
        var expansions = lookup.form.expansions
        if (expansions.isEmpty()) return null
        val nextAnalyses = next?.let { dictionary.analyses(it) }.orEmpty()
        val key = EnForms.key(word)
        val question = key in QUESTION_D
        val advice = key.endsWith("'d") && next.equals("better", true) && afterNext != null &&
            (afterNext.equals("not", true) || baseVerb(afterNext))
        if (question) {
            // The next word may be a subject, even when the dictionary also lists it as a verb.
            expansions = listOf(EnExpansion(listOf(key.dropLast(2), "did"))) + expansions
        } else if (key.endsWith("'d") && next != null) {
            val form = if (EnForms.key(next) in AUX_ADVERBS) afterNext else next
            if (form != null) {
                val participle = EnForms.key(form) in PARTICIPLE_ONLY || EnForms.key(form) in UNCHANGED_PARTICIPLES ||
                    dictionary.analyses(form).any { it.entry.pos == "verb" && "participle" in it.tags && "past" in it.tags }
                // Rare dictionary headwords such as "been" are not ordinary infinitives.
                val base = EnForms.key(form) !in PARTICIPLE_ONLY && baseVerb(form)
                if (advice || participle && !base) expansions = expansions.filter { "had" in it.words }
                else if (base && !participle && !form.equals("better", true)) expansions = expansions.filter { "would" in it.words }
            }
        }
        if (EnForms.key(word).endsWith("'s") && next != null) {
            if (EnForms.key(next) == "been") expansions = expansions.filter { "has" in it.words }
            else if (nextAnalyses.any { "participle" in it.tags && "present" in it.tags })
                expansions = expansions.filter { "is" in it.words }
        }
        if (expansions.isEmpty()) expansions = lookup.form.expansions
        val own = lexical(word).firstOrNull { it.entry.ru.isNotEmpty() }
        val shown = EnForms.key(word).let { if (it.startsWith("i'")) "I" + it.drop(1) else it }
        val ownRussian = own?.entry?.ru.orEmpty().takeIf { expansions==lookup.form.expansions }.orEmpty()
        val explained = if (advice && !question) listOf("лучше бы (had better)")
            else expansions.mapNotNull { explain(it) }
        val entry = LexEntry(shown, "сокр.", ownRussian.ifEmpty { explained.ifEmpty { expansions.map { "Сокращение: ${it.text}" } } },
            expansions.map { it.text }, key = shown + "/contraction", pronunciation = own?.entry?.pronunciation.orEmpty(),
            source = own?.entry?.source ?: "грамматический разбор")
        return LexAnalysis(word, entry, "сокращение: " + expansions.joinToString(" / ") { it.text })
    }

    private fun explain(expansion: EnExpansion): String? {
        val words=expansion.words
        val first=words.firstOrNull() ?: return null
        val keys=words.map(EnForms::key)
        val pronouns=mapOf("i" to "я","you" to "ты / вы","he" to "он","she" to "она","it" to "это / оно",
            "we" to "мы","they" to "они","who" to "кто","what" to "что","where" to "где","when" to "когда",
            "why" to "почему","how" to "как","that" to "это","there" to "там","here" to "здесь","this" to "это")
        if(keys.size==2 && keys.last()=="not") return when(keys.first()) {
            "did" -> "не (${expansion.text} — отрицание в прошедшем времени)"
            "do","does" -> "не (${expansion.text} — отрицание в настоящем времени)"
            "can","could" -> "не мочь; не иметь возможности (${expansion.text})"
            "will","shall" -> "не (${expansion.text} — отрицание будущего или отказ)"
            else -> "не (${expansion.text} — отрицательная форма)"
        }
        val subject=pronouns[keys.first()] ?: lexical(first).firstOrNull { it.entry.pos=="сущ." }?.entry?.ru?.firstOrNull()?.substringBefore(',')?.substringBefore(';') ?: return null
        return when(keys.getOrNull(1)) {
            "am","is","are" -> "$subject (${expansion.text}; форма глагола «быть»)"
            "have","has","had" -> "$subject (${expansion.text}; вспомогательный глагол перфекта)"
            "did" -> "$subject (${expansion.text}; вопрос в прошедшем времени)"
            "would" -> "$subject бы (${expansion.text}; также будущее в прошедшем)"
            "will" -> "$subject (${expansion.text}; будущее время)"
            else -> null
        }
    }

    /** The readings of a word, the likeliest here first; [Ranked.before] is the one chosen up to 0.53.1. */
    private class Ranked(val now: List<LexAnalysis>, val before: LexAnalysis? = now.firstOrNull())

    private fun choices(word: String, before: String? = null, after: String? = null, before2: String? = null, after2: String? = null): List<LexAnalysis> =
        ranked(word, before, after, before2, after2).now

    private fun ranked(word: String, before: String?, after: String?, before2: String?, after2: String?): Ranked {
        val ordinary = lexical(word)
        val lookup = if (word.any { it in "'’‘" }) dictionary.lookup(word) else null
        val possessive = lookup?.possessiveAnalyses.orEmpty().map { convert(it, true) }
        val contracted = lookup?.let { contraction(word, after, after2, it) }
        if (lookup == null && ordinary.size <= 1) return Ranked(ordinary)
        val next = after?.let { lexical(it) }.orEmpty()
        if (lookup?.form?.possessive == null && contracted != null) return Ranked(listOf(contracted) + ordinary)
        if (possessive.isNotEmpty()) {
            val nounPhraseAfter = after2?.let { EnForms.key(it) !in (OBJECTS+SUBJECTS+NOUN_MARKERS) && lexical(it).any { x -> x.entry.pos == "сущ." } } == true &&
                next.any { it.entry.pos == "прил." } &&
                (next.none { it.entry.pos == "сущ." } || dictionary.contains("$after $after2"))
            // A homograph of an irregular participle (gun → gin) is usually
            // the possessed noun if the following verb starts the predicate.
            val directNoun = next.firstOrNull()?.entry?.pos == "сущ." &&
                next.none { "-ing" in it.grammar } &&
                (after2 == null || lexical(after2).any { it.entry.isVerb })
            val contractionFirst = !directNoun && !nounPhraseAfter && (next.any { "причастие" in it.grammar || "-ing" in it.grammar } ||
                (next.any { it.entry.pos == "прил." } && next.none { it.entry.pos == "сущ." }))
            return Ranked(if (contractionFirst && contracted != null) listOf(contracted) + possessive + ordinary
            else possessive + listOfNotNull(contracted) + ordinary)
        }
        if (ordinary.isEmpty()) return Ranked(listOfNotNull(contracted))
        val key = EnForms.key(word)
        val previous = before?.let(EnForms::key)
        val following = after?.let(EnForms::key)
        val preferredLemma = PAST_FIRST[key]
        val previousChoices = before?.let(::lexical).orEmpty()
        val pastCandidate = ordinary.any { it.entry.isVerb && ("Past Simple" in it.grammar || "причастие прошедшего" in it.grammar) }
        val infinitive = previous in setOf("can","could","may","might","will","would","shall","should","must","to")
        val title = key in setOf("private","general","major","captain","colonel","lieutenant","corporal") &&
            word.firstOrNull()?.isUpperCase()==true && after?.firstOrNull()?.isUpperCase()==true
        val secondBefore = before2?.let(EnForms::key)
        // Generic verb cues ("... him", "... the") also fit prepositions and
        // conjunctions. Prefer the attested grammatical reading in these frames,
        // retaining all alternatives for the dictionary panel.
        val preferredKey = when (key) {
            "a", "an" -> if (after != null && (word.first().isLowerCase() || before == null))
                "$key/article" else null
            "at" -> "at/prep"
            // A following determiner also fits verb objects. Do not invent a multiword verb for "by the river".
            "by" -> if (following in NOUN_MARKERS || following in OBJECTS) "by/prep" else null
            "of" -> "of/prep"
            "on" -> if (following == null && previous !in BE_FORMS) "on/adv" else "on/prep"
            "to" -> if (following !in NOUN_MARKERS && following !in OBJECTS && after?.firstOrNull()?.isLowerCase() == true &&
                next.any { it.entry.isVerb && it.grammar.isEmpty() && EnForms.key(it.entry.lemma) == following })
                "to/particle" else "to/prep"
            "is", "was", "were", "are", "am" -> "be/verb"
            // The form index also lists "come" as a participle of a slang homograph.
            // The ordinary verb is itself unchanged in the perfect ("has come").
            "come" -> "come/verb"
            "me" -> "me/pron"
            "with" -> "with/prep"
            "and" -> "and/conj"
            "the" -> if ((following in COMPARATIVES || next.any { "сравнительная степень" in it.grammar }) &&
                (after2 == null || EnForms.key(after2) in SUBJECTS ||
                    following in COMPARATIVES && (previous == null || previous in OBJECTS))) "the/adv" else "the/article"
            "for" -> if (following in SUBJECTS && after2 != null &&
                (EnForms.key(after2) in MODALS || lexical(after2).any { it.entry.isVerb }))
                "for/conj" else "for/prep"
            "just" -> when {
                previous in NOUN_MARKERS && next.any { it.entry.pos == "сущ." } -> "just/adj"
                previous in BE_FORMS && following == null -> "just/adj"
                else -> "just/adv"
            }
            "minutes" -> if (following in NOUN_MARKERS &&
                (previous in THIRD_PERSON || previousChoices.firstOrNull()?.entry?.pos == "сущ." && previous !in TIME_QUANTIFIERS))
                "minute/verb" else "minute/noun"
            "minute" -> when {
                previous == "to" && following in NOUN_MARKERS -> "minute/verb"
                following in PRECISION_NOUNS -> "minute/adj"
                previous in TIME_QUANTIFIERS || following in TIME_FOLLOWERS || following == null -> "minute/noun"
                else -> null
            }
            "might" -> if (following in FINITE_AUX) "might/noun" else null
            "can" -> when {
                following == "of" -> "can/noun"
                next.any { it.entry.isVerb && it.grammar.isEmpty() && EnForms.key(it.entry.lemma) == following } &&
                    following !in FINITE_AUX && following !in MODALS -> "can/verb"
                previous in CAN_NOUN_MARKERS -> "can/noun"
                else -> "can/verb"
            }
            else -> null
        }
        fun score(a: LexAnalysis): Int {
            var value = if (a.entry.ru.isEmpty()) 5 else 0
            if (a.entry.isName) value += 3
            if (secondBefore in BE_FORMS && before?.firstOrNull()?.isUpperCase() == true &&
                a.entry.isVerb && "-ing" in a.grammar) value -= 20
            if (a.entry.isVerb && a.entry.rank==0) value+=2
            if (key in MODALS && a.entry.isVerb && EnForms.key(a.entry.lemma)==key && (previous in SUBJECTS || following !in (FINITE_AUX+MODALS) && next.any { it.entry.isVerb && EnForms.key(it.entry.lemma)==following && it.grammar.isEmpty() })) value-=12
            if (pastCandidate && key !in MODALS && a.entry.isVerb && ("Past Simple" in a.grammar || "причастие прошедшего" in a.grammar)) value-=5
            if (a.entry.isVerb && infinitive) value-=24
            if (a.entry.isVerb && following in (OBJECTS + setOf("myself","yourself","himself","herself","itself","ourselves","yourselves","themselves"))) value-=26
            if (a.entry.isVerb && previousChoices.firstOrNull()?.let { it.entry.pos=="сущ." && "мн. ч." in it.grammar }==true) value-=12
            if (a.entry.pos=="сущ." && next.firstOrNull()?.entry?.pos!="сущ." && secondBefore in NOUN_MARKERS && previousChoices.any { it.entry.pos=="прил." }) value-=16
            if (a.entry.pos=="мест." && (previous in BE_FORMS || secondBefore in BE_FORMS && previous in SUBJECTS)) value-=24
            if (a.entry.pos=="нар." && previous in OBJECTS && before2?.let { lexical(it).any { x->x.entry.isVerb } }==true) value-=25
            if (title && a.entry.pos=="сущ.") value-=24
            if (preferredLemma != null && EnForms.key(a.entry.lemma) == preferredLemma && a.entry.isVerb) value -= 3
            if (previous in NOUN_MARKERS) {
                if (next.any { it.entry.pos == "сущ." } && a.entry.pos == "прил.") value -= 15
                else if (a.entry.pos == "сущ.") value -= 12
            } else if (previous in SUBJECTS || following in NOUN_MARKERS) {
                if (a.entry.isVerb && a.grammar.contains("Past Simple") && EnForms.key(a.entry.lemma) != key) value -= 12
                else if (a.entry.isVerb) value -= 8
            }
            if (previous in setOf("have", "has", "had") && a.grammar.contains("причастие")) value -= 20
            if (previous in setOf("am", "is", "are", "was", "were", "be", "been") &&
                (a.grammar.contains("-ing") || a.grammar.contains("причастие"))) value -= 20
            if (key == "left" && next.any { it.entry.pos == "сущ." } && a.entry.pos == "прил.") value -= 20
            return value
        }
        // Frames added after 0.53.1, kept out of the score that stored answers go by.
        fun later(a: LexAnalysis): Int {
            var bonus = 0
            // What music do you like?
            if (key == "like" && a.entry.isVerb && previous in SUBJECTS && secondBefore !in BE_FORMS) bonus += 30
            // They want to found a company: the infinitive, not the past of find.
            if (previous == "to" && a.entry.isVerb && a.grammar.isEmpty() && EnForms.key(a.entry.lemma) == key) bonus += 10
            // Lead is a metal, the past is gone.
            val usual = hints.usual(key)
            if (a.entry.pos == "сущ." && (following in FINITE_AUX || following in MODALS) && (previous in NOUN_MARKERS ||
                previous == null && usual != null && usual.substringAfter('/') in setOf("verb", "adj", "noun") && key !in MODALS + FINITE_AUX)) bonus += 12
            // A light in the window, the café light was on.
            if (a.entry.pos == "сущ." && key !in SUBJECTS && key !in NOUN_MARKERS && (previous in NOUN_MARKERS && following in AFTER_NOUN ||
                following in FINITE_AUX && previousChoices.firstOrNull()?.entry?.pos == "сущ.")) bonus += 12
            // The two platforms.
            if (a.entry.pos == "числ." && key in NUMBER_WORDS && previous in NOUN_MARKERS && next.any { it.entry.pos == "сущ." }) bonus += 20
            // Down the steps, past the house: the direction, not «to down».
            if (a.entry.pos == "предл." && key in DIRECTIONS && following in NOUN_MARKERS && previous !in SUBJECTS && previous != "to" && previous !in MODALS) bonus += 20
            if (usual == null && key.endsWith("ing") && previous !in NOUN_MARKERS && ordinary.any { it.entry.isVerb && "-ing" in it.grammar }) {
                // sat looking, kept talking: the verb rather than its verbal noun; «taking» as a verb of its own is «принимаемый».
                if (a.entry.pos == "сущ.") bonus -= 3
                if (a.entry.isVerb && "-ing" !in a.grammar) bonus -= 6
            }
            return bonus
        }
        val scores = ordinary.associateWith(::score)
        val tie = { it: LexAnalysis -> if (it.entry.isVerb && it.grammar.isNotEmpty()) it.entry.rank.takeIf { r -> r > 0 } ?: Int.MAX_VALUE else 0 }
        val old = ordinary.sortedWith(compareBy<LexAnalysis> { it.entry.key != preferredKey }.thenBy { scores.getValue(it) }.thenBy(tie))
        val usual = hints.usual(key)
        val strong = hints.strong(key)
        fun rare(a: LexAnalysis) = hints.rare(a.entry.key) || fragment(key, a) ||
            strong && a.entry.key != usual && EnForms.key(a.entry.lemma) != key &&
            // It confused him: the verb after all.
            !(usual!!.endsWith("/adj") && a.entry.isVerb && (following in OBJECTS || following in NOUN_MARKERS))
        // The usual reading decides between readings the neighbours leave equal: will is a verb, do is not «вечеринка».
        return Ranked(ordinary.sortedWith(compareBy<LexAnalysis> { rare(it) }.thenBy { it.entry.key != preferredKey }
            .thenBy { scores.getValue(it) - (if (it.entry.key == usual) USUAL_BONUS else 0) -
                (if (it.entry.ru.isEmpty() && hints.of(it.entry.key) != null) 5 else 0) - later(it) }
            .thenBy(tie)), old.firstOrNull())
    }

    /** The form index holds the bare ending of doubled consonants: red as the past of bar, bed of grab. */
    private fun fragment(word: String, a: LexAnalysis): Boolean = a.entry.isVerb && a.grammar.isNotEmpty() &&
        (word.length == 3 && word.endsWith("ed") || word.length == 4 && word.endsWith("ing")) &&
        EnForms.key(a.entry.lemma).let { it.length > 2 && it.endsWith(word[0]) && it[0] != word[0] }

    fun tokenize(text: String): List<RToken> {
        val result = ArrayList<RToken>()
        var i = 0
        while (i < text.length) {
            val start = i
            val c = text[i]
            val kind = when {
                info.isWordChar(c) || (c in "'’" && listOf("em", "cause").any { tail ->
                    text.regionMatches(i + 1, tail, 0, tail.length, ignoreCase = true) &&
                        (i + tail.length + 1 >= text.length || !text[i + tail.length + 1].isLetter()) }) -> {
                    i++
                    while (i < text.length && (info.isWordChar(text[i]) || Character.getType(text[i]) == Character.NON_SPACING_MARK.toInt() ||
                                (text[i] in "'’-" && i + 1 < text.length && info.isWordChar(text[i + 1])))) i++
                    // A terminal apostrophe after plural s belongs to the possessive, unless it closes a quotation.
                    if (i < text.length && text[i] in "'’" && text[i - 1].lowercaseChar() == 's' &&
                        (start == 0 || text[start - 1] !in "'‘’")) i++
                    TokenKind.HAN
                }
                c.isWhitespace() -> { while (i < text.length && text[i].isWhitespace()) i++; TokenKind.SPACE }
                c.isDigit() -> { while (i < text.length && text[i].isLetterOrDigit()) i++; TokenKind.OTHER }
                else -> { i++; TokenKind.PUNCT }
            }
            result += RToken(text.substring(start, i), "", kind, start, i, kind == TokenKind.HAN)
        }
        return result
    }

    override fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText = { text ->
        val tokens = tokenize(text)
        val out = tokens.mapIndexed { i, token ->
            if (token.kind != TokenKind.HAN) token else {
                val ranked = ranked(token.text, nextWord(tokens, i, -1)?.let { tokens[it].text },
                    nextWord(tokens, i, 1)?.let { tokens[it].text },
                    nextWord(tokens,i,-1)?.let { nextWord(tokens,it,-1) }?.let { tokens[it].text },
                    nextWord(tokens,i,1)?.let { nextWord(tokens,it,1) }?.let { tokens[it].text })
                val name = nameHere(tokens, i)
                val chosen = name ?: ranked.now.firstOrNull()
                // A later lookup by key alone loses the following verb that distinguished had from would.
                val resolved = chosen?.entry?.takeIf { it.key.endsWith("'d/contraction") && it.en.size == 1 }
                token.copy(pinyin = chosen?.entry?.key.orEmpty(), defined = chosen != null,
                    contextMeaning = resolved?.let(::short),
                    readBefore = ranked.before?.entry?.key?.takeIf { it != chosen?.entry?.key })
            }
        }.toMutableList()
        // One hint per adjacent expression; never join across punctuation or a paragraph break.
        var i = 0
        while (i < out.size) {
            val separated = separatedStarting(out, i)
            val range = separated?.first ?: phraseStarting(out, text, i)
            if (range != null) {
                val key = separated?.second ?: phraseKey(out, text, range.first, range.last)!!
                val lemma = separated?.second ?: choices(key).firstOrNull()?.entry?.lemma ?: key
                val meaning = when (key) {
                    "spread out" -> if (separated != null) SPREAD_VERB.ru.first() else null
                    RUN_OUT_OF.lemma -> RUN_OUT_OF.ru.first()
                    "pick up the phone" -> "брать трубку"
                    else -> null
                }
                out[i] = out[i].copy(pinyin = key, contextMeaning = meaning, defined = true, phraseLemma = lemma)
                // The object remains an ordinary, independently tappable word.
                for (j in i + 1..range.last) if (out[j].kind == TokenKind.HAN && (separated == null || j == range.last))
                    out[j] = out[j].copy(pinyin = IN_PHRASE, contextMeaning = null, phraseLemma = lemma)
                i = range.last + 1
            } else i++
        }
        applySenses(out,text)
        for ((index, token) in out.withIndex()) {
            if (token.contextMeaning != null || token.phraseLemma != null) continue
            val meaning = when (token.pinyin) {
                "I've/contraction", "you've/contraction", "we've/contraction", "they've/contraction" -> {
                    val next = nextWord(out, index, 1)
                    val verb = if (next != null && EnForms.key(out[next].text) in setOf("already", "just", "never", "not"))
                        nextWord(out, next, 1) else next
                    if (verb != null && out[verb].text.equals("got", true)) {
                        val to = nextWord(out, verb, 1)
                        val action = to?.let { nextWord(out, it, 1) }
                        if (to != null && out[to].text.equals("to", true) && action != null && baseVerb(out[action].text))
                            "нужно (have got to)" else null
                    } else if (verb != null && dictionary.analyses(out[verb].text).any {
                        it.entry.pos == "verb" && "participle" in it.tags && "past" in it.tags
                    }) "вспомогательный глагол перфекта" else null
                }
                "minute/noun" -> if (token.text.equals("minutes", ignoreCase = true)) {
                    val previous = nextWord(out, index, -1)?.let { EnForms.key(out[it].text) }
                    val following = nextWord(out, index, 1)?.let { EnForms.key(out[it].text) }
                    val beforePrevious = nextWord(out, index, -1)?.let { nextWord(out, it, -1) }?.let { EnForms.key(out[it].text) }
                    if (previous in MINUTE_RECORDS || previous == "the" &&
                        (beforePrevious in MINUTE_RECORDS || following == "of")) "протокол" else "минуты"
                } else null
                "just/adv" -> {
                    val next = nextWord(out, index, 1)?.let { out[it] }
                    when {
                        next != null && (next.pinyin.endsWith("/verb") || next.phraseLemma != null) && lexical(next.text).any {
                            "Past Simple" in it.grammar || "причастие прошедшего" in it.grammar
                        } -> "только что"
                        next?.text?.lowercase() in NUMBER_WORDS -> "всего"
                        else -> "просто"
                    }
                }
                else -> null
            }
            if (meaning != null) out[index] = token.copy(contextMeaning = meaning)
        }
        applyEnglishContext(out, text)
        applyNarrativeContext(out, text)
        applySenses(out, text, usage, later = true)
        applyUsage(out)
        PreparedText(text, text, out)
    }

    override fun cardAnalyses(tokens: List<RToken>, text: String, a: Int, b: Int): List<LexAnalysis> {
        val word = text.substring(tokens[a].start, tokens[b].end)
        val separated = if (a == b) separatedAt(tokens, a) else null
        val head = separated?.first?.first ?: a
        val reading = tokens[head].pinyin
        val phrase = if (a!=b) phraseKey(tokens,text,a,b) else null
        val all = if (a!=b) choices(phrase ?: word)
            else if (separated != null) choices(separated.second) + choices(word)
            else if (' ' in reading && reading!=IN_PHRASE) choices(reading) + choices(word)
            else choices(word, nextWord(tokens,a,-1)?.let { tokens[it].text },nextWord(tokens,a,1)?.let { tokens[it].text },
                nextWord(tokens,a,-1)?.let { nextWord(tokens,it,-1) }?.let { tokens[it].text },
                nextWord(tokens,a,1)?.let { nextWord(tokens,it,1) }?.let { tokens[it].text }).sortedBy { if(it.entry.key==reading) 0 else 1 }
        // The dictionary only supplies an adjective for contiguous "spread out".
        if (separated?.second == "spread out" || phrase == "spread out" && separatedStarting(tokens, a)?.first == a..b)
            return listOf(LexAnalysis(word, SPREAD_VERB, "")) + all
        val annotated = contextualRange(tokens, a)
        if (annotated != null && (a == b || annotated == a..b)) {
            val lemma = tokens[annotated.first].phraseLemma!!
            val meaning = tokens[annotated.first].contextMeaning!!
            val form = text.substring(tokens[annotated.first].start, tokens[annotated.last].end)
            // Retain other dictionary senses when the hint only disambiguates this occurrence.
            val article = choices(lemma).firstOrNull { it.entry.lemma == lemma }?.entry
            if (article != null) {
                val resolved = article.copy(contextMeaning = meaning,
                    source = (article.source ?: "Словарь") + "; локальный выбор по контексту")
                return listOf(LexAnalysis(form, resolved, "")) + all.filterNot { it.entry.key == article.key }
            }
            val entry = LexEntry(lemma, "выраж.", listOf(meaning), emptyList(),
                contextMeaning = meaning, source = "Локальный выбор по контексту")
            return listOf(LexAnalysis(form, entry, "")) +
                all.filterNot { it.entry.lemma == lemma }
        }
        val selected = tokens[head].contextMeaning.takeIf { a==b || phrase==reading }
        return all.mapIndexed { i,analysis -> if(i!=0 || selected==null || analysis.entry.pos=="сокр.") analysis
            else analysis.copy(entry=analysis.entry.copy(contextMeaning=selected,source=(analysis.entry.source ?: "Словарь") + "; локальный выбор по контексту")) }
    }

    override fun senses(entry: LexEntry): List<String> = entry.contextMeaning?.let { listOf(it) + entry.ru.filterNot { x -> x==it } }
        ?: hintOf(entry)?.let { hint -> listOf(hint) + entry.ru.filterNot { it == hint } } ?: entry.ru

    /** Choose an occurrence sense after morphology and expressions; lexical caches stay context-free. */
    private fun applySenses(tokens: MutableList<RToken>, text: String, rules: ContextRules = this.rules, later: Boolean = false) {
        val words=tokens.indices.filter { tokens[it].kind==TokenKind.HAN }
        var start=0
        while(start<words.size) {
            var end=start
            while(end+1<words.size && (words[end]+1 until words[end+1]).none { j ->
                tokens[j].text.any { it=='\n' || it=='\r' } ||
                    tokens[j].kind==TokenKind.PUNCT && tokens[j].text.indices.any { k ->
                        tokens[j].text[k] in ".!?…;" && SentenceBoundary.ends(text,tokens[j].start+k) }
            }) end++
            val indices=words.subList(start,end+1)
            val candidates=HashMap<Int,List<LexAnalysis>>()
            fun analyses(k:Int)=candidates.getOrPut(k) {
                val t=tokens[indices[k]]
                if (' ' in t.pinyin && t.pinyin!=IN_PHRASE) lexical(t.pinyin) else lexical(t.text)
            }
            val sentence=ContextRules.Sentence(indices.map { EnForms.key(tokens[it].text) },
                { k -> analyses(k).flatMap { listOf(it.entry.key,it.entry.lemma) }.toSet() },
                { k -> analyses(k).firstOrNull { it.entry.key==tokens[indices[k]].pinyin }?.entry?.isVerb==true },
                { a,b -> (minOf(indices[a],indices[b])+1 until maxOf(indices[a],indices[b])).all { tokens[it].kind==TokenKind.SPACE } })
            val contextLemmas = indices.map {
                val t = tokens[it]
                t.pinyin.takeUnless { key -> key == IN_PHRASE }?.substringBefore('/')?.substringBefore(' ')
                    ?.takeIf(String::isNotEmpty) ?: EnForms.key(t.text)
            }
            for(k in indices.indices) {
                val t=tokens[indices[k]]
                if(t.pinyin==IN_PHRASE || later && t.pinyin.endsWith("/name") || later && t.contextMeaning!=null && !(t.pinyin=="mean/verb" && t.phraseLemma==null)) continue
                val options=analyses(k)
                val keys=options.flatMap { listOf(it.entry.key,it.entry.lemma) }.toSet()
                val selected = if (rules.covers(keys)) rules.resolve(keys,sentence,k) else null
                if (selected != null) {
                    val candidate=options.firstOrNull { it.entry.key==selected.lemma || it.entry.lemma==selected.lemma } ?: continue
                    val key=if(' ' in t.pinyin && candidate.entry.lemma==t.pinyin) t.pinyin else candidate.entry.key
                    tokens[indices[k]]=if (later) t.withUsage(selected.meaning, key) else t.copy(pinyin=key,contextMeaning=selected.meaning)
                } else if (!later && ' ' !in t.pinyin && t.pinyin.endsWith("/noun")) {
                    val raw = dictionary.analyses(t.text).filter { it.entry.word + "/noun" == t.pinyin && it.entry.pos == "noun" }
                    val previous = tokens.getOrNull(indices[k]-2)
                    val number = previous?.let { p -> p.text.all(Char::isDigit) || EnForms.key(p.text) in NUMBER_WORDS } == true &&
                        tokens.getOrNull(indices[k]-1)?.let { it.kind == TokenKind.SPACE && '\n' !in it.text && '\r' !in it.text } == true
                    val meaning = EnSenseEvidence.select(raw.flatMap { it.entry.translations }, EnForms.key(t.text), sentence.words,
                        contextLemmas, k, number)
                    if (meaning != null) tokens[indices[k]] = t.copy(contextMeaning=meaning)
                }
            }
            start=end+1
        }
    }

    /** A meaning chosen by the rules added after 0.53.1; what stood here before stays known for stored answers. */
    private fun RToken.withUsage(meaning: String, key: String = pinyin) = copy(pinyin = key, contextMeaning = meaning,
        glossBefore = glossBefore ?: contextMeaning.orEmpty(), readBefore = readBefore ?: pinyin.takeIf { it != key })

    /**
     * A capitalised word inside a sentence that is also a first name (gave Will a rose, Mark, May). At the start
     * of a sentence only names that are not ordinary words (Tom, John) or a name before its verb (Rose gave) count.
     */
    private fun nameHere(tokens: List<RToken>, i: Int): LexAnalysis? {
        val text = tokens[i].text
        if (text.length < 2 || !text[0].isUpperCase() || text[1].isUpperCase()) return null
        val possessive = EnForms.key(text).endsWith("'s")
        val base = if (possessive) text.dropLast(2) else text
        val word = EnForms.key(base)
        val sure = word in SURE_NAMES
        if (!sure && word !in WORD_NAMES) return null
        val next = nextWord(tokens, i, 1)?.let { tokens[it].text }
        if (!sure) {
            var j = i - 1
            while (j >= 0 && tokens[j].kind == TokenKind.SPACE) j--
            val inside = j >= 0 && (tokens[j].kind == TokenKind.HAN || tokens[j].text == ",")
            // In a heading every word has a capital.
            val heading = inside && tokens[j].kind == TokenKind.HAN && tokens[j].text[0].isUpperCase() && EnForms.key(tokens[j].text) !in TITLES
            val verb = next?.let { n -> n[0].isLowerCase() && (EnForms.key(n) in FINITE_AUX + setOf("will", "would") ||
                dictionary.analyses(n).any { it.entry.pos == "verb" && "past" in it.tags && "participle" !in it.tags }) } == true
            if (!(if (inside) !heading else verb || possessive && next != null)) return null
        }
        val entry = dictionary.analyses(base).filter { it.entry.word == base && (it.entry.pos == "name" || EnDictionary.exclusivelyName(it.entry)) }
            .minByOrNull { if (it.entry.pos != "name") 2 else if (it.entry.russian.isEmpty()) 1 else 0 } ?: return null
        return convert(entry, possessive)
    }

    /** Titles, «used to», «Well, …», «He lied»: frames a one-word rule cannot describe. */
    private fun applyUsage(tokens: MutableList<RToken>) {
        fun at(i: Int, offset: Int): String? {
            var j = i
            repeat(kotlin.math.abs(offset)) { j = nextWord(tokens, j, if (offset < 0) -1 else 1) ?: return null }
            return EnForms.key(tokens[j].text)
        }
        for (i in tokens.indices) {
            val t = tokens[i]
            if (t.kind != TokenKind.HAN || t.phraseLemma != null) continue
            val word = EnForms.key(t.text)
            when (word) {
                "mr", "mrs", "ms", "dr" -> if (t.text[0].isUpperCase()) tokens[i] = t.withUsage(TITLE_MEANINGS.getValue(word))
                "miss" -> if (t.text[0].isUpperCase() && nextWord(tokens, i, 1)?.let { tokens[it].text[0].isUpperCase() } == true)
                    tokens[i] = t.withUsage("мисс", "miss/noun")
                "well" -> if (tokens.getOrNull(i + 1)?.text == ",") {
                    var j = i - 1
                    while (j >= 0 && tokens[j].kind == TokenKind.SPACE) j--
                    if (j < 0 || tokens[j].kind == TokenKind.PUNCT) tokens[i] = t.withUsage("ну, что ж", "well/intj")
                }
                "lied" -> tokens[i] = t.withUsage("лгать, солгать")
                "used" -> {
                    if (at(i, 1) != "to") continue
                    val previous = at(i, -1)
                    val then = at(i, 2)
                    val accustomed = previous in BE_FORMS || previous in setOf("get", "gets", "got", "getting", "become", "became", "i'm", "he's", "she's", "we're", "they're", "you're", "not", "quite")
                    val subject = previous == null || previous in SUBJECTS || previous in setOf("there", "that", "never", "always", "also", "people", "which") ||
                        at(i, -2) in NOUN_MARKERS && at(i, -3) == null
                    val meaning = if (accustomed) "привыкший к" else if (subject && then != null && baseVerb(then)) "раньше, бывало" else continue
                    val to = nextWord(tokens, i, 1)!!
                    if (tokens[to].phraseLemma != null || t.contextMeaning != null) continue
                    tokens[i] = t.copy(pinyin = "used to", phraseLemma = "used to", contextMeaning = meaning, defined = true)
                    tokens[to] = tokens[to].copy(pinyin = IN_PHRASE, phraseLemma = "used to", contextMeaning = null)
                }
            }
        }
    }

    // A locally recognised contiguous expression may have no standalone dictionary article.
    private fun contextualRange(tokens: List<RToken>, index: Int): IntRange? {
        val lemma = tokens.getOrNull(index)?.phraseLemma ?: return null
        var start = index
        while (tokens[start].pinyin == IN_PHRASE) {
            start = nextWord(tokens, start, -1) ?: return null
            if (tokens[start].phraseLemma != lemma) return null
        }
        if (tokens[start].contextMeaning == null) return null
        var end = start
        while (true) {
            val j = nextWord(tokens, end, 1) ?: break
            if (tokens[j].phraseLemma != lemma || tokens[j].pinyin != IN_PHRASE) break
            end = j
        }
        return (start..end).takeIf { end > start }
    }

    override fun phraseKey(tokens: List<RToken>, text: String, a: Int, b: Int): String? {
        if (a >= b || tokens[a].kind != TokenKind.HAN || tokens[b].kind != TokenKind.HAN) return null
        if (tokens[a].contextMeaning != null && contextualRange(tokens, a) == a..b) return tokens[a].phraseLemma
        val selected = tokens.subList(a, b + 1)
        if (selected.any { it.kind !in setOf(TokenKind.HAN, TokenKind.SPACE) || '\n' in it.text || '\r' in it.text }) return null
        separatedStarting(tokens,a)?.takeIf { it.first.last == b }?.let { return it.second }
        // The dictionary only has "run out". Include "of" for an exhausted supply,
        // never for a path of motion ("ran out of the building").
        if (b == a + 4 && tokens[b].text.equals("of", true) && tokens[a + 2].text.equals("out", true) &&
            EnForms.key(tokens[a].text) in RUN_FORMS) {
            val objectIndex = nextWord(tokens, b, 1)
            if (objectIndex != null && EnForms.key(tokens[objectIndex].text) in SUPPLIES) return RUN_OUT_OF.lemma
        }
        val surface = selected.filter { it.kind == TokenKind.HAN }.joinToString(" ") { it.text }
        val exact = if (dictionary.contains(surface)) lexical(surface).firstOrNull { usefulPhrase(it.entry.lemma) } else null
        fun valid(key: String): Boolean {
            if (hints.apart(EnForms.key(key))) return false
            // «I see» alone is «понимаю»; I see the house is not.
            if (EnForms.key(key) == "i see" && nextWord(tokens, b, 1)?.let { EnForms.key(tokens[it].text) } in (NOUN_MARKERS + OBJECTS)) return false
            // She is coming to meet me: an infinitive follows, not «come to».
            if (key == "come to" && hints !== EnHints.EMPTY && nextWord(tokens, b, 1)?.let { baseVerb(tokens[it].text) && EnForms.key(tokens[it].text) !in NOUN_MARKERS } == true) return false
            // He was «about to» leave; a book is about cats.
            if (key.endsWith(" about") && EnForms.key(key).substringBefore(' ').let { it == "be" || it in BE_FORMS }) return false
            // Leaves fall in the fall, it runs in the family: the place, not «fall in», «run in».
            if (EnForms.key(key).substringAfter(' ') == "in" && EnForms.key(key).substringBefore(' ') in setOf("fall", "run", "be") &&
                nextWord(tokens, b, 1)?.let { EnForms.key(tokens[it].text) } in NOUN_MARKERS) return false
            val parts=EnForms.key(key).split(' ')
            // In "the keys were found out in the yard", out is a location.
            if (key in setOf("find out", "found out") && EnForms.key(tokens[a].text) == "found" &&
                nextWord(tokens, a, -1)?.let { EnForms.key(tokens[it].text) } in BE_FORMS &&
                nextWord(tokens, b, 1)?.let { EnForms.key(tokens[it].text) } in OUT_LOCATIONS) return false
            // A short alias for "I told you so" must not swallow the start of an instruction.
            if (key.equals("I told you so", ignoreCase = true) && parts.last() != EnForms.key(tokens[b].text)) {
                val next = nextWord(tokens, b, 1)
                if (next != null && (EnForms.key(tokens[next].text) == "to" ||
                    (EnForms.key(tokens[next].text) in setOf("not", "never") &&
                        nextWord(tokens, next, 1)?.let { EnForms.key(tokens[it].text) } == "to"))) return false
            }
            // In "told me to go", preserve the infinitive. Keep the food sense of "to go".
            if (key == "to go" && tokens[a].pinyin == "to/particle") {
                var prev = nextWord(tokens, a, -1)
                if (prev != null && EnForms.key(tokens[prev].text) in setOf("not", "never"))
                    prev = nextWord(tokens, prev, -1)
                if (prev != null) {
                    val recipient = tokens[prev].text
                    if (EnForms.key(recipient) == "told") return false
                    if ((EnForms.key(recipient) in personalObjects || recipient.firstOrNull()?.isUpperCase() == true) &&
                        nextWord(tokens, prev, -1)?.let { EnForms.key(tokens[it].text) } == "told") return false
                }
            }
            // Do not convert a literal gaze (look into her eyes) into an investigation.
            if (key == "look into") {
                val next = nextWord(tokens, b, 1) ?: return false
                val obj = if (EnForms.key(tokens[next].text) in NOUN_MARKERS)
                    nextWord(tokens, next, 1) ?: return false else next
                if (EnForms.key(tokens[obj].text) !in INVESTIGATION_OBJECTS) return false
            }
            if (parts.size!=2 || parts.last() !in OBJECTS) return true
            val first=selected.first().text
            return EnForms.key(first)==parts.first() && nextWord(tokens,a,-1)?.let { EnForms.key(tokens[it].text) } !in (SUBJECTS + BE_FORMS + setOf("have","has","had","would","will","could","can","should","must"))
        }
        if (exact != null && valid(exact.entry.lemma)) return exact.entry.lemma
        val words = selected.filter { it.kind == TokenKind.HAN }
        val rest = words.drop(1).joinToString(" ") { EnForms.key(it.text) }
        return choices(words.first().text).asSequence().filter { it.entry.isVerb }.map { it.entry.lemma + " " + rest }
            .firstOrNull { usefulPhrase(it) && valid(it) && dictionary.contains(it) && lexical(it).isNotEmpty() }
    }

    private fun usefulPhrase(word: String): Boolean {
        val words = EnForms.key(word).split(' ')
        if (words.size !in 2..6 || words.first() in NOUN_MARKERS || words.last() in NOUN_MARKERS) return false
        return EnForms.key(word) !in setOf("of the", "in the", "to the", "and the", "he is", "it is", "i am")
    }

    override fun phraseAt(tokens: List<RToken>, text: String, index: Int): IntRange? {
        if (tokens.getOrNull(index)?.kind != TokenKind.HAN) return null
        contextualRange(tokens, index)?.let { return it }
        separatedAt(tokens,index)?.let { return it.first }
        var best: IntRange? = null
        val left = generateSequence(index) { nextWord(tokens, it, -1) }.take(6).toList()
        for (a in left) {
            val range = phraseStarting(tokens, text, a) ?: continue
            val gap = separatedStarting(tokens,a)?.first
            if (gap == range && index != range.first && index != range.last) continue
            if (index in range && (best == null || range.last - range.first > best!!.last - best!!.first)) best = range
        }
        return best
    }

    /** A pronoun or a short, attested object frame may intervene.
     * The object keeps its own card. Never cross punctuation or a newline. */
    private fun separatedStarting(tokens: List<RToken>, start: Int): Pair<IntRange,String>? {
        val head = tokens.getOrNull(start)?.takeIf { it.kind == TokenKind.HAN } ?: return null
        if (head.pinyin == IN_PHRASE) return null
        val objectIndex = nextWord(tokens,start,1) ?: return null
        val first = EnForms.key(tokens[objectIndex].text)
        if (first !in OBJECTS && first !in NOUN_MARKERS && first !in SEPARABLE_NOUNS) return null
        val second = nextWord(tokens,objectIndex,1) ?: return null
        val hasDeterminer = first in NOUN_MARKERS && EnForms.key(tokens[second].text) in SEPARABLE_NOUNS
        val end = if (hasDeterminer) nextWord(tokens,second,1) ?: return null else second
        val particle = EnForms.key(tokens[end].text)
        if (particle !in SEPARABLE_PARTICLES) return null
        val verb = choices(head.text, nextWord(tokens,start,-1)?.let { tokens[it].text },tokens[objectIndex].text)
            .firstOrNull { it.entry.isVerb }?.entry ?: return null
        val key = EnForms.key(verb.lemma) + " " + particle
        if (hasDeterminer || first !in OBJECTS) {
            val noun = if (hasDeterminer) EnForms.key(tokens[second].text) else first
            if (noun !in SEPARABLE_OBJECTS[key].orEmpty()) return null
        }
        val following = nextWord(tokens,end,1)?.let { EnForms.key(tokens[it].text) }
        // A following preposition may introduce another construction (take it out on,
        // put it down to, give them up to). Do not truncate it to a two-word sense.
        if (following in setOf("to","for","with","on","at","of","over","through","under") &&
            !(key == "pick up" && following == "at") &&
            !(key == "put off" && following == "for")) return null
        // A particle starting another noun phrase may be an ordinary preposition instead.
        if (particle in setOf("on","off","up","down","in","out") && following in NOUN_MARKERS) return null
        if (key == "find out" && (following in OUT_LOCATIONS ||
            first != "it" && !hasDeterminer && first in OBJECTS)) return null
        if (key == "spread out" && EnForms.key(tokens[objectIndex].text) == "it" &&
            (following == null || following in setOf("right", "flat", "carefully", "and", "in")) &&
            generateSequence(start) { nextWord(tokens, it, -1) }.drop(1).take(14)
                .any { EnForms.key(tokens[it].text) in PAPER_CUES })
            return (start..end) to key
        if (key !in SEPARABLE_FRAMES || !dictionary.contains(key) || lexical(key).isEmpty()) return null
        return (start..end) to key
    }

    private fun separatedAt(tokens: List<RToken>, index: Int): Pair<IntRange,String>? {
        separatedStarting(tokens,index)?.let { return it }
        if (EnForms.key(tokens[index].text) !in SEPARABLE_PARTICLES) return null
        val objectIndex = nextWord(tokens,index,-1) ?: return null
        val head = nextWord(tokens,objectIndex,-1) ?: return null
        separatedStarting(tokens,head)?.takeIf { it.first.last == index }?.let { return it }
        val earlier = nextWord(tokens,head,-1) ?: return null
        return separatedStarting(tokens,earlier)?.takeIf { it.first.last == index }
    }

    private fun phraseStarting(tokens: List<RToken>, text: String, start: Int): IntRange? {
        if (tokens.getOrNull(start)?.kind != TokenKind.HAN) return null
        var best: IntRange? = null
        for (end in generateSequence(start) { nextWord(tokens, it, 1) }.take(6).drop(1)) {
            if (phraseKey(tokens, text, start, end) != null) best = start..end
        }
        return best
    }

    /** «people» and «means» share the key of their singular, but not its meaning. */
    private fun hintOf(entry: LexEntry): String? = when {
        entry.key == "person/noun" && entry.ru.firstOrNull()?.contains("нация") == true -> hints.of("people/noun")
        entry.key == "mean/noun" && entry.ru.firstOrNull()?.startsWith("способ") == true -> hints.of("means/noun")
        else -> hints.of(entry.key)
    }

    /** The hint over the text: checked by hand, else the first sense without labels and references. */
    private fun short(entry: LexEntry): String? {
        hintOf(entry)?.let { return it }
        val fixed = shortBefore(entry)
        if (entry.key in FIXED || entry.key.endsWith("/contraction") || entry.contextMeaning != null) return fixed
        return EnGloss.short(entry.ru) ?: EnGloss.variantOf(entry.ru)?.takeIf { !it.equals(entry.lemma, true) }?.let { other ->
            lexical(other).firstOrNull { it.entry.pos == entry.pos }?.entry?.let { hints.of(it.key) ?: EnGloss.short(it.ru) }
        } ?: fixed?.takeUnless(EnGloss::isReference) ?: entry.en.firstOrNull()?.take(48) ?: fixed
    }

    /**
     * What a stored DeepSeek answer was keyed by before the hints were corrected: the hint and the dictionary form.
     * The answer stays valid and is not paid for again.
     */
    fun before(token: RToken): Before {
        // An expression replaces the reading of its first word.
        val key = if (token.phraseLemma != null) token.pinyin else token.readBefore ?: token.pinyin
        val entry = if (' ' in key) pick(token.text, key) else (lexical(token.text) + choices(token.text)).firstOrNull { it.entry.key == key }?.entry
        val meaning = if (token.glossBefore != null) token.glossBefore.ifEmpty { null } else token.contextMeaning
        return Before(meaning ?: entry?.let(::shortBefore).orEmpty(), entry?.lemma)
    }

    class Before(val base: String, val lemma: String?)

    /** The hint as it was cut up to 0.53.1. Do not change: keys of stored answers are made of it. */
    private fun shortBefore(entry: LexEntry): String? = when (entry.key) {
        "huh/intj" -> "а? / да?"
        "dinge/noun" -> "устар. расистское оскорбление"
        "with/prep" -> "с"
        "me/pron" -> "меня, мне"
        "of/prep" -> "кого, чего"
        "to/particle" -> "показатель инфинитива"
        "a/article", "an/article" -> "неопределённый артикль"
        "the/article" -> "определённый артикль"
        "the/adv" -> "чем … тем"
        "can/noun" -> "банка"
        "won't/contraction" -> "не (will not)"
        "wouldn't/contraction" -> "не (would not)"
        "don't/contraction" -> "не (do not)"
        else -> entry.ru.firstOrNull()?.let {
            val compact = it.substringBefore(';').substringBefore(',').take(48)
            if (entry.key.endsWith("/contraction") && entry.en.isNotEmpty() && '(' in compact && ')' !in compact)
                compact.substringBefore('(').trimEnd() + " (" + entry.en.joinToString(" / ") + ")"
            else compact
        } ?: entry.en.firstOrNull()?.take(48)
    }

    private fun pick(word: String, reading: String?): LexEntry? {
        if (reading == IN_PHRASE) return null
        if (reading == SPREAD_VERB.key) return SPREAD_VERB
        if (reading != null && ' ' in reading) {
            val key = ContextRules.key(reading)
            val entries = choices(key.substringBeforeLast('/', key))
            return entries.firstOrNull { it.entry.key == key }?.entry ?: entries.firstOrNull()?.entry
        }
        val all = choices(word)
        return all.firstOrNull { it.entry.key == reading }?.entry ?: all.firstOrNull()?.entry
    }

    override fun glossShort(word: String, reading: String?): String? = pick(word, reading)?.let(::short)
    override fun cardTranslation(word: String, reading: String?): String? = pick(word, reading)?.let { senses(it).ifEmpty { it.en }.take(2).joinToString("; ").ifEmpty { null } }
    override fun lemma(word: String): String = choices(word).firstOrNull()?.entry?.lemma ?: EnForms.key(word)
    override fun reading(word: String): String? = choices(word).firstOrNull()?.entry?.pronunciation?.takeIf { it.isNotEmpty() }
    override fun studyable(word: String): Boolean = choices(word).firstOrNull()?.entry?.let {
        !it.isName && (it.ru.isNotEmpty() || it.en.isNotEmpty()) &&
            !(word.firstOrNull()?.isUpperCase() == true && isName(word))
    } == true
    override fun isName(word: String): Boolean {
        if (EnForms.key(word) == "i") return false
        val all = choices(word)
        if (all.isEmpty()) return word.firstOrNull()?.isUpperCase() == true
        if (all.all { it.entry.isName }) return true
        // A proper noun still occupies a noun slot in grammar. Only exclude it
        // from study if every dictionary analysis is exclusively a name.
        if (word.firstOrNull()?.isUpperCase() != true || all.any { !it.entry.isName && it.entry.pos != "сущ." }) return false
        val entries = dictionary.analyses(word)
        return entries.isNotEmpty() && entries.all { it.entry.pos == "name" || EnDictionary.exclusivelyName(it.entry) }
    }
    /** Suppress a name at this location without changing the POS used by its neighbours. */
    override fun sureNames(tokens: List<RToken>): List<IntRange> {
        fun nominal(i: Int): Boolean {
            val t = tokens[i]
            if (t.kind != TokenKind.HAN || t.text.firstOrNull()?.isUpperCase() != true ||
                t.pinyin.substringAfterLast('/') !in setOf("noun", "name")) return false
            val base = t.pinyin.substringBeforeLast('/')
            return base.firstOrNull()?.isUpperCase() == true &&
                dictionary.analyses(base).any { it.entry.word == base &&
                    (it.entry.pos == "name" || EnDictionary.exclusivelyName(it.entry)) }
        }
        // A common noun can also be a first name or nickname. Only use that
        // alternative immediately before a confirmed surname, never in isolation.
        fun beforeSurname(i: Int): Boolean {
            val head = tokens[i]
            if (head.kind != TokenKind.HAN || !head.pinyin.endsWith("/noun") ||
                head.text.firstOrNull()?.isUpperCase() != true) return false
            val j = nextWord(tokens, i, 1) ?: return false
            if (!nominal(j)) return false
            val last = tokens[j].pinyin.substringBeforeLast('/')
            if (dictionary.analyses(last).none { a -> a.entry.word == last &&
                    (a.entry.english.any { it.contains("surname", true) } ||
                        a.entry.nativeRussian.any { it.contains("фамили", true) }) }) return false
            return dictionary.analyses(head.text).any { a ->
                a.entry.word == head.text && (a.entry.pos == "name" || EnDictionary.exclusivelyName(a.entry))
            }
        }
        val out = mutableListOf<IntRange>()
        for ((i, t) in tokens.withIndex()) {
            // Tom, and Rose or Mark where they are people. May and June keep their hint.
            if (t.pinyin.substringAfterLast('/') in setOf("name", "noun") && nameHere(tokens, i) != null && EnForms.key(t.text) !in MONTHS) {
                out += i..i
                continue
            }
            if (!nominal(i)) {
                if (beforeSurname(i)) out += i..i
                continue
            }
            val previous = nextWord(tokens, i, -1)
            val title = (previous ?: (i - 2).takeIf { it >= 1 && tokens[it].text == "." &&
                tokens[it + 1].kind == TokenKind.SPACE && '\n' !in tokens[it + 1].text })?.let { j ->
                val prefix = if (tokens[j].text == ".") tokens.getOrNull(j - 1)?.text else tokens[j].text
                prefix?.lowercase() in setOf("mr", "mrs", "ms", "dr", "miss", "professor", "captain")
            } == true
            val paired = previous?.let { nominal(it) || beforeSurname(it) } == true ||
                nextWord(tokens, i, 1)?.let(::nominal) == true
            val possessive = EnForms.key(t.text).endsWith("'s") && t.pinyin.endsWith("/noun")
            if (title || paired || possessive) out += i..i
        }
        return out
    }

    override fun knownByParts(word: String, known: Set<String>): Boolean {
        if (lemma(word) in known || EnForms.key(word) in known) return true
        val expansions = EnForms.parse(word).expansions
        return expansions.isNotEmpty() && expansions.all { expansion -> expansion.words.all { lemma(it) in known || EnForms.key(it) in known } }
    }
    override fun searchForm(text: String): String = text.map { if (it in "’‘") '\'' else it.lowercaseChar() }.joinToString("")

    override fun analyze(bookId: Long, book: BookSource, onProgress: (Int, Int) -> Unit): BookAnalysis {
        val counts = LinkedHashMap<String, IntArray>()
        val names = HashSet<String>()
        var total = 0
        for (c in book.chapters) {
            val texts = book.blocks(c.index).mapNotNull { (it as? EpubBlock.Text)?.text }
            val prepare = chapter(texts, TextOptions())
            for (text in texts) for (token in prepare(text).tokens) {
                if (token.kind != TokenKind.HAN) continue
                total++
                if (token.pinyin == IN_PHRASE) continue
                val key = if (' ' in token.pinyin) token.pinyin else token.pinyin.substringBefore('/').ifEmpty { lemma(token.text) }
                if (isName(token.text)) names += key
                counts.getOrPut(key) { intArrayOf(0, c.index) }[0]++
            }
            onProgress(c.index + 1, book.chapters.size)
        }
        return BookAnalysis(counts.map { (word, count) -> BookWord(bookId, word, count[0], count[1], ignored = word in names) }, total)
    }

    override val levels: WordLevels = object : WordLevels {
        private val bands = listOf(500, 1500, 3000, 5000, 8000, 16000)
        private val names = listOf("A1", "A2", "B1", "B2", "C1", "C2")
        // Already read on the loader thread from a small table, never from JSON articles in Compose.
        private val ranked = dictionary.rankedWords
        private val knownByLevel = bands.map { band -> ranked.filterValues { it <= band }.keys.toSet() }
        override val name = ""
        override val scaleTitle = "уровней A1–C2 (приблизительно по частотности)"
        override val all = (1..6).toList()
        override fun title(level: Int) = names.getOrElse(level - 1) { "C2+" }
        override fun of(word: String): Int = choices(word).firstOrNull()?.entry?.rank?.takeIf { it > 0 }?.let { rank -> bands.indexOfFirst { rank <= it }.let { if (it < 0) 0 else it + 1 } } ?: 0
        override fun estimate(word: String) = of(word).takeIf { it > 0 } ?: 7
        override fun knownAt(level: Int): Set<String> = if (level <= 0) emptySet() else knownByLevel[level.coerceAtMost(6) - 1]
    }

    override fun formNote(tokens: List<RToken>, index: Int, analyses: List<LexAnalysis>): FormNote? {
        val a = analyses.firstOrNull() ?: return null
        return a.grammar.takeIf { it.isNotBlank() }?.let {
            FormNote(it, null, "Разбор словарной формы. Другие значения и варианты доступны в карточке.",
                construction = if (a.entry.pos == "сокр.") a.entry.en.joinToString(" / ") else null)
        }
    }

    override fun conjugationTable(lemma: String): Conjugation {
        val forms = dictionary.verbForms(lemma)
        fun row(title: String, match: (Set<String>) -> Boolean): String? = forms.filter { match(it.second) }.map { it.first }.distinct()
            .takeIf { it.isNotEmpty() }?.let { "$title: ${it.joinToString(" / ")}" }
        return Conjugation(listOfNotNull("Начальная форма: $lemma", row("Past Simple") { "past" in it && "participle" !in it },
            row("Past Participle") { "past" in it && "participle" in it }, row("-ing") { "present" in it && "participle" in it || "gerund" in it },
            row("3-е лицо ед. ч.") { "present" in it && "third-person" in it }), emptyList())
    }

    fun occurrences(example: String, word: String): List<IntRange> =
        occurrenceGroups(example, word).flatten()

    /** Each group belongs to one answer. A separated particle is a second range;
     * the intervening object must stay visible and is never part of the answer. */
    internal fun occurrenceGroups(example: String, word: String): List<List<IntRange>> {
        val prepared = chapter(listOf(example), TextOptions())(example)
        val key = EnForms.key(word)
        return prepared.tokens.mapIndexedNotNull { i, token ->
            if (token.kind != TokenKind.HAN || !token.pinyin.substringBefore('/').equals(key, true)) null
            else if (' ' !in key) listOf(token.start until token.end)
            else {
                val split = separatedStarting(prepared.tokens, i)?.takeIf { it.second == key }
                if (split != null) {
                    val tail = prepared.tokens[split.first.last]
                    if (tail.pinyin != IN_PHRASE || tail.phraseLemma != token.phraseLemma) return@mapIndexedNotNull null
                    return@mapIndexedNotNull listOf(token.start until token.end, tail.start until tail.end)
                }
                var end = i
                while (true) {
                    val next = nextWord(prepared.tokens, end, 1) ?: break
                    if (prepared.tokens[next].pinyin != IN_PHRASE) break
                    end = next
                }
                if (end == i) null else listOf(token.start until prepared.tokens[end].end)
            }
        }
    }

    companion object {
        private const val USUAL_BONUS = 4
        private val AFTER_NOUN = setOf("in", "on", "at", "of", "from", "by", "with", "for", "under", "near", "and")
        private val DIRECTIONS = setOf("down", "up", "through", "past", "near", "round", "along", "over", "across", "inside", "outside", "behind")
        /** Hints that were already written by hand in [shortBefore]. */
        private val FIXED = setOf("huh/intj", "dinge/noun", "with/prep", "me/pron", "of/prep", "to/particle", "a/article", "an/article",
            "the/article", "the/adv", "can/noun")
        private val TITLES = setOf("mr", "mrs", "ms", "dr", "miss", "sir", "lady", "lord", "uncle", "aunt", "professor", "captain", "doctor")
        private val TITLE_MEANINGS = mapOf("mr" to "мистер", "mrs" to "миссис", "ms" to "мисс, миссис", "dr" to "доктор")
        private val MONTHS = setOf("may", "june", "april", "august", "january")
        /** First names that no ordinary sentence starts with as words. */
        private val SURE_NAMES = ("john tom peter paul mary harry george james sam mike tony jane kate anna joe steve jeff eric daniel henry ben " +
            "martin simon larry jerry dave brian rachel laura emma jenny carl luke claire louis kyle helen morgan maggie barry johnson " +
            "terry jean bruce parker joseph donna vincent steven betty frankie ross lewis tina nina nancy beth jonathan vic matt pete " +
            "ellen wayne cooper marie jimmy billy jake alan alex alice amy andrew arthur charlie david edward emily jessica jim julia " +
            "kevin linda lucy michael oliver oscar patrick richard robert roger ryan sarah scott sophie susan thomas timothy tim walter william").split(' ').toSet()
        /** First names that are ordinary words too: decided by the capital inside a sentence or the verb after it. */
        private val WORD_NAMES = ("will mark rose bill grace hope faith joy may june april august frank pat sue rob art gene ray don guy drew miles " +
            "dale jack nick dick bob bobby christian dawn ivy lily daisy violet ruby pearl amber summer max victor dean grant chase clay " +
            "crystal hazel heather iris jade jasmine holly olive robin sandy wade ward chuck ted dan rick josh lance earl duke doc buddy").split(' ').toSet()
        // Separable transitive frames; English dictionary entries alone do not retain this syntax.
        // Translations still come from those entries; prepositional look after/look into are excluded.
        private val INVESTIGATION_OBJECTS = setOf("it", "this", "that", "matter", "case", "problem",
            "issue", "complaint", "claims", "claim", "possibility", "murder", "death", "disappearance",
            "incident", "reports", "allegations", "options", "cause", "situation", "what", "why", "how")
        private val PAPER_CUES = setOf("paper", "newspaper", "map", "sheet", "bill", "banknote", "wallet")
        private val SPREAD_VERB = LexEntry("spread out", "гл.", listOf("разложить, расправить"), emptyList(),
            key = "spread out/verb", source = "Локальный выбор по контексту")
        private val RUN_OUT_OF = LexEntry("run out of", "гл.", listOf("остаться без, исчерпать запас"), emptyList(),
            key = "run out of/verb", source = "Локальный разбор выражения")
        private val RUN_FORMS = setOf("run", "ran", "runs", "running")
        private val OUT_LOCATIONS = setOf("in", "on", "at", "near", "by", "under", "there", "here")
        private val SUPPLIES = setOf("milk", "paper", "water", "food", "gas", "gasoline", "petrol", "fuel",
            "time", "money", "cash", "space", "room", "air", "breath", "patience", "luck", "ideas", "options",
            "coffee", "tea", "bread", "sugar", "flour", "salt", "ink", "power", "supplies", "ammunition")
        private val SEPARABLE_OBJECTS = mapOf(
            "pick up" to (passengerNouns + setOf("phone", "receiver", "keys", "book", "bag", "coin", "parcel", "package")),
            "put off" to eventNouns, "call off" to eventNouns,
            "find out" to setOf("truth", "answer", "name", "address"),
            "look up" to setOf("word", "number", "address", "name", "meaning", "definition"),
            "turn down" to setOf("volume", "music", "radio", "offer", "invitation", "request")
        )
        private val SEPARABLE_NOUNS = SEPARABLE_OBJECTS.values.flatten().toSet()
        private val SEPARABLE_FRAMES = setOf("turn on","turn off","turn up","turn down","pick up","look up","find out",
            "take off","take away","take out","put on","put off","put away","put down","put back",
            "bring up","bring back","call off","give up","set up","let in","let out","throw out","chew up")
        private val SEPARABLE_PARTICLES = SEPARABLE_FRAMES.map { it.substringAfter(' ') }.toSet()
        private val NUMBER_WORDS = setOf("a","an","one","two","three","four","five","six","seven","eight","nine","ten",
            "eleven","twelve","twenty","thirty","forty","fifty","sixty","hundred","thousand")
        private val LOW_PRIORITY = Regex("^(?:устар\\.|редк\\.|obsolete\\b|archaic\\b)",RegexOption.IGNORE_CASE)
        private val FINITE_AUX = setOf("am","is","are","was","were","has","had","does","did")
        private val MODALS = setOf("may","might","can","could","will","would","shall","should","must")
        private val BE_FORMS = setOf("am","is","are","was","were","be","been")
        private val OBJECTS = setOf("me","you","him","her","us","them","it")
        private val SUBJECTS = setOf("i", "you", "he", "she", "it", "we", "they", "who")
        private val PARTICIPLE_ONLY = setOf("been", "got", "had", "forgotten", "written", "gone", "seen", "done")
        private val QUESTION_D = setOf("how'd", "who'd", "why'd", "what'd", "where'd", "when'd")
        private val AUX_ADVERBS = setOf("already", "just", "never", "not", "practically", "certainly")
        private val UNCHANGED_PARTICIPLES = setOf("read", "cut", "put", "set", "hit", "hurt", "let", "shut", "split",
            "spread", "cost", "cast", "burst", "fit", "bet", "quit", "come", "become", "run")
        private val NOUN_MARKERS = setOf("a", "an", "the", "my", "your", "his", "her", "its", "our", "their", "this", "that", "these", "those")
        private val COMPARATIVES = setOf("more", "less", "better", "worse", "fewer")
        private val THIRD_PERSON = setOf("he", "she", "it")
        private val TIME_QUANTIFIERS = NUMBER_WORDS + setOf("few", "several", "many", "some", "couple", "every", "each")
        private val PRECISION_NOUNS = setOf("detail", "details", "particle", "particles", "amount", "amounts", "difference", "differences")
        private val MINUTE_RECORDS = setOf("approve", "approved", "record", "recorded", "read", "meeting", "take", "taking", "took", "sign", "signed")
        private val TIME_FOLLOWERS = setOf("later", "earlier", "ago", "after", "before", "of", "or", "to", "and")
        private val CAN_NOUN_MARKERS = setOf("a", "an", "the", "my", "your", "his", "her", "its", "our", "their",
            "tin", "coffee", "soda", "beer", "garbage", "trash", "empty", "metal", "aluminium", "aluminum", "watering")
        private val PAST_FIRST = mapOf("went" to "go", "gone" to "go", "saw" to "see", "left" to "leave", "found" to "find",
            "was" to "be", "were" to "be", "is" to "be", "are" to "be", "am" to "be", "been" to "be", "did" to "do", "does" to "do", "has" to "have", "had" to "have")
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        @Volatile private var loading: CompletableDeferred<EnEngine>? = null
        fun release() { synchronized(this) { loading = null } }
        @OptIn(ExperimentalCoroutinesApi::class)
        fun ready(): EnEngine? = loading?.takeIf { it.isCompleted && !it.isCancelled }?.let { runCatching { it.getCompleted() }.getOrNull() }
        fun warmUp(context: Context): CompletableDeferred<EnEngine> = synchronized(this) {
            loading?.takeUnless { it.isCancelled } ?: CompletableDeferred<EnEngine>().also { deferred ->
                loading = deferred
                scope.launch {
                    runCatching { val start = System.nanoTime(); EnEngine(EnDictionary.load(context), (System.nanoTime() - start) / 1_000_000,
                        runCatching { context.assets.open("en/context.tsv").bufferedReader().useLines { ContextRules.parse(it) } }.getOrDefault(ContextRules.EMPTY),
                        context.assets.open("en/hints.tsv").use(EnHints::read),
                        context.assets.open("en/usage.tsv").bufferedReader().useLines { ContextRules.parse(it) }) }
                        .fold({ deferred.complete(it) }, { deferred.completeExceptionally(it) })
                }
            }
        }
    }
}

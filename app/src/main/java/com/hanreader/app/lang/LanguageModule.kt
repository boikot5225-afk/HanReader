package com.hanreader.app.lang

import com.hanreader.app.BookWord
import com.hanreader.app.ScriptMode
import com.hanreader.app.epub.BookSource
import com.hanreader.app.epub.EpubBlock
import com.hanreader.app.reader.BookAnalysis
import com.hanreader.app.reader.RToken
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.isHan
import android.content.Context
import java.util.Locale
import kotlinx.coroutines.Deferred

/**
 * The "socket" between the reader and a language. Everything the reader, pages, themes,
 * bookmarks, cards and backups do is language-neutral; what knows about a particular language
 * (how text splits into words, the dictionary, the line drawn above words, levels, speech)
 * sits behind [LanguageModule]. Chinese ([com.hanreader.app.reader.ZhEngine]) is the first module.
 *
 * Tokens: [TokenKind.HAN] means "a word of the language" (a tappable word), whatever the script.
 */
data class LanguageInfo(
    /** BCP 47 tag: the study language of cards and the speech voice ("zh-CN"). */
    val tag: String,
    /** The language's name in Russian, for the interface ("Китайский"). */
    val title: String,
    /** What the line above words is called ("пиньинь"); null when the language draws none. */
    val readingTitle: String?,
    /** The word-level system ("HSK"); null when the language has none yet. */
    val levelsTitle: String?,
    /** Characters that end a sentence (to cut the example sentence for a card). */
    val sentenceEnd: String,
    /** Shown when the phone has no voice for the language. */
    val voiceMissing: String,
    /** Shown when pasted text has no words of the language. */
    val noWordsMessage: String,
    /** A letter of the language: tells a text in it from other text, and a name the reader may mark. */
    val isWordChar: (Char) -> Boolean,
    /** The usual encoding of old .txt files that are not UTF-8. */
    val legacyCharset: String,
    /** Where a word may be broken across lines (offsets of the break); null: words are never broken. */
    val hyphenate: ((String) -> List<Int>)? = null,
    /**
     * Whether a stored word (a «Знаю» mark, a level mark) belongs to this language: the marks of
     * all languages share one table, each language counts and uses only its own.
     */
    val ownsWord: (String) -> Boolean = { true },
    /** The language's adjective for «Добавь … книгу»: «испанскую». */
    val bookAdjective: String = "",
    /**
     * Its commonest small words (lower case): a book in a language with an alphabet is recognized
     * by how many of its words are these. Empty for Chinese, recognized by its characters.
     */
    val markers: Set<String> = emptySet(),
    /** Text written for the appearance preview, in this language. */
    val appearanceSample: String = "Aa",
    /** Words treated as familiar in the appearance preview. */
    val appearanceKnownWords: Set<String> = emptySet()
) {
    val locale: Locale get() = Locale.forLanguageTag(tag)
}

/** Reading options a chapter is prepared with. */
data class TextOptions(
    /** Words to keep whole although the dictionary lacks them (names found in the book or marked by the reader). */
    val extra: Set<String> = emptySet(),
    /** Dictionary words the reader split: never kept whole. */
    val blocked: Set<String> = emptySet(),
    /** Chinese only: the characters to draw. Other languages ignore it. */
    val script: ScriptMode = ScriptMode.AS_BOOK
)

/**
 * One paragraph ready to draw. [text] is what the dictionary, search and cards use;
 * [shown] is what is drawn (same length, offsets shared); [tokens] cover [text] with offsets.
 */
data class PreparedText(val text: String, val shown: String, val tokens: List<RToken>)

/** Both stages of one attempt. Most engines use a single deferred for both. */
internal class EngineLoad(val core: Deferred<LanguageModule>, val full: Deferred<LanguageModule> = core) {
    val failed: Boolean get() = core.isCancelled || full.isCancelled
}

interface LanguageModule {
    val info: LanguageInfo

    /** How long the dictionary took to load, ms (shown under a chapter). */
    val loadMs: Long get() = 0

    /** The dictionary form of a word on the page (Spanish: hablo → hablar); cards and «Знаю» use it. */
    fun lemma(word: String): String = word

    /**
     * Prepares a chapter: called once with all its paragraphs (a module may look at the whole
     * chapter first, as Chinese does to detect traditional script), returns the function that
     * prepares each paragraph.
     */
    fun chapter(paragraphs: List<String>, options: TextOptions): (String) -> PreparedText

    /** A few words to write above an unknown word; null if there is no meaning. */
    fun glossShort(word: String, reading: String? = null): String?

    /** An occurrence's selected sense must not alter the pronunciation or dictionary cache. */
    fun glossShort(token: RToken): String? = token.contextMeaning ?: glossShort(token.text, token.pinyin)

    /** The meaning stored on a flash card; null if there is none. */
    fun cardTranslation(word: String, reading: String? = null): String?

    /** All the dictionary says of [word], to compare meanings with; the card may show less. */
    fun wholeMeaning(word: String, reading: String?): String? = cardTranslation(word, reading)

    // Everything below has a neutral default: a new language starts with the methods above
    // and fills these in when it has the data.

    /** The dictionary reading stored on a card (pinyin); null when the language has none. */
    fun reading(word: String): String? = null

    /** Worth suggesting for study: has a meaning and is not a proper noun. */
    fun studyable(word: String): Boolean = true

    /** A proper name (person, place, organisation) from the language's own data. */
    fun isName(word: String): Boolean = false

    /** Token ranges of a paragraph that may be a name; a range counts only if the book lists it as one. */
    fun nameCandidates(tokens: List<RToken>): List<IntRange> = emptyList()

    /** Token ranges of a paragraph that are certainly parts of a name (Chinese: next to a middle dot). */
    fun sureNames(tokens: List<RToken>): List<IntRange> = emptyList()

    /** The word levels (HSK, later A1–C2), or null when the language has none yet. */
    val levels: WordLevels? get() = null

    /**
     * [word] is not in [known] but follows from words in it (Chinese: 看 + 着, 一 + 个人;
     * Spanish: habló, if hablar is known).
     */
    fun knownByParts(word: String, known: Set<String>): Boolean = false

    /** Words that follow from [base] and count as known with it (Chinese: 他 → 他们). */
    fun expandKnown(base: Collection<String>): Set<String> = emptySet()

    /** The form text is searched in (Chinese: simplified characters); offsets must not change. */
    fun searchForm(text: String): String = text

    /** The query is a reading (Chinese: pinyin), not text: search with [readingMatches]. */
    fun isReadingQuery(query: String): Boolean = false

    /** Character ranges of [text] whose reading matches [query]. */
    fun readingMatches(text: String, query: String): List<IntRange> = emptyList()

    /**
     * Counts every word of a book once (the book's dictionary). The default goes through
     * [chapter]; a module may do it faster or also find the book's names.
     */
    fun analyze(bookId: Long, book: BookSource, onProgress: (Int, Int) -> Unit = { _, _ -> }): BookAnalysis {
        val counts = HashMap<String, IntArray>() // [count, firstChapter]
        var tokens = 0
        for (c in book.chapters) {
            val texts = book.blocks(c.index).mapNotNull { (it as? EpubBlock.Text)?.text }
            val prepare = chapter(texts, TextOptions())
            for (t in texts) for (tok in prepare(t).tokens) {
                if (tok.kind != TokenKind.HAN) continue
                tokens++
                counts.getOrPut(tok.text) { intArrayOf(0, c.index) }[0]++
            }
            onProgress(c.index + 1, book.chapters.size)
        }
        return BookAnalysis(counts.map { (w, e) -> BookWord(bookId, w, e[0], e[1]) }, tokens)
    }
}

/** Word levels of a language, from easiest. Chinese: HSK 3.0, 1..7 (7 = 7–9). */
interface WordLevels {
    /** "HSK"; empty when the titles say it all (A1). */
    val name: String
    /** The scale in a sentence: «HSK 3.0», «уровней A1–C2 (по частотности слов)». */
    val scaleTitle: String get() = name
    val all: List<Int>
    /** "7–9" for level 7 of HSK 3.0. */
    fun title(level: Int): String
    /** "HSK 7–9", "B1". */
    fun label(level: Int): String = if (name.isEmpty()) title(level) else "$name ${title(level)}"
    /** The level of a listed word; 0 when it is not on the lists. */
    fun of(word: String): Int
    /** The level of any word: listed, or guessed (e.g. from frequency); above [all] for rare words. */
    fun estimate(word: String): Int
    /** Every word known at [level]: the lists up to it plus what follows from them. */
    fun knownAt(level: Int): Set<String>
    /** What choosing a level does, for the level dialog; null: the A1–C2 frequency bands. */
    val about: String? get() = null
}

/**
 * The languages the app knows. One language is read at a time: [current], chosen in the library
 * and kept in the app's settings; switching restarts the app with the other dictionary.
 */
object Languages {
    val CHINESE = LanguageInfo(
        tag = "zh-CN",
        title = "Китайский",
        readingTitle = "пиньинь",
        levelsTitle = "HSK",
        sentenceEnd = "。！？!?…；;\n",
        voiceMissing = "Нет китайского голоса. Установи его: Настройки Android → Синтез речи",
        noWordsMessage = "В тексте нет китайских иероглифов",
        isWordChar = { it.isHan() },
        legacyCharset = "GB18030",
        ownsWord = { w -> w.any { it.isHan() } },
        bookAdjective = "китайскую",
        appearanceSample = "门口的街灯很暗。",
        appearanceKnownWords = setOf("门口")
    )

    val SPANISH = LanguageInfo(
        tag = "es-ES",
        title = "Испанский",
        readingTitle = null,
        levelsTitle = "A1–C2",
        sentenceEnd = ".!?…;\n",
        voiceMissing = "Нет испанского голоса. Установи его: Настройки Android → Синтез речи",
        noWordsMessage = "В тексте нет испанских слов",
        isWordChar = { it.isLetter() },
        legacyCharset = "windows-1252",
        hyphenate = com.hanreader.app.es.EsHyphenator::points,
        ownsWord = { w -> w.isNotEmpty() && w.all { !it.isLetter() || Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN } && w.any { it.isLetter() } },
        bookAdjective = "испанскую",
        markers = setOf("de", "la", "que", "el", "en", "y", "los", "se", "del", "las", "un", "por", "con", "no", "una",
            "su", "para", "es", "al", "lo", "como", "más", "pero", "sus", "le", "ya", "o", "fue", "este", "ha", "sí", "porque"),
        appearanceSample = "La farola ilumina la puerta cada noche.",
        appearanceKnownWords = setOf("puerta")
    )

    val ENGLISH = LanguageInfo(
        tag = "en-US", title = "Английский", readingTitle = null, levelsTitle = "A1–C2",
        sentenceEnd = ".!?…;\n",
        voiceMissing = "Нет английского голоса. Установи его: Настройки Android → Синтез речи",
        noWordsMessage = "В тексте нет английских слов",
        isWordChar = { it.isLetter() && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN },
        legacyCharset = "windows-1252", ownsWord = SPANISH.ownsWord, bookAdjective = "английскую",
        markers = setOf("the", "and", "of", "to", "in", "is", "was", "it", "that", "he", "for", "with", "as", "on",
            "his", "at", "by", "be", "this", "had", "not", "are", "but", "from", "they", "you", "she", "we", "have", "were"),
        appearanceSample = "At night, I stood by the door, waiting.",
        appearanceKnownWords = setOf("door")
    )

    val JAPANESE = LanguageInfo(
        tag = "ja-JP", title = "Японский", readingTitle = "фуригана", levelsTitle = "JLPT",
        sentenceEnd = "。！？!?…\n",
        voiceMissing = "Нет японского голоса. Установи его: Настройки Android → Синтез речи",
        noWordsMessage = "В тексте нет японских слов",
        isWordChar = com.hanreader.app.ja.JaScript::isJapanese,
        legacyCharset = "Shift_JIS",
        ownsWord = { w -> w.any(com.hanreader.app.ja.JaScript::isJapanese) },
        bookAdjective = "японскую",
        appearanceSample = "雨の夜、街灯が光る。",
        appearanceKnownWords = setOf("雨")
    )

    /** Append languages: statistics keep their days by the index here. */
    val ALL = listOf(CHINESE, SPANISH, ENGLISH, JAPANESE)

    /**
     * The languages this app reads, in the order of BuildConfig.LANGUAGES ("es,zh": Spanish and
     * Chinese); the first is the one it opens with.
     */
    val AVAILABLE: List<LanguageInfo> by lazy {
        val tags = com.hanreader.app.BuildConfig.LANGUAGES.split(',').map { it.trim() }
        tags.mapNotNull { t -> ALL.firstOrNull { it.tag.substringBefore('-') == t } }.distinct().ifEmpty { ALL }
    }

    /**
     * The language of a stored word from before words carried one (marks, names, meanings, old
     * backups): Chinese if it has a Chinese character, else Spanish, the only other language then.
     */
    fun legacyOf(word: String): String = if (word.any { it.isHan() }) CHINESE.tag else SPANISH.tag

    /** The language a book or setting falls back to: the app's first one. */
    val default: LanguageInfo get() = AVAILABLE.first()

    /** Chinese until [init] reads the setting (tests never call it). */
    @Volatile var current: LanguageInfo = CHINESE
        internal set

    private const val PREFS = "language"
    private const val KEY = "studyLanguage"

    fun init(context: Context) {
        val tag = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        current = AVAILABLE.firstOrNull { it.tag == tag } ?: default
        if (current == ENGLISH) LanguageEngines.warmUp(context)
    }

    /** Saves [language] as the one to read; takes effect after a restart ([restart]). */
    fun choose(context: Context, language: LanguageInfo) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, language.tag).commit()
    }

    /** Starts the app again, so every screen and the dictionary load for the chosen language. */
    fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }
}

/** How a language's module is loaded and let go. */
interface EngineLoader {
    /** The complete module, loaded once per process in the background. */
    fun warmUp(context: Context): Deferred<LanguageModule>
    /** Enough to build and show a chapter, as soon as possible (Chinese: the dictionary alone). */
    fun core(context: Context): Deferred<LanguageModule> = warmUp(context)
    /** Lets the loaded dictionaries go; the next [warmUp] loads them again. */
    fun release()
}

/**
 * Loads the module of [Languages.current] once per process. The dictionaries of one language take
 * tens of megabytes: loading one lets the others go, so a switch without a restart (tests, a backup
 * restored) never keeps two on a small phone. A new language adds its loader to [LOADERS].
 */
object LanguageEngines {
    private val LOADERS: Map<LanguageInfo, EngineLoader> by lazy {
        mapOf(
            Languages.CHINESE to object : EngineLoader {
                override fun warmUp(context: Context) = com.hanreader.app.reader.ZhEngine.warmUp(context)
                override fun core(context: Context) = com.hanreader.app.reader.ZhEngine.core(context)
                override fun release() = com.hanreader.app.reader.ZhEngine.release()
            },
            Languages.SPANISH to object : EngineLoader {
                override fun warmUp(context: Context) = com.hanreader.app.es.EsEngine.warmUp(context)
                override fun release() = com.hanreader.app.es.EsEngine.release()
            },
            Languages.ENGLISH to object : EngineLoader {
                override fun warmUp(context: Context) = com.hanreader.app.en.EnEngine.warmUp(context)
                override fun release() = com.hanreader.app.en.EnEngine.release()
            },
            Languages.JAPANESE to object : EngineLoader {
                override fun warmUp(context: Context) = com.hanreader.app.ja.JaEngine.warmUp(context)
                override fun release() = com.hanreader.app.ja.JaEngine.release()
            }
        )
    }

    private fun loader(): EngineLoader {
        val current = Languages.current
        LOADERS.forEach { (l, loader) -> if (l != current) loader.release() }
        return LOADERS[current] ?: LOADERS.getValue(Languages.CHINESE)
    }

    internal fun load(context: Context): EngineLoad {
        val loader = loader()
        return if (loader === LOADERS.getValue(Languages.CHINESE)) com.hanreader.app.reader.ZhEngine.loadBoth(context)
        else EngineLoad(loader.warmUp(context))
    }

    /** The complete module: everything it knows (Chinese: Russian meanings, HSK, names). */
    fun warmUp(context: Context): Deferred<LanguageModule> = loader().warmUp(context)

    /** Enough to build and show a chapter, as soon as possible (Chinese: the dictionary alone). */
    fun core(context: Context): Deferred<LanguageModule> = loader().core(context)
}

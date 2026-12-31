package com.hanreader.app.reader

import com.hanreader.app.lang.ContextRules
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.hanreader.app.Appearance
import com.hanreader.app.AppearanceStore
import com.hanreader.app.GlossMode
import com.hanreader.app.LearningSettingsStore
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.ReaderSave
import com.hanreader.app.ReadingMode
import com.hanreader.app.ReadingProfile
import com.hanreader.app.Speaker
import com.hanreader.app.WordFont
import com.hanreader.app.ai.*
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Selected tokens [first..last] of paragraph [block]. [phrase]: selected by long press and drag
 * (or «всё предложение»): the phrase sheet opens once [done], when the finger is lifted.
 */
internal data class Selection(val block: Int, val first: Int, val last: Int, val phrase: Boolean = false, val done: Boolean = true,
    val directTap: Boolean = false, val recallOpportunity: Boolean = false, val openedAt: Long = 0L)

internal data class ReaderGlosses(
    val values: Map<String, String>?,
    val units: Map<String, String> = emptyMap(),
    val contextualSenses: Map<Int, Map<Int, String>> = emptyMap(),
    val adaptiveCorrections: Map<String, String> = emptyMap()
) {
    /** One visibility decision for the canvas and for recording assisted encounters.
     * Contextual and AI results may change a translation, never expand "unknown only". */
    fun hideTranslation(
        block: Int, token: RToken, matcher: KnownMatcher, known: Set<String>, marked: Set<String>,
        names: Set<String>, manual: Map<String, String>, alphabetic: Boolean,
        filter: UnknownGlossFilter?, page: AdaptivePage?, showContextualSenses: Boolean
    ): Boolean {
        val location = "$block:${token.start}"
        val span = units[location]
        val key = if (alphabetic) ContextRules.key(token.pinyin).substringBefore('/') else ""
        val phrase = token.phraseLemma ?: key.takeIf { ' ' in it }
        val expression = span ?: phrase
        val vocabulary = known as? KnownWords
        fun markedIn(words: Set<String>): Boolean = if (expression != null)
            expression in words || (phrase != null && phrase in words)
        else token.text in words || key in words
        if (filter != null && vocabulary == null) return true
        if (token.text in names || markedIn(names)) return true
        if (markedIn(vocabulary?.unknown.orEmpty())) return false
        if (filter != null && (markedIn(marked) || filter.excludes(token.text, expression,
                matcher.isDirectlyKnown(token)))) return true
        if (location in manual) return false
        if (span == null) page?.at(block, token)?.let { return it.hide }
        return hideKnown(block, token, matcher, known, manual, showContextualSenses)
    }

    fun hideKnown(block: Int, token: RToken, matcher: KnownMatcher, known: Set<String>, manual: Map<String, String>,
                  showContextualSenses: Boolean = true): Boolean {
        val location = "$block:${token.start}"
        if (location in manual) return false
        if (showContextualSenses && contextualSenses[block]?.containsKey(token.start) == true) return false
        val unit = units[location]
        return if (unit == null) matcher.isDirectlyKnown(token) else unit in known
    }
}

/** Keep dictionary work off Compose's main thread. Obsolete results are cancelled on key changes. */
@Composable
private fun <T> readerWork(initial: T, vararg keys: Any?, keepPrevious: Boolean = false, work: suspend () -> T): T {
    val result by produceState(initial, *keys) {
        if (!keepPrevious) value = initial
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { work() }
    }
    return result
}

/** Paragraphs past the screen checked in advance by the automatic DeepSeek check. */
private const val AI_AHEAD = 2
private const val AI_AHEAD_CHARS = 240
private const val AI_FAMILIAR_PER_BLOCK = 4

internal fun readerAiSpans(visible: List<WikiVisibleSpan>, media: List<WikiVisibleSpan>): List<WikiVisibleSpan> {
    val current = media.firstOrNull()
    val aligned = visible.filter { shown -> current == null || shown.block != current.block || media.any(shown::overlaps) }
    return (media.take(1) + aligned + media.drop(1)).groupBy { it.block }.map { (block, spans) ->
        WikiVisibleSpan(block, spans.minOf { it.start }, spans.maxOf { it.end })
    }
}

private fun WikiVisibleSpan.overlaps(other: WikiVisibleSpan): Boolean =
    block == other.block && start < other.end && end > other.start

/** Keep the published hints while a new result for the same chapter is being computed. */
@Composable
internal fun <T> chapterWork(scope: Any, initial: T, vararg keys: Any?, work: suspend () -> T): T =
    key(scope) { readerWork(initial, *keys, keepPrevious = true, work = work) }

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class, ExperimentalLayoutApi::class)
@Composable
fun ReaderScreen(vm: ReaderViewModel, onClose: () -> Unit) {
    BackHandler { vm.closeBook(); onClose() }
    val open by vm.open.collectAsState()
    val saved by vm.savedWords.collectAsState()
    // Underlined as "in study": once learned (30+ days) a word reads like any known word.
    val studying by vm.studyingWords.collectAsState()
    // Translations of words whose cards are still in the hint stage (StudyStages).
    val studyHints by vm.studyHints.collectAsState()
    val cardsByWord by vm.cardsByWord.collectAsState()
    val engine by vm.engine.collectAsState()
    val known by vm.knownWords.collectAsState()
    val marked by vm.markedKnown.collectAsState()
    val meaningOnly by vm.meaningOnly.collectAsState()
    val chineseKnown by vm.chineseKnown.collectAsState()
    val speed by vm.speed.collectAsState()
    val loadingState by vm.loadingState.collectAsState()
    // Keep the document launcher alive if loading completes while the file picker is open.
    val saveLoadingReport = rememberReaderReportSaver()
    val book = open ?: run {
        val error by vm.openingError.collectAsState()
        val initial = remember { ReaderLoadState(ReaderLoadStage.FILE) }
        ReaderLoadingPanel(loadingState ?: initial.copy(failure = if (error != null) ReaderLoadFailure.FILE else null),
            onCancel = { vm.closeBook(); onClose() }, onRetry = vm::retryLoading,
            initialLabel = if (loadingState == null) "Открываю книгу…" else null, onSaveReport = saveLoadingReport)
        return
    }
    val context = LocalContext.current
    val language = com.hanreader.app.lang.Languages.current
    val speaker = remember(context, language) {
        Speaker(context).apply { rate = LearningSettingsStore(context).load(language.tag).speechRate }
    }
    DisposableEffect(speaker) { onDispose { speaker.close() } }

    val settings by AppearanceStore.appearance.collectAsState()
    var revealHints by remember(book.entity.id, book.chapter?.index, settings) { mutableStateOf(false) }
    LaunchedEffect(revealHints) {
        if (revealHints) { delay(15_000); revealHints = false }
    }
    // Temporary local dictionary help never changes the saved profile.
    val appearance = if (revealHints) settings.withTemporaryHelp() else settings
    val pinyinMode = appearance.pinyinMode
    val adaptive = appearance.profile == ReadingProfile.ADAPTIVE
    val free = appearance.profile == ReadingProfile.FREE
    val classicFade = !adaptive && appearance.glossFade
    val trackHistory = historyEnabled()
    val requests = remember(book.entity.id, language, adaptive, trackHistory, wordHistoryRevision) { ReadingRequests() }
    var undo by remember(requests) { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var showVoiceSettings by remember { mutableStateOf(false) }
    var showAppearance by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var showKnowledge by remember(book.entity.id) { mutableStateOf(false) }
    var knowledgeEntry by remember(book.entity.id) { mutableStateOf<Long?>(null) }
    var showPrepare by remember { mutableStateOf(false) }
    var writing by remember(book.entity.id) { mutableStateOf<BookWritingRequest?>(null) }
    // The end-of-chapter review, frozen while it is open (a word marked «Знаю» stays in the list).
    var summaryOpen by remember { mutableStateOf<List<SummaryItem>?>(null) }
    var selection by remember { mutableStateOf<Selection?>(null) }
    /** The text of a tapped footnote, shown in a sheet. */
    var noteText by remember { mutableStateOf<String?>(null) }
    // A tapped word highlighted in the whole book: its highlight, paragraph and token.
    var bookNote by remember { mutableStateOf<Triple<com.hanreader.app.Highlight, Int, Int>?>(null) }
    // The menu over the text: hidden while reading, a tap in the middle shows it.
    var chrome by remember { mutableStateOf(false) }
    BackHandler {
        when {
            chrome -> chrome = false
            revealHints -> revealHints = false
            else -> onClose()
        }
    }
    // A search match to mark in the text, and the place to return to after a jump.
    var highlight by remember { mutableStateOf<SearchHit?>(null) }
    var returnPath by remember(book.entity.id) { mutableStateOf<List<ReaderReturnPoint>>(emptyList()) }
    var scene by remember(book.entity.id) { mutableStateOf<ReadingScene?>(null) }
    // Chapters whose «трудная глава» note was already shown in this session.
    var hardShown by remember(book.entity.id) { mutableStateOf(setOf<Int>()) }
    // Shows paragraph [block] at character [char] (the page holding it); set by the page or scroll view.
    var blockJump by remember { mutableStateOf<((Int, Int) -> Unit)?>(null) }
    // One subscription per book: calling vm.bookmarks() in every recomposition re-queried the database each time.
    val bookmarksFlow = remember(book.entity.id) { vm.bookmarks(book.entity.id) }
    val bookmarks by bookmarksFlow.collectAsState(initial = emptyList())
    val highlightsFlow = remember(book.entity.id) { vm.highlights(book.entity.id) }
    val highlights by highlightsFlow.collectAsState(initial = emptyList())
    // Words highlighted in the whole book (a name and who it is).
    val bookWide = remember(highlights) { highlights.filter { it.chapterIndex == Highlights.BOOK_WIDE } }

    var wikiTarget by remember(book.entity.id) { mutableStateOf<WikiNoteTarget?>(null) }
    LaunchedEffect(book.chapter?.index) { wikiTarget = null }
    val sheetOpen = writing != null || showVoiceSettings || scene != null || showAppearance || showToc || showKnowledge || showPrepare || selection != null || summaryOpen != null || wikiTarget != null
    // Reading aloud: one sentence at a time, the page follows the voice.
    val readAloud = remember(context, language, book.entity.id) { ReadAloud(context, language = language) }
    DisposableEffect(readAloud) { onDispose { readAloud.close() } }
    // The journal shows whether the screen was stopped (off, another app) while reading went on.
    val readerLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(readerLifecycle, readAloud) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (readAloud.active && event != androidx.lifecycle.Lifecycle.Event.ON_ANY)
                com.hanreader.app.TtsLog.add("SCREEN", "экран чтения ${event.name}, играет=${readAloud.playing}")
        }
        readerLifecycle.addObserver(observer)
        onDispose { readerLifecycle.removeObserver(observer) }
    }
    val playback = remember(book.entity.id) { com.hanreader.app.media.MediaPlayback(context) }
    DisposableEffect(playback) { onDispose { playback.release() } }
    readAloud.title = book.entity.title
    // Remove the page from composition, including its accessibility tree, history timers,
    // page statistics and automatic translation jobs. Listening keeps the original bookmark.
    val practice = readAloud.listening
    if (practice != null) {
        ImmersiveEffects(hideBars = false, keepOn = appearance.keepScreenOn || readAloud.playing,
            brightness = appearance.brightness)
        BackHandler { readAloud.stop() }
        ListeningScreen(readAloud, practice,
            onReadHere = { fragment ->
                vm.savePosition(fragment.chapter, fragment.block, fragment.start)
                readAloud.stop()
            },
            onAnswer = { fragment, understood, repeats ->
                vm.recordListening(book.entity.id, fragment.chapter, fragment.block, fragment.start, understood, repeats)
            })
        return
    }
    // A card over the text pauses the voice; closing it goes on reading.
    val speechCovered = writing != null || scene != null || selection != null || bookNote != null || wikiTarget != null || showKnowledge || showPrepare || summaryOpen != null
    var resumeAfterSheet by remember { mutableStateOf(false) }
    LaunchedEffect(speechCovered) {
        if (speechCovered) {
            if (readAloud.playing) { readAloud.pause(); resumeAfterSheet = true }
        } else {
            if (resumeAfterSheet && readAloud.active && !readAloud.playing) readAloud.resume()
            resumeAfterSheet = false
        }
    }
    var resumeMediaAfterSheet by remember { mutableStateOf(false) }
    LaunchedEffect(speechCovered) {
        if (speechCovered) {
            if (playback.playing) { playback.pause(); resumeMediaAfterSheet = true }
        } else {
            if (resumeMediaAfterSheet && !playback.playing) playback.play()
            resumeMediaAfterSheet = false
        }
    }
    ImmersiveEffects(hideBars = !chrome && !sheetOpen, keepOn = appearance.keepScreenOn || readAloud.playing || playback.playing, brightness = appearance.brightness)

    val spec = LocalThemeSpec.current
    val scheme = MaterialTheme.colorScheme
    val hanFamily = WordFont
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val metrics = rememberRubyMetrics(measurer, appearance, spec, hanFamily)
    val colors = rubyColors(appearance, spec)

    val chapter = book.chapter
    val chapterScope = remember(book.epub, chapter, engine) { Any() }
    val glossScope = remember(chapterScope, appearance.gloss, revealHints) { Any() }
    var scrollToSpeech by remember { mutableStateOf<(suspend (Int, Int) -> Unit)?>(null) }

    // ---- a transcript of a recording: its player above the text ----
    var mediaBook by remember(book.entity.id) { mutableStateOf<com.hanreader.app.media.MediaBook?>(null) }
    LaunchedEffect(book.entity.id) { mediaBook = vm.mediaBook(book.entity) }
    val timeline = remember(mediaBook) { mediaBook?.let { com.hanreader.app.media.MediaTimeline(it) } }
    // Paragraph k of the transcript's chapter is the k-th text paragraph on screen.
    val mediaBlocks = remember(chapter, timeline) {
        if (timeline == null || chapter == null) emptyList()
        else chapter.blocks.indices.filter { (chapter.blocks[it] as? ReaderBlock.Text)?.let { b -> !b.heading && b.text.isNotBlank() } == true }
    }
    LaunchedEffect(timeline) {
        val tl = timeline ?: return@LaunchedEffect
        // Start where the reader stopped reading.
        val start = book.entity.let { e ->
            val para = mediaBlocks.indexOf(e.blockIndex).coerceAtLeast(0)
            tl.sentenceFor(e.chapterIndex, para, e.charOffset).coerceAtLeast(0)
        }
        playback.load(tl, android.net.Uri.parse(tl.book.uri), start)
    }
    LaunchedEffect(playback.playing) {
        while (playback.playing) { playback.tick(); kotlinx.coroutines.delay(40) }
        playback.tick()
    }
    LaunchedEffect(readAloud.active, playback.audioOnly) {
        if (readAloud.active && playback.audioOnly) { playback.pause(); playback.closeAudioOnly() }
    }
    if (timeline != null && playback.audioOnly && !readAloud.active) {
        com.hanreader.app.media.RecordingListeningScreen(playback) { ch, para, char ->
            chrome = false
            if (ch == chapter?.index) vm.savePosition(ch, mediaBlocks.getOrNull(para) ?: para, char)
            else vm.goToChapter(ch, block = para, char = char)
        }
        return
    }
    // (block, characters, a single word) heard now in this chapter.
    val mediaSpoken: Triple<Int, IntRange, Boolean>? = run {
        val cue = timeline?.sentences?.getOrNull(playback.sentence) ?: return@run null
        if (cue.chapter != chapter?.index) return@run null
        val block = mediaBlocks.getOrNull(cue.paragraph) ?: return@run null
        val w = playback.word
        Triple(block, if (w != null) w.start until w.end else cue.span.start until cue.span.end, w != null)
    }
    val mediaScope = rememberCoroutineScope()
    val relinkMedia = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) mediaScope.launch { vm.relinkMedia(book.entity, uri)?.let { mediaBook = it } }
    }
    val matcher = remember(known, engine) { KnownMatcher(known, engine) }
    // Words of this chapter treated as known (marked, learned or transparent compounds of them).
    val vocabulary = known as? KnownWords
    val knownSnapshot = chapterWork<Set<String>?>(chapterScope, null, matcher) {
        if (vocabulary == null) null else chapter?.let { matcher.knownIn(it) }
    }
    val knownHere = knownSnapshot.orEmpty()
    val bookWordsFlow = remember(book.entity.id) { vm.bookWords(book.entity.id) }
    val bookWords by bookWordsFlow.collectAsState(initial = emptyList())
    val userNames by vm.userNames.collectAsState()
    val userMeanings by vm.userMeanings.collectAsState()
    val ai = vm.contextAi
    val aiConfig by ai.settings.config.collectAsState()
    val aiFlow = remember(book.entity.id, chapter?.index) { ai.repository.observeChapter(book.entity.id, chapter?.index ?: -1) }
    val aiRows by aiFlow.collectAsState(initial = emptyList())
    val aiBusy by ai.repository.busy.collectAsState()
    val automaticAi = !free && aiConfig.automatic && !com.hanreader.app.diary.DiaryEntry.isDiaryReading(book.entity.fileName)
    val aiLanguage = com.hanreader.app.lang.Languages.current.tag
    val supportedAi = AiContext.supports(aiLanguage)
    val independent = aiConfig.useIndependent && aiLanguage != "ja-JP"
    val allBookAiTerms by ai.repository.bookTerms.collectAsState()
    // Legacy book-wide AI guesses would otherwise suppress a fresh independent lookup.
    val bookAiTerms = if (supportedAi && aiConfig.enabled && !independent) allBookAiTerms[book.entity.id].orEmpty() else emptyMap()
    val aiReady by vm.aiReady.collectAsState()
    val aiEngine = engine
    val bookInfo = com.hanreader.app.ai.bookContext(book.entity, aiConfig)
    val aiResource = book.epub.chapters.getOrNull(chapter?.index ?: -1)?.path.orEmpty()
    // Do not retain a previous strategy’s overlays while the new rows are being validated.
    val aiGlossScope = remember(glossScope, aiConfig.enabled, aiConfig.model, independent, aiConfig.useIndependentPro, aiConfig.useSelectivePro) { Any() }
    val (validAiRows, adaptiveCorrections) = key(aiGlossScope, book.entity.id, chapter, engine, userMeanings, appearance.esVariant, aiResource, bookInfo) {
        val empty = emptyList<AiCheck>() to emptyMap<String, String>()
        produceState(empty, aiRows) {
            value = if (!supportedAi || !aiConfig.enabled || chapter == null || aiEngine == null) empty
            else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val corrections = mutableMapOf<String, String>()
                val valid = aiRows.filter { it.chapter == chapter.index }.groupBy { it.block }.flatMap { (bi, rows) ->
                    val fragment = AiContext.build(book.entity.id, chapter, bi, aiResource, aiEngine, userMeanings,
                        appearance.esVariant.name, includeMissing = true, bookInfo = bookInfo, includeNested = true)
                        ?.withStrategy(aiConfig)
                    if (fragment == null) return@flatMap emptyList()
                    val matches = AiContext.applicable(fragment, rows, aiConfig.model)
                    if (independent) for (row in matches) {
                        val gloss = AiContext.adaptiveCorrection(fragment, row) ?: continue
                        if (matches.none { it !== row && it.start < row.end && row.start < it.end })
                            corrections["@$bi:${row.start}"] = gloss
                    }
                    matches
                }
                valid to corrections
            }
        }.value
    }
    val pinyinRows = remember(validAiRows) { validAiRows.filter { it.state == "accepted" && it.pinyin != null } }
    val displayChapter = remember(chapter, pinyinRows) { chapter?.let { AiPinyin.chapter(it, pinyinRows) } }
    val userSplits by vm.userSplits.collectAsState()
    // Names of this book (found or «Не учить») and the reader's own «Это имя».
    // Names of this chapter: a word written with a capital inside a sentence and never in lower case here
    // (Amado Carrillo) is a name at the start of a sentence too («Amado está en el Caribe»), not «любимый».
    val chapterNames = readerWork(emptySet<String>(), chapter, engine) {
        val eng = engine
        val out = HashSet<String>()
        if (chapter != null && eng != null && eng !is ZhEngine) {
            val lower = HashSet<String>()
            chapter.blocks.forEach { b ->
                val tokens = (b as? ReaderBlock.Text)?.tokens ?: return@forEach
                for (r in eng.sureNames(tokens)) out += tokens[r.first].text
                tokens.forEach { t -> if (t.kind == TokenKind.HAN && t.text.firstOrNull()?.isLowerCase() == true) lower += t.text }
            }
            out.removeAll { it.lowercase() in lower }
        }
        out
    }
    val names = remember(bookWords, userNames, chapterNames) { bookWords.filter { it.ignored }.mapTo(HashSet()) { it.word }.apply { addAll(userNames); addAll(chapterNames) } }
    val coverage = readerWork<KnownCoverage?>(null, chapter, matcher, names, engine) { chapter?.let { KnownCoverage.of(it, matcher, names, engine) } }
    // A language without a line above words (Spanish) never reserves room for it.
    val showPinyin = pinyinMode != PinyinMode.OFF && com.hanreader.app.lang.Languages.current.readingTitle != null
    // Recommended words for the reader's level (blue), words not known yet (red).
    val levelMark by vm.levelMark.collectAsState()
    val readerLevel = chapterWork<ReaderLevel?>(chapterScope, null, matcher, levelMark) { engine?.let { e ->
        if (e is ZhEngine) Recommendations.level(levelMark, matcher, e.hsk)
        else e.levels?.let { Recommendations.level(levelMark.level, matcher, it) }
    } }
    val bookWordMap = remember(bookWords) { bookWords.associateBy { it.word } }
    val wantRecommended = appearance.markRecommended || pinyinMode == PinyinMode.RECOMMENDED || appearance.gloss == GlossMode.RECOMMENDED
    val recommended = chapterWork(chapterScope, emptyList<Recommendation>(), matcher, saved, names, bookWordMap, readerLevel, appearance.recommendedPerChapter, wantRecommended) {
        val eng = engine
        if (!wantRecommended || chapter == null || eng == null || readerLevel == null) emptyList()
        else Recommendations.forChapter(chapter, matcher, saved, names, bookWordMap, eng, readerLevel, appearance.recommendedPerChapter)
    }
    val chapterWords = readerWork(emptySet<String>(), chapter) {
        chapter?.blocks?.flatMap { b -> (b as? ReaderBlock.Text)?.tokens?.filter { it.kind == TokenKind.HAN }?.map { it.text }.orEmpty() }?.toHashSet() ?: hashSetOf()
    }
    // Recommendations are dictionary forms (Spanish hablar); the marks and hints go on the words of
    // the page that are forms of them (habló, hablaban).
    val recommendedSet = chapterWork(chapterScope, emptySet<String>(), recommended, chapterWords) {
        val lemmas = recommended.mapTo(HashSet()) { it.word }
        val eng = engine
        if (lemmas.isEmpty() || eng == null || eng is ZhEngine) lemmas else chapterWords.filterTo(HashSet()) { eng.lemma(it) in lemmas }
    }
    // Outside adaptive reading the classic filter follows the vocabulary. In adaptive
    // reading a known meaning does not establish a pronunciation in either CJK language.
    val selectivePinyin = !adaptive && pinyinMode == PinyinMode.UNKNOWN &&
        language == com.hanreader.app.lang.Languages.CHINESE
    val wantUnknown = appearance.markUnknown || appearance.gloss == GlossMode.UNKNOWN || selectivePinyin
    val wantReading = adaptive && showPinyin && pinyinMode == PinyinMode.UNKNOWN
    // Both channels exclude names. Look them up once off the UI thread, including
    // when the translation row and the unknown-word underlines are disabled.
    val hintableWords = chapterWork(chapterScope, emptySet<String>(), chapterWords, names, wantUnknown || wantReading, engine) {
        val eng = engine
        if (!(wantUnknown || wantReading) || eng == null) emptySet()
        else chapterWords.filterTo(HashSet()) { it !in names && !VocabularyStats.isName(it, eng) }
    }
    val unknownSet = chapterWork(chapterScope, emptySet<String>(), hintableWords, knownSnapshot, known, wantUnknown) {
        if (!wantUnknown || knownSnapshot == null || vocabulary == null) emptySet()
        else hintableWords.filterTo(HashSet()) {
            // Saving a card only bookmarks it for study. It never removes the word's help.
            it in vocabulary.unknown || it !in knownHere
        }
    }
    // Words of the page whose card still shows its translation (Spanish habló: the card of hablar).
    val hintFor: Map<String, String> = chapterWork(chapterScope, emptyMap(), chapterWords, studyHints, names) {
        val eng = engine
        if (studyHints.isEmpty() || eng == null) emptyMap()
        else HashMap<String, String>().apply {
            for (w in chapterWords) {
                if (w in names) continue
                (studyHints[w] ?: if (eng is ZhEngine) null else studyHints[eng.lemma(w)])?.let { put(w, it) }
            }
        }
    }
    // Short translations above the pinyin: over unknown words or over recommended ones, and over words in study.
    val localMeanings = remember(book.entity.id, chapter?.index, userMeanings) {
        chapter?.let { ContextMeanings.herein(userMeanings, book.entity.id, it.index) }.orEmpty()
    }
    val baseGlossFor: Map<String, String>? = chapterWork(glossScope, null, chapterWords, unknownSet, recommendedSet, hintFor, userMeanings, appearance.esVariant, known) {
        val eng = engine
        // A language with an alphabet: phrases carry one hint, words their reading in context.
        val zhless = eng is com.hanreader.app.lang.AlphabeticModule
        val words = when (appearance.gloss) {
            GlossMode.OFF -> null
            GlossMode.UNKNOWN -> if (revealHints) chapterWords else unknownSet + hintFor.keys
            GlossMode.RECOMMENDED -> recommendedSet + hintFor.keys
        }
        if (words == null || eng == null) null
        else HashMap<String, String>().apply {
            // The reader's own meaning wins over the card's, the card's over the dictionary's.
            for (w in words) (userMeanings[w] ?: hintFor[w] ?: eng.glossShort(w))?.let { put(w, it) }
            // A single character gets the meaning of each reading it has on these pages (慢慢地 de, 土地 dì).
            chapter?.blocks?.forEach { b ->
                val tokens = (b as? ReaderBlock.Text)?.tokens ?: return@forEach
                // Spanish phrases (trajeron cola): the meaning of the phrase over its first word when any of
                // its words is to be hinted; the other words of the phrase get no hint of their own.
                if (zhless) for ((i, t) in tokens.withIndex()) {
                    if (t.kind != TokenKind.HAN || ' ' !in ContextRules.key(t.pinyin)) continue
                    val last = phraseLastIndex(tokens, i)
                    val hinted = (i..last).any { k ->
                        val part = tokens[k]
                        part.kind == TokenKind.HAN && (k == i || part.pinyin == com.hanreader.app.lang.IN_PHRASE) &&
                            part.text in words
                    }
                    // A phrase the reader marked «Знаю» (in the chapter review) gets no hint.
                    if (!hinted || (!revealHints && matcher.isDirectlyKnown(t))) continue
                    eng.glossShort(t)?.let { put(t.glossKey, it) }
                    for (k in i + 1..last) if (tokens[k].pinyin == com.hanreader.app.lang.IN_PHRASE)
                        put(tokens[k].text + "|" + tokens[k].pinyin, "")
                }
                tokens.forEach { t ->
                    // Spanish: a word read in context (se alza: alzar, not alza) carries that reading too.
                    if ((t.text.length == 1 || zhless || t.contextMeaning != null) && t.text in words && t.pinyin.isNotEmpty() && t.text !in userMeanings && t.text !in hintFor) {
                        val key = t.glossKey
                        if (key !in this) eng.glossShort(t)?.let { put(key, it) }
                    }
                }
            }
            // The reader's meanings for this book and for single places win over the dictionary's.
            if (chapter != null) ContextMeanings.addTo(this, chapter, localMeanings,
                ContextMeanings.ofBook(userMeanings, book.entity.id), eng, words)
        }
    }
    val ready = chapterWork(aiGlossScope, ReaderGlosses(baseGlossFor), baseGlossFor, validAiRows, adaptiveCorrections, aiConfig.indicators,
        bookAiTerms, userMeanings, appearance.markContextSenses, matcher, cardsByWord) {
        val base = baseGlossFor
        val eng = engine
        if (chapter == null || eng == null || (base == null && !appearance.markContextSenses)) ReaderGlosses(base)
        else {
            val glosses = HashMap(base.orEmpty())
            val units = HashMap<String, String>()
            val rowsByBlock = validAiRows.groupBy { it.block }
            rowsByBlock.forEach { (bi, rows) ->
                (chapter.blocks.getOrNull(bi) as? ReaderBlock.Text)?.let { AiContext.overlay(glosses, it, bi, rows, aiConfig.indicators, units) }
            }
            val senses = HashMap<Int, Map<Int, String>>()
            if (bookAiTerms.isNotEmpty() || appearance.markContextSenses) chapter.blocks.forEachIndexed { bi, b ->
                val block = b as? ReaderBlock.Text ?: return@forEachIndexed
                if (block.heading) return@forEachIndexed
                val hasManualMeaning: (RToken) -> Boolean = { token ->
                    AiContext.manual(book.entity.id, chapter.index, bi, token, eng, userMeanings) != null
                }
                AiContext.overlayBook(glosses, block, bi, bookAiTerms, aiConfig.indicators, units) { token ->
                    hasManualMeaning(token) || "@$bi:${token.start}" in glosses
                }
                if (appearance.markContextSenses) {
                    val contextual = ContextSenseHints.inBlock(block, bi, eng, matcher, cardsByWord,
                        rowsByBlock[bi].orEmpty(), glosses, hasManualMeaning)
                    if (contextual.isNotEmpty()) {
                        senses[bi] = contextual
                        if (base != null) contextual.forEach { (start, value) -> glosses.putIfAbsent("@$bi:$start", value) }
                    }
                }
            }
            ReaderGlosses(glosses.takeIf { base != null }, units, senses, adaptiveCorrections)
        }
    }
    val readyGlosses = ready.values
    // A Japanese word clear from Chinese keeps its furigana and underline and loses only the translation.
    val bridge = com.hanreader.app.cjk.rememberCjkBridge(appearance.cjkBridge)
    val clearPlaces = chapterWork(chapterScope, emptySet<String>(), bridge, chineseKnown, vocabulary, ready, studyHints, userMeanings, localMeanings, validAiRows) {
        val eng = engine as? com.hanreader.app.ja.JaEngine
        if (bridge == null || chapter == null || eng == null || vocabulary == null || chineseKnown.isEmpty()) emptySet()
        else throughChinese(chapter, eng, bridge, chineseKnown, vocabulary.unknown, studyHints.keys,
            userMeanings.keys + ContextMeanings.ofBook(userMeanings, book.entity.id).keys, localMeanings.keys, ready,
            validAiRows.filter { it.state == "proposed" && it.translation != null })
    }.takeIf { appearance.gloss == GlossMode.UNKNOWN }.orEmpty()
    val contextualSenses = if (appearance.markContextSenses) ready.contextualSenses else emptyMap()
    // Reserve the row throughout asynchronous updates (known words, manual meanings, AI).
    // null means that the user turned translations off, never that a calculation is pending.
    val glossFor = glossesForMode(appearance.gloss, readyGlosses)
    // Fading translations: a word's first few appearances carry it, the later ones only the underline.
    // Counted from where reading started in this chapter (the place the book opened at), not from its start.
    val fadeFrom = remember(chapter?.index) { if (chapter != null && book.entity.chapterIndex == chapter.index) book.entity.blockIndex else 0 }
    val glossTokens: Map<Int, Set<Int>>? = chapterWork(aiGlossScope, null, glossFor, classicFade, fadeFrom, vocabulary?.unknown) {
        val g = glossFor
        if (g == null || chapter == null || !classicFade) null else fadingGlosses(chapter, g,
            com.hanreader.app.Appearance.GLOSS_REPEATS, fadeFrom, vocabulary?.unknown.orEmpty())
    }
    val pinyinFilter = remember(selectivePinyin, unknownSet, known, names) {
        if (selectivePinyin) UnknownGlossFilter(unknownSet, known, names) else null
    }
    val readingForms = chapterWork(chapterScope, emptySet<String>(), meaningOnly, chapter, adaptive, pinyinMode) {
        if (adaptive || pinyinMode != PinyinMode.UNKNOWN) emptySet() else meaningReadingForms(chapter, meaningOnly)
    }
    val hidePinyinFor = when (pinyinMode) {
        PinyinMode.UNKNOWN -> if (adaptive) null else remember(knownHere, readingForms) {
            if (readingForms.isEmpty()) knownHere else knownHere - readingForms
        }
        PinyinMode.RECOMMENDED -> chapterWords - recommendedSet
        else -> null
    }
    val chapterCount = book.epub.chapters.size

    // Fixed insets: hiding the system bars must not reflow the text.
    val bars = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).asPaddingValues()
    var progress by remember { mutableStateOf(ReadingProgress()) }
    val scope = rememberCoroutineScope()
    val aiLifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val encounterSource = remember(book.entity.id, book.entity.title) { EncounterSource("book:${book.entity.id}", book.entity.title, book.entity.id) }
    val encounterViewport = remember(chapter) { EncounterViewport() }
    val encounterSpans by remember(encounterViewport) { derivedStateOf { encounterViewport.visible() } }
    val historySpans by remember(encounterViewport) { derivedStateOf { encounterViewport.stableVisible() } }
    val mediaAiSpans = remember(timeline, playback.playing, playback.sentence, chapter, mediaBlocks) {
        if (!playback.playing || timeline == null) emptyList() else {
            val first = playback.sentence.coerceIn(0, timeline.sentences.size)
            timeline.sentences.subList(first, minOf(first + 1 + AI_AHEAD, timeline.sentences.size)).mapNotNull { cue ->
                if (cue.chapter != chapter?.index) null
                else mediaBlocks.getOrNull(cue.paragraph)?.let { WikiVisibleSpan(it, cue.span.start, cue.span.end) }
            }
        }
    }
    val aiSpans = remember(encounterSpans, mediaAiSpans) { readerAiSpans(encounterSpans, mediaAiSpans) }
    val familiarity = rememberWordFamiliarity(appearance.markUnknown && appearance.colorUnknownByHistory,
        chapter, engine, encounterSpans, unknownSet, adaptive = adaptive)
    // Freeze each decision while the viewport stays still. Reserve ruby space even when hiding it.
    val canObserveReading = !revealHints && !sheetOpen && !chrome && bookNote == null && noteText == null &&
        aiLifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    val adaptivePage = if (adaptive) rememberAdaptivePage(encounterSource, chapter, engine, encounterSpans,
        ready, cardsByWord, known, marked, knownHere, hintFor, requests,
        appearance.gloss == GlossMode.UNKNOWN, names, appearance.glossFade && trackHistory,
        canGrant = canObserveReading && appearance.gloss != GlossMode.OFF, manualMeanings = userMeanings,
        grantSpans = historySpans, clear = clearPlaces) else null
    val presentedGlosses = remember(readyGlosses, adaptivePage, chapter, engine) {
        val all = if (readyGlosses == null || adaptivePage == null) readyGlosses else {
            val extra = buildMap<String, String> {
                adaptivePage.decisions.forEach { (bi, tokens) ->
                    val drawn = (chapter?.blocks?.getOrNull(bi) as? ReaderBlock.Text)?.tokens
                    tokens.forEach { (start, d) -> if (!d.hide) d.extra?.let { extra ->
                        val t = drawn?.let { list -> list.getOrNull(list.binarySearchBy(start) { it.start }) }
                        // The dictionary's meaning, not one chosen for this place: the endings still change it.
                        put("@$bi:$start", if (t?.glossPrefix != null && extra == engine?.glossShort(t)) withPrefix(t.glossPrefix, inlineGloss(extra)) else extra)
                    } }
                }
            }
            if (extra.isEmpty()) readyGlosses else readyGlosses + extra
        }
        val module = engine
        if (all == null || module == null) all else withDenials(all, chapter?.blocks.orEmpty(), module)
    }
    // The same final decision drives both the drawn translation and exposure tracking.
    val hideKnownGloss: (Int, RToken) -> Boolean = remember(adaptivePage, ready, matcher,
        appearance.gloss, appearance.markContextSenses, unknownSet, known, marked, names, engine, localMeanings, clearPlaces) {
        val filter = if (appearance.gloss == GlossMode.UNKNOWN) UnknownGlossFilter(unknownSet, known, names) else null
        val alphabetic = engine is com.hanreader.app.lang.AlphabeticModule
        val hide: (Int, RToken) -> Boolean = { bi, t ->
            ready.hideTranslation(bi, t, matcher, known, marked, names, localMeanings, alphabetic,
                filter, adaptivePage, appearance.markContextSenses) ||
                // The adaptive page has already weighed it, together with a request for help.
                "$bi:${t.start}" in clearPlaces && adaptivePage?.at(bi, t) == null
        }
        hide
    }
    // Extra glosses withheld by the adaptive policy never occupy space in RubyText.
    val hiddenExtra: (Int, RToken) -> Boolean = remember(adaptivePage) {
        { bi, token -> adaptivePage?.at(bi, token)?.let { it.hide && !it.extra.isNullOrBlank() } == true }
    }
    val historyHints = when {
        appearance.gloss == GlossMode.OFF -> null
        presentedGlosses == null || (classicFade && glossTokens == null) -> null
        else -> HistoryHints(presentedGlosses, glossTokens.takeIf { classicFade }, hideKnownGloss, hiddenExtra)
    }
    TrackWordEncounters(encounterSource, chapter, engine, historySpans,
        canObserveReading, hints = historyHints, adaptive = adaptive)
    var automaticAiJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val currentAiSpans by androidx.compose.runtime.rememberUpdatedState(aiSpans)
    val pendingProposals = remember(validAiRows) { validAiRows.filter { it.state == "proposed" }.groupBy { it.block } }
    val aiObscured = revealHints || sheetOpen || chrome || bookNote != null || noteText != null
    val currentAiObscured by androidx.compose.runtime.rememberUpdatedState(aiObscured)
    DisposableEffect(book.entity.id, chapter, aiConfig.enabled, aiConfig.automatic, aiConfig.hasKey,
        aiConfig.consent, aiConfig.model, independent, aiConfig.useIndependentPro, aiConfig.useSelectivePro, appearance.esVariant, aiLifecycle) {
        onDispose { automaticAiJob?.cancel(); automaticAiJob = null }
    }
    LaunchedEffect(book.entity.id, chapter, aiSpans, mediaAiSpans.firstOrNull(), matcher, saved, names, aiConfig, automaticAi,
        userMeanings, appearance.esVariant, appearance.markContextSenses, aiLifecycle, aiObscured, aiReady, bookAiTerms, pendingProposals) {
        if (!supportedAi || !aiConfig.enabled || !automaticAi || !aiConfig.hasKey || !aiReady ||
            chapter == null || aiEngine == null || aiObscured ||
            aiSpans.isEmpty() || !aiLifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@LaunchedEffect
        if (mediaAiSpans.isEmpty()) kotlinx.coroutines.delay(300)
        // A new position cancels this waiter. A paid request already sent can still be saved.
        automaticAiJob?.join()
        // The visible paragraphs and the next ones go together (up to AiContext.BATCH words per request),
        // so the text arrives already corrected; the rest of the book is not prefetched.
        val fragments = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            fun eligible(fragment: AiFragment, block: ReaderBlock.Text, visible: IntRange, focus: IntRange?): AiFragment? {
                // Known single characters next to each other are often a name or a word the dictionary lacks (丽茹, 板筋).
                val pieces = AiContext.splitPieces(block)
                val learned = AiContext.bookTermSpans(block, bookAiTerms).map { it.first }
                val proposals = pendingProposals[fragment.block].orEmpty().mapTo(HashSet()) { it.termStart }
                val localSenses = if (aiEngine is ZhEngine) block.tokens.filter { it.contextMeaning != null }.mapTo(HashSet()) { it.start }
                    else emptySet()
                val familiar = if (aiEngine is ZhEngine && appearance.markContextSenses) block.tokens.asSequence()
                    .filter { it.start in visible && it.start !in localSenses && AiContext.canShiftChineseSense(it, aiEngine) &&
                        (matcher.isKnown(it.text) || it.text in saved) }
                    .sortedByDescending { focus != null && it.start in focus }
                    .take(AI_FAMILIAR_PER_BLOCK).map { it.start }.toSet() else emptySet()
                return AiContext.visibleTerms(fragment, visible, priority = pieces + familiar, focus = focus) { term ->
                    term.start !in localSenses && learned.none { it.first < term.end && it.last >= term.start } &&
                        (term.start in proposals || term.start in pieces || term.start in familiar ||
                            term.lemma !in saved && term.original !in names && term.lemma !in names &&
                            !matcher.isKnown(term.original) && !matcher.isKnown(term.lemma) && !aiEngine.isName(term.original))
                }
            }
            val activeCue = mediaAiSpans.firstOrNull()
            val visible = aiSpans.mapNotNull { span ->
                val block = chapter.blocks.getOrNull(span.block) as? ReaderBlock.Text ?: return@mapNotNull null
                AiContext.build(book.entity.id, chapter, span.block, aiResource, aiEngine, userMeanings,
                    appearance.esVariant.name, includeMissing = true, bookInfo = bookInfo)?.let { built ->
                    val focus = activeCue?.takeIf { it.block == span.block }?.let { it.start until it.end }
                    eligible(built, block, span.start until span.end, focus)
                }?.let { fragment -> fragment to { !currentAiObscured && currentAiSpans.any(span::overlaps) } }
            }
            val last = aiSpans.maxOfOrNull { it.block } ?: -1
            val ahead = if (last < 0) emptyList() else (last + 1 until chapter.blocks.size)
                .filter { (chapter.blocks[it] as? ReaderBlock.Text)?.let { b -> !b.heading && b.shown.isNotBlank() } == true }
                .take(AI_AHEAD).mapNotNull { bi ->
                    val block = chapter.blocks[bi] as ReaderBlock.Text
                    AiContext.build(book.entity.id, chapter, bi, aiResource, aiEngine, userMeanings,
                        appearance.esVariant.name, includeMissing = true, bookInfo = bookInfo)?.let { built ->
                        eligible(built, block, 0 until minOf(block.shown.length, AI_AHEAD_CHARS), null)
                    }?.let { fragment -> fragment to { !currentAiObscured && currentAiSpans.any { it.block == last } } }
                }
            visible + ahead
        }
        if (fragments.isEmpty()) return@LaunchedEffect
        val request = scope.launch { vm.checkAiGroup(fragments) }
        automaticAiJob = request
        request.join()
    }
    var manualAiJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    DisposableEffect(book.entity.id, chapter, aiConfig, userMeanings, appearance.esVariant, aiLifecycle) {
        onDispose { manualAiJob?.cancel(); manualAiJob = null }
    }
    fun checkManualAi(target: Selection) {
        if (chapter == null || aiEngine == null || !supportedAi || !aiConfig.enabled || !aiReady || manualAiJob?.isActive == true) return
        manualAiJob = scope.launch {
            try {
                val paragraph = chapter.blocks.getOrNull(target.block) as? ReaderBlock.Text ?: return@launch
                val start = paragraph.tokens.getOrNull(target.first)?.start ?: return@launch
                val end = paragraph.tokens.getOrNull(target.last)?.end ?: return@launch
                val fragment = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    AiContext.build(book.entity.id, chapter, target.block, aiResource, aiEngine, userMeanings,
                        appearance.esVariant.name, range = start until end, bookInfo = bookInfo)
                }
                if (fragment != null) vm.checkAi(fragment, automatic = false)
                else ai.repository.noticeWord(
                    AiWordLocation.book(book.entity.id, chapter.index, target.block, start, end, aiConfig.model, aiConfig.translationStrategy(aiLanguage)), when {
                    paragraph.text.length > AiContext.MAX_PARAGRAPH -> "Абзац слишком длинный для контекстной проверки (более ${AiContext.MAX_PARAGRAPH} символов)."
                    paragraph.heading -> "Проверка доступна для слов в тексте главы, кроме заголовков."
                    else -> "Не удалось подготовить выделение для проверки. Выбери слово или выражение без своего перевода."
                })
            } finally { manualAiJob = null }
        }
    }
    // Page mode exposes its controls to the bottom panel through these.
    var jumpToPage by remember { mutableStateOf<((Int) -> Unit)?>(null) }

    val highlightsHere = remember(highlights, chapter?.index) { highlights.filter { it.chapterIndex == chapter?.index }.groupBy { it.blockIndex } }
    // Words tapped in this chapter: they come first in its review.
    val tappedHere = remember(book.entity.id, chapter?.index) { androidx.compose.runtime.mutableStateMapOf<String, Pair<Int, Int>>() }
    val tappedSnapshot = tappedHere.keys.toSet()
    val summaryCandidates = readerWork(emptyList<ChapterSummary.Candidate>(), chapter, glossFor, known, saved, studying, names, appearance.chapterSummary, engine, matcher) {
        val eng = engine
        if (chapter == null || eng == null || !appearance.chapterSummary) emptyList()
        else ChapterSummary.collect(
            chapter, eng, glossFor, com.hanreader.app.Appearance.GLOSS_REPEATS,
            isKnown = { word, key -> key in known || (' ' !in key && matcher.isKnown(word)) },
            skip = { word, key -> key in saved || key in studying || word in names || key in names || VocabularyStats.isName(word, eng) }
        )
    }
    val summaryItems = readerWork(emptyList(), summaryCandidates, tappedSnapshot) {
        ChapterSummary.items(summaryCandidates, tappedSnapshot)
    }
    val paragraph: @Composable (ReaderBlock.Text, Int, IntRange?) -> Unit = { block, i, lines ->
        val boundsKey = "$i:${lines?.first}:${lines?.last}"
        DisposableEffect(encounterViewport, boundsKey) { onDispose {
            encounterViewport.bounds.remove(boundsKey); encounterViewport.lines.remove(boundsKey)
        } }
        val (hlMarked, hlNoted) = remember(block, highlightsHere[i]) { Highlights.tokens(block, highlightsHere[i]) }
        val dashed = remember(block, bookWide) { Highlights.bookTokens(block, bookWide) }
        RubyParagraph(
            modifier = Modifier.onGloballyPositioned { coordinates ->
                val bounds = i to androidx.compose.ui.geometry.Rect(coordinates.positionInWindow(), coordinates.size.toSize())
                if (encounterViewport.bounds[boundsKey] != bounds) encounterViewport.bounds[boundsKey] = bounds
            },
            onLines = { ranges -> if (encounterViewport.lines[boundsKey] != ranges) encounterViewport.lines[boundsKey] = ranges },
            dashed = dashed,
            onNote = { noteText = it; chrome = false },
            marked = hlMarked,
            noted = hlNoted,
            block = block,
            metrics = metrics,
            showPinyin = showPinyin,
            hidePinyinFor = if (showPinyin) hidePinyinFor else null,
            saved = if (free) emptySet() else studying,
            hideReading = if (pinyinFilter != null) {
                { token -> token.text in names || (!token.meaningMarked(meaningOnly) &&
                    pinyinFilter.hidePinyin(token.text, matcher.isDirectlyKnown(token), null)) }
            } else if (wantReading) {
                { token ->
                    val unknown = vocabulary?.unknown.orEmpty()
                    val key = if (token.jaReading == null) token.text else ContextRules.key(token.pinyin).substringBefore('/')
                    vocabulary == null || token.text !in hintableWords || token.text in names ||
                        (!token.meaningMarked(meaningOnly) && hideAdaptiveReading(
                            adaptivePage?.at(i, token), token.text in marked || key in marked,
                            token.text in unknown || key in unknown, appearance.restoreFailedReading))
                }
            } else null,
            selection = selection?.takeIf { it.block == i }?.let { it.first..it.last },
            colors = colors,
            onTap = { t ->
                chrome = false; highlight = null
                // A word highlighted in the whole book with a note: the note first (who this is).
                val note = if (t in dashed) Highlights.bookWideAt(bookWide, block, block.tokens[t].start, block.tokens[t].end)?.takeIf { it.note.isNotBlank() } else null
                if (note != null) bookNote = Triple(note, i, t) else {
                    val token = block.tokens[t]
                    val recall = !revealHints && token.phraseLemma == null && token.pinyin != com.hanreader.app.lang.IN_PHRASE &&
                        (appearance.gloss == GlossMode.OFF || historyHints?.isUnassisted(i, t, token) == true)
                    selection = Selection(i, t, t, directTap = true, recallOpportunity = recall, openedAt = System.currentTimeMillis())
                }
            },
            onRange = { a, b, done ->
                chrome = false; highlight = null
                selection = Selection(i, minOf(a, b), maxOf(a, b), phrase = true, done = done)
            },
            lines = lines,
            glossFor = glossesForMode(appearance.gloss, presentedGlosses),
            glossOnly = if (classicFade) glossTokens?.get(i) else null,
            blockIndex = i,
            unknownMarks = if (appearance.markUnknown) unknownSet else null,
            directlyKnown = matcher::isDirectlyKnown,
            hideKnownGloss = if (revealHints) null else hideKnownGloss,
            contextSenseStarts = contextualSenses[i]?.keys.orEmpty(),
            familiarity = familiarity.takeIf { appearance.colorUnknownByHistory },
            noMarks = remember(block, names, engine) { engine?.let { VocabularyStats.nameTokens(block, names, it) } ?: emptySet() },
            recommendedMarks = if (appearance.markRecommended) recommendedSet else null,
            highlight = highlight?.takeIf { it.chapter == chapter?.index && it.block == i }?.let { h ->
                val first = block.tokens.indexOfFirst { it.end > h.start }
                val last = block.tokens.indexOfLast { it.start < h.end }
                if (first in 0..last) first..last else null
            },
            spoken = readAloud.audible?.takeIf { it.chapter == chapter?.index && it.block == i }?.let { speech ->
                tokensOf(block, readAloud.word ?: (speech.start until speech.end))
            } ?: mediaSpoken?.takeIf { it.first == i && !readAloud.active }?.let { tokensOf(block, it.second) },
            spokenWord = if (readAloud.active) readAloud.word != null else mediaSpoken?.third == true
        )
    }

    // ---- reading aloud: next chapter, following the voice, stopping in the background ----
    val startListening: (() -> Unit)? = if (chapter == null || book.loading || book.error != null) null else ({
        val spoken = readAloud.current?.takeIf { readAloud.active && it.chapter == chapter.index }
        val visible = encounterSpans.firstOrNull()
        val here = book.entity.takeIf { it.chapterIndex == chapter.index }
        val block = spoken?.block ?: visible?.block ?: here?.blockIndex ?: 0
        val char = spoken?.start ?: visible?.start ?: here?.charOffset ?: 0
        if (playback.playing) playback.pause()
        if (readAloud.startListening(chapter, block, char)) {
            chrome = false
            revealHints = false
        } else {
            android.widget.Toast.makeText(context, "В разделе нет текста для озвучки", android.widget.Toast.LENGTH_SHORT).show()
        }
    })
    val voiceNav = voiceNavigation(readAloud, playback, timeline, mediaBlocks, chapter, encounterSpans,
        book.entity, scrollToSpeech, { ch, b, c -> vm.goToChapter(ch, block = b, char = c) }, { chrome = false })
    readAloud.onChapterEnd = {
        val c = chapter
        com.hanreader.app.TtsLog.add("SCREEN", "конец главы: на экране глава ${c?.index} из $chapterCount" +
            if (c != null && c.index < chapterCount - 1) ", загружаю ${c.index + 1}" else ", книга кончилась")
        if (c != null && c.index < chapterCount - 1) vm.goToChapter(c.index + 1) else readAloud.stop()
    }
    // A new chapter on screen while reading (the previous one ended, or the reader went there): read it from its position.
    LaunchedEffect(chapter?.index) {
        val c = chapter ?: return@LaunchedEffect
        if (readAloud.active && readAloud.chapterIndex != c.index) {
            com.hanreader.app.TtsLog.add("SCREEN", "на экране глава ${c.index}, читалась ${readAloud.chapterIndex}: " +
                if (readAloud.playing) "читаю новую" else "стоп (на паузе)")
            if (!readAloud.playing) readAloud.stop()
            else {
                val here = book.entity.chapterIndex == c.index
                readAloud.start(c, if (here) book.entity.blockIndex else 0, if (here) book.entity.charOffset else 0)
            }
        }
    }
    suspend fun followSpeech(speech: Spoken?) {
        speech ?: return
        if (speech.chapter != chapter?.index) return
        val char = readAloud.confirmedOffset ?: speech.start
        scrollToSpeech?.invoke(speech.block, char)
    }
    LaunchedEffect(readAloud.audible, readAloud.confirmedOffset, readAloud.playing, scrollToSpeech, voiceNav.follow) {
        if (voiceNav.follow && readAloud.playing) followSpeech(readAloud.audible)
    }
    val mediaCue = timeline?.sentences?.getOrNull(playback.sentence)
    // Chapter loading follows sentence changes. Word updates only move within the loaded chapter.
    LaunchedEffect(playback.sentence, playback.playing, scrollToSpeech, voiceNav.follow) {
        if (!voiceNav.follow || !playback.playing) return@LaunchedEffect
        val cue = mediaCue ?: return@LaunchedEffect
        val c = chapter ?: return@LaunchedEffect
        if (cue.chapter != c.index) vm.goToChapter(cue.chapter, block = cue.paragraph, char = cue.span.start)
    }
    LaunchedEffect(mediaCue, playback.followOffset, playback.playing, chapter, scrollToSpeech, voiceNav.follow) {
        if (!voiceNav.follow || !playback.playing) return@LaunchedEffect
        val cue = mediaCue ?: return@LaunchedEffect
        if (cue.chapter == chapter?.index) {
            val char = playback.followOffset ?: cue.span.start
            mediaBlocks.getOrNull(cue.paragraph)?.let { scrollToSpeech?.invoke(it, char) }
        }
    }
    fun pauseForJump() {
        resumeAfterSheet = false
        resumeMediaAfterSheet = false
        if (readAloud.playing) readAloud.pause()
        if (playback.playing) playback.pause()
    }
    val pauseSpeechForNavigation = { if (voiceNav.follow) pauseForJump() }

    fun jump(toChapter: Int, toBlock: Int, toChar: Int = 0, returning: Boolean = false, bookmark: String? = null) {
        val cur = chapter ?: return
        if (toChapter == cur.index && blockJump == null) return
        returnPath = if (returning) returnPath.dropLast(1) else returnPath.beforeJump(
            visibleAnchor(book.returnPoint(), cur.index, encounterSpans),
            ReaderReturnPoint(toChapter, toBlock, toChar)
        )
        if (voiceNav.follow || toChapter != cur.index) pauseForJump()
        chrome = false
        if (toChapter == cur.index) blockJump?.invoke(toBlock, toChar) else vm.goToChapter(toChapter, block = toBlock, char = toChar, bookmark = bookmark)
    }
    val chapterBookmarks = bookmarks.filter { it.chapterIndex == chapter?.index }
    val pageBookmark = chapterBookmarks.firstOrNull { it.blockIndex in progress.firstBlock..progress.lastBlock }

    // The player panel takes the top of the screen; the text starts below it.
    var mediaPanelHeight by remember { mutableStateOf(0.dp) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val textBars = if (timeline == null || readAloud.active) bars else PaddingValues(
        start = bars.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
        top = bars.calculateTopPadding() + mediaPanelHeight,
        end = bars.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
        bottom = bars.calculateBottomPadding()
    )
    Box(Modifier.fillMaxSize().background(scheme.background).onGloballyPositioned { encounterViewport.viewport = it.boundsInWindow() }) {
        when {
            book.error != null || chapter == null || book.loading && loadingState?.keepContent != true -> {
                val initial = remember(book.entity.id) { ReaderLoadState(ReaderLoadStage.CHAPTER) }
                ReaderLoadingPanel(loadingState ?: initial.copy(failure = if (book.error != null) ReaderLoadFailure.CHAPTER else null),
                    onCancel = { vm.closeBook(); onClose() }, onRetry = vm::retryLoading, onSaveReport = saveLoadingReport)
            }
            appearance.mode == ReadingMode.PAGES -> PagedChapter(
                vm = vm,
                book = book,
                chapter = displayChapter ?: chapter,
                metrics = metrics,
                colors = colors,
                appearance = appearance,
                showPinyin = showPinyin,
                hidePinyinFor = hidePinyinFor,
                showBanner = false,
                glossFor = glossFor,
                banner = {
                    if (engine != null && coverage != null && coverage.total > 0) {
                        KnownIndicator(coverage.percent, coverage.unknownDistinct, if (appearance.markRecommended) recommended.size else 0) { showPrepare = true }
                    }
                },
                paragraph = paragraph,
                bars = textBars,
                speed = speed,
                keysEnabled = appearance.volumeKeys && !sheetOpen,
                onSummary = if (appearance.chapterSummary && !chrome && !readAloud.active && !sheetOpen)
                    ({ summaryOpen = summaryItems }) else null,
                onTapCenter = { chrome = !chrome },
                onAnyTap = { if (chrome) { chrome = false; true } else false },
                onProgress = { progress = it },
                registerJump = { jumpToPage = it },
                registerBlockJump = { blockJump = it },
                registerSpeechScroll = { scrollToSpeech = it },
                registerNextSpeechPageStart = { readAloud.nextSpeechPageStart = it },
                bookmarkedBlocks = chapterBookmarks.map { it.blockIndex }.toSet(),
                onCancelLoading = { vm.closeBook(); onClose() }, onSaveLoadingReport = saveLoadingReport,
                hideRunningHeader = readAloud.active && !chrome,
                onManualNavigation = pauseSpeechForNavigation
            )
            else -> ScrollChapter(
                vm = vm,
                book = book,
                chapter = displayChapter ?: chapter,
                appearance = appearance,
                emPx = metrics.emWidth.toFloat(),
                paragraph = paragraph,
                bars = textBars,
                speed = speed,
                banner = {
                    if (engine != null && coverage != null && coverage.total > 0) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            KnownIndicator(coverage.percent, coverage.unknownDistinct, if (appearance.markRecommended) recommended.size else 0) { showPrepare = true }
                        }
                    }
                },
                footer = {
                    if (appearance.chapterSummary) {
                        Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                            ChapterSummaryPlaque(summaryItems) { summaryOpen = summaryItems }
                        }
                    }
                    ChapterFooter(
                        chapter = chapter, matcher = matcher, names = names, engine = engine, count = chapterCount,
                        engineMs = engine?.loadMs,
                        onPrev = { pauseForJump(); vm.goToChapter(chapter.index - 1) },
                        onNext = { pauseForJump(); vm.goToChapter(chapter.index + 1) }
                    )
                },
                onTap = { chrome = !chrome },
                onProgress = { progress = it },
                registerJump = { jumpToPage = it },
                registerBlockJump = { blockJump = it },
                registerSpeechScroll = { scrollToSpeech = it },
                encounterViewport = encounterViewport,
                playerVisible = readAloud.active && !chrome,
                onManualNavigation = pauseSpeechForNavigation
            )
        }

        if (timeline != null && !readAloud.active) {
            val screenHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
            com.hanreader.app.media.MediaPanel(
                voiceNav = voiceNav,
                playback = playback,
                video = timeline.book.video,
                maxVideoHeight = screenHeight * 0.35f,
                onRelink = { relinkMedia.launch(arrayOf("audio/*", "video/*")) },
                onUserSeek = { chrome = false },
                originalTranscript = timeline.book.originalTranscript,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = bars.calculateTopPadding())
                    .onSizeChanged { size -> with(density) { size.height.toDp() }.let { if (it != mediaPanelHeight) mediaPanelHeight = it } }
            )
        }

        // ---- the menu over the text ----
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut()) {
            // Measure the lower controls in the space left by the top bar, also in landscape
            // and with enlarged system type. Both panels can scroll independently.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = this@BoxWithConstraints.maxHeight * .55f).background(scheme.surface)
                            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top)).verticalScroll(rememberScrollState())
                    ) {
                        ReaderTopBar(
                            onCollapse = { chrome = false },
                            voiceNav = voiceNav,
                            title = chapter?.title ?: book.entity.title,
                            subtitle = book.entity.title,
                            pinyinMode = pinyinMode,
                            onBack = onClose,
                            onToc = { showToc = true },
                            onPinyin = vm::setPinyinMode,
                            appearanceOpen = showAppearance,
                            onAppearance = { showAppearance = true },
                            reading = readAloud.active,
                            onReadAloud = {
                                val c = chapter
                                if (readAloud.active) readAloud.stop()
                                else if (c != null) {
                                    val visible = encounterSpans.firstOrNull()
                                    val here = book.entity.chapterIndex == c.index
                                    val block = visible?.block ?: if (here) book.entity.blockIndex else 0
                                    val char = visible?.start ?: if (here) book.entity.charOffset else 0
                                    if (playback.playing) playback.pause()
                                    readAloud.start(c, block, char)
                                    chrome = false
                                }
                            },
                            bookmarked = pageBookmark != null,
                            onBookmark = {
                                val c = chapter ?: return@ReaderTopBar
                                val existing = pageBookmark
                                if (existing != null) vm.removeBookmark(existing.id) else {
                                    val at = visibleAnchor(book.returnPoint(), c.index, encounterSpans)
                                    vm.addBookmark(c, at.block, at.charOffset)
                                }
                            }
                        )
                        HorizontalDivider(color = scheme.outlineVariant)
                    }
                    ReaderBottomPanel(
                        onScene = chapter?.let { current -> {
                            scene = readingScene(current, encounterSpans, names)
                            chrome = false
                        } },
                        bookVoiceLabel = voiceNav.bookSource,
                        onRecording = if (timeline != null && !readAloud.active && playback.canListenWithoutText)
                            ({ if (!readAloud.active) { chrome = false; playback.listenWithoutText() } }) else null,
                        progress = progress,
                        chapterIndex = chapter?.index ?: 0,
                        chapterCount = chapterCount,
                        coverage = coverage,
                        appearance = appearance,
                        onJump = { target ->
                            highlight = null
                            if (jumpToPage != null) chapter?.let {
                                returnPath = returnPath.beforeJump(visibleAnchor(book.returnPoint(), it.index, encounterSpans))
                            }
                            pauseSpeechForNavigation()
                            jumpToPage?.invoke(target)
                        },
                        onPrevChapter = { chapter?.let { if (it.index > 0) { highlight = null; jump(it.index - 1, 0) } } },
                        onNextChapter = { chapter?.let { if (it.index < chapterCount - 1) { highlight = null; jump(it.index + 1, 0) } } },
                        onToc = { showToc = true },
                        onPrepare = { showPrepare = true },
                        onBookWriting = if (displayChapter != null && aiEngine is ZhEngine && !book.loading) ({
                            writing = BookWritingRequest(book.entity, displayChapter, historySpans, aiEngine,
                                userMeanings, validAiRows, names, known, saved, trackHistory)
                            chrome = false
                        }) else null,
                        onListening = startListening
                    )
                }
            }
        }
        val back = returnPath.lastOrNull()
        if (back != null && !chrome && !sheetOpen && undo == null && (!readAloud.active || readAloud.message.isEmpty())) {
            ReturnPill(
                section = back.chapter + 1,
                onReturn = { highlight = null; jump(back.chapter, back.block, back.charOffset, returning = true) },
                onDismiss = { returnPath = emptyList() },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bars).padding(bottom = 36.dp)
            )
        }
        // A chapter well below comfortable reading: offer to prepare its words, once, for a few seconds.
        val cov = coverage
        val hasRoomForSuggestion = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= 480
        val hard = hasRoomForSuggestion && !free && chapter != null && cov != null && cov.total >= 50 && cov.percent < 90 && chapter.index !in hardShown
        LaunchedEffect(chapter?.index, hard) {
            if (hard) { delay(9_000); chapter?.let { hardShown = hardShown + it.index } }
        }
        if (hard && !chrome && back == null && !readAloud.active && !sheetOpen && undo == null) {
            HardChapterPill(
                percent = cov.percent,
                onPrepare = { chapter?.let { hardShown = hardShown + it.index }; showPrepare = true },
                onDismiss = { chapter?.let { hardShown = hardShown + it.index } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bars).padding(bottom = 36.dp, start = 16.dp, end = 16.dp)
            )
        }
        if (readAloud.active && !chrome) {
            ReadAloudBar(
                readAloud,
                voiceNav = voiceNav,
                onSeek = { if (voiceNav.follow && !readAloud.playing) scope.launch { followSpeech(readAloud.current) } },
                onListening = startListening,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = bars.calculateTopPadding())
                    .padding(horizontal = 8.dp).height(HEADER_H)
            )
            ReadAloudMessage(readAloud, Modifier.align(Alignment.BottomCenter).padding(bars))
        }
        val pending = undo
        if (pending != null && !sheetOpen && !chrome) {
            LaunchedEffect(pending) { delay(5_000); undo = null }
            Snackbar(Modifier.align(Alignment.BottomCenter).padding(bars), action = {
                TextButton(onClick = { undo = null; pending.second() }) { Text("Отменить") }
            }) { Text("Отметка · ${pending.first}", maxLines = 1) }
        }
    }

    // Keep the reader mounted so closing the exercise returns to the very same page or scroll offset.
    writing?.let { request ->
        BookWritingDialog(request, speaker) { writing = null }
    }
    val sumEngine = engine
    val sumItems = summaryOpen
    if (sumItems != null && chapter != null && sumEngine != null) {
        val summaryChapter = displayChapter ?: chapter
        val summaryMeanings = remember(book.entity.id, summaryChapter, sumEngine, userMeanings, validAiRows) {
            ChapterMeanings(book.entity.id, summaryChapter, sumEngine, userMeanings, validAiRows)
        }
        ChapterSummarySheet(
            chapter = summaryChapter, items = sumItems, engine = sumEngine, percent = coverage?.takeIf { it.total > 0 }?.percent,
            meanings = summaryMeanings, tappedAt = tappedHere.toMap(),
            onKnown = vm::setKnown,
            onSave = { item, group, translation, sentence, done ->
                val token = (summaryChapter.blocks[group?.block ?: item.block] as? ReaderBlock.Text)?.tokens?.let { tokens ->
                    if (group != null) tokens.firstOrNull { it.start == group.start } else tokens.getOrNull(item.token)
                }
                val pinyin = if (sumEngine is ZhEngine) (group?.reading ?: token?.pinyin)?.takeIf { it.isNotBlank() }
                    else if (sumEngine is com.hanreader.app.ja.JaEngine && token != null) sumEngine.lemmaReading(token)
                    else token?.jaReading?.takeIf { token.text == item.key }
                vm.saveWord(ReaderSave(
                    word = item.key, reading = pinyin ?: sumEngine.reading(item.key).orEmpty(), translation = translation, sentence = sentence,
                    bookId = book.entity.id, bookTitle = book.entity.title, chapterIndex = chapter.index, chapterTitle = chapter.title
                ), done)
            },
            onHelp = { summaryOpen = null; chrome = false; revealHints = true },
            onChangeBook = {
                summaryOpen = null
                vm.suggestAfter = book.entity.id
                onClose()
            },
            onDismiss = { summaryOpen = null }
        )
    }
    val prepEngine = engine
    if (showPrepare && chapter != null && prepEngine != null) {
        PrepareChapterSheet(vm, book, chapter, prepEngine, names = names, shown = displayChapter ?: chapter, aiRows = validAiRows,
            onDismiss = { showPrepare = false })
    }

    if (showVoiceSettings) ReaderVoiceSettings(readAloud, playback) { showVoiceSettings = false }
    if (showAppearance) {
        AppearanceSheet(
            onDismiss = { showAppearance = false },
            onVoice = { showAppearance = false; showVoiceSettings = true },
            onRevealHints = { showAppearance = false; chrome = false; revealHints = true },
            levelText = readerLevel?.let { it.title + if (it.auto) " — определён автоматически" else " — выбран в библиотеке" }
        )
    }

    if (showToc) {
        NavigationSheet(
            vm = vm,
            book = book,
            bookmarks = bookmarks,
            onDismiss = { showToc = false },
            onEntities = { showToc = false; knowledgeEntry = null; showKnowledge = true },
            onChapter = { index ->
                showToc = false
                selection = null
                highlight = null
                jump(index, 0)
            },
            onBookmark = { b ->
                showToc = false
                highlight = null
                val char = if (chapter?.index == b.chapterIndex)
                    chapter.blocks.getOrNull(b.blockIndex).bookmarkOffset(b.snippet) else 0
                jump(b.chapterIndex, b.blockIndex, char, bookmark = b.snippet)
            },
            onRemoveBookmark = { vm.removeBookmark(it.id) },
            highlights = highlights,
            onHighlight = { h ->
                showToc = false
                highlight = null
                // A highlight of the whole book has no one place to open.
                if (h.chapterIndex >= 0) jump(h.chapterIndex, h.blockIndex, h.startChar)
                else bookNote = Triple(h, -1, -1)
            },
            onRemoveHighlight = { vm.removeHighlight(it.id) },
            onExport = {
                val md = Highlights.markdown(book.entity.title, book.entity.author, highlights)
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, book.entity.title + " — выделения")
                    putExtra(android.content.Intent.EXTRA_TEXT, md)
                }
                runCatching { context.startActivity(android.content.Intent.createChooser(send, "Экспорт выделений")) }
            },
            onHit = { h ->
                showToc = false
                highlight = h
                jump(h.chapter, h.block, h.start)
            }
        )
    }

    scene?.let { ReaderSceneSheet(it) { scene = null } }

    if (showKnowledge) BookKnowledgeSheet(vm, book, highlights,
        initialEntry = knowledgeEntry,
        onDismiss = { showKnowledge = false },
        onQuote = { h ->
            showKnowledge = false
            selection = null
            highlight = SearchHit(h.chapterIndex, h.chapterTitle, h.blockIndex, h.startChar, h.endChar, h.text, h.text.indices)
            jump(h.chapterIndex, h.blockIndex, h.startChar)
        },
        onExport = { entries ->
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_SUBJECT, book.entity.title + " — люди и понятия")
                putExtra(android.content.Intent.EXTRA_TEXT, BookKnowledge.markdown(book.entity.title, book.entity.author, entries))
            }
            runCatching { context.startActivity(android.content.Intent.createChooser(send, "Экспорт записей")) }
        })

    val sel = selection
    val block = sel?.let { chapter?.blocks?.getOrNull(it.block) as? ReaderBlock.Text }
    val eng = engine
    val entityMatch = if (sel != null && block != null) EntityLinks.at(bookWide, block, block.tokens[sel.first].start, block.tokens[sel.last].end) else null
    val entityControls: @Composable () -> Unit = {
        if (sel != null && block != null && chapter != null) {
            val selectedText = block.shown.substring(block.tokens[sel.first].start, block.tokens[sel.last].end)
            val local = Highlights.at(highlights, chapter.index, sel.block, block.tokens[sel.first].start, block.tokens[sel.last].end)
            EntityLinksPanel(highlights, entityMatch?.entry, selectedText, entityMatch?.automatic == true,
                onLink = { text, id, done -> vm.linkEntity(text, id, local?.note.orEmpty(), done) }, onUnlink = vm::unlinkEntity, onUseSaved = vm::linkSavedEntity,
                canUnlink = entityMatch?.let { EntityLinks.key(it.spelling) == EntityLinks.key(selectedText) } == true)
            val quoteTarget = WikiNoteTarget(book.entity.id, chapter.index, chapter.title, sel.block,
                block.tokens[sel.first].start, block.tokens[sel.last].end, selectedText,
                ChapterBuilder.sentence(block.shown, block.tokens[sel.first].start, block.tokens[sel.last].end))
            EntityQuoteAction(bookWide, entityMatch?.entry) { id -> vm.saveEntityQuote(quoteTarget, id) }
        }
    }
    val openWikipedia: () -> Unit = {
        if (sel != null && block != null && chapter != null) {
            val start = block.tokens[sel.first].start
            val end = block.tokens[sel.last].end
            wikiTarget = WikiNoteTarget(book.entity.id, chapter.index, chapter.title, sel.block, start, end,
                block.shown.substring(start, end), ChapterBuilder.sentence(block.shown, start, end), entityMatch?.entry?.text ?: block.shown.substring(start, end))
            selection = null
        }
    }
    wikiTarget?.let { target ->
        WikipediaSheet(target, com.hanreader.app.lang.Languages.current.tag, vm.wikipedia,
            engine = eng, known = known, meanings = userMeanings, onKnown = vm::setKnown, studying = studying, levelMark = levelMark, pinyinMode = pinyinMode, onPinyinMode = vm::setPinyinMode,
            onSave = { article, definition -> vm.saveWikipediaNote(target, article, definition) },
            onDismiss = { wikiTarget = null })
    }
    // A long press on one word is the same as a tap on it.
    val asWord = sel != null && block != null && sel.phrase && sel.done && sel.first == sel.last && block.tokens[sel.first].kind == TokenKind.HAN
    if (sel != null && block != null && chapter != null && sel.phrase && sel.done && !asWord) {
        val start = block.tokens[sel.first].start
        val end = block.tokens[sel.last].end
        val text = block.shown.substring(start, end)
        PhraseSheet(
            text = text,
            reading = if (com.hanreader.app.lang.Languages.current.tag == "en-US") "" else
                block.tokens.subList(sel.first, sel.last + 1).filter { it.kind == TokenKind.HAN }.joinToString(" ") { it.pinyin },
            highlight = entityMatch?.entry ?: Highlights.at(highlights, chapter.index, sel.block, start, end),
            canWiden = Highlights.sentence(block, sel.first, sel.last) != sel.first..sel.last,
            onSentence = { val r = Highlights.sentence(block, sel.first, sel.last); selection = sel.copy(first = r.first, last = r.last) },
            onColor = { color, existing, whole ->
                if (existing != null) vm.updateHighlight(existing.copy(color = color))
                else if (whole) vm.addBookHighlight(block.shown.substring(start, end), color)
                else vm.addHighlight(chapter, sel.block, start, end, color)
            },
            onWholeBook = { h, on -> moveHighlight(vm, h, on, chapter, sel.block, start, end) },
            onNote = { h, note -> vm.updateHighlight(h.copy(note = note)) },
            onRemove = { vm.removeHighlight(it.id); selection = null },
            onDismiss = { selection = null },
            onWikipedia = openWikipedia,
            entityPanel = entityControls,
            aiExplain = if (supportedAi) { {
                if (eng != null && !block.heading && aiRefinable(text)) {
                    val location = AiWordLocation.book(book.entity.id, chapter.index, sel.block, start, end, aiConfig.model, aiConfig.translationStrategy(aiLanguage))
                    val feedback by ai.repository.wordFeedback.collectAsState()
                    val usage by ai.repository.usage.collectAsState()
                    val row = validAiRows.firstOrNull {
                        it.block == sel.block && it.start == start && it.end == end &&
                            (it.state != "checked" || it.termStart == start && it.termEnd == end)
                    }
                    val enabled = aiConfig.enabled && aiConfig.consent && aiConfig.hasKey
                    val checking = feedback.isChecking(location)
                    val limited = usage.requests >= aiConfig.limit
                    val manual = remember(block, sel, userMeanings, eng, book.entity.id, chapter.index) {
                        block.tokens.subList(sel.first, sel.last + 1).any { token ->
                            token.kind == TokenKind.HAN &&
                                AiContext.manual(book.entity.id, chapter.index, sel.block, token, eng, userMeanings) != null
                        }
                    }
                    AiWordControls(row, enabled, aiBusy || checking || !aiReady || manualAiJob != null, limited, manual,
                        onCheck = { checkManualAi(sel) },
                        onState = { check, state -> scope.launch { ai.repository.setState(check.cacheKey, state, independent) } },
                        status = aiWordStatus(row, enabled, checking, feedback.error(location), automaticAi, limited, manual))
                }
                com.hanreader.app.ai.AiExplainPanel(com.hanreader.app.lang.Languages.current.tag, appearance.esVariant.name,
                    text, block.shown, focus = text, focusRange = start until end, contextAi = ai,
                    bookInfo = bookInfo, chapter = chapter, blockIndex = sel.block)
            } } else null
        )
    }
    bookNote?.let { (record, bi, t) ->
        val h = bookWide.firstOrNull { it.id == record.id }?.let { EntityLinks.root(it, bookWide) } ?: record
        ModalBottomSheet(onDismissRequest = { bookNote = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(Highlights.color(h.color)))
                    Spacer(Modifier.width(8.dp))
                    Text(h.text, style = MaterialTheme.typography.titleMedium, fontFamily = WordFont)
                }
                var editingNote by remember(h.id) { mutableStateOf(false) }
                var sharedNote by remember(h.id) { mutableStateOf(h.note) }
                if (editingNote) {
                    OutlinedTextField(sharedNote, { sharedNote = it }, label = { Text("Общая заметка") }, modifier = Modifier.fillMaxWidth(), maxLines = 8)
                    TextButton(onClick = { vm.updateHighlight(h.copy(note = sharedNote)); editingNote = false }) { Text("Сохранить общую заметку") }
                } else {
                    Text(h.note, style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = { sharedNote = h.note; editingNote = true }) { Text("Изменить общую заметку") }
                }
                val selectedBlock = chapter?.blocks?.getOrNull(bi) as? ReaderBlock.Text
                if (selectedBlock != null) {
                    val spelling = selectedBlock.tokens.getOrNull(t)?.text.orEmpty()
                    val match = selectedBlock.tokens.getOrNull(t)?.let { EntityLinks.at(bookWide, selectedBlock, it.start, it.end) }
                    EntityLinksPanel(highlights, match?.entry ?: h, spelling, match?.automatic == true,
                        onLink = { text, id, done -> vm.linkEntity(text, id, "", done) }, onUnlink = vm::unlinkEntity, onUseSaved = vm::linkSavedEntity,
                        onChanged = { bookNote = null },
                        canUnlink = match?.let { EntityLinks.key(it.spelling) == EntityLinks.key(spelling) } == true)
                    selectedBlock.tokens.getOrNull(t)?.let { token ->
                        val range = match?.tokens
                        val start = range?.let { selectedBlock.tokens[it.first].start } ?: token.start
                        val end = range?.let { selectedBlock.tokens[it.last].end } ?: token.end
                        val target = WikiNoteTarget(book.entity.id, chapter!!.index, chapter.title, bi, start, end,
                            selectedBlock.shown.substring(start, end), ChapterBuilder.sentence(selectedBlock.shown, start, end))
                        EntityQuoteAction(bookWide, match?.entry ?: h) { id -> vm.saveEntityQuote(target, id) }
                    }
                } else EntityLinksPanel(highlights, h, h.text, false,
                    onLink = { text, id, done -> vm.linkEntity(text, id, "", done) }, onUnlink = vm::unlinkEntity, onUseSaved = vm::linkSavedEntity,
                    onChanged = { bookNote = null })
                Text(Highlights.BOOK_WIDE_TITLE, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { bookNote = null; knowledgeEntry = h.id; showKnowledge = true }) { Text("Открыть запись и сохранённые фрагменты") }
                if (bi >= 0 && t >= 0) TextButton(onClick = { bookNote = null; selection = Selection(bi, t, t) }, contentPadding = PaddingValues(0.dp)) {
                    Text("Карточка слова · изменить заметку")
                }
            }
        }
    }
    noteText?.let { text ->
        ModalBottomSheet(onDismissRequest = { noteText = null }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Сноска", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    if (sel != null && block != null && eng != null && chapter != null && (!sel.phrase || asWord)) {
        val start = block.tokens[sel.first].start
        val end = block.tokens[sel.last].end
        val wordLocation = AiWordLocation.book(book.entity.id, chapter.index, sel.block, start, end, aiConfig.model, aiConfig.translationStrategy(aiLanguage))
        val feedback by ai.repository.wordFeedback.collectAsState()
        val usage by ai.repository.usage.collectAsState()
        val target = block.tokens.getOrNull(historyHeadIndex(block.tokens, sel.first))
        val unit = remember(target, eng, adaptive) {
            if (adaptive && target != null) adaptiveRequestKey(block.tokens, sel.first, eng) else null
        }
        if (sel.first == sel.last && target != null) LaunchedEffect(chapter.index, sel.block, start, end) {
            if (unit != null) requests.request(unit, ReadingPlace(chapter.index, sel.block, target.start))
            val key = ChapterSummary.keyOf(target, eng)
            if (!key.isNullOrBlank()) tappedHere[key] = sel.block to target.start
        }
        // A detached word inside a phrasal verb has its own mark. Never apply it to the phrase.
        fun markHere(word: String, value: Boolean?) {
            if (unit != null && target != null && word == adaptiveUnit(target, eng)) requests.markKnown(unit, value)
        }
        WordSheet(
            recordLookup = { card ->
                RecordWordLookup(encounterSource, chapter, eng, WikiVisibleSpan(sel.block, start, end),
                    adaptive = adaptive, card = card)
            },
            hereKeyAt = { offset -> ContextMeanings.here(book.entity.id, chapter.index, sel.block, offset) },
            compact = appearance.compactDictionary && sel.directTap && sel.first == sel.last,
            adaptive = adaptive,
            onWikipedia = openWikipedia,
            entityPanel = entityControls,
            selection = sel,
            clearThroughChinese = sel.first == sel.last && "${sel.block}:$start" in clearPlaces,
            grammarHistory = remember(trackHistory, eng, context) {
                val dao = com.hanreader.app.LexiconDatabase.get(context).wordHistoryDao()
                ({ lemma: String -> dao.contexts(eng.info.tag, lemma) }).takeIf { trackHistory }
            },
            wordFamiliarity = if (sel.first == sel.last) familiarity[block.tokens[sel.first].text] else null,
            markedContextSense = sel.first == sel.last && contextualSenses[sel.block]?.containsKey(start) == true,
            studyPanel = { cardWord, here, sentence ->
                cardsByWord[cardWord]?.let { entries ->
                    val token = block.tokens[sel.first]
                    val related = adaptiveCardsForSense(token, entries, here, eng.info.tag)
                    val match = related.singleOrNull()?.takeIf { compatibleReading(token, it) }
                    // The tap records visibility for one lexical unit only. A wider dictionary
                    // or AI expression cannot inherit an independent answer from the tapped word.
                    val independent = sel.recallOpportunity && cardWord.none(Char::isWhitespace) &&
                        cardWord == adaptiveUnit(token, eng)
                    StudyWordPanel(entries, here, sentence, match, independent, sel.openedAt, vm::reviewInText)
                }
            },
            writingCards = cardsByWord,
            block = block,
            engine = eng,
            saved = saved,
            known = known,
            isKnown = matcher::isKnown,
            markOf = vm::knownMark,
            speaker = speaker,
            appearance = appearance,
            temporaryHelp = revealHints,
            onSelectiveReading = { vm.setPinyinMode(PinyinMode.UNKNOWN) },
            bookVoiceLabel = voiceNav.source,
            onMeaningOnly = { word ->
                val previous = unit?.let { requests.markFor(it) }
                undo = null
                markHere(word, true)
                revealHints = false
                vm.markMeaningWithUndo(word) { old, next ->
                    undo = word to { vm.undoMark(old, next) { markHere(word, previous) } }
                }
            },
            onKnown = { word, value ->
                val previous = unit?.let { requests.markFor(it) }
                undo = null
                markHere(word, value)
                if (value) {
                    revealHints = false
                    vm.markWithUndo(word) { old, next ->
                        undo = word to { vm.undoMark(old, next) { markHere(word, previous) } }
                    }
                } else vm.setKnown(word, false)
            },
            onClearKnown = { word -> undo = null; markHere(word, null); vm.clearKnown(word) },
            highlight = entityMatch?.entry ?: Highlights.at(highlights, chapter.index, sel.block, block.tokens[sel.first].start, block.tokens[sel.last].end),
            onHighlight = { color, existing, whole ->
                val start = block.tokens[sel.first].start
                val end = block.tokens[sel.last].end
                if (existing != null) vm.updateHighlight(existing.copy(color = color))
                else if (whole) vm.addBookHighlight(block.shown.substring(start, end), color)
                else vm.addHighlight(chapter, sel.block, start, end, color)
            },
            onHighlightWholeBook = { h, on -> moveHighlight(vm, h, on, chapter, sel.block, block.tokens[sel.first].start, block.tokens[sel.last].end) },
            onNote = { h, note -> vm.updateHighlight(h.copy(note = note)) },
            onRemoveHighlight = { vm.removeHighlight(it.id) },
            aiCheck = validAiRows.firstOrNull { it.block == sel.block && it.start <= start && it.end >= end && it.state == "accepted" }
                ?: validAiRows.firstOrNull { it.block == sel.block && it.start <= start && it.end >= end && it.state != "checked" }
                ?: validAiRows.firstOrNull { it.block == sel.block && it.termStart == start && it.termEnd >= end },
            aiAvailable = supportedAi,
            aiEnabled = aiConfig.enabled && aiConfig.consent && aiConfig.hasKey,
            aiBusy = aiBusy || manualAiJob != null || !aiReady,
            aiChecking = feedback.isChecking(wordLocation),
            aiMessage = feedback.error(wordLocation),
            aiAutomatic = automaticAi,
            aiLimitReached = usage.requests >= aiConfig.limit,
            onAiCheck = { checkManualAi(sel) },
            onAiState = { row, state -> scope.launch { ai.repository.setState(row.cacheKey, state, independent) } },
            aiExplain = {
                com.hanreader.app.ai.AiExplainPanel(com.hanreader.app.lang.Languages.current.tag, appearance.esVariant.name,
                    ChapterBuilder.sentence(block.shown, start, end), block.shown, focus = block.shown.substring(start, end),
                    label = "Объяснить предложение", contextAi = ai, focusRange = start until end, bookInfo = bookInfo,
                    chapter = chapter, blockIndex = sel.block,
                    useGloss = { range, gloss, model ->
                        val fragment = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            AiContext.build(book.entity.id, chapter, sel.block, aiResource, eng, userMeanings,
                                appearance.esVariant.name, range = range, bookInfo = bookInfo)?.takeIf { candidate ->
                                candidate.terms.singleOrNull()?.let { it.start == range.first && it.end == range.last + 1 } == true
                            }
                        }
                        fragment != null && vm.useExplanationGloss(fragment, gloss, model)
                    })
            },
            userMeanings = userMeanings,
            meaningKey = { scope, key ->
                when (scope) {
                    MeaningScope.HERE -> ContextMeanings.here(book.entity.id, chapter.index, sel.block, block.tokens[sel.first].start)
                    MeaningScope.BOOK -> ContextMeanings.inBook(book.entity.id, key)
                    MeaningScope.EVERYWHERE -> block.text.substring(block.tokens[sel.first].start, block.tokens[sel.last].end)
                }
            },
            onUserMeaning = vm::setUserMeaning,
            userSplits = userSplits,
            onSplit = { w, split -> vm.setSplit(w, split); selection = null },
            onChange = { selection = it.copy(directTap = false, recallOpportunity = false) },
            onDismiss = { selection = null },
            onReadFromHere = {
                val tl = timeline
                if (tl != null && !readAloud.active) {
                    resumeMediaAfterSheet = false
                    val para = mediaBlocks.indexOf(sel.block)
                    if (para >= 0) playback.playSentence(tl.sentenceFor(chapter.index, para, block.tokens[sel.first].start))
                } else {
                    resumeAfterSheet = false
                    resumeMediaAfterSheet = false
                    if (playback.playing) playback.pause()
                    readAloud.startSentence(chapter, sel.block, block.tokens[sel.first].start)
                }
                selection = null
            },
            recommendation = if (eng is ZhEngine) {
                val word = block.text.substring(start, end)
                recommended.firstOrNull { it.word == word }
            } else null,
            userNames = userNames,
            bookNames = names,
            onUserName = { w, on -> vm.setUserName(w, on); selection = null },
            doubtSource = book.entity.title + " · " + chapter.title,
            onSave = { word, reading, translation, sentence, done ->
                vm.saveWord(
                    ReaderSave(
                        word = word,
                        reading = reading,
                        translation = translation,
                        sentence = sentence,
                        bookId = book.entity.id,
                        bookTitle = book.entity.title,
                        chapterIndex = chapter.index,
                        chapterTitle = chapter.title
                    ),
                    done
                )
            }
        )
    }
}

/** Moves highlight [h] to the whole book ([on]) or back to the place [start, end) of [block], keeping its colour and note. */
private fun moveHighlight(vm: ReaderViewModel, h: com.hanreader.app.Highlight?, on: Boolean, chapter: ChapterContent, block: Int, start: Int, end: Int) {
    if (h == null || on == (h.chapterIndex == Highlights.BOOK_WIDE)) return
    vm.removeHighlight(h.id)
    if (on) vm.addBookHighlight(h.text, h.color, h.note) else vm.addHighlight(chapter, block, start, end, h.color, h.note)
}

/** Page numbers change on reflow. Keep the source offset, including within long paragraphs. */
internal data class ReaderReturnPoint(val chapter: Int, val block: Int, val charOffset: Int)

internal fun OpenBook.returnPoint() = ReaderReturnPoint(entity.chapterIndex, entity.blockIndex, entity.charOffset)

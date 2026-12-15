package com.hanreader.app.reader

import com.hanreader.app.ai.*

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.runtime.key
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.hanreader.app.Appearance
import com.hanreader.app.GlossMode
import com.hanreader.app.ReaderKeys
import com.hanreader.app.ReadingMode
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanreader.app.LexiconIcons
import com.hanreader.app.LearningSettingsStore
import com.hanreader.app.Panel
import com.hanreader.app.ReaderSave
import com.hanreader.app.Speaker
import com.hanreader.app.AppearanceStore
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.WordFont
import com.hanreader.app.zh.TokenKind
import com.hanreader.app.zh.isHan
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Tapped word: paragraph index and token range, which the user can widen or narrow. */
/**
 * Selected tokens [first..last] of paragraph [block]. [phrase]: selected by long press and drag
 * (or «всё предложение»): the phrase sheet opens once [done], when the finger is lifted.
 */
internal data class Selection(val block: Int, val first: Int, val last: Int, val phrase: Boolean = false, val done: Boolean = true)

internal data class ReaderGlosses(
    val values: Map<String, String>?,
    val units: Map<String, String> = emptyMap(),
    val contextualSenses: Map<Int, Map<Int, String>> = emptyMap()
) {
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
    val pinyinMode by vm.pinyinMode.collectAsState()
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

    val appearance by AppearanceStore.appearance.collectAsState()
    var showAppearance by remember { mutableStateOf(false) }
    var showToc by remember { mutableStateOf(false) }
    var showKnowledge by remember(book.entity.id) { mutableStateOf(false) }
    var knowledgeEntry by remember(book.entity.id) { mutableStateOf<Long?>(null) }
    var showPrepare by remember { mutableStateOf(false) }
    // The end-of-chapter review, frozen while it is open (a word marked «Знаю» stays in the list).
    var summaryOpen by remember { mutableStateOf<List<SummaryItem>?>(null) }
    var selection by remember { mutableStateOf<Selection?>(null) }
    /** The text of a tapped footnote, shown in a sheet. */
    var noteText by remember { mutableStateOf<String?>(null) }
    // A tapped word highlighted in the whole book: its highlight, paragraph and token.
    var bookNote by remember { mutableStateOf<Triple<com.hanreader.app.Highlight, Int, Int>?>(null) }
    // The menu over the text: hidden while reading, a tap in the middle shows it.
    var chrome by remember { mutableStateOf(false) }
    BackHandler { if (chrome) chrome = false else onClose() }
    // A search match to mark in the text, and the place to return to after a jump.
    var highlight by remember { mutableStateOf<SearchHit?>(null) }
    var returnTo by remember { mutableStateOf<Pair<Int, Int>?>(null) }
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
    val sheetOpen = showAppearance || showToc || showKnowledge || showPrepare || selection != null || summaryOpen != null || wikiTarget != null
    // Reading aloud: one sentence at a time, the page follows the voice.
    val readAloud = remember(context, language) { ReadAloud(context, language = language) }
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
    // A card over the text pauses the voice; closing it goes on reading.
    val speechCovered = selection != null || bookNote != null || wikiTarget != null || showKnowledge || showPrepare || summaryOpen != null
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
    val glossScope = remember(chapterScope, appearance.gloss) { Any() }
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
    val knownHere = chapterWork(chapterScope, emptySet<String>(), matcher) { chapter?.let { matcher.knownIn(it) } ?: emptySet() }
    val bookWordsFlow = remember(book.entity.id) { vm.bookWords(book.entity.id) }
    val bookWords by bookWordsFlow.collectAsState(initial = emptyList())
    val userNames by vm.userNames.collectAsState()
    val userMeanings by vm.userMeanings.collectAsState()
    val ai = vm.contextAi
    val aiConfig by ai.settings.config.collectAsState()
    val aiFlow = remember(book.entity.id, chapter?.index) { ai.repository.observeChapter(book.entity.id, chapter?.index ?: -1) }
    val aiRows by aiFlow.collectAsState(initial = emptyList())
    val aiBusy by ai.repository.busy.collectAsState()
    val automaticAi = aiConfig.automatic && !com.hanreader.app.diary.DiaryEntry.isDiaryReading(book.entity.fileName)
    val supportedAi = AiContext.supports(com.hanreader.app.lang.Languages.current.tag)
    val allBookAiTerms by ai.repository.bookTerms.collectAsState()
    // Names and split words DeepSeek identified anywhere in this book: shown in every chapter, never asked again.
    val bookAiTerms = if (supportedAi && aiConfig.enabled) allBookAiTerms[book.entity.id].orEmpty() else emptyMap()
    val aiReady by vm.aiReady.collectAsState()
    val aiEngine = engine
    val bookInfo = com.hanreader.app.ai.bookContext(book.entity, aiConfig)
    val aiResource = book.epub.chapters.getOrNull(chapter?.index ?: -1)?.path.orEmpty()
    val validAiRows by key(book.entity.id, chapter, engine, userMeanings, aiConfig.enabled, aiConfig.model, appearance.esVariant, aiResource, bookInfo) {
        produceState(emptyList<AiCheck>(), aiRows) {
            value = if (!supportedAi || !aiConfig.enabled || chapter == null || aiEngine == null) emptyList()
            else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                aiRows.filter { it.chapter == chapter.index }.groupBy { it.block }.flatMap { (bi, rows) ->
                    val fragment = AiContext.build(book.entity.id, chapter, bi, aiResource, aiEngine, userMeanings,
                        appearance.esVariant.name, includeMissing = true, bookInfo = bookInfo)
                    if (fragment == null) emptyList() else AiContext.applicable(fragment, rows, aiConfig.model).filter { row ->
                        fragment.protected.none { it.first < row.end && it.last >= row.start }
                    }
                }
            }
        }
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
    val wantUnknown = appearance.markUnknown || appearance.gloss == GlossMode.UNKNOWN
    val unknownSet = chapterWork(chapterScope, emptySet<String>(), chapterWords, knownHere, saved, names, wantUnknown) {
        val eng = engine
        if (!wantUnknown) emptySet()
        else chapterWords.filterTo(HashSet()) { it !in knownHere && it !in saved && it !in names && (eng == null || !VocabularyStats.isName(it, eng)) }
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
    val baseGlossFor: Map<String, String>? = chapterWork(glossScope, null, unknownSet, recommendedSet, hintFor, userMeanings, appearance.esVariant, known) {
        val eng = engine
        // A language with an alphabet: phrases carry one hint, words their reading in context.
        val zhless = eng is com.hanreader.app.lang.AlphabeticModule
        val words = when (appearance.gloss) {
            GlossMode.OFF -> null
            GlossMode.UNKNOWN -> unknownSet + hintFor.keys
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
                    if (t.kind != TokenKind.HAN || ' ' !in t.pinyin) continue
                    var j = i
                    var hinted = false
                    while (j < tokens.size && (j == i || tokens[j].kind != TokenKind.HAN || tokens[j].pinyin == com.hanreader.app.lang.IN_PHRASE)) {
                        if (tokens[j].kind == TokenKind.HAN && tokens[j].text in words) hinted = true
                        j++
                    }
                    // A phrase the reader marked «Знаю» (in the chapter review) gets no hint.
                    if (!hinted || matcher.isDirectlyKnown(t)) continue
                    eng.glossShort(t.text, t.pinyin)?.let { put(t.text + "|" + t.pinyin, it) }
                    for (k in i + 1 until j) if (tokens[k].kind == TokenKind.HAN) put(tokens[k].text + "|" + tokens[k].pinyin, "")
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
    val ready = chapterWork(glossScope, ReaderGlosses(baseGlossFor), baseGlossFor, validAiRows, aiConfig.indicators,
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
            ReaderGlosses(glosses.takeIf { base != null }, units, senses)
        }
    }
    val readyGlosses = ready.values
    val contextualSenses = if (appearance.markContextSenses) ready.contextualSenses else emptyMap()
    val hideKnownGloss: (Int, RToken) -> Boolean = remember(matcher, known, localMeanings, ready.units,
        ready.contextualSenses, appearance.markContextSenses) {
        { block, token -> ready.hideKnown(block, token, matcher, known, localMeanings, appearance.markContextSenses) }
    }
    // Reserve the row throughout asynchronous updates (known words, manual meanings, AI).
    // null means that the user turned translations off, never that a calculation is pending.
    val glossFor = glossesForMode(appearance.gloss, readyGlosses)
    // Fading translations: a word's first few appearances carry it, the later ones only the underline.
    // Counted from where reading started in this chapter (the place the book opened at), not from its start.
    val fadeFrom = remember(chapter?.index) { if (chapter != null && book.entity.chapterIndex == chapter.index) book.entity.blockIndex else 0 }
    val glossTokens: Map<Int, Set<Int>>? = chapterWork(glossScope, null, glossFor, appearance.glossFade, fadeFrom) {
        val g = glossFor
        if (g == null || chapter == null || !appearance.glossFade) null else fadingGlosses(chapter, g, com.hanreader.app.Appearance.GLOSS_REPEATS, fadeFrom)
    }
    val hidePinyinFor = when (pinyinMode) {
        PinyinMode.UNKNOWN -> knownHere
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
        chapter, engine, encounterSpans, unknownSet)
    val historyHints = when {
        appearance.gloss == GlossMode.OFF -> HistoryHints(null)
        readyGlosses == null || (appearance.glossFade && glossTokens == null) -> null
        else -> HistoryHints(readyGlosses, glossTokens.takeIf { appearance.glossFade }, hideKnownGloss)
    }
    TrackWordEncounters(encounterSource, chapter, engine, encounterSpans,
        !sheetOpen && !chrome && bookNote == null && noteText == null &&
            aiLifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED), hints = historyHints)
    var automaticAiJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val currentAiSpans by androidx.compose.runtime.rememberUpdatedState(aiSpans)
    val pendingProposals = remember(validAiRows) { validAiRows.filter { it.state == "proposed" }.groupBy { it.block } }
    val aiObscured = sheetOpen || chrome || bookNote != null || noteText != null
    val currentAiObscured by androidx.compose.runtime.rememberUpdatedState(aiObscured)
    DisposableEffect(book.entity.id, chapter, aiConfig.enabled, aiConfig.automatic, aiConfig.hasKey,
        aiConfig.consent, aiConfig.model, appearance.esVariant, aiLifecycle) {
        onDispose { automaticAiJob?.cancel(); automaticAiJob = null }
    }
    LaunchedEffect(book.entity.id, chapter, aiSpans, mediaAiSpans.firstOrNull(), matcher, saved, names, aiConfig,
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
                    AiWordLocation.book(book.entity.id, chapter.index, target.block, start, end, aiConfig.model), when {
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
    val tappedHere = remember(chapter?.index) { androidx.compose.runtime.mutableStateListOf<String>() }
    val tappedSnapshot = tappedHere.toSet()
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
            saved = studying,
            selection = selection?.takeIf { it.block == i }?.let { it.first..it.last },
            colors = colors,
            onTap = { t ->
                chrome = false; highlight = null
                // A word highlighted in the whole book with a note: the note first (who this is).
                val note = if (t in dashed) Highlights.bookWideAt(bookWide, block, block.tokens[t].start, block.tokens[t].end)?.takeIf { it.note.isNotBlank() } else null
                if (note != null) bookNote = Triple(note, i, t) else selection = Selection(i, t, t)
                engine?.let { e -> ChapterSummary.keyOf(block.tokens[t], e)?.let { k -> if (k !in tappedHere) tappedHere += k } }
            },
            onRange = { a, b, done ->
                chrome = false; highlight = null
                selection = Selection(i, minOf(a, b), maxOf(a, b), phrase = true, done = done)
            },
            lines = lines,
            glossFor = glossFor,
            glossOnly = if (appearance.glossFade) glossTokens?.get(i) else null,
            blockIndex = i,
            unknownMarks = if (appearance.markUnknown) unknownSet else null,
            directlyKnown = matcher::isDirectlyKnown,
            hideKnownGloss = hideKnownGloss,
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
    LaunchedEffect(readAloud.audible, readAloud.confirmedOffset, readAloud.playing, scrollToSpeech) {
        if (readAloud.playing) followSpeech(readAloud.audible)
    }
    val mediaCue = timeline?.sentences?.getOrNull(playback.sentence)
    // Chapter loading follows sentence changes. Word updates only move within the loaded chapter.
    LaunchedEffect(playback.sentence, playback.playing, scrollToSpeech) {
        if (!playback.playing) return@LaunchedEffect
        val cue = mediaCue ?: return@LaunchedEffect
        val c = chapter ?: return@LaunchedEffect
        if (cue.chapter != c.index) vm.goToChapter(cue.chapter, block = cue.paragraph, char = cue.span.start)
    }
    LaunchedEffect(mediaCue, playback.followOffset, playback.playing, chapter, scrollToSpeech) {
        if (!playback.playing) return@LaunchedEffect
        val cue = mediaCue ?: return@LaunchedEffect
        if (cue.chapter == chapter?.index) {
            val char = playback.followOffset ?: cue.span.start
            mediaBlocks.getOrNull(cue.paragraph)?.let { scrollToSpeech?.invoke(it, char) }
        }
    }
    val pauseSpeechForNavigation = { if (readAloud.playing) readAloud.pause() }

    /** Jump to a paragraph, remembering where the reader was. */
    fun jump(toChapter: Int, toBlock: Int, toChar: Int = 0) {
        val cur = chapter ?: return
        returnTo = cur.index to book.entity.blockIndex
        pauseSpeechForNavigation()
        chrome = false
        if (toChapter == cur.index) blockJump?.invoke(toBlock, toChar) else vm.goToChapter(toChapter, block = toBlock, char = toChar)
    }
    val chapterBookmarks = bookmarks.filter { it.chapterIndex == chapter?.index }
    val pageBookmark = chapterBookmarks.firstOrNull { it.blockIndex in progress.firstBlock..progress.lastBlock }

    // The player panel takes the top of the screen; the text starts below it.
    var mediaPanelHeight by remember { mutableStateOf(0.dp) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val textBars = if (timeline == null) bars else PaddingValues(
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
                    if (summaryItems.isNotEmpty()) {
                        Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                            ChapterSummaryPlaque(summaryItems) { summaryOpen = summaryItems }
                        }
                    }
                    ChapterFooter(
                        chapter = chapter, matcher = matcher, names = names, engine = engine, count = chapterCount,
                        engineMs = engine?.loadMs,
                        onPrev = { vm.goToChapter(chapter.index - 1) },
                        onNext = { vm.goToChapter(chapter.index + 1) }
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

        if (timeline != null) {
            val screenHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
            com.hanreader.app.media.MediaPanel(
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
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Column(
                Modifier.fillMaxWidth().background(scheme.surface)
                    .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top))
            ) {
                ReaderTopBar(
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
                            readAloud.start(c, block, char)
                            chrome = false
                        }
                    },
                    bookmarked = pageBookmark != null,
                    onBookmark = {
                        val c = chapter ?: return@ReaderTopBar
                        val existing = pageBookmark
                        if (existing != null) vm.removeBookmark(existing.id) else vm.addBookmark(c, progress.firstBlock)
                    }
                )
                HorizontalDivider(color = scheme.outlineVariant)
            }
        }
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            ReaderBottomPanel(
                progress = progress,
                chapterIndex = chapter?.index ?: 0,
                chapterCount = chapterCount,
                coverage = coverage,
                appearance = appearance,
                onJump = { target ->
                    chapter?.let { returnTo = it.index to book.entity.blockIndex }
                    pauseSpeechForNavigation()
                    jumpToPage?.invoke(target)
                },
                onPrevChapter = { chapter?.let { if (it.index > 0) vm.goToChapter(it.index - 1) } },
                onNextChapter = { chapter?.let { if (it.index < chapterCount - 1) vm.goToChapter(it.index + 1) } },
                onToc = { showToc = true },
                onPrepare = { showPrepare = true }
            )
        }
        val back = returnTo
        if (back != null && !chrome) {
            ReturnPill(
                onReturn = { returnTo = null; jump(back.first, back.second); returnTo = null },
                onDismiss = { returnTo = null },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bars).padding(bottom = 36.dp)
            )
        }
        // A chapter well below comfortable reading: offer to prepare its words, once, for a few seconds.
        val cov = coverage
        val hard = chapter != null && cov != null && cov.total >= 50 && cov.percent < 90 && chapter.index !in hardShown
        LaunchedEffect(chapter?.index, hard) {
            if (hard) { delay(9_000); chapter?.let { hardShown = hardShown + it.index } }
        }
        if (hard && !chrome && back == null && !readAloud.active && cov != null) {
            HardChapterPill(
                percent = cov.percent,
                onPrepare = { chapter?.let { hardShown = hardShown + it.index }; showPrepare = true },
                onDismiss = { chapter?.let { hardShown = hardShown + it.index } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bars).padding(bottom = 36.dp, start = 16.dp, end = 16.dp)
            )
        }
        // The last page of a chapter in page mode: its review.
        if (summaryItems.isNotEmpty() && progress.pages && progress.count > 0 && progress.position >= progress.count - 1 &&
            !chrome && back == null && !readAloud.active && appearance.mode == ReadingMode.PAGES) {
            ChapterSummaryPlaque(summaryItems, Modifier.align(Alignment.BottomCenter).padding(bars).padding(bottom = 36.dp)) { summaryOpen = summaryItems }
        }
        if (readAloud.active && !chrome) {
            ReadAloudBar(
                readAloud,
                onSeek = { if (!readAloud.playing) scope.launch { followSpeech(readAloud.current) } },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = bars.calculateTopPadding())
                    .padding(horizontal = 8.dp).height(HEADER_H)
            )
            if (readAloud.message.isNotEmpty()) {
                val messageContext = LocalContext.current
                Snackbar(Modifier.align(Alignment.BottomCenter).padding(bars), action = {
                    TextButton(onClick = { readAloud.logState("ОТЧЁТ после сообщения"); com.hanreader.app.shareTtsLog(messageContext) }) {
                        Text("Журнал")
                    }
                }) { Text(readAloud.message) }
            }
        }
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
            meanings = summaryMeanings,
            onKnown = vm::setKnown,
            onSave = { item, group, translation, sentence ->
                val token = (summaryChapter.blocks[item.block] as? ReaderBlock.Text)?.tokens?.getOrNull(item.token)
                val pinyin = if (sumEngine is ZhEngine) (group?.reading ?: token?.pinyin)?.takeIf { it.isNotBlank() }
                    else token?.jaReading?.takeIf { token.text == item.key }
                vm.saveWord(ReaderSave(
                    word = item.key, reading = pinyin ?: sumEngine.reading(item.key).orEmpty(), translation = translation, sentence = sentence,
                    bookId = book.entity.id, bookTitle = book.entity.title, chapterIndex = chapter.index, chapterTitle = chapter.title
                )) {}
            },
            onDismiss = { summaryOpen = null }
        )
    }
    val prepEngine = engine
    if (showPrepare && chapter != null && prepEngine != null) {
        PrepareChapterSheet(vm, book, chapter, prepEngine, names = names, shown = displayChapter ?: chapter, aiRows = validAiRows,
            onDismiss = { showPrepare = false })
    }

    if (showAppearance) {
        AppearanceSheet(
            onDismiss = { showAppearance = false },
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
                jump(b.chapterIndex, b.blockIndex)
            },
            onRemoveBookmark = { vm.removeBookmark(it.id) },
            highlights = highlights,
            onHighlight = { h ->
                showToc = false
                highlight = null
                // A highlight of the whole book has no one place to open.
                if (h.chapterIndex >= 0) jump(h.chapterIndex, h.blockIndex)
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
                jump(h.chapter, h.block)
            }
        )
    }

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
                    val location = AiWordLocation.book(book.entity.id, chapter.index, sel.block, start, end, aiConfig.model)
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
                        onState = { check, state -> scope.launch { ai.repository.setState(check.cacheKey, state) } },
                        status = aiWordStatus(row, enabled, checking, feedback.error(location), automaticAi, limited, manual))
                }
                com.hanreader.app.ai.AiExplainPanel(com.hanreader.app.lang.Languages.current.tag, appearance.esVariant.name,
                    text, block.shown, contextAi = ai, bookInfo = bookInfo, chapter = chapter, blockIndex = sel.block)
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
        val wordLocation = AiWordLocation.book(book.entity.id, chapter.index, sel.block, start, end, aiConfig.model)
        val feedback by ai.repository.wordFeedback.collectAsState()
        val usage by ai.repository.usage.collectAsState()
        RecordWordLookup(encounterSource, chapter, eng,
            WikiVisibleSpan(sel.block, start, end))
        WordSheet(
            onWikipedia = openWikipedia,
            entityPanel = entityControls,
            selection = sel,
            wordFamiliarity = if (sel.first == sel.last) familiarity[block.tokens[sel.first].text] else null,
            markedContextSense = sel.first == sel.last && contextualSenses[sel.block]?.containsKey(start) == true,
            studyPanel = { cardWord, here, sentence ->
                cardsByWord[cardWord]?.let { StudyWordPanel(it, here, sentence, vm::gradeInText, vm::peekedInText) }
            },
            writingCards = cardsByWord,
            block = block,
            engine = eng,
            saved = saved,
            known = known,
            isKnown = matcher::isKnown,
            markOf = vm::knownMark,
            speaker = speaker,
            onKnown = vm::setKnown,
            onClearKnown = vm::clearKnown,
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
            onAiState = { row, state -> scope.launch { ai.repository.setState(row.cacheKey, state) } },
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
            onChange = { selection = it },
            onDismiss = { selection = null },
            onReadFromHere = {
                val tl = timeline
                if (tl != null && !readAloud.active) {
                    resumeMediaAfterSheet = false
                    val para = mediaBlocks.indexOf(sel.block)
                    if (para >= 0) playback.playSentence(tl.sentenceFor(chapter.index, para, block.tokens[sel.first].start))
                } else {
                    resumeAfterSheet = false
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

/** Where the reader is inside the chapter, for the running footer and the bottom panel. */
data class ReadingProgress(
    val position: Int = 0,
    val count: Int = 1,
    val minutesLeft: Int = 0,
    val pages: Boolean = true,
    /** Paragraphs on screen: a bookmark on any of them marks this page. */
    val firstBlock: Int = 0,
    val lastBlock: Int = 0
)

private fun minutesLeft(chars: Int, speed: Float): Int =
    if (chars <= 0) 0 else kotlin.math.ceil(chars / speed.coerceAtLeast(30f)).toInt()

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Full-screen reading: system bars hidden while reading, screen kept on, reader brightness. */
@Composable
private fun ImmersiveEffects(hideBars: Boolean, keepOn: Boolean, brightness: Float) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }
    DisposableEffect(window, hideBars) {
        val w = window
        if (w != null) {
            val c = WindowCompat.getInsetsController(w, view)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (hideBars) c.hide(WindowInsetsCompat.Type.systemBars()) else c.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { w?.let { WindowCompat.getInsetsController(it, view).show(WindowInsetsCompat.Type.systemBars()) } }
    }
    DisposableEffect(view, keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(window, brightness) {
        window?.let { w ->
            val lp = w.attributes
            lp.screenBrightness = if (brightness < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness.coerceIn(0.02f, 1f)
            w.attributes = lp
        }
        onDispose {
            window?.let { w ->
                val lp = w.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                w.attributes = lp
            }
        }
    }
}

private val HEADER_H = 44.dp
/** How far a vertical swipe on a page must go to open the menu. */
private val MENU_SWIPE = 56.dp
private val FOOTER_H = 30.dp
private val BANNER_H = 64.dp

@Composable
private fun RunningHeader(text: String, bookmarked: Boolean = false, indicator: @Composable () -> Unit = {}) {
    val spec = LocalThemeSpec.current
    Row(Modifier.fillMaxWidth().height(HEADER_H), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), color = spec.muted, fontFamily = spec.display, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        ReaderClock(Modifier.padding(horizontal = 10.dp))
        if (bookmarked) Icon(LexiconIcons.BookmarkFilled, contentDescription = "Закладка", tint = spec.accent, modifier = Modifier.size(18.dp))
        indicator()
    }
}

/** Mark a problematic translation locally and open the existing scoped correction editor. */
@Composable
private fun DoubtRow(word: String, key: String, shown: String, sentence: String, source: String, onCorrect: () -> Unit) {
    val context = LocalContext.current
    var doubted by remember(word, sentence) { mutableStateOf(Doubts.has(context, word, sentence)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = {
            if (!doubted) {
                Doubts.add(context, Doubts.Doubt(word, key, shown, sentence, source))
                ReadingChecks.record(context, ReadingChecks.Event.FLAG)
                doubted = true
            }
            onCorrect()
        }, contentPadding = PaddingValues(0.dp)) {
            Text(if (doubted) "Отмечено · исправить" else "Не подходит", style = MaterialTheme.typography.bodyMedium)
        }
        if (doubted) TextButton(onClick = {
            Doubts.remove(context, word, sentence); doubted = false
        }) { Text("Убрать отметку", style = MaterialTheme.typography.bodySmall) }
    }
}

/** Moves highlight [h] to the whole book ([on]) or back to the place [start, end) of [block], keeping its colour and note. */
private fun moveHighlight(vm: ReaderViewModel, h: com.hanreader.app.Highlight?, on: Boolean, chapter: ChapterContent, block: Int, start: Int, end: Int) {
    if (h == null || on == (h.chapterIndex == Highlights.BOOK_WIDE)) return
    vm.removeHighlight(h.id)
    if (on) vm.addBookHighlight(h.text, h.color, h.note) else vm.addHighlight(chapter, block, start, end, h.color, h.note)
}

/** The time, updated each minute: reading full screen hides the phone's own clock. */
@Composable
internal fun ReaderClock(modifier: Modifier = Modifier) {
    val spec = LocalThemeSpec.current
    val context = LocalContext.current
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000 - value % 60_000)
        }
    }
    // The phone's own format: 21:05, or 9:05 PM.
    val text = remember(now) { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(now)) }
    Text(text, modifier, color = spec.muted, fontFamily = spec.display, fontSize = 12.sp, maxLines = 1)
}

/** «← Вернуться» after a jump by contents, search, bookmark or slider. */
@Composable
private fun ReturnPill(onReturn: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier = modifier, shape = RoundedCornerShape(24.dp), color = scheme.inverseSurface, contentColor = scheme.inverseOnSurface, shadowElevation = 4.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onReturn) { Text("← Вернуться", color = scheme.inverseOnSurface) }
            IconButton(onClick = onDismiss) { Icon(LexiconIcons.Close, contentDescription = "Не возвращаться", tint = scheme.inverseOnSurface, modifier = Modifier.size(18.dp)) }
        }
    }
}

/** «Трудная глава: знакомо 74%» with a way to prepare its words first. */
@Composable
private fun HardChapterPill(percent: Int, onPrepare: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier = modifier, shape = RoundedCornerShape(24.dp), color = scheme.inverseSurface, contentColor = scheme.inverseOnSurface, shadowElevation = 4.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
            Text("Трудная глава: знакомо $percent%", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = onPrepare) { Text("Подготовиться", color = scheme.inverseOnSurface, fontWeight = FontWeight.SemiBold) }
            IconButton(onClick = onDismiss) { Icon(LexiconIcons.Close, contentDescription = "Скрыть", tint = scheme.inverseOnSurface, modifier = Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun RunningFooter(left: String, right: String) {
    val spec = LocalThemeSpec.current
    Row(Modifier.fillMaxWidth().height(FOOTER_H), verticalAlignment = Alignment.CenterVertically) {
        Text(left, Modifier.weight(1f), color = spec.muted, fontFamily = spec.display, fontSize = 12.sp, maxLines = 1)
        Text(right, color = spec.muted, fontFamily = spec.display, fontSize = 12.sp)
    }
}

/** Page mode: the chapter split into screens, turned by swipe, side taps or the volume keys. */
@Composable
internal fun PagedChapter(
    vm: ReaderViewModel?,
    book: OpenBook,
    chapter: ChapterContent,
    metrics: RubyMetrics,
    colors: RubyColors,
    appearance: Appearance,
    showPinyin: Boolean,
    hidePinyinFor: Set<String>?,
    showBanner: Boolean,
    glossFor: Map<String, String>?,
    banner: @Composable () -> Unit,
    paragraph: @Composable (ReaderBlock.Text, Int, IntRange?) -> Unit,
    bars: PaddingValues,
    speed: Float,
    keysEnabled: Boolean,
    onTapCenter: () -> Unit,
    onAnyTap: () -> Boolean,
    onProgress: (ReadingProgress) -> Unit,
    registerJump: (((Int) -> Unit)?) -> Unit,
    registerBlockJump: (((Int, Int) -> Unit)?) -> Unit,
    bookmarkedBlocks: Set<Int>,
    onCancelLoading: (() -> Unit)? = null,
    onSaveLoadingReport: ((ReaderLoadState) -> Unit)? = null,
    onPosition: ((Int, Int, Int) -> Unit)? = null,
    imageAspect: (suspend (String) -> Float?)? = null,
    imageContent: (@Composable (String) -> Unit)? = null,
    hideRunningHeader: Boolean = false,
    onManualNavigation: (() -> Unit)? = null,
    registerSpeechScroll: ((suspend (Int, Int) -> Unit)?) -> Unit = {},
    registerNextSpeechPageStart: (((Spoken) -> Int?)?) -> Unit = {}
) {
    val density = LocalDensity.current
    val saveReport = onSaveLoadingReport ?: rememberReaderReportSaver()
    val spec = LocalThemeSpec.current
    BoxWithConstraints(Modifier.fillMaxSize().padding(bars)) {
        val margin = appearance.margin.dp
        val widthPx = with(density) { (maxWidth - margin * 2).toPx() }
        val heightPx = with(density) { (maxHeight - HEADER_H - FOOTER_H).toPx() }
        val pageSpec = PageSpec(
            widthPx = widthPx,
            heightPx = heightPx,
            paragraphSpacingPx = with(density) { appearance.paragraphSpacing.dp.toPx() },
            bannerHeightPx = with(density) { BANNER_H.toPx() },
            showBanner = showBanner,
            gapPx = with(density) { colors.wordGap.toPx() },
            lineGapPx = with(density) { colors.lineGap.toPx() },
            showPinyin = showPinyin,
            hidePinyinFor = if (showPinyin) hidePinyinFor else null,
            justify = colors.justify,
            indent = colors.indent,
            // Hint text never changes word widths. Pagination only needs the row's presence;
            // passing the changing map here restarted pagination on every dictionary/AI update.
            glossFor = if (appearance.gloss != GlossMode.OFF || glossFor != null) emptyMap() else null
        )
        // Use the same identity for producing and accepting pages. A rebuilt chapter can
        // be equal by content but be another object (especially an image-only cover).
        // produceState compares keys by equality: comparing its result to chapter with ===
        // then discarded ready pages forever without starting another pagination job.
        // A different source/chapter/geometry gets a new key, rejecting stale pages.
        // Parse duration/title are metadata, not page geometry. Background analysis may
        // rebuild identical blocks with another parseMs: keep their prepared pages too.
        val layoutKey = remember(book.entity.id, book.epub, chapter.index, chapter.blocks, pageSpec, metrics) { Any() }
        var retry by remember(layoutKey) { androidx.compose.runtime.mutableIntStateOf(0) }
        val requestKey = remember(layoutKey, retry) { Any() }
        val pageLoading = remember(requestKey) { ReaderLoadState(ReaderLoadStage.PAGES) }
        var pageExpired by remember(requestKey) { mutableStateOf(false) }
        val pageMeasurer = rememberTextMeasurer(cacheSize = 0)
        val pages by produceState<Pair<Any, Result<List<Page>>>?>(null, requestKey) {
            val result = try {
                Result.success(kotlinx.coroutines.withTimeout(READER_LOAD_TIMEOUT_MS) {
                    Paginator.paginateInBackground(chapter, metrics.withMeasurer(pageMeasurer), pageSpec) { path ->
                        imageAspect?.invoke(path) ?: vm?.imageAspect(path)
                    }
                })
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) { Result.failure(e) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
            value = requestKey to result
        }
        val result = pages?.takeIf { it.first === requestKey }?.second
        // Keep the escape UI bounded even if image IO ignores coroutine cancellation.
        LaunchedEffect(requestKey, result != null) {
            if (result == null) {
                kotlinx.coroutines.delay(READER_LOAD_TIMEOUT_MS)
                pageExpired = true
            }
        }
        val list = result?.getOrNull()?.takeUnless { pageExpired }
        if (list == null) {
            val error = result?.exceptionOrNull()
            ReaderLoadingPanel(pageLoading.copy(failure = when {
                pageExpired || error is kotlinx.coroutines.TimeoutCancellationException -> ReaderLoadFailure.TIMEOUT
                error != null -> ReaderLoadFailure.PAGES
                else -> null
            }), onCancel = onCancelLoading ?: { vm?.closeBook(); Unit },
                onRetry = { retry++ }, onScroll = { AppearanceStore.update { it.copy(mode = ReadingMode.SCROLL) } },
                onSaveReport = saveReport)
            return@BoxWithConstraints
        }
        val manualNavigation by rememberUpdatedState(onManualNavigation)
        val hasPrev = chapter.index > 0
        val hasNext = chapter.index < book.epub.chapters.size - 1
        val lead = if (hasPrev) 1 else 0
        val total = list.size + lead + (if (hasNext) 1 else 0)
        val here = book.entity.chapterIndex == chapter.index
        val savedBlock = if (here) book.entity.blockIndex else 0
        val savedChar = if (here) book.entity.charOffset else 0
        key(chapter.index, list) {
            // The saved spot; pages are rebuilt when hints or fonts change, and a rebuilt page
            // that still holds this spot must not overwrite it with its own (earlier) start.
            val saved = remember { intArrayOf(savedBlock, savedChar) }
            val pager = rememberPagerState(initialPage = lead + Paginator.pageFor(list, savedBlock, savedChar)) { total }
            val scope = rememberCoroutineScope()
            fun turn(by: Int) {
                manualNavigation?.invoke()
                val target = (pager.currentPage + by).coerceIn(0, total - 1)
                scope.launch { pager.animateScrollToPage(target) }
            }
            LaunchedEffect(pager) {
                pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) manualNavigation?.invoke() }
            }
            DisposableEffect(pager) {
                registerJump { page -> scope.launch { pager.scrollToPage(lead + page.coerceIn(0, list.size - 1)) } }
                registerBlockJump { block, char ->
                    val target = lead + Paginator.pageFor(list, block, char)
                    if (pager.currentPage != target) scope.launch { pager.scrollToPage(target) }
                }
                registerSpeechScroll { block, char ->
                    val target = lead + Paginator.pageFor(list, block, char)
                    if (pager.currentPage != target) pager.scrollToPage(target)
                }
                registerNextSpeechPageStart { speech ->
                    if (speech.chapter == chapter.index) Paginator.nextSpeechPageStart(list, speech) else null
                }
                onDispose {
                    registerJump(null)
                    registerBlockJump(null)
                    registerSpeechScroll(null)
                    registerNextSpeechPageStart(null)
                }
            }
            DisposableEffect(keysEnabled) {
                val owner = Any()
                if (keysEnabled) ReaderKeys.acquire(owner)
                onDispose { ReaderKeys.release(owner) }
            }
            // A nested article reader must never turn the suspended book's pages too.
            LaunchedEffect(pager, keysEnabled) { if (keysEnabled) ReaderKeys.turns.collect { turn(it) } }
            LaunchedEffect(pager, speed) {
                var shownAt = System.currentTimeMillis()
                var shownChars = 0
                snapshotFlow { pager.settledPage }.collect { p ->
                    val now = System.currentTimeMillis()
                    vm?.recordPage(shownChars, now - shownAt)
                    shownAt = now
                    when {
                        p < lead -> vm?.goToChapter(chapter.index - 1, atEnd = true)
                        p >= lead + list.size -> vm?.goToChapter(chapter.index + 1)
                        else -> {
                            val page = list[p - lead]
                            shownChars = page.chars
                            if (Paginator.pageFor(list, saved[0], saved[1]) != p - lead) {
                                saved[0] = page.firstBlock; saved[1] = page.firstChar
                                if (onPosition != null) onPosition(chapter.index, page.firstBlock, page.firstChar)
                                else vm?.savePosition(chapter.index, page.firstBlock, page.firstChar)
                            }
                            val left = list.subList(p - lead, list.size).sumOf { it.chars }
                            val blocks = page.items.filter { it !is PageItem.Banner }.map { it.block }
                            onProgress(
                                ReadingProgress(
                                    p - lead, list.size, minutesLeft(left, speed), pages = true,
                                    firstBlock = blocks.minOrNull() ?: page.firstBlock, lastBlock = blocks.maxOrNull() ?: page.firstBlock
                                )
                            )
                        }
                    }
                }
            }
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1) { index ->
                Column(
                    Modifier.fillMaxSize().background(spec.background).padding(horizontal = margin)
                        .pointerInput(Unit) {
                            detectTapGestures { pos ->
                                if (onAnyTap()) return@detectTapGestures
                                // The running header and footer have no words: a tap anywhere on them is the menu.
                                val edge = pos.y < HEADER_H.toPx() || pos.y > size.height - FOOTER_H.toPx()
                                when {
                                    edge -> onTapCenter()
                                    pos.x < size.width * 0.3f -> turn(-1)
                                    pos.x > size.width * 0.7f -> turn(1)
                                    else -> onTapCenter()
                                }
                            }
                        }
                        // Pages turn sideways, so a swipe up or down is free: it shows or hides the menu.
                        .pointerInput(Unit) {
                            var moved = 0f
                            detectVerticalDragGestures(
                                onDragStart = { moved = 0f },
                                onDragEnd = { if (kotlin.math.abs(moved) > MENU_SWIPE.toPx()) onTapCenter() },
                                onVerticalDrag = { change, dy -> moved += dy; change.consume() }
                            )
                        }
                ) {
                    val pageIndex = index - lead
                    val onPage = list.getOrNull(pageIndex)?.items?.map { it.block }?.toSet().orEmpty()
                    if (hideRunningHeader) Spacer(Modifier.height(HEADER_H))
                    else RunningHeader(chapter.title, bookmarked = onPage.any { it in bookmarkedBlocks }, indicator = banner)
                    Column(Modifier.weight(1f).fillMaxWidth()) {
                        if (pageIndex < 0 || pageIndex >= list.size) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    if (pageIndex < 0) "← Предыдущий раздел" else "Следующий раздел →",
                                    color = spec.muted, fontFamily = spec.display
                                )
                            }
                        } else {
                            for (item in list[pageIndex].items) {
                                when (item) {
                                    PageItem.Banner -> Box(Modifier.fillMaxWidth().height(BANNER_H)) { banner() }
                                    is PageItem.Lines -> {
                                        val b = chapter.blocks.getOrNull(item.block) as? ReaderBlock.Text
                                        if (b != null) {
                                            if (item.spacingBefore) Spacer(Modifier.height(with(density) { item.spacingBeforePx.toDp() }))
                                            paragraph(b, item.block, item.lines)
                                        }
                                    }
                                    is PageItem.Image -> {
                                        val img = chapter.blocks.getOrNull(item.block) as? ReaderBlock.Image
                                        if (img != null) {
                                            if (item.spacingBefore) Spacer(Modifier.height(with(density) { item.spacingBeforePx.toDp() }))
                                            Box(Modifier.fillMaxWidth().height(with(density) { item.heightPx.toDp() })) {
                                                if (imageContent != null) imageContent(img.path) else if (vm != null) BookImage(vm, img.path)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val shown = pageIndex.coerceIn(0, list.size - 1)
                    val left = list.subList(shown, list.size).sumOf { it.chars }
                    RunningFooter(
                        left = if (left > 0) "≈ ${minutesLeft(left, speed)} мин до конца раздела" else "",
                        right = "${shown + 1} / ${list.size}"
                    )
                }
            }
        }
    }
}

/** Scroll mode: the chapter as one long column. */
@OptIn(FlowPreview::class)
@Composable
private fun ScrollChapter(
    vm: ReaderViewModel,
    book: OpenBook,
    chapter: ChapterContent,
    appearance: Appearance,
    emPx: Float,
    paragraph: @Composable (ReaderBlock.Text, Int, IntRange?) -> Unit,
    bars: PaddingValues,
    speed: Float,
    banner: @Composable () -> Unit,
    footer: @Composable () -> Unit,
    onTap: () -> Unit,
    onProgress: (ReadingProgress) -> Unit,
    registerJump: (((Int) -> Unit)?) -> Unit,
    registerBlockJump: (((Int, Int) -> Unit)?) -> Unit,
    registerSpeechScroll: ((suspend (Int, Int) -> Unit)?) -> Unit,
    encounterViewport: EncounterViewport,
    playerVisible: Boolean,
    onManualNavigation: () -> Unit
) {
    val density = LocalDensity.current
    val paragraphPx = with(density) { appearance.paragraphSpacing.dp.toPx() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val blockChars = remember(chapter) {
        chapter.blocks.map { b -> if (b is ReaderBlock.Text) b.tokens.sumOf { t -> if (t.kind == TokenKind.HAN) t.text.length else 0 } else 0 }
    }
    val manualNavigation by rememberUpdatedState(onManualNavigation)
    val speechTop by rememberUpdatedState(with(density) { (bars.calculateTopPadding() + HEADER_H).toPx() })
    val speechBottom by rememberUpdatedState(with(density) { bars.calculateBottomPadding().toPx() })
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) manualNavigation() }
    }
    DisposableEffect(listState, encounterViewport) {
        registerSpeechScroll { block, char ->
            var line = encounterViewport.lineBounds(block, char)
            if (line == null) {
                listState.scrollToItem(block + 1)
                line = kotlinx.coroutines.withTimeoutOrNull(300) {
                    snapshotFlow { encounterViewport.lineBounds(block, char) }.filterNotNull().first()
                }
            }
            if (line != null) {
                val top = encounterViewport.viewport.top + speechTop
                val bottom = encounterViewport.viewport.bottom - speechBottom
                if (line.top < top || line.bottom > bottom) listState.scrollBy(line.top - top)
            }
        }
        registerJump { block -> scope.launch { listState.scrollToItem(block.coerceIn(0, chapter.blocks.size) + 1) } }
        registerBlockJump { block, char ->
            val item = block.coerceIn(0, chapter.blocks.size) + 1
            // Already on screen (reading aloud moved within it): stay; a jump from elsewhere scrolls.
            val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == item }
            if (char == 0 || !visible) scope.launch { listState.scrollToItem(item) }
        }
        onDispose { registerJump(null); registerBlockJump(null); registerSpeechScroll(null) }
    }
    // Restore the saved position once per chapter, then keep saving it while scrolling.
    LaunchedEffect(chapter.index) {
        val target = if (chapter.index == book.entity.chapterIndex) book.entity.blockIndex else 0
        // Item 0 is the chapter banner, paragraph i is item i + 1.
        if (target > 0) listState.scrollToItem(target.coerceIn(0, chapter.blocks.size) + 1)
        var saved = target
        // Reading time in scroll mode: paragraphs passed forward since the last stop, and the time it took.
        var readFrom = target
        var readAt = System.currentTimeMillis()
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .debounce(400)
            .collect { first ->
                val block = (first - 1).coerceIn(0, (chapter.blocks.size - 1).coerceAtLeast(0))
                // Still the restored paragraph: keep the exact spot saved in page mode.
                if (block != saved) { saved = block; vm.savePosition(chapter.index, block) }
                val now = System.currentTimeMillis()
                if (block > readFrom) vm.recordPage(blockChars.subList(readFrom, block).sum(), now - readAt)
                readFrom = block
                readAt = now
                val left = blockChars.drop(block).sum()
                onProgress(
                    ReadingProgress(
                        block, chapter.blocks.size.coerceAtLeast(1), minutesLeft(left, speed), pages = false,
                        firstBlock = block, lastBlock = (first + listState.layoutInfo.visibleItemsInfo.size - 2).coerceAtLeast(block)
                    )
                )
            }
    }
    Box(Modifier.fillMaxSize().padding(top = if (playerVisible) HEADER_H else 0.dp)) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onTap() } },
        contentPadding = PaddingValues(
            start = appearance.margin.dp, end = appearance.margin.dp,
            top = bars.calculateTopPadding() + 16.dp, bottom = bars.calculateBottomPadding() + 16.dp
        ),
        verticalArrangement = Arrangement.Top
    ) {
        item(key = "prepare:${chapter.index}") { banner() }
        itemsIndexed(chapter.blocks, key = { i, _ -> "${chapter.index}:$i" }) { i, block ->
            val current = (block as? ReaderBlock.Text)?.style ?: com.hanreader.app.epub.EpubTextStyle()
            val previous = (chapter.blocks.getOrNull(i - 1) as? ReaderBlock.Text)?.style
            val gap = with(density) { blockSpacingPx(current, previous, paragraphPx, emPx).toDp() }
            when (block) {
                is ReaderBlock.Text -> Column {
                    if (gap.value > 0f) Spacer(Modifier.height(gap))
                    paragraph(block, i, null)
                }
                is ReaderBlock.Image -> Column {
                    if (gap.value > 0f) Spacer(Modifier.height(gap))
                    BookImage(vm, block.path)
                }
            }
        }
        item(key = "footer:${chapter.index}") {
            Spacer(Modifier.height(appearance.paragraphSpacing.dp))
            footer()
        }
    }
    // The time at the top, in the strip above the text, on the page colour so scrolled text passes under it.
    if (!playerVisible) ReaderClock(
        Modifier.align(Alignment.TopEnd).padding(top = bars.calculateTopPadding(), end = appearance.margin.dp)
            .background(LocalThemeSpec.current.background).padding(horizontal = 4.dp, vertical = 1.dp)
    )
    }
}

/** The bottom half of the menu: position in the chapter, time left, chapters, brightness. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderBottomPanel(
    progress: ReadingProgress,
    chapterIndex: Int,
    chapterCount: Int,
    coverage: KnownCoverage?,
    appearance: Appearance,
    onJump: (Int) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onToc: () -> Unit,
    onPrepare: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    var dragging by remember { mutableStateOf<Float?>(null) }
    Column(
        Modifier.fillMaxWidth().background(scheme.surface)
            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Bottom))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        HorizontalDivider(color = scheme.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val shown = (dragging?.toInt() ?: progress.position) + 1
            Text(
                "Раздел ${chapterIndex + 1} из $chapterCount · " + (if (progress.pages) "стр. $shown из ${progress.count}" else "абзац $shown из ${progress.count}"),
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium
            )
            if (progress.minutesLeft > 0) {
                Text("≈ ${progress.minutesLeft} мин", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
        if (progress.count > 1) {
            Slider(
                value = dragging ?: progress.position.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { onJump(it.toInt()) }; dragging = null },
                valueRange = 0f..(progress.count - 1).toFloat()
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPrevChapter, enabled = chapterIndex > 0) { Text("← Раздел") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onToc) { Text("Оглавление") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onNextChapter, enabled = chapterIndex < chapterCount - 1) { Text("Раздел →") }
        }
        if (coverage != null && coverage.total > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Знакомо ${coverage.percent}% · незнакомых слов: ${coverage.unknownDistinct}", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                if (coverage.unknownDistinct > 0) TextButton(onClick = onPrepare) { Text("Подготовиться") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(LexiconIcons.Sun, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            val system = appearance.brightness < 0f
            Slider(
                value = if (system) 0.5f else appearance.brightness,
                onValueChange = { v -> AppearanceStore.update { it.copy(brightness = v.coerceIn(0.02f, 1f)) } },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Яркость" }
            )
            FilterChip(
                selected = system,
                onClick = { AppearanceStore.update { it.copy(brightness = if (system) 0.5f else -1f) } },
                label = { Text("Как в системе") }
            )
        }
    }
}

@Composable
private fun ReaderTopBar(
    title: String,
    subtitle: String,
    pinyinMode: PinyinMode,
    onBack: () -> Unit,
    onToc: () -> Unit,
    onPinyin: (PinyinMode) -> Unit,
    appearanceOpen: Boolean,
    onAppearance: () -> Unit,
    bookmarked: Boolean = false,
    onBookmark: () -> Unit = {},
    reading: Boolean = false,
    onReadAloud: () -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) { Icon(LexiconIcons.Back, contentDescription = "Назад в библиотеку") }
        Column(Modifier.weight(1f).clickable(onClick = onToc).padding(vertical = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onReadAloud) {
            Icon(
                LexiconIcons.Headphones,
                contentDescription = if (reading) "Остановить чтение вслух" else "Читать вслух",
                tint = if (reading) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        }
        IconButton(onClick = onBookmark) {
            Icon(
                if (bookmarked) LexiconIcons.BookmarkFilled else LexiconIcons.BookmarkLine,
                contentDescription = if (bookmarked) "Убрать закладку" else "Добавить закладку",
                tint = if (bookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
            )
        }
        IconButton(onClick = onToc) { Icon(LexiconIcons.ListBullets, contentDescription = "Оглавление, закладки, поиск") }
        if (com.hanreader.app.lang.Languages.current.readingTitle != null) PinyinMenu(pinyinMode, onPinyin)
        TextButton(onClick = onAppearance) {
            Text("Aa", fontFamily = WordFont, color = if (appearanceOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun PinyinMenu(mode: PinyinMode, onPick: (PinyinMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text(
                // Japanese: furigana, «ふり».
                (if (com.hanreader.app.lang.Languages.current == com.hanreader.app.lang.Languages.JAPANESE) "ふり" else "pīn") + when (mode) {
                    PinyinMode.ALL, PinyinMode.OFF -> ""
                    PinyinMode.UNKNOWN -> "·?"
                    PinyinMode.RECOMMENDED -> "·★"
                },
                color = if (mode == PinyinMode.OFF) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                fontWeight = if (mode == PinyinMode.OFF) FontWeight.Normal else FontWeight.Bold
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                (com.hanreader.app.lang.Languages.current.readingTitle ?: "пиньинь").replaceFirstChar { it.uppercase() },
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            PinyinMode.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.title) },
                    onClick = { open = false; onPick(option) },
                    trailingIcon = {
                        if (option == mode) Icon(LexiconIcons.Check, null, tint = MaterialTheme.colorScheme.primary)
                    }
                )
            }
        }
    }
}

@Composable
private fun ChapterFooter(
    chapter: ChapterContent,
    matcher: KnownMatcher,
    names: Set<String>,
    engine: com.hanreader.app.lang.LanguageModule?,
    count: Int,
    engineMs: Long?,
    onPrev: () -> Unit,
    onNext: () -> Unit
) {
    val coverage = remember(chapter, matcher, names) { KnownCoverage.of(chapter, matcher, names, engine) }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onPrev, enabled = chapter.index > 0) { Text("← Назад") }
            OutlinedButton(onClick = onNext, enabled = chapter.index < count - 1) { Text("Дальше →") }
        }
        Spacer(Modifier.height(12.dp))
        if (coverage.total > 0) {
            Text(
                "Знакомо ${coverage.percent}% слов раздела · незнакомых разных слов: ${coverage.unknownDistinct}",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(4.dp))
        }
        Text(
            "Раздел ${chapter.index + 1} из $count · ${chapter.chars} знаков · разбор ${chapter.parseMs} мс" +
                (engineMs?.let { " · словарь $it мс" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun BookImage(vm: ReaderViewModel, path: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val maxPx = constraints.maxWidth
        val bitmap by produceState<android.graphics.Bitmap?>(null, path, maxPx) { value = vm.image(path, maxPx) }
        val bmp = bitmap
        if (bmp != null) {
            val density = LocalDensity.current
            val w = with(density) { minOf(bmp.width, maxPx).toDp() }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Image(
                    bmp.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.width(w).heightIn(max = 520.dp),
                    contentScale = ContentScale.Fit
                )
            }
        } else {
            Spacer(Modifier.height(48.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun WordSheet(
    selection: Selection,
    block: ReaderBlock.Text,
    engine: com.hanreader.app.lang.LanguageModule,
    saved: Set<String>,
    known: Set<String>,
    /** Whether a word counts as known (marks, level, cards or known parts). */
    isKnown: (String) -> Boolean,
    /** The reader's / the level's mark of a word. */
    markOf: (String) -> kotlinx.coroutines.flow.Flow<com.hanreader.app.KnownWord?>,
    speaker: Speaker,
    onKnown: (String, Boolean) -> Unit,
    onClearKnown: (String) -> Unit,
    highlight: com.hanreader.app.Highlight?,
    /** (colour, the highlight there is, for the whole book) */
    onHighlight: (Int, com.hanreader.app.Highlight?, Boolean) -> Unit,
    onHighlightWholeBook: (com.hanreader.app.Highlight?, Boolean) -> Unit = { _, _ -> },
    onNote: (com.hanreader.app.Highlight, String) -> Unit,
    onRemoveHighlight: (com.hanreader.app.Highlight) -> Unit,
    /** The reader's own meanings (see [ContextMeanings]), the key of this word for each scope, and how to change one (blank removes it). */
    aiCheck: AiCheck? = null,
    aiAvailable: Boolean = false,
    aiEnabled: Boolean = false,
    aiBusy: Boolean = false,
    aiChecking: Boolean = false,
    aiMessage: String? = null,
    aiAutomatic: Boolean = false,
    aiLimitReached: Boolean = false,
    onAiCheck: () -> Unit = {},
    onAiState: (AiCheck, String) -> Unit = { _, _ -> },
    /** «Объяснить предложение» with this word in focus. */
    aiExplain: (@Composable () -> Unit)? = null,
    userMeanings: Map<String, String> = emptyMap(),
    meaningKey: (MeaningScope, String) -> String = { _, key -> key },
    onUserMeaning: (String, String) -> Unit = { _, _ -> },
    /** Words the reader split, and how to split or join one. */
    userSplits: Set<String> = emptySet(),
    onSplit: (String, Boolean) -> Unit = { _, _ -> },
    onChange: (Selection) -> Unit,
    onDismiss: () -> Unit,
    /** Starts reading aloud from the sentence of the word. */
    onReadFromHere: (() -> Unit)? = null,
    onSave: (String, String, String, String, (Result<Boolean>) -> Unit) -> Unit,
    recommendation: Recommendation? = null,
    userNames: Set<String> = emptySet(),
    /** Names the book analysis found (and the reader marked): their card gives the name in Russian. */
    bookNames: Set<String> = emptySet(),
    onUserName: (String, Boolean) -> Unit = { _, _ -> },
    /** Where the word stands, for a doubted translation: «El narco · 5. Magnates». */
    doubtSource: String = "",
    onWikipedia: (() -> Unit)? = null,
    entityPanel: (@Composable () -> Unit)? = null,
    wordFamiliarity: WordFamiliarity? = null,
    markedContextSense: Boolean = false,
    /** The word's cards: stage, review, «Помню / Забыл», picture. Gets the card word, the meaning chosen here ("" for none) and the sentence. */
    studyPanel: (@Composable (String, String, String) -> Unit)? = null,
    writingCards: Map<String, List<com.hanreader.app.WordCard>> = emptyMap(),
) {
    val tokens = block.tokens
    val first = tokens[selection.first]
    val last = tokens[selection.last]
    val word = block.text.substring(first.start, last.end)
    // The Chinese card: dictionary entry, characters, readings. Other languages: their own part below.
    val zh = engine as? ZhEngine
    // A language with an alphabet (Spanish, English): its readings of the word, the one the context chose first.
    val alpha = engine as? com.hanreader.app.lang.AlphabeticModule
    val es = remember(engine, tokens, selection) { alpha?.cardAnalyses(tokens, block.text, selection.first, selection.last).orEmpty() }
    // The word «Знаю» and the conjugation are about (limitarse: limitar).
    val esLemma = remember(engine, es) { alpha?.cardLemma(es) }
    val entry = remember(word) { zh?.lookup(word)?.takeIf { it.hasDefinition } }
    // A combination the dictionary lacks: its dictionary words (革命 + 党), else its characters.
    val composed = remember(word) { if (entry == null) zh?.compose(word) else null }
    val chars = remember(word) { if (entry == null) composed ?: zh?.characters(word).orEmpty() else emptyList() }
    // The word cards and «Знаю» are about: Spanish hablo → hablar; Chinese: the word itself.
    val cardWord = remember(word, esLemma, engine) { if (zh != null) word else esLemma ?: engine.lemma(word) }
    // One token: its reading in context (慢慢地 de, not the dictionary's dì).
    val contextualToken = remember(first, aiCheck) { AiPinyin.apply(first, aiCheck) }
    val contextualPinyin = contextualToken.pinyin
    val japaneseReading = contextualToken.jaReading.takeIf { selection.first == selection.last }
    // A construction DeepSeek read anew (借钱不还: bù huán) keeps that reading over the dictionary's.
    val aiReading = remember(tokens, selection, aiCheck) {
        if (aiCheck?.pinyin == null || aiCheck.state != "accepted") null
        else tokens.subList(selection.first, selection.last + 1).filter { it.kind == TokenKind.HAN }
            .map { AiPinyin.apply(it, aiCheck) }.takeIf { t -> t.any { it.pinyin.isNotEmpty() } }?.joinToString(" ") { it.pinyin }
    }
    val reading = if (zh == null) "" else if (selection.first == selection.last && contextualPinyin.isNotEmpty())
        contextualPinyin
        else aiReading ?: entry?.pinyin ?: tokens.subList(selection.first, selection.last + 1).joinToString(" ") { it.pinyin }
    // A single token keeps the meanings of its reading on the page (得 de, 重重 zhòng zhòng).
    val pageReading = if (zh != null && selection.first == selection.last) first.pinyin.takeIf { it.isNotEmpty() } else null
    val selectedMeaning = first.contextMeaning.takeIf { selection.first == selection.last }
    val russian = zh?.russianSenses(word, pageReading, selectedMeaning) ?: es.firstOrNull()?.entry?.let { alpha?.senses(it) }.orEmpty()
    val otherReadings = remember(word, pageReading) { zh?.otherReadings(word, pageReading).orEmpty() }
    // A tapped marker of a Chinese construction in this sentence (把, 虽然 … 但是): what the construction means.
    val grammar = remember(word, selection) {
        if (zh == null || selection.first != selection.last) emptyList() else {
            val r = Highlights.sentence(block, selection.first, selection.first)
            com.hanreader.app.zh.Grammar.at(tokens.subList(r.first, r.last + 1).map { it.text }, selection.first - r.first)
        }
    }
    // The reader's own meaning: for this place, this book or every book; the nearest wins.
    val meaningKeys = remember(word, selection, es) {
        val key = if (zh != null) word else es.firstOrNull()?.entry?.key ?: word.lowercase()
        MeaningScope.entries.associateWith { meaningKey(it, key) }
    }
    val own = MeaningScope.entries.firstNotNullOfOrNull { sc -> userMeanings[meaningKeys.getValue(sc)]?.let { sc to it } }
    val userMeaning = own?.second
    // A name without a Russian meaning: the name in Russian letters (罗飞 «Ло Фэй (имя)»), not its characters' meanings.
    val nameInRussian = remember(word) {
        if (zh == null || russian.isNotEmpty() || (word !in bookNames && word !in userNames && zh.nameKind(word) == null)) null
        else {
            val syllables = tokens.subList(selection.first, selection.last + 1).flatMap { t -> t.syllables.ifEmpty { t.pinyin.split(' ') } }
            com.hanreader.app.zh.Palladius.name(syllables, ChineseNames.isSurname(word[0]) && word.length in 2..4)?.let { "$it (имя)" }
        }
    }
    // A language with an alphabet: the reading the sentence chose (with its meaning, «durmiente#шпала»), else the card's first.
    val alphaReading = first.pinyin.takeIf { '#' in it && (selection.first == selection.last || com.hanreader.app.lang.ContextRules.key(it) == es.firstOrNull()?.entry?.key) } ?: es.firstOrNull()?.entry?.key
    val aiTranslation = aiCheck?.takeIf { it.state == "accepted" }?.translation
    val aiExpression = aiCheck?.takeIf { row -> userMeaning == null && aiTranslation != null &&
        (row.original.any(Char::isWhitespace) || tokens.count {
            it.kind == TokenKind.HAN && it.start >= row.start && it.end <= row.end
        } > 1) }?.let { row -> if (zh != null) engine.searchForm(row.original) else row.original }
    val aiExpressionReading = if (zh != null && aiExpression != null && aiCheck != null)
        tokens.filter { it.kind == TokenKind.HAN && it.start >= aiCheck.start && it.end <= aiCheck.end }
            .map { it.pinyin }.filter { it.isNotBlank() }.joinToString(" ") else ""
    val saveWord = aiExpression ?: cardWord
    val translation = userMeaning ?: aiTranslation ?: nameInRussian ?: (if (zh == null) engine.cardTranslation(word, alphaReading) else zh.cardTranslation(word, pageReading, selectedMeaning))
        ?: chars.joinToString(" + ") { engine.cardTranslation(it.word) ?: it.shortGloss(1) }.ifEmpty { "нет в словаре" }
    val sentence = remember(word, selection) { ChapterBuilder.sentence(block.text, first.start, last.end) }
    var status by remember(word) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val isSaved = saveWord in saved

    val context = LocalContext.current
    LaunchedEffect(Unit) { ReadingChecks.record(context, ReadingChecks.Event.OPEN) }
    var correcting by remember(selection, word) { mutableStateOf(false) }
    var correctingHere by remember(selection, word) { mutableStateOf(false) }
    var details by remember(selection, word) { mutableStateOf(false) }
    val growLeft = SelectionBounds.neighbour(tokens, selection.first, -1)
    val growRight = SelectionBounds.neighbour(tokens, selection.last, 1)
    val shrinkLeft = SelectionBounds.shrink(tokens, selection.first..selection.last, true)
    val shrinkRight = SelectionBounds.shrink(tokens, selection.first..selection.last, false)
    fun changeBounds(range: IntRange) {
        ReadingChecks.record(context, ReadingChecks.Event.BOUNDARY)
        onChange(selection.copy(first=range.first,last=range.last))
    }
    val phrase = remember(engine, block.text, tokens, selection) {
        if (selection.first != selection.last) null
        else alpha?.let { e -> e.phraseAt(tokens,block.text,selection.first)?.let { r ->
            val key = e.phraseKey(tokens,block.text,r.first,r.last) ?: block.text.substring(tokens[r.first].start,tokens[r.last].end)
            val meaning = e.cardAnalyses(tokens,block.text,r.first,r.last).firstOrNull()?.entry?.let { e.senses(it).firstOrNull() }
            Triple(r,key,meaning ?: e.cardTranslation(key))
        } }
    }
    val titleEnd = phrase?.first?.takeIf { it.first == selection.first && first.phraseLemma == cardWord }
        ?.let { tokens[it.last].end } ?: last.end
    val shownWord = block.shown.substring(first.start, titleEnd)
    val sourceWord = block.text.substring(first.start, titleEnd)
    var writing by remember(selection, shownWord) { mutableStateOf(false) }
    // Japanese: kanji and kana are written with KanjiVG strokes, readings from KANJIDIC2.
    val japaneseWriting = zh == null && com.hanreader.app.lang.Languages.current == com.hanreader.app.lang.Languages.JAPANESE &&
        shownWord.any(com.hanreader.app.ja.JaScript::isJapanese)
    if (writing && japaneseWriting) {
        val writingChars = com.hanreader.app.writing.rememberJapaneseWritingChars(shownWord)
        val writingExample = remember(shownWord, selection, translation, japaneseReading) {
            com.hanreader.app.WordCard(
                language = com.hanreader.app.lang.Languages.JAPANESE.tag, word = shownWord,
                reading = japaneseReading.orEmpty(), translation = translation,
                example = ChapterBuilder.sentence(block.shown, first.start, titleEnd), exampleTranslation = "",
            )
        }
        val savedCards = remember(writingCards) { writingCards.values.flatten() }
        com.hanreader.app.writing.WritingSheet(shownWord, writingChars, example = writingExample, savedCards = savedCards,
            script = com.hanreader.app.writing.WritingScript.JAPANESE) { writing = false }
    }
    if (writing && zh != null) {
        val writingChars = remember(shownWord, tokens, selection, aiCheck, zh) {
            val syllables = tokens.subList(selection.first, selection.last + 1).flatMap { raw ->
                val token = AiPinyin.apply(raw, aiCheck)
                token.display.mapIndexedNotNull { index, char ->
                    if (char.isHan()) token.syllables.getOrNull(index).orEmpty() else null
                }
            }
            shownWord.filter { it.isHan() }.mapIndexed { index, char ->
                val dictionaryChar = zh.searchForm(char.toString())
                val pronunciation = syllables.getOrNull(index)?.takeIf(String::isNotBlank) ?: zh.reading(dictionaryChar)
                com.hanreader.app.writing.WritingChar(char.toString(), pronunciation, zh.charGloss(dictionaryChar, pronunciation))
            }
        }
        val writingExample = remember(shownWord, selection, translation) {
            com.hanreader.app.WordCard(
                language = com.hanreader.app.lang.Languages.CHINESE.tag, word = shownWord,
                reading = writingChars.mapNotNull { it.pinyin }.joinToString(" "), translation = translation,
                example = ChapterBuilder.sentence(block.shown, first.start, titleEnd), exampleTranslation = "",
            )
        }
        val savedCards = remember(writingCards) { writingCards.values.flatten() }
        com.hanreader.app.writing.WritingSheet(shownWord, writingChars, example = writingExample, savedCards = savedCards) { writing = false }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Wraps: a long combination must not squeeze the reading into a column.
            val mark by key(cardWord) { remember(cardWord) { markOf(cardWord) }.collectAsState(initial = null) }
            val knownNow = when (mark?.source) {
                ReaderViewModel.UNKNOWN -> false
                "manual" -> true
                else -> isKnown(cardWord) || (first.phraseLemma == cardWord && first.pinyin in known)
            }
            val wordChar = com.hanreader.app.lang.Languages.current.isWordChar
            val canMark = if (alpha != null) word.any(wordChar) && word.all {
                wordChar(it) || it in "'’- " || Character.getType(it) == Character.NON_SPACING_MARK.toInt()
            } else word.length <= 8 && word.all(wordChar)
            val knownReason = when {
                mark?.source == ReaderViewModel.UNKNOWN -> "отмечено «Не знаю»"
                mark?.source == "manual" -> "отмечено «Знаю»"
                mark != null -> "знакомо по уровню " + mark!!.source.replace("hsk3:", "HSK 3.0 · ").replace("hsk2:", "HSK 2.0 · ")
                    .let { s -> engine.levels?.takeIf { zh == null && s.startsWith(com.hanreader.app.lang.Languages.current.tag + ":") }
                        ?.label(s.substringAfter(':').toIntOrNull() ?: 0) ?: s }
                word in known || cardWord in known -> "выучено в карточках"
                knownNow -> "знакомо по частям слова"
                else -> null
            }
            Row(verticalAlignment = Alignment.Top) {
                FlowRow(Modifier.weight(1f), verticalArrangement = Arrangement.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(shownWord, fontFamily = WordFont, fontSize = when { shownWord.length > 6 -> 28.sp; shownWord.length >= 3 -> 32.sp; else -> 40.sp }, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.alignByBaseline())
                    if (shownWord != sourceWord) {
                        Text(sourceWord, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
                    }
                    // A form of another word: hablo → hablar.
                    if (zh == null && !cardWord.equals(sourceWord, ignoreCase = true)) {
                        Text("→ $cardWord", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.alignByBaseline())
                    }
                    Text(if (zh == null) japaneseReading ?: es.firstOrNull()?.entry?.pronunciation.orEmpty() else reading, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.alignByBaseline())
                }
                if (canMark) KnownToggle(known = knownNow, onKnown = { onKnown(cardWord, it) })
            }
            // A set expression: said before its meaning, since it is not read word by word.
            idiomKind(entry?.gloss)?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            val primaryMeaning = userMeaning ?: aiTranslation ?: nameInRussian ?: russian.firstOrNull() ?: translation
            MeaningSummary(primaryMeaning, russian,
                aiTranslation != null || selectedMeaning != null || es.firstOrNull()?.entry?.contextMeaning != null,
                own?.first, userMeaning != null || aiTranslation != null || nameInRussian != null || russian.isNotEmpty())
            if (zh != null && shownWord.any { it.isHan() } || japaneseWriting) {
                TextButton(onClick = { writing = true }) {
                    Icon(LexiconIcons.Pen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Написать")
                }
            }
            if (knownNow && markedContextSense) {
                Text("Здесь у слова другое значение", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!knownNow && wordFamiliarity != null) {
                Text("${wordFamiliarity.level.label} · Встреч: ${wordFamiliarity.encounters} · " +
                    "Без подсказки и словаря: ${wordFamiliarity.unassisted} · Обращений: ${wordFamiliarity.lookups}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Only a meaning chosen for this place (own or DeepSeek's) can differ from the card's; the dictionary's cannot.
            studyPanel?.invoke(saveWord, (userMeaning ?: aiTranslation).orEmpty(), sentence)
            DoubtRow(word, cardWord, primaryMeaning, sentence, doubtSource) { correctingHere = true; correcting = true }
            key(selection) { OwnMeaning(word, own, editing = correcting, startHere = correctingHere, onEditingChange = { open -> if (open) correctingHere = false; correcting = open }, suggestions = remember(word, russian, es) {
                (russian + es.drop(1).flatMap { it.entry.ru.take(2) }).distinct().take(8)
            }) { scope, text, _ ->
                val value = text.trim()
                ContextMeanings.edits(meaningKeys,scope,value).forEach { (key, meaning) -> onUserMeaning(key,meaning) }
                Doubts.correct(context,word,sentence,value,scope)
                if (value.isNotEmpty()) ReadingChecks.record(context,ReadingChecks.Event.CORRECT)
            } }
            Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                Text(sentence, Modifier.padding(14.dp), fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { speaker.speak(word, STUDY_LANGUAGE) }) {
                    Icon(LexiconIcons.Volume, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Слово")
                }
                OutlinedButton(onClick = { speaker.speak(sentence, STUDY_LANGUAGE) }) {
                    Icon(LexiconIcons.Volume, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Фраза")
                }
            }
            if (onReadFromHere != null) {
                OutlinedButton(onClick = onReadFromHere, modifier = Modifier.fillMaxWidth()) {
                    Icon(LexiconIcons.Play, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Читать отсюда")
                }
            }
            Surface(
                onClick = {
                    // Spanish: the card's second line is the part of speech and gender («сущ., ж. р.»).
                    onSave(saveWord, if (aiExpression != null) aiExpressionReading else if (zh == null) es.firstOrNull()?.entry?.let { e ->
                        val pronunciation = japaneseReading?.takeIf { word == saveWord } ?: e.pronunciation
                        listOf(pronunciation, e.posLabel).filter { it.isNotEmpty() }.joinToString(" · ")
                    } ?: japaneseReading?.takeIf { word == saveWord }.orEmpty() else reading, primaryMeaning, sentence) { r ->
                        scope.launch {
                            status = r.fold(
                                onSuccess = { created -> if (created) "Добавлено в карточки" else "Уже в карточках: добавлен новый пример" },
                                onFailure = { "Не удалось сохранить: ${it.message}" }
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(if (writingCards[saveWord].orEmpty().any { it.translation == primaryMeaning }) "Добавить пример к карточке"
                        else if (isSaved) "Сохранить отдельное значение" else if (aiExpression != null) "Сохранить выражение в карточки" else "Сохранить в карточки", style = MaterialTheme.typography.titleMedium)
                }
            }
            status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            speaker.message.takeIf { it.isNotEmpty() }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            phrase?.let { (range, phraseWord, meaning) ->
                Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Выражение: $phraseWord", style = MaterialTheme.typography.titleSmall)
                        meaning?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        TextButton(onClick = { changeBounds(range) }) { Text("Выделить выражение") }
                    }
                }
            }
            WordHistoryPanel(engine.info.tag, if (selection.first == selection.last) engine.lemma(word) else word.lowercase())
            if (aiAvailable) {
                val status = aiWordStatus(aiCheck, aiEnabled, aiChecking, aiMessage, aiAutomatic, aiLimitReached, userMeaning != null)
                WordSheetSection("DeepSeek", subtitle = status) {
                    AiWordControls(aiCheck, aiEnabled, aiBusy || aiChecking, aiLimitReached, userMeaning != null, onAiCheck, onAiState,
                        refinable = aiRefinable(word))
                    aiExplain?.invoke()
                }
            }
            TextButton(onClick = { details = !details }, contentPadding = PaddingValues(0.dp)) {
                Text(if (details) "Скрыть разбор и словарь" else "Разбор и словарь")
            }
            if (details) {
                if (canMark && knownReason != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(knownReason.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (mark?.source == ReaderViewModel.UNKNOWN || mark?.source == "manual") {
                            TextButton(onClick = { onClearKnown(cardWord) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("Сбросить", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                // Meanings of the individual characters (目 глаз, 不 не…).
                val charRows = remember(word, selection) {
                    val inWord = tokens.subList(selection.first, selection.last + 1)
                    val syllables = inWord.flatMap { t -> if (t.syllables.size == t.text.length) t.syllables else List(t.text.length) { "" } }
                    if (zh == null || entry == null || word.length !in 2..4 || !word.all { it.isHan() }) emptyList()
                    else word.mapIndexed { k, c -> c.toString() to zh.charGloss(c.toString(), syllables.getOrNull(k)?.takeIf { it.isNotEmpty() }) }
                        .takeIf { rows -> rows.all { it.second != null } }.orEmpty()
                }
                if (charRows.isNotEmpty()) CharBreakdown(charRows)
                (if (zh != null && selectedMeaning != null) "локальное контекстное правило" else zh?.russianSource(word)?.label
                    ?: es.firstOrNull()?.let { it.entry.source ?: if (it.entry.machine) "машинный перевод Викисловаря" else "Викисловарь" })?.let {
                    Text("Русский · $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val measureWords = remember(word) { zh?.measureWords(word).orEmpty() }
                if (measureWords.isNotEmpty()) {
                    Text("Счётное слово: " + measureWords.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (otherReadings.isNotEmpty()) {
                    Text("Другие чтения", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    otherReadings.take(3).forEach { (p, ru) ->
                        Text("$p — $ru", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                grammar.forEach { GrammarNote(it.point) }
                if (entry != null) {
                    if (russian.isNotEmpty()) {
                        Text("English", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    entry.gloss.split("; ", "/").map { it.trim() }.filter { it.isNotEmpty() }
                        .take(if (russian.isEmpty()) 6 else 3).forEachIndexed { i, sense ->
                        Text(
                            "${i + 1}. $sense",
                            style = if (russian.isEmpty()) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                            color = if (russian.isEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    recommendation?.let { r ->
                        Text(
                            "Рекомендовано для твоего уровня: в книге ${r.bookCount} раз" +
                                (if (r.level in 1..7) " · HSK ${HskSystem.HSK3.levelTitle(r.level)}" else ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalThemeSpec.current.recommendedLine
                        )
                    }
                    if (entry.rank > 0) {
                        Text("Частотность: №${entry.rank}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (zh != null) {
                    Text(
                        if (composed != null) "Сочетание слов:" else "Слова нет в словаре. По иероглифам:",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    chars.forEach { c ->
                        Text("${c.word}  ${c.pinyin} — ${engine.cardTranslation(c.word) ?: c.shortGloss(2)}", style = MaterialTheme.typography.bodyLarge)
                    }
                } else if (es.isEmpty()) {
                    Text("Слова нет в словаре", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (zh == null && es.isNotEmpty()) {
                    // Spanish: what the form is (hablar, гл. · 3 л. ед. ч., претерит), other readings, English.
                    es.forEachIndexed { i, a ->
                        val about = listOf(a.entry.posLabel, a.grammar).filter { it.isNotEmpty() }.joinToString(" · ")
                        if (i > 0) {
                            Text("${a.entry.lemma} — ${(a.entry.ru.ifEmpty { a.entry.en }).take(2).joinToString("; ")}",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (about.isNotEmpty()) {
                            Text((if (i > 0 || a.entry.lemma != word.lowercase()) a.entry.lemma + ": " else "") + about,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    // Grammar of a verb form: tense or mood, person, compound forms with the neighbours, when it is used.
                    val note = remember(word, selection) {
                        alpha?.takeIf { selection.first == selection.last }?.formNote(tokens, selection.first, es)
                    }
                    note?.let { n ->
                        Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Разбор", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                n.construction?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontFamily = WordFont) }
                                Text(n.tense, style = MaterialTheme.typography.bodyLarge)
                                n.person?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                                n.pronouns?.let { Text("с местоимениями: $it", style = MaterialTheme.typography.bodyMedium) }
                                Text(n.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    // The whole conjugation of the verb, on demand (built from the forms table in the background).
                    if (es.first().entry.isVerb) {
                        val lemma = esLemma ?: es.first().entry.lemma
                        var showConj by remember(lemma) { mutableStateOf(false) }
                        TextButton(onClick = { showConj = !showConj }, contentPadding = PaddingValues(0.dp)) {
                            Text(if (showConj) "Скрыть спряжение" else "Спряжение $lemma")
                        }
                        if (showConj) {
                            // Null while it is being built; then the table, or nothing when the language has none.
                            val conj by produceState<Result<com.hanreader.app.lang.Conjugation?>?>(null, lemma) {
                                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                    runCatching { alpha?.conjugationTable(lemma) }
                                }
                            }
                            val c = conj
                            if (c == null) Text("Собираю формы…", style = MaterialTheme.typography.bodySmall)
                            else c.getOrNull()?.let { ConjugationTable(it) } ?: Text("Форм нет в словаре", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    val en = es.first().entry.en
                    if (en.isNotEmpty()) {
                        Text("English", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        en.take(if (russian.isEmpty()) 4 else 2).forEachIndexed { i, sense ->
                            Text("${i + 1}. $sense", style = if (russian.isEmpty()) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                                color = if (russian.isEmpty()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } // Optional dictionary and grammar details.
            WordSheetSection("Границы выделения") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { growLeft?.let { changeBounds(it..selection.last) } }, enabled = growLeft != null) { Text("← слово") }
                    OutlinedButton(onClick = { growRight?.let { changeBounds(selection.first..it) } }, enabled = growRight != null) { Text("слово →") }
                    if (shrinkLeft != null) OutlinedButton(onClick = { changeBounds(shrinkLeft) }) { Text("Убрать слева") }
                    if (shrinkRight != null) OutlinedButton(onClick = { changeBounds(shrinkRight) }) { Text("Убрать справа") }
                }
                // The dictionary glued two words together (把头 «подрядчик» where the text means 把 + 头): split it.
                val oneMultiChar = selection.first == selection.last && word.length >= 2 && word.all { it.isHan() }
                if (oneMultiChar) {
                    TextButton(onClick = { onSplit(word, true) }, contentPadding = PaddingValues(0.dp)) {
                        Text("Разделить «$word» на отдельные слова")
                    }
                } else if (word in userSplits) {
                    TextButton(onClick = { onSplit(word, false) }, contentPadding = PaddingValues(0.dp)) {
                        Text("Соединить «$word» обратно")
                    }
                }
            }
            WordSheetSection("Заметки и Википедия") {
                if (onWikipedia != null) TextButton(onClick = onWikipedia, contentPadding = PaddingValues(0.dp)) { Text("Найти в Википедии") }
                entityPanel?.invoke()
                val lexiconName = zh?.nameKind(word)
                val isUserName = word in userNames
                if (lexiconName != null || isUserName) {
                    Text(
                        "Имя собственное · " + (lexiconName?.title ?: "отмечено тобой"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (lexiconName == null) {
                    OutlinedButton(
                        onClick = { onUserName(word, !isUserName) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Text(if (isUserName) "Это не имя" else "Это имя — не учить, не подчёркивать")
                    }
                }
                val sentenceRange = remember(selection) { Highlights.sentence(block, selection.first, selection.last) }
                HighlightPanel(
                    current = highlight,
                    canWiden = sentenceRange != selection.first..selection.last,
                    onColor = { c, whole -> onHighlight(c, highlight, whole) },
                    onWholeBook = { on -> onHighlightWholeBook(highlight, on) },
                    onSentence = { onChange(selection.copy(first = sentenceRange.first, last = sentenceRange.last, phrase = true, done = true)) },
                    onNote = { n -> highlight?.let { onNote(it, n) } },
                    onRemove = { highlight?.let(onRemoveHighlight) }
                )
            }
        }
    }
}

@Composable
private fun WordSheetSection(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text(if (expanded) "−" else "+")
        }
    }
    if (expanded) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

/** A verb's forms by tense and person (yo hablo, tú hablas…), the forms without a person first. */
@Composable
private fun ConjugationTable(c: com.hanreader.app.lang.Conjugation) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (c.nonFinite.isNotEmpty()) Text(c.nonFinite.joinToString("   "), style = MaterialTheme.typography.bodyMedium)
        for ((tense, rows) in c.tenses) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(tense, style = MaterialTheme.typography.labelLarge)
                for ((who, forms) in rows) {
                    Row {
                        Text(who, Modifier.width(118.dp), style = MaterialTheme.typography.bodySmall, color = muted)
                        Text(forms, style = MaterialTheme.typography.bodyMedium, fontFamily = WordFont)
                    }
                }
            }
        }
    }
}

/** The kind of set expression a dictionary meaning marks, CC-CEDICT style: chengyu, proverb, xiehouyu. */
internal fun idiomKind(gloss: String?): String? = when {
    gloss == null -> null
    gloss.contains("(xiehouyu)") -> "歇后语 · иносказание: первая часть намекает на смысл второй"
    gloss.contains("(proverb)") -> "谚语 · пословица"
    gloss.contains("(idiom)") -> "成语 · идиома: смысл не складывается из слов"
    else -> null
}

/** A grammar construction the tapped word belongs to: its pattern, what it means, an example. */
@Composable
private fun GrammarNote(point: com.hanreader.app.zh.GrammarPoint) {
    Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Грамматика · ${point.title}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(point.explanation, style = MaterialTheme.typography.bodyMedium)
            Text(point.example, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
            Text(point.exampleRu, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** «Знаю» / «Не знаю» as one small two-part switch next to the word: the current state is filled. */
@Composable
internal fun KnownToggle(known: Boolean, onKnown: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.height(36.dp).border(1.dp, scheme.outline, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp))
    ) {
        for (value in listOf(true, false)) {
            val selected = known == value
            Box(
                Modifier.fillMaxHeight().background(if (selected) scheme.primary else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onKnown(value) }).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (value) "Знаю" else "Не знаю",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Playback controls in the reader's reserved header. */
@Composable
private fun ReadAloudBar(r: ReadAloud, onSeek: () -> Unit, modifier: Modifier = Modifier) {
    var voiceMenu by remember { mutableStateOf(false) }
    var practiceMenu by remember { mutableStateOf(false) }
    if (voiceMenu) VoiceDialog(onDismiss = { voiceMenu = false })
    if (practiceMenu) ReadAloudPracticeDialog(r, onDismiss = { practiceMenu = false },
        onVoice = { practiceMenu = false; voiceMenu = true })
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { r.previous(); onSeek() }) { Icon(LexiconIcons.SkipBack, contentDescription = "Предыдущее предложение") }
            IconButton(onClick = { if (r.playing) r.pause() else r.resume() }) {
                Icon(if (r.playing) LexiconIcons.Pause else LexiconIcons.Play,
                    contentDescription = when {
                        r.playing -> "Пауза"
                        r.sentenceFinished -> "Воспроизвести следующее предложение"
                        else -> "Продолжить"
                    }, tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = { r.next(); onSeek() }) { Icon(LexiconIcons.SkipForward, contentDescription = "Следующее предложение") }
            IconButton(onClick = r::toggleRepeat) {
                Icon(LexiconIcons.Repeat,
                    contentDescription = if (r.repeat) "Повтор предложения включён" else "Повторять предложение",
                    tint = if (r.repeat) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { practiceMenu = true }) {
                Icon(LexiconIcons.Settings, contentDescription = "Настройки озвучки", modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                val left = sleepMinutesLeft(r)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (r.practicePause) "Пауза" else speechRateLabel(r.rate))
                    Text(
                        "${(r.position + 1).coerceAtMost(r.total)}/${r.total}" + when {
                            left != null -> " · сон $left′"
                            r.sleepMinutes == ReadAloud.SLEEP_CHAPTER -> " · сон ⏹"
                            else -> ""
                        },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = r::stop) { Icon(LexiconIcons.Close, contentDescription = "Остановить чтение") }
        }
    }
}

/** The reader's own meaning: shown first; added, edited or removed in place, for this place, this book or every book. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OwnMeaning(
    word: String,
    /** The meaning set now and where it applies; null: none. */
    own: Pair<MeaningScope, String>?,
    editing: Boolean,
    startHere: Boolean = false,
    onEditingChange: (Boolean) -> Unit,
    /** Dictionary senses to pick with one tap. */
    suggestions: List<String>,
    /** (where, meaning — blank removes it, where it applied before) */
    onChange: (MeaningScope, String, MeaningScope?) -> Unit
) {
    var text by remember(word, own) { mutableStateOf(own?.second.orEmpty()) }
    // A correction of one occurrence must not silently replace other senses in the book.
    var scope by remember(word, own, editing, startHere) { mutableStateOf(if (startHere) MeaningScope.HERE else own?.first ?: MeaningScope.HERE) }
    if (editing) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.material3.OutlinedTextField(
                value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Моё значение") }, placeholder = { Text("например: держать в руках") },
                shape = RoundedCornerShape(14.dp), maxLines = 4
            )
            if (suggestions.isNotEmpty()) {
                Text("Из словаря", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    suggestions.forEach { s ->
                        androidx.compose.material3.SuggestionChip(onClick = { text = s }, label = { Text(s) })
                    }
                }
            }
            Text("Где показывать", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MeaningScope.entries.forEach { sc ->
                    androidx.compose.material3.FilterChip(selected = scope == sc, onClick = { scope = sc }, label = { Text(sc.title) })
                }
            }
            Row {
                TextButton(onClick = { onChange(scope, text.trim(), own?.first); onEditingChange(false) }, enabled = text.isNotBlank()) { Text("Сохранить") }
                if (own != null) TextButton(onClick = { onChange(own.first, "", null); onEditingChange(false) }) { Text("Удалить") }
                TextButton(onClick = { text = own?.second.orEmpty(); scope = own?.first ?: MeaningScope.HERE; onEditingChange(false) }) { Text("Отмена") }
            }
        }
    } else {
        TextButton(onClick = { onEditingChange(true) }, contentPadding = PaddingValues(0.dp)) {
            Text(if (own != null) "Изменить моё значение" else "+ Своё значение")
        }
    }
}

/** One line per character of a word: the character and its meaning in a few words. */
@Composable
internal fun CharBreakdown(rows: List<Pair<String, String?>>, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((c, gloss) in rows) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c, fontFamily = WordFont, fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(8.dp))
                Text(
                    gloss.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

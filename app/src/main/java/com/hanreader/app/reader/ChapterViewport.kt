package com.hanreader.app.reader

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanreader.app.Appearance
import com.hanreader.app.AppearanceStore
import com.hanreader.app.GlossMode
import com.hanreader.app.LexiconIcons
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.ReaderKeys
import com.hanreader.app.ReadingMode
import com.hanreader.app.zh.TokenKind
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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

internal val HEADER_H = 44.dp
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

@Composable
internal fun RunningFooter(left: String, right: String, onSummary: (() -> Unit)? = null) {
    val spec = LocalThemeSpec.current
    Row(Modifier.fillMaxWidth().height(FOOTER_H), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (onSummary == null) {
                Text(left, color = spec.muted, fontFamily = spec.display, fontSize = 12.sp, maxLines = 1)
            } else {
                // Keep the same footer height. Never float the exercise over the last lines of prose.
                Text("Итог главы →", Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onSummary),
                    color = spec.accent, fontFamily = spec.display, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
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
    onSummary: (() -> Unit)? = null,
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
            val positionListener by rememberUpdatedState(onPosition)
            fun saveAt(block: Int, char: Int) {
                if (saved[0] == block && saved[1] == char) return
                saved[0] = block
                saved[1] = char
                val listener = positionListener
                if (listener != null) listener(chapter.index, block, char)
                else vm?.savePosition(chapter.index, block, char)
            }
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
                    val offset = chapter.blocks.getOrNull(block).sourceOffset(char)
                    val target = lead + Paginator.pageFor(list, block, offset)
                    scope.launch {
                        if (pager.currentPage != target || pager.isScrollInProgress) pager.scrollToPage(target)
                        // A search hit can be on this very page. Its exact address must survive
                        // reflow, reopening the book and switching to continuous scrolling.
                        if (pager.currentPage == target && block in chapter.blocks.indices) saveAt(block, offset)
                    }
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
                            if (saved[0] !in chapter.blocks.indices || Paginator.pageFor(list, saved[0], saved[1]) != p - lead) {
                                saveAt(page.firstBlock, page.firstChar)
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
                        right = "${shown + 1} / ${list.size}",
                        onSummary = onSummary.takeIf { pageIndex == list.lastIndex }
                    )
                }
            }
        }
    }
}

private data class ScrollFrame(val item: Int, val pixels: Int)

// Identity separates successive seeks, even if they land on the same line.
private class ScrollMove(val moving: Boolean = false, val landing: ScrollFrame? = null)

/** Scroll mode: the chapter as one long column. */
@OptIn(FlowPreview::class)
@Composable
internal fun ScrollChapter(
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
    val listState = key(book.entity.id, chapter.index) { rememberLazyListState() }
    val scope = key(listState, encounterViewport) { rememberCoroutineScope() }
    val blocks = chapter.blocks
    val charsLeft = remember(blocks) {
        IntArray(blocks.size + 1).apply {
            for (i in blocks.indices.reversed()) {
                val tokens = (blocks[i] as? ReaderBlock.Text)?.tokens.orEmpty()
                this[i] = this[i + 1] + tokens.sumOf { if (it.kind == TokenKind.HAN) it.text.length else 0 }
            }
        }
    }
    val manualNavigation by rememberUpdatedState(onManualNavigation)
    val currentBook by rememberUpdatedState(book.entity)
    val currentSpeed by rememberUpdatedState(speed)
    val progress by rememberUpdatedState(onProgress)
    val safeTop by rememberUpdatedState(with(density) { (bars.calculateTopPadding() + HEADER_H).toPx() })
    val safeBottom by rememberUpdatedState(with(density) { bars.calculateBottomPadding().toPx() })
    fun frame() = ScrollFrame(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
    var move by remember(listState) { mutableStateOf(ScrollMove(landing = frame())) }

    suspend fun seek(target: Int, char: Int, speech: Boolean = false, restore: Boolean = false) {
        val block = target.coerceIn(0, blocks.size)
        val text = blocks.getOrNull(block) as? ReaderBlock.Text
        val offset = text.sourceOffset(char)
        val drawn = if (speech || offset > 0) text?.drawnOffset(offset) else null
        val knownLine = drawn?.let { encounterViewport.lineBounds(block, it) }
        if (speech && knownLine != null && knownLine.top >= encounterViewport.viewport.top + safeTop &&
            knownLine.bottom <= encounterViewport.viewport.bottom - safeBottom) return

        val request = ScrollMove(moving = true)
        move = request
        try {
            // Item 0 is the chapter banner. A whole paragraph is one lazy item, even if
            // it spans many screens. Wait for its measured lines when it was off screen.
            if (knownLine == null) listState.scrollToItem(block + 1)
            if (drawn != null) {
                val line = knownLine ?: kotlinx.coroutines.withTimeoutOrNull(1_000) {
                    snapshotFlow { encounterViewport.lineBounds(block, drawn) }.filterNotNull().first()
                }
                if (move !== request) return
                if (line != null) listState.scrollBy(line.top - encounterViewport.viewport.top - safeTop)
            }
            if (move === request && !restore && block in blocks.indices) vm.savePosition(chapter.index, block, offset)
        } finally {
            // Preserve the exact hit even when the chapter ends too soon to put it at the top.
            if (move === request) move = ScrollMove(landing = frame().takeIf { block in blocks.indices })
        }
    }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) {
                if (move.moving) move = ScrollMove()
                manualNavigation()
            }
        }
    }
    DisposableEffect(listState, encounterViewport) {
        registerSpeechScroll { block, char -> seek(block, char, speech = true) }
        registerJump { block -> scope.launch { seek(block, 0) } }
        registerBlockJump { block, char -> scope.launch { seek(block, char) } }
        onDispose { registerJump(null); registerBlockJump(null); registerSpeechScroll(null) }
    }
    LaunchedEffect(listState, encounterViewport) {
        val saved = currentBook
        if (chapter.index == saved.chapterIndex && (saved.blockIndex > 0 || saved.charOffset > 0)) {
            seek(saved.blockIndex, saved.charOffset, restore = true)
        }
    }
    // Cancelling a restore with a drag must not cancel subsequent progress tracking.
    LaunchedEffect(listState, encounterViewport) {
        var previous: ScrollMove? = null
        var shown = emptyList<WikiVisibleSpan>()
        var readAt = 0L
        snapshotFlow { move to frame() }
            .debounce(400)
            .collect { (navigation, stop) ->
                if (move !== navigation || navigation.moving) return@collect
                val first = (stop.item - 1).coerceIn(0, blocks.lastIndex.coerceAtLeast(0))
                val visible = encounterViewport.visible()
                val line = if (blocks.getOrNull(first) is ReaderBlock.Text) {
                    visible.firstOrNull { it.block in first..blocks.lastIndex }
                } else null
                val block = line?.block ?: first
                val char = line?.start ?: 0
                val now = android.os.SystemClock.elapsedRealtime()
                // A seek always starts a new reading interval. Only a subsequent manual
                // scroll can earn credit for text that was actually on the screen.
                if (previous === navigation) {
                    vm.recordPage(scrollCharsPassed(blocks, shown, block, char), now - readAt)
                }
                if ((previous === navigation || stop != navigation.landing) &&
                    (block != currentBook.blockIndex || char != currentBook.charOffset)) {
                    vm.savePosition(chapter.index, block, char)
                }
                previous = navigation
                shown = visible
                readAt = now
                val last = (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: stop.item) - 1
                progress(
                    ReadingProgress(
                        block, blocks.size.coerceAtLeast(1), minutesLeft(charsLeft[block], currentSpeed), pages = false,
                        firstBlock = block, lastBlock = last.coerceAtMost(blocks.lastIndex).coerceAtLeast(block)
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

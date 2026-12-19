package com.hanreader.app.reader

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.graphicsLayer
import com.hanreader.app.HomeAction
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.hanreader.app.media.MediaImportState
import com.hanreader.app.media.MediaTranscription
import com.hanreader.app.BookEntity
import com.hanreader.app.LexiconIcons
import com.hanreader.app.Overline
import com.hanreader.app.Panel
import com.hanreader.app.ProgressBar
import com.hanreader.app.LocalThemeSpec
import com.hanreader.app.WordFont
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext

/** File types the picker offers: EPUB, FB2 (also zipped) and plain text. */
val BOOK_MIME_TYPES = arrayOf(
    "application/epub+zip", "application/x-fictionbook+xml", "application/x-fictionbook", "text/xml",
    "text/plain", "application/zip", "application/x-zip-compressed", "application/octet-stream",
    "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(vm: ReaderViewModel, padding: PaddingValues, onOpen: (Long) -> Unit, onStats: (Long) -> Unit,
    onReadingStats: () -> Unit = {}, onPaste: () -> Unit = {}, onGenerate: (() -> Unit)? = null) {
    val all by vm.library.collectAsState()
    val sort by vm.sort.collectAsState()
    val grid by vm.grid.collectAsState()
    val books = remember(all, sort) { vm.sorted(all, sort) }
    val analysis by vm.analysis.collectAsState()
    // A previous lexical snapshot, not an estimate of actual comprehension.
    val progressRows by vm.bookProgress.collectAsState(initial = emptyList())
    val knownShare = remember(progressRows) { progressRows.groupBy { it.bookId }.mapValues { (_, r) -> r.maxBy { it.day }.percent } }
    val known by vm.knownWords.collectAsState()
    val levelMark by vm.levelMark.collectAsState()
    var alternativeTo by remember { mutableStateOf(vm.suggestAfter) }
    androidx.compose.runtime.LaunchedEffect(vm) { vm.suggestAfter = null }
    var choosing by remember { mutableStateOf(alternativeTo != null) }
    var trial by remember { mutableStateOf<Long?>(null) }
    if (choosing || trial != null) {
        BookChoicePanel(vm, books, trial, onClose = { choosing = false; trial = null; alternativeTo = null },
            onOpen = onOpen, alternativeTo = alternativeTo)
    }
    var showSources by rememberSaveable { mutableStateOf(false) }
    var showStats by rememberSaveable { mutableStateOf(false) }
    val mediaState by MediaTranscription.state.collectAsState()
    var showLevel by remember { mutableStateOf(false) }
    var showWikipedia by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<BookEntity?>(null) }
    var langBook by remember { mutableStateOf<BookEntity?>(null) }
    val demo = DemoBooks.forLanguage(com.hanreader.app.lang.Languages.current.tag)
    if (showWikipedia) WikipediaLibrary(vm, onDismiss = { showWikipedia = false })
    val openDemo: () -> Unit = {
        importing = true
        error = null
        vm.openDemoBook { result ->
            importing = false
            result.onSuccess(onOpen).onFailure { error = it.message }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            error = null
            vm.importBook(uri) { r ->
                importing = false
                r.onSuccess { onOpen(it) }.onFailure { error = it.message ?: "Не удалось добавить книгу" }
            }
        }
    }

    val current = remember(all) { startBook(all) }
    val multilingual = com.hanreader.app.lang.Languages.AVAILABLE.size > 1
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val low = maxHeight < 300.dp && maxWidth >= 450.dp
        val largeText = LocalDensity.current.fontScale > 1.5f
        val columns = if (largeText || maxWidth < 350.dp) 2 else 3
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (multilingual && !low) item { LanguagePanel() }
            item {
                when {
                    current != null -> HomeAction(
                        current.title, sectionLabel(current),
                        if (current.lastOpenedAt > 0L) "Продолжить" else "Открыть книгу", low,
                        enabled = !importing
                    ) { onOpen(current.id) }
                    demo != null -> HomeAction(
                        demo.russianTitle, "Пробный рассказ · офлайн", "Читать пробную книгу", low,
                        enabled = !importing, onClick = openDemo
                    )
                    else -> HomeAction("Моя библиотека", "EPUB, FB2, TXT, DOCX, DOC", "Добавить книгу", low,
                        enabled = !importing) { picker.launch(BOOK_MIME_TYPES) }
                }
            }
            if (multilingual && low) item { LanguagePanel() }
            if (importing) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.padding(8.dp))
                    Text("Добавляю книгу…")
                }
            }
            error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (current != null || demo != null) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = { picker.launch(BOOK_MIME_TYPES) }, enabled = !importing
                        ) { Text("Добавить книгу") }
                    }
                    TextButton(onClick = { showSources = !showSources }) {
                        Text(if (showSources) "Скрыть источники" else "Другие источники")
                    }
                }
            }
            if (showSources) item {
                Column(Modifier.fillMaxWidth()) {
                    Text("Файлы книг · EPUB, FB2, FB2.ZIP, TXT, DOCX, DOC",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = onPaste, enabled = !importing) { Text("Вставить текст или ссылку") }
                    if (demo != null && books.isNotEmpty()) {
                        TextButton(onClick = openDemo, enabled = !importing) { Text("Открыть пробную книгу") }
                    }
                    TextButton(onClick = { showWikipedia = true }) { Text("Википедия · читать и сохранять статьи") }
                    if (onGenerate != null) TextButton(onClick = onGenerate) { Text("Создать текст") }
                }
            }
            if (showSources || mediaState !is MediaImportState.Idle) item {
                com.hanreader.app.media.MediaImportSection(vm, onOpen)
            }
            if (books.isEmpty()) item {
                Text(
                    "Коснись слова в книге, чтобы узнать перевод и сохранить слово вместе с предложением. Словарь и карточки работают без сети.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (books.isNotEmpty()) {
                        TextButton(onClick = { choosing = true }) { Text("Что почитать") }
                    }
                    TextButton(onClick = { showStats = !showStats }) {
                        Text(if (showStats) "Скрыть уровень и статистику" else "Уровень и статистика")
                    }
                }
            }
            if (showStats) {
                item {
                    KnownWordsPanel(known.size, levelMark, onChoose = { showLevel = true },
                        withLevels = com.hanreader.app.lang.Languages.current.levelsTitle != null)
                }
                item { ActivityPanel(vm, onReadingStats) }
                item { DoubtsPanel() }
            }
            if (books.isNotEmpty()) item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Overline("Моя библиотека", Modifier.padding(vertical = 12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SortMenu(sort, vm::setSort)
                        IconButton(onClick = { vm.setGrid(!grid) }) {
                            Icon(
                                if (grid) LexiconIcons.ListBullets else LexiconIcons.Library,
                                contentDescription = if (grid) "Показать списком" else "Показать обложками"
                            )
                        }
                    }
                }
            }
            if (grid) {
                items(books.chunked(columns), key = { row -> row.first().id }) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { book ->
                            BookTile(vm, book, analysis[book.id], knownShare[book.id]?.takeIf { known.isNotEmpty() && book.analyzedTokens > 0 }, Modifier.weight(1f), onOpen = { onOpen(book.id) }, onStats = { onStats(book.id) }, onLanguage = { langBook = book }, onTrial = { trial = book.id }, onDelete = { confirmDelete = book })
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            } else {
                items(books, key = { it.id }) { book ->
                    BookRow(
                        vm,
                        book,
                        progress = analysis[book.id],
                        known = knownShare[book.id]?.takeIf { known.isNotEmpty() && book.analyzedTokens > 0 },
                        onOpen = { onOpen(book.id) },
                        onStats = { onStats(book.id) },
                        onLanguage = { langBook = book },
                        onTrial = { trial = book.id }, onDelete = { confirmDelete = book }
                    )
                }
            }
        }
    }

    if (showLevel) {
        if (com.hanreader.app.lang.Languages.current == com.hanreader.app.lang.Languages.CHINESE) LevelDialog(vm, levelMark, onClose = { showLevel = false })
        else SimpleLevelDialog(vm, levelMark, onClose = { showLevel = false })
    }

    confirmDelete?.let { book ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Удалить книгу?") },
            text = { Text("«${book.title}» исчезнет из библиотеки. Сохранённые из неё слова и карточки останутся.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteBook(book); confirmDelete = null }) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Отмена") } }
        )
    }

    langBook?.let { book ->
        BookLanguageDialog(book, onPick = { vm.setBookLanguage(book, it); langBook = null }, onClose = { langBook = null })
    }
}

/** «Язык книги: сменить»: the book moves to the chosen language's library. */
@Composable
private fun BookLanguageDialog(book: BookEntity, onPick: (com.hanreader.app.lang.LanguageInfo) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val current = remember(book.id) { com.hanreader.app.lang.BookLanguages.of(context, book.id) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Язык книги") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "«${book.title}» будет в библиотеке выбранного языка; её словарь посчитается заново.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                com.hanreader.app.lang.Languages.AVAILABLE.forEach { l ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPick(l) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.RadioButton(selected = l.tag == current, onClick = { onPick(l) })
                        Text(l.title, Modifier.padding(start = 4.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Отмена") } }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(vm: ReaderViewModel, book: BookEntity, progress: Float?, known: Int?, onOpen: () -> Unit, onStats: () -> Unit, onLanguage: () -> Unit, onTrial: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(LocalThemeSpec.current.corner), color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Box {
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onClickLabel = "Открыть", onLongClickLabel = "Действия")
            .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BookCover(vm, book, Modifier.width(64.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(book.title, fontFamily = WordFont, fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (book.author.isNotBlank()) {
                    Text(book.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                Spacer(Modifier.height(4.dp))
                SectionPosition(book)
                known?.let { DifficultyLabel(it) }
                BookVocabularyAction(book, progress, onStats)
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onDelete) {
                Icon(LexiconIcons.Trash, contentDescription = "Удалить книгу", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Прочитать отрывок") }, onClick = { menu = false; onTrial() })
            DropdownMenuItem(text = { Text("Словарь книги") }, onClick = { menu = false; onStats() })
            if (com.hanreader.app.lang.Languages.AVAILABLE.size > 1) {
                DropdownMenuItem(text = { Text("Язык книги: сменить") }, onClick = { menu = false; onLanguage() })
            }
            DropdownMenuItem(text = { Text("Удалить", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
        }
        }
    }
}

/** Sorting the shelf or importing another title must not change which book resumes. */
internal fun startBook(books: List<BookEntity>): BookEntity? =
    books.maxByOrNull { it.lastOpenedAt }?.takeIf { it.lastOpenedAt > 0L } ?: books.maxByOrNull { it.addedAt }

/** The start of the current section. Opening a book does not mean the section has been read. */
internal fun sectionPosition(book: BookEntity): Float =
    if (book.chapterCount > 0 && book.lastOpenedAt > 0L) {
        book.chapterIndex.coerceIn(0, book.chapterCount - 1).toFloat() / book.chapterCount
    } else 0f

internal fun sectionLabel(book: BookEntity): String = when {
    book.lastOpenedAt <= 0L -> "Ещё не открыта"
    book.chapterCount <= 0 -> "Открыта ранее"
    else -> "Раздел ${book.chapterIndex.coerceIn(0, book.chapterCount - 1) + 1} из ${book.chapterCount}"
}

@Composable
private fun SectionPosition(book: BookEntity) {
    if (book.chapterCount > 1 && book.lastOpenedAt > 0L) ProgressBar(sectionPosition(book), Modifier.fillMaxWidth())
    Text(sectionLabel(book), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A book in the cover grid; long press offers the book's vocabulary and deleting. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookTile(vm: ReaderViewModel, book: BookEntity, progress: Float?, known: Int?, modifier: Modifier, onOpen: () -> Unit, onStats: () -> Unit, onLanguage: () -> Unit, onTrial: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            BookCover(
                vm, book,
                Modifier.fillMaxWidth().semantics { contentDescription = book.title }
                    .combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onClickLabel = "Открыть", onLongClickLabel = "Действия")
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Прочитать отрывок") }, onClick = { menu = false; onTrial() })
                DropdownMenuItem(text = { Text("Словарь книги") }, onClick = { menu = false; onStats() })
                if (com.hanreader.app.lang.Languages.AVAILABLE.size > 1) {
                    DropdownMenuItem(text = { Text("Язык книги: сменить") }, onClick = { menu = false; onLanguage() })
                }
                DropdownMenuItem(text = { Text("Удалить", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onDelete() })
            }
        }
        SectionPosition(book)
        Text(book.title, fontFamily = WordFont, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (progress != null) {
            Text("Словарь… ${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else known?.let { DifficultyLabel(it, short = true) }
    }
}

/** «Для тебя: 97% · комфортно»: how much of the book the reader knows and what that means for reading. */
@Composable
private fun DifficultyLabel(percent: Int, short: Boolean = false) {
    val d = ReadingStats.Difficulty.of(percent)
    val color = when (d) {
        ReadingStats.Difficulty.COMFORTABLE, ReadingStats.Difficulty.WITH_HINTS -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        (if (short) "Словарь ≈" else "По словарю ≈") + "$percent% · ${d.title}",
        style = MaterialTheme.typography.bodySmall, color = color
    )
}

/** The book's own cover, or one drawn from its title in the theme's colours. */
@Composable
fun BookCover(vm: ReaderViewModel, book: BookEntity, modifier: Modifier = Modifier) {
    val spec = LocalThemeSpec.current
    val bitmap by produceState<android.graphics.Bitmap?>(null, book.id) { value = vm.cover(book) }
    val shape = RoundedCornerShape(if (spec.corner > 0.dp) 8.dp else 2.dp)
    Box(
        modifier.aspectRatio(0.68f).clip(shape).background(spec.surfaceHigh)
            .border(1.dp, spec.border, shape),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else {
            Column(Modifier.matchParentSize().padding(8.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.width(24.dp).height(3.dp).background(spec.accent))
                Text(book.title, color = spec.text, fontFamily = WordFont, fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(book.author, color = spec.muted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SortMenu(sort: ReaderViewModel.LibrarySort, onPick: (ReaderViewModel.LibrarySort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(sort.title) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ReaderViewModel.LibrarySort.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.title) },
                    onClick = { open = false; onPick(s) },
                    trailingIcon = { if (s == sort) Icon(LexiconIcons.Check, contentDescription = "Выбрано", tint = MaterialTheme.colorScheme.primary) }
                )
            }
        }
    }
}

@Composable
private fun KnownWordsPanel(count: Int, mark: LevelMark, onChoose: () -> Unit, withLevels: Boolean = true) {
    val appearance by com.hanreader.app.AppearanceStore.appearance.collectAsState()
    val language = com.hanreader.app.lang.Languages.current
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Знакомые слова · $count", style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    !withLevels -> "Отмечай слова «Знаю» в карточке слова."
                    mark.level == 0 -> "Можно отметить знакомые слова по уровню."
                    else -> "Отмечено до " + (when (language) {
                        com.hanreader.app.lang.Languages.CHINESE -> "${mark.system.title} ${mark.system.levelTitle(mark.level)}"
                        com.hanreader.app.lang.Languages.JAPANESE -> "JLPT N${6 - mark.level}"
                        else -> listOf("A1", "A2", "B1", "B2", "C1", "C2").getOrElse(mark.level - 1) { "?" }
                    }) + " и слова «Знаю»"
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (withLevels) TextButton(onClick = onChoose) { Text(if (mark.level == 0) "Уровень" else "Изменить уровень") }
            Text("Подсказки в книге", style = MaterialTheme.typography.titleSmall)
            Text("Перевод · ${appearance.gloss.title}", style = MaterialTheme.typography.bodySmall)
            language.readingTitle?.let { name ->
                val reading = if (appearance.pinyinMode == PinyinMode.OFF) "Выкл" else appearance.pinyinMode.title
                Text("$name · $reading", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Levels of a language other than Chinese (Spanish: A1–C2 by word frequency, Japanese: JLPT). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SimpleLevelDialog(vm: ReaderViewModel, current: LevelMark, onClose: () -> Unit) {
    val engine by vm.engine.collectAsState()
    val levels = engine?.levels
    var level by remember { mutableStateOf(current.level) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Какие слова ты уже знаешь?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    levels?.about ?: ("Все слова до выбранного уровня станут знакомыми. Уровни приблизительные: по частотности слов, " +
                        "A1 — 500 самых частых, A2 — 1 500, B1 — 3 000, B2 — 5 000, C1 — 8 000, C2 — 16 000. Слова «Знаю» не изменятся."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (levels == null) Text("Словарь ещё загружается…")
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = level == 0, onClick = { level = 0 }, label = { Text("Начинаю") })
                    levels.all.forEach { l -> FilterChip(selected = level == l, onClick = { level = l }, label = { Text(levels.label(l)) }) }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && levels != null, onClick = {
                busy = true
                vm.setLevel(current.system, level) { r ->
                    busy = false
                    r.onSuccess { onClose() }.onFailure { error = it.message ?: "Не получилось" }
                }
            }) { Text(if (busy) "Сохраняю…" else "Готово") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Отмена") } }
    )
}

@Composable
internal fun LanguageChoice(title: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(8.dp))
        Icon(LexiconIcons.ChevronDown, contentDescription = "Сменить язык")
    }
}

/** The language being read, and the switch to another one (the app restarts with its dictionary). */
@Composable
private fun LanguagePanel() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val current = com.hanreader.app.lang.Languages.current
    var choosing by remember { mutableStateOf(false) }
    LanguageChoice(current.title) { choosing = true }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Какой язык читать?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Приложение перезапустится со словарём выбранного языка. Книги, карточки и знакомые слова сохранятся.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    com.hanreader.app.lang.Languages.AVAILABLE.forEach { l ->
                        FilterChip(selected = l == current, onClick = {
                            choosing = false
                            if (l != current) {
                                com.hanreader.app.lang.Languages.choose(context, l)
                                com.hanreader.app.lang.Languages.restart(context)
                            }
                        }, label = { Text(l.title) })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Отмена") } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LevelDialog(vm: ReaderViewModel, current: LevelMark, onClose: () -> Unit) {
    var system by remember { mutableStateOf(current.system) }
    var level by remember { mutableStateOf(current.level) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Какие слова ты уже знаешь?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Все слова до выбранного уровня станут знакомыми. Слова, отмеченные вручную, не изменятся.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HskSystem.entries.forEach { s ->
                        FilterChip(selected = system == s, onClick = {
                            system = s
                            if (level !in s.levels) level = s.levels.last()
                        }, label = { Text(s.title) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = level == 0, onClick = { level = 0 }, label = { Text("Начинаю") })
                    system.levels.forEach { l ->
                        FilterChip(selected = level == l, onClick = { level = l }, label = { Text(system.levelTitle(l)) })
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                vm.setLevel(system, level) { r ->
                    busy = false
                    r.onSuccess { onClose() }.onFailure { error = it.message ?: "Не получилось" }
                }
            }) { Text(if (busy) "Сохраняю…" else "Готово") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Отмена") } }
    )
}

/** Today's reading and the streak; opens the statistics. */
@Composable
private fun ActivityPanel(vm: ReaderViewModel, onOpen: () -> Unit) {
    val days by vm.activity.collectAsState(initial = emptyList())
    val today = ReadingStats.today()
    val row = days.firstOrNull { it.day == today }
    val streak = remember(days, today) { ReadingStats.streak(days, today) }
    Panel(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Overline("Статистика")
                Text(
                    "Сегодня ${(row?.readMillis ?: 0L) / 60_000} мин · серия ${streak.current} " +
                        com.hanreader.app.RussianText.plural(streak.current, "день", "дня", "дней") +
                        days.sumOf { it.readChars.toLong() }.let { if (it > 0) " · прочитано ${ReadingStats.amount(it)}" else "" },
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Icon(LexiconIcons.ChevronDown, contentDescription = null, modifier = Modifier.graphicsLayer(rotationZ = -90f))
        }
    }
}

/** «Переводы под вопросом: 5» — send them in one message, copy them, or clear the list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DoubtsPanel() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val count by Doubts.count.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { if (count < 0) Doubts.all(context) }
    val checks by ReadingChecks.counts.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { ReadingChecks.load(context) }
    if (count <= 0 && checks.opened == 0) return
    var copied by remember { mutableStateOf(false) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    fun text() = Doubts.message(com.hanreader.app.BuildConfig.APP_NAME, Doubts.all(context)) + "\nПроверка чтения · " + com.hanreader.app.BuildConfig.VERSION_NAME + "\n" + checks.line()
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 6.dp)) {
            Text("Проверка чтения · ${com.hanreader.app.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
            Text(checks.line(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            checks.flagsPer100?.let { rate ->
                Text("Отметок на 100 карточек: " + String.format(java.util.Locale.forLanguageTag("ru"),"%.1f",rate),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Счётчики только на этом устройстве. Это отметки читателя, а не измеренная точность переводов.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { ReadingChecks.reset(context) }) { Text("Начать проверку заново") }
            if (count > 0) {
                Text("Переводы под вопросом: $count", style = MaterialTheme.typography.titleMedium)
                Text("Отправь их разработчику одним сообщением — значения проверят и поправят в словаре.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow {
                    TextButton(onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, text())
                        }
                        runCatching { context.startActivity(android.content.Intent.createChooser(send, "Отправить переводы под вопросом")) }
                    }) { Text("Отправить") }
                    TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text())); copied = true }) {
                        Text(if (copied) "Скопировано" else "Копировать")
                    }
                    TextButton(onClick = { Doubts.clear(context) }) { Text("Очистить отметки") }
                }
            }
        }
    }
}

package com.hanreader.app.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.hanreader.app.BookEntity
import com.hanreader.app.LexiconIcons
import com.hanreader.app.Overline
import com.hanreader.app.Panel
import com.hanreader.app.ProgressBar
import com.hanreader.app.WordFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SIZES = listOf(10, 20, 30)

/**
 * The list of words to study: the top [size] candidates are checked by default; each row can
 * be marked «Знаю» (known everywhere) or «Не учить» (hidden in this book).
 */
@Composable
internal fun CandidatePicker(
    candidates: List<StudyCandidate>,
    countLabel: String,
    busy: Boolean,
    status: String?,
    onKnown: (StudyCandidate) -> Unit,
    onIgnore: (StudyCandidate) -> Unit,
    onAdd: (List<StudyCandidate>) -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable (List<StudyCandidate>) -> Unit = {},
    sentenceFor: (StudyCandidate) -> String? = { null },
    loading: Boolean = false,
    reasons: Map<String, String> = emptyMap(),
    indexed: Set<String>? = null,
    actions: @Composable (List<StudyCandidate>) -> Unit = {}
) {
    var size by remember { mutableStateOf(10) }
    var unchecked by remember { mutableStateOf(setOf<String>()) }
    val shown = candidates.take(size)
    val chosen = shown.filter { it.word !in unchecked }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (indexed == null) "Самые частые:" else "Показать", style = MaterialTheme.typography.bodyMedium)
            SIZES.forEach { n ->
                FilterChip(selected = size == n, onClick = { size = n }, label = { Text("$n") })
            }
        }
        preview(chosen)
        if (loading) CircularProgressIndicator()
        if (shown.isEmpty() && !loading) {
            Text(
                if (indexed == null) "Незнакомых слов для изучения не осталось." else "В этой подборке пока нет слов. Можно продолжить чтение.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        shown.forEach { c ->
            CandidateRow(
                c,
                countLabel = countLabel,
                checked = c.word !in unchecked,
                onCheck = { on -> unchecked = if (on) unchecked - c.word else unchecked + c.word },
                onKnown = { onKnown(c) },
                onIgnore = { onIgnore(c) },
                sentence = sentenceFor(c),
                reason = reasons[c.word],
                indexed = indexed == null || c.word in indexed
            )
        }
        Spacer(Modifier.height(4.dp))
        actions(chosen)
        Surface(
            onClick = { if (!busy && chosen.isNotEmpty()) onAdd(chosen) },
            enabled = !busy && chosen.isNotEmpty(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    if (busy) "Добавляю…" else "Добавить в карточки: ${chosen.size}",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
        Text(
            "Новые карточки входят в повторение по дневному лимиту новых слов (настройки во вкладке «Учить»).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        status?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun CandidateRow(
    c: StudyCandidate,
    countLabel: String,
    checked: Boolean,
    onCheck: (Boolean) -> Unit,
    onKnown: () -> Unit,
    onIgnore: () -> Unit,
    sentence: String? = null,
    reason: String? = null,
    indexed: Boolean = true
) {
    Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = checked, onCheckedChange = onCheck)
            Column(Modifier.weight(1f).clickable { onCheck(!checked) }) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(c.word, fontFamily = WordFont, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.width(8.dp))
                    Text(c.pinyin, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                }
                if (c.meanings.isEmpty()) Text(c.gloss, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                else MeaningLines(c.meanings, c.pinyin)
                Text("$countLabel: ${c.count}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (!sentence.isNullOrBlank()) Text(sentence, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onKnown) { Text("Знаю") }
                TextButton(onClick = onIgnore) { Text(if (indexed) "Не учить" else "Скрыть", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

/**
 * The meanings a word has in the chapter, the one for the card first: each with where it comes from
 * and, when there are several, how often it stands so; another reading is shown before its meaning.
 */
@Composable
internal fun MeaningLines(groups: List<MeaningGroup>, reading: String, max: Int = 3) {
    groups.take(max).forEachIndexed { i, g ->
        val head = (if (g.reading.isNotBlank() && g.reading != reading) g.reading + " — " else "") + g.meaning.ifBlank { "нет перевода" }
        val note = g.source.label + if (groups.size > 1) " · ${g.count}×" else ""
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                append(head)
                pushStyle(androidx.compose.ui.text.SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp))
                append("  $note")
                pop()
            },
            style = if (i == 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
    if (groups.size > max) Text("и ещё ${groups.size - max}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** «Подготовиться к разделу»: personal, difficult, multi-word and frequent items. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PrepareChapterSheet(vm: ReaderViewModel, book: OpenBook, chapter: ChapterContent, engine: com.hanreader.app.lang.LanguageModule,
    names: Set<String> = emptySet(),
    /** The chapter as drawn (readings DeepSeek chose), and the DeepSeek answers still valid for it. */
    shown: ChapterContent = chapter, aiRows: List<com.hanreader.app.ai.AiCheck> = emptyList(),
    onDismiss: () -> Unit) {
    val known by vm.knownWords.collectAsState()
    val saved by vm.savedWords.collectAsState()
    val bookWordsFlow = remember(book.entity.id) { vm.bookWords(book.entity.id) }
    val bookWords by bookWordsFlow.collectAsState(initial = emptyList())
    val ignored = remember(bookWords, names) { bookWords.filter { it.ignored }.mapTo(HashSet()) { it.word }.apply { addAll(names) } }
    // Drop the previous snapshot immediately when the source/marks change; never mix chapters.
    val userMeanings by vm.userMeanings.collectAsState()
    val level by vm.levelMark.collectAsState()
    val assisted = repeatedLookups(engine.info.tag)
    val historyOn = historyEnabled()
    var focus by remember(shown.index, book.entity.id) { mutableStateOf(SuggestionFocus.PERSONAL) }
    var hidden by remember(shown.index, book.entity.id) { mutableStateOf(emptySet<String>()) }
    val snapshot by androidx.compose.runtime.key(shown, known, saved, ignored, engine, userMeanings, aiRows, level, assisted, bookWords) {
        produceState<PreparationSnapshot?>(null) {
            value = withContext(Dispatchers.Default) {
                val meanings = ChapterMeanings(book.entity.id, shown, engine, userMeanings, aiRows)
                val index = bookWords.associateBy { it.word }
                val suggestions = Recommendations.prepare(shown, known, saved, ignored, index, engine, level, assisted, meanings)
                PreparationSnapshot(suggestions, ChapterPreparation.of(shown, known, ignored, engine),
                    suggestions.associate { it.candidate.word to it.reason }, index.keys)
            }
        }
    }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val aiConfig by vm.contextAi.settings.config.collectAsState()
    val aiBusy by vm.contextAi.repository.busy.collectAsState()
    val aiMessage by vm.contextAi.repository.message.collectAsState()
    var refining by remember { mutableStateOf(false) }
    var refined by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 700.dp), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp)) {
            item {
                Text("Подготовиться к разделу", style = MaterialTheme.typography.titleLarge)
                Text(
                    chapter.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(12.dp))
                val prepared = snapshot
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SuggestionFocus.entries.forEach { option ->
                        FilterChip(selected = option == focus, onClick = { focus = option }, label = { Text(option.title) })
                    }
                }
                Text(when (focus) {
                    SuggestionFocus.PERSONAL -> "Учитываем повторы, уровень и твои отметки." +
                        if (historyOn) " Частые обращения к словарю повышают приоритет." else ""
                    SuggestionFocus.DIFFICULT -> if (historyOn) "Отметки «Не знаю» и обращения к словарю в разных местах, впервые встреченных за 14 дней."
                        else "Показываем слова с отметкой «Не знаю». История встреч выключена."
                    SuggestionFocus.EXPRESSIONS -> "Выражения из текста. Прогноз по словарю учитывает только отдельные слова."
                    SuggestionFocus.FREQUENT -> "Сначала те, что чаще встречаются в разделе."
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val suggestions = remember(prepared, focus, hidden) {
                    focus.select(prepared?.suggestions.orEmpty()).filter { it.candidate.word !in hidden }
                }
                CandidatePicker(
                    candidates = suggestions.map { it.candidate },
                    reasons = prepared?.reasons.orEmpty(),
                    indexed = prepared?.indexed.orEmpty(),
                    loading = prepared == null,
                    countLabel = "В разделе",
                    busy = busy,
                    status = status,
                    onKnown = { vm.setKnown(it.word, true) },
                    onIgnore = {
                        if (it.word in prepared?.indexed.orEmpty()) vm.setIgnored(book.entity.id, it.word, true)
                        else hidden = hidden + it.word
                    },
                    preview = { chosen -> prepared?.let { PreparationForecast(it.plan, chosen) } },
                    sentenceFor = { it.meanings.firstOrNull()?.sentence },
                    actions = { chosen ->
                        if (com.hanreader.app.ai.AiContext.supports(engine.info.tag) && aiConfig.enabled) {
                            val targets = refineTargets(chosen)
                            androidx.compose.material3.OutlinedButton(
                                onClick = {
                                    refining = true; refined = true
                                    scope.launch {
                                        val fragments = withContext(Dispatchers.Default) {
                                            refineFragments(book.entity.id, chapter, book.epub.chapters.getOrNull(chapter.index)?.path.orEmpty(),
                                                engine, userMeanings, targets, com.hanreader.app.ai.bookContext(book.entity, aiConfig))
                                        }
                                        vm.checkAiChosen(fragments) { refining = false }
                                    }
                                },
                                enabled = !refining && !aiBusy && targets.isNotEmpty() && aiConfig.hasKey && aiConfig.consent,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (refining) "DeepSeek проверяет…" else "Уточнить у DeepSeek: ${targets.sumOf { it.second.size }} мест")
                            }
                            Text(
                                if (!aiConfig.hasKey || !aiConfig.consent) "Подключи сервер Amauta и разреши отправку фрагментов в настройках ИИ."
                                else if (targets.isEmpty()) "У выбранных слов значения уже взяты из контекста."
                                else "Проверка в контексте оплачивается с баланса DeepSeek. Неполный ответ может потребовать повтора." +
                                    if (aiConfig.twoStage) " Для сомнительных переводов возможен ещё один платный запрос." else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (refined && !refining) aiMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                        }
                    },
                    onAdd = { list ->
                        busy = true
                        vm.addCandidates(book.entity, list, chapter) { r ->
                            busy = false
                            status = r.fold({ "Добавлено новых карточек: $it" }, { "Не удалось: ${it.message}" })
                        }
                    }
                )
            }
        }
    }
}

/** Words to ask DeepSeek about and where: the places of their meanings not chosen by context, two at most per word. */
internal fun refineTargets(chosen: List<StudyCandidate>): List<Pair<StudyCandidate, List<MeaningGroup>>> =
    chosen.mapNotNull { c -> c.meanings.filter { !it.source.contextual }.take(2).takeIf { it.isNotEmpty() }?.let { c to it } }

/** One request's worth of fragments: one per paragraph, with every chosen place in it as a term. */
internal fun refineFragments(book: Long, chapter: ChapterContent, resource: String, engine: com.hanreader.app.lang.LanguageModule,
    meanings: Map<String, String>, targets: List<Pair<StudyCandidate, List<MeaningGroup>>>,
    bookInfo: String? = null): List<com.hanreader.app.ai.AiFragment> {
    val variant = com.hanreader.app.AppearanceStore.appearance.value.esVariant.name
    return targets.flatMap { it.second }.groupBy { it.block }.mapNotNull { (bi, groups) ->
        val parts = groups.mapNotNull { g ->
            com.hanreader.app.ai.AiContext.build(book, chapter, bi, resource, engine, meanings, variant, range = g.start until g.end, bookInfo = bookInfo)
        }
        parts.firstOrNull()?.copy(terms = parts.flatMap { it.terms }.distinctBy { it.start }.sortedBy { it.start })
    }
}

private data class PreparationSnapshot(
    val suggestions: List<StudySuggestion>, val plan: ChapterPreparation,
    val reasons: Map<String, String>, val indexed: Set<String>
)

@Composable
internal fun PreparationForecast(plan: ChapterPreparation, chosen: List<StudyCandidate>) {
    val selected = chosen.map { it.word }.toSet()
    val forecast by androidx.compose.runtime.key(plan, selected) {
        produceState<KnownCoverage?>(null) {
            value = withContext(Dispatchers.Default) { plan.afterLearning(selected) }
        }
    }
    val after = forecast
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Знакомо сейчас: ${plan.coverage.percent}% слов раздела", style = MaterialTheme.typography.bodyMedium)
        Text("Если выучить выбранные слова (${chosen.size}): " + (after?.let { "${it.percent}%" } ?: "считаю…"),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Text((after?.let { "Дополнительно знакомых вхождений: ${it.known - plan.coverage.known}. " } ?: "") +
            "Учитываются повторы и словоформы. Это прогноз: добавление в карточки не отмечает слова как знакомые.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** «Словарь книги»: how much of the book is known, what HSK covers, and what to learn first. */
@Composable
fun BookStatsScreen(vm: ReaderViewModel, bookId: Long, onClose: () -> Unit) {
    BackHandler { onClose() }
    val library by vm.library.collectAsState()
    val book = library.firstOrNull { it.id == bookId }
    val engine by vm.engine.collectAsState()
    val known by vm.knownWords.collectAsState()
    val saved by vm.savedWords.collectAsState()
    val progress by vm.analysis.collectAsState()
    val wordsFlow = remember(bookId) { vm.bookWords(bookId) }
    val words by wordsFlow.collectAsState(initial = emptyList())
    LaunchedEffect(book?.analyzedTokens) { if (book != null && book.analyzedTokens == 0) vm.analyzeBook(bookId) }
    val eng = engine
    val stats by produceState<BookStats?>(null, words, known, saved, eng) {
        value = if (eng == null || book == null || book.analyzedTokens == 0 || words.isEmpty()) null
        else withContext(Dispatchers.Default) { VocabularyStats.book(words, book.analyzedTokens, known, saved, eng) }
    }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(LexiconIcons.Back, contentDescription = "Назад") }
            Column(Modifier.weight(1f)) {
                Text("Словарь книги", style = MaterialTheme.typography.titleMedium)
                Text(
                    book?.title.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val s = stats
        val p = progress[bookId]
        if (s == null || book == null) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (p != null) {
                    Text("Разбираю книгу… ${(p * 100).toInt()}%")
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                } else {
                    CircularProgressIndicator()
                }
            }
            return@Column
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Panel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Ты знаешь ${s.knownPercent}% слов текста", style = MaterialTheme.typography.headlineSmall)
                        ProgressBar(s.knownPercent / 100f)
                        Text(
                            "Всего слов в тексте: ${s.tokens} · разных: ${s.distinct} · незнакомых разных: ${s.unknownDistinct}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            // Difficulty by word levels: only for a language that has them (Chinese, HSK).
            if (s.levels.isNotEmpty()) item {
                Panel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val lv = eng?.levels
                        fun label(l: Int) = lv?.label(l) ?: "HSK ${HskSystem.HSK3.levelTitle(l)}"
                        Overline("Сложность относительно " + (lv?.scaleTitle ?: "HSK 3.0"))
                        val level95 = s.levelFor(95)
                        val level90 = s.levelFor(90)
                        Text(
                            when {
                                level90 == null -> "Даже слова всех уровней покрывают меньше 90% текста: много редких слов и имён."
                                level95 == null -> "Слова до ${label(level90)} покрывают 90% текста; 95% не набирается."
                                else -> "Для 95% знакомых слов нужен примерно ${label(level95)}."
                            },
                            style = MaterialTheme.typography.bodyLarge
                        )
                        s.levels.forEach { l ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(label(l.level), Modifier.width(76.dp), style = MaterialTheme.typography.bodyMedium)
                                ProgressBar(l.percent / 100f, Modifier.weight(1f))
                                Text("${l.percent}%", Modifier.width(48.dp).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Text(
                            "Оценка по словам, а не официальный уровень: грамматику и имена она не учитывает.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item {
                Overline("Что выучить в первую очередь")
                Spacer(Modifier.height(8.dp))
                CandidatePicker(
                    candidates = s.candidates,
                    countLabel = "В книге",
                    busy = busy,
                    status = status,
                    onKnown = { vm.setKnown(it.word, true) },
                    onIgnore = { vm.setIgnored(bookId, it.word, true) },
                    onAdd = { list ->
                        busy = true
                        vm.addCandidates(book, list, null) { r ->
                            busy = false
                            status = r.fold({ "Добавлено новых карточек: $it" }, { "Не удалось: ${it.message}" })
                        }
                    }
                )
            }
        }
    }
}

/** Shown at the top of a chapter: how many unknown words it has, with a way to prepare. */
@Composable
fun ChapterPrepareBanner(unknown: Int, percent: Int, recommended: Int = 0, onPrepare: () -> Unit) {
    Surface(
        onClick = onPrepare,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Знакомо $percent% · незнакомых слов: $unknown", style = MaterialTheme.typography.bodyMedium)
                if (recommended > 0) {
                    Text(
                        "Рекомендуемых для твоего уровня: $recommended",
                        style = MaterialTheme.typography.bodySmall,
                        color = com.hanreader.app.LocalThemeSpec.current.recommendedLine
                    )
                }
                Text("Подготовиться к разделу →", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** Library helper: a small "Словарь книги" action with the analysis progress. */
@Composable
fun BookVocabularyAction(book: BookEntity, progress: Float?, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(
            when {
                progress != null -> "Словарь… ${(progress * 100).toInt()}%"
                else -> "Словарь книги"
            }
        )
    }
}

/**
 * A small indicator in the page header: a ring with the share of known words of the chapter and,
 * if any, a blue mark with the number of recommended words. A tap opens «Подготовиться к разделу».
 */
@Composable
fun KnownIndicator(percent: Int, unknown: Int, recommended: Int, onClick: () -> Unit) {
    val spec = com.hanreader.app.LocalThemeSpec.current
    val label = "Знакомо $percent% слов раздела, незнакомых $unknown" +
        (if (recommended > 0) ", рекомендуемых $recommended" else "") + ". Подготовиться к разделу"
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.height(44.dp).semantics(mergeDescendants = true) { contentDescription = label }
    ) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
                val stroke = 3.dp.toPx()
                val inset = stroke / 2
                val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                drawArc(spec.border, 0f, 360f, false, topLeft, arcSize, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawArc(
                    spec.text, -90f, 360f * percent.coerceIn(0, 100) / 100f, false, topLeft, arcSize,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                )
            }
            Text("$percent%", color = spec.muted, fontFamily = spec.display, fontSize = 12.sp)
            if (recommended > 0) {
                Box(Modifier.size(8.dp).background(spec.recommendedLine, CircleShape))
                Text("$recommended", color = spec.recommendedLine, fontFamily = spec.display, fontSize = 12.sp)
            }
        }
    }
}

package com.hanreader.app.reader

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanreader.app.BookEntity
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.Panel
import com.hanreader.app.WordFont
import com.hanreader.app.lang.LanguageModule
import com.hanreader.app.lang.Languages
import com.hanreader.app.lang.TextOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/** Distinct assisted positions, not taps at one position. */
@Composable
internal fun repeatedLookups(language: String): Map<String, Int> {
    if (!historyEnabled()) return emptyMap()
    val context = LocalContext.current
    val date = LocalDate.now()
    val counts by key(language, date, wordHistoryRevision) {
        produceState(emptyMap<String, Int>()) {
            val zone = ZoneId.systemDefault()
            val tomorrow = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val since = date.minusDays(13).atStartOfDay(zone).toInstant().toEpochMilli()
            value = try {
                // A cutoff after the latest place restricts recentWords to the repeated-lookup arm.
                LexiconDatabase.get(context).wordHistoryDao().recentWords(language, since, tomorrow, tomorrow)
                    .filter { it.assistedPlaces >= 2 }.associate { it.lemma to it.assistedPlaces }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyMap() }
        }
    }
    return counts
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun BookChoicePanel(
    vm: ReaderViewModel, books: List<BookEntity>, initialTrial: Long?, onClose: () -> Unit, onOpen: (Long) -> Unit,
    alternativeTo: Long? = null
) {
    val language = Languages.current.tag
    val context = LocalContext.current
    val prefs = remember(context, language) { context.getSharedPreferences("trials-$language", Context.MODE_PRIVATE) }
    fun BookEntity.prefKey() = "$id-$addedAt"
    var ratings by remember(books, prefs) {
        mutableStateOf(books.associate { book ->
            val key = book.prefKey()
            val rating = prefs.getString("ease-$key", null)
            book.id to BookPreference(prefs.getBoolean("like-$key", false), TrialRating.entries.find { it.name == rating },
                TrialProfile.decode(prefs.getString("sample-$key", null)))
        })
    }
    fun rate(book: BookEntity, preference: BookPreference) {
        val key = book.prefKey()
        ratings = ratings + (book.id to preference)
        prefs.edit().putBoolean("like-$key", preference.interested)
            .putString("ease-$key", preference.rating?.name)
            .putString("sample-$key", preference.profile?.encode()).apply()
    }
    var trial by remember { mutableStateOf(initialTrial) }
    var goal by remember { mutableStateOf(ReadingGoal.SHORTLIST) }
    var author by remember { mutableStateOf("") }
    val known by vm.knownWords.collectAsState()
    val names by vm.userNames.collectAsState()
    val engine by vm.engine.collectAsState()
    val trialBook = books.firstOrNull { it.id == trial }
    fun open(book: BookEntity) { onClose(); onOpen(book.id) }
    if (initialTrial == null) {
        val studying by vm.studyingWords.collectAsState()
        val assisted = repeatedLookups(language)
        val fits by key(books, engine, known, names, studying, assisted) {
            produceState<Map<Long, ReadingFit>?>(null) {
                val module = engine ?: return@produceState
                val vocabulary = known as? KnownWords ?: return@produceState
                value = withContext(Dispatchers.Default) {
                    val targets = studying + vocabulary.unknown + assisted.keys
                    // Read one local index at a time, only while the user is choosing a book.
                    books.filter { it.analyzedTokens > 0 }.associate { book ->
                        val fit = try {
                            val matcher = KnownMatcher(vocabulary, module)
                            readingFit(vm.bookWords(book.id).first(), vocabulary.isNotEmpty(), matcher::isKnown,
                                { it in names || module.isName(it) }, targets)
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { ReadingFit() }
                        book.id to fit
                    }
                }
            }
        }
        val choices = remember(books, ratings, fits, goal, author, alternativeTo) {
            bookPicks(books.filterNot { it.id == alternativeTo }, ratings, fits.orEmpty(), goal, author)
        }
        ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text("Что почитать", style = MaterialTheme.typography.headlineSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReadingGoal.entries.forEach { option ->
                            FilterChip(selected = goal == option, onClick = { goal = option }, label = { Text(option.title) })
                        }
                    }
                    if (goal == ReadingGoal.AUTHOR) {
                        OutlinedTextField(author, { author = it }, label = { Text("Имя или фамилия автора") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    if (alternativeTo != null && books.none { it.id != alternativeTo }) {
                        Text("Других книг на этом языке пока нет. Закрой подборку, чтобы добавить книгу.")
                    }
                    Text(when (goal) {
                        ReadingGoal.SHORTLIST -> "До трёх вариантов. По возможности подберём книгу по интересу или автору, вариант полегче и что-то новое. Попробуй отрывок без изменения закладки."
                        ReadingGoal.INTEREST -> "Отметь интересные книги. Они и другие книги этих авторов поднимутся в подборке."
                        ReadingGoal.REVIEW -> "Показываем совпадения во всей книге со словами из изучаемых карточек и отметок «Не знаю». Учитываем и слова, для которых словарь открывали в разных местах, впервые встреченных за 14 дней."
                        ReadingGoal.AUTHOR -> "Сначала авторы других открытых или отмеченных книг."
                        else -> "Сначала твоя оценка отрывка. Без неё учитываем долю знакомых слов с повторами и признаки нагрузки в последней пробе. Это ориентир, а не проверка понимания."
                    }, style = MaterialTheme.typography.bodyMedium)
                    if (known.isEmpty()) Text("Пока мало данных о словаре. Оцени сложность отрывка.", style = MaterialTheme.typography.bodySmall)
                    if (goal == ReadingGoal.REVIEW && choices.isEmpty()) {
                        Text(if (fits == null && engine != null) "Сверяю словари…" else "Совпадений пока нет. Для новых книг открой «Словарь книги».",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (goal == ReadingGoal.AUTHOR && choices.isEmpty()) Text("Такой автор не найден")
                }
                items(choices, key = { it.book.id }) { pick ->
                    val book = pick.book
                    Panel(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(book.title, style = MaterialTheme.typography.titleMedium, fontFamily = WordFont)
                            if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.bodyMedium)
                            val reasons = listOfNotNull(
                                if (pick.familiarAuthor) "Знакомый автор" else null,
                                pick.preference.rating?.title,
                                pick.fit.percent?.let { "Знакомо $it% по словарю" },
                                if (book.analyzedTokens <= 0) "Словарь книги ещё не готов" else null
                            )
                            if (reasons.isNotEmpty()) Text(reasons.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                            pick.preference.profile?.let { profile ->
                                Text("Последняя проба · " + profile.summary(), style = MaterialTheme.typography.bodySmall)
                            }
                            if (pick.fit.distinctReturns > 0) Text(
                                "Совпадений в книге — " + pick.fit.distinctReturns + " · " + pick.fit.examples.joinToString(", "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = pick.preference.interested, label = { Text("Интересно") },
                                    onClick = { rate(book, pick.preference.copy(interested = !pick.preference.interested)) })
                                TextButton(onClick = { trial = book.id }) { Text("Отрывок") }
                                TextButton(onClick = { open(book) }) { Text(if (book.lastOpenedAt > 0) "Продолжить" else "Читать") }
                            }
                        }
                    }
                }
            }
        }
    }
    if (trialBook != null) {
        TrialDialog(vm, trialBook, engine, known, names, ratings.getValue(trialBook.id),
            onRate = { rate(trialBook, it) }, onRead = { open(trialBook) },
            onDismiss = { if (initialTrial == null) trial = null else onClose() })
    } else if (initialTrial != null) LaunchedEffect(initialTrial) { onClose() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrialDialog(
    vm: ReaderViewModel, book: BookEntity, engine: LanguageModule?, known: Set<String>, names: Set<String>,
    preference: BookPreference, onRate: (BookPreference) -> Unit, onRead: () -> Unit, onDismiss: () -> Unit
) {
    val sample by produceState<String?>(null, book) {
        value = try { vm.trialText(book) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { "" }
    }
    val profile by key(sample, known, names, engine) {
        produceState<TrialProfile?>(null) {
            val snippet = sample?.takeIf { it.isNotBlank() } ?: return@produceState
            if (engine == null || known !is KnownWords) return@produceState
            value = try {
                withContext(Dispatchers.Default) {
                    val ignored = vm.bookWords(book.id).first().filter { it.ignored }.mapTo(hashSetOf()) { it.word } + names
                    val paragraphs = snippet.lines().filter { it.isNotBlank() }
                    val prepare = engine.chapter(paragraphs, TextOptions(extra = ignored))
                    val blocks = paragraphs.map { text -> prepare(text).let { ReaderBlock.Text(it.text, false, it.tokens) } }
                    trialProfile(blocks, known, ignored, engine)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }
    LaunchedEffect(profile, book.id) {
        profile?.let { if (preference.profile != it) onRate(preference.copy(profile = it)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(book.title, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Пробное чтение · место в книге сохранится", style = MaterialTheme.typography.labelMedium)
                val text = sample
                when {
                    text == null -> Text("Открываю отрывок…")
                    text.isBlank() -> Text("Здесь нет доступного отрывка. Можно открыть книгу обычным способом.")
                    else -> {
                        profile?.let { result ->
                            Text(result.summary(), style = MaterialTheme.typography.bodySmall)
                            var explanation by remember { mutableStateOf(false) }
                            TextButton(onClick = { explanation = !explanation }) {
                                Text(if (explanation) "Скрыть пояснение" else "Как оценена сложность")
                            }
                            if (explanation) Text(
                                "Длинное предложение — от 24 слов. Возможный сложный синтаксис отмечаем по двум запятым или словам связи, например although, aunque, 如果. Считаем полные участки по 10 слов внутри абзаца. Плотный участок содержит хотя бы три слова без отметки знания. " +
                                    "Если таких участков или предложений не меньше трети, в подборке отрывок может считаться труднее. Твоя оценка важнее. Это примерная оценка по отрывку.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Text(text, style = MaterialTheme.typography.bodyLarge, fontFamily = WordFont)
                        Text("Как читалось?", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TrialRating.entries.forEach { rating ->
                                FilterChip(selected = preference.rating == rating, label = { Text(rating.title) }, onClick = {
                                    onRate(preference.copy(rating = rating.takeUnless { it == preference.rating }))
                                })
                            }
                            FilterChip(selected = preference.interested, label = { Text("Интересно") },
                                onClick = { onRate(preference.copy(interested = !preference.interested)) })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onRead) { Text("Открыть книгу") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } }
    )
}


private fun TrialProfile.summary() = listOfNotNull(
    percent?.let { "Знакомо ≈$it% по словарю" },
    "Длинных предложений — $long из $sentences",
    "Со связками или несколькими запятыми — $linked",
    if (familiar >= 0 && windows > 0) "Плотных участков — $dense из $windows" else null
).joinToString(" · ")

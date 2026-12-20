package com.hanreader.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class WordFilter(val title: String) {
    ALL("Все"),
    NEW("Новые"),
    HARD("Трудные"),
    LEARNED("Интервал от 30 дней");

    fun accepts(card: WordCard): Boolean = when (this) {
        ALL -> true
        NEW -> card.introducedAt == 0L && card.recentErrors() == 0
        HARD -> card.recentErrors() > 0
        LEARNED -> card.isLearned() && card.recentErrors() == 0
    }
}

/** The chips and their results must count the same set of search matches. */
internal fun matchingCards(cards: List<WordCard>, search: String): List<WordCard> {
    val query = search.trim()
    if (query.isEmpty()) return cards
    return cards.filter { card ->
        card.word.contains(query, ignoreCase = true) ||
            card.reading.contains(query, ignoreCase = true) ||
            card.translation.contains(query, ignoreCase = true)
    }
}

private fun rowShape(index: Int, count: Int): Shape {
    val r = 20.dp
    return when {
        count == 1 -> RoundedCornerShape(r)
        index == 0 -> RoundedCornerShape(topStart = r, topEnd = r)
        index == count - 1 -> RoundedCornerShape(bottomStart = r, bottomEnd = r)
        else -> RectangleShape
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DictionaryScreen(
    cards: List<WordCard>,
    examples: List<CardExample>,
    language: String,
    speaker: Speaker,
    vm: LexiconViewModel,
    padding: PaddingValues,
    filter: WordFilter,
    onFilter: (WordFilter) -> Unit,
    onImport: () -> Unit,
    onRead: () -> Unit,
    onHanziStudy: (() -> Unit)? = null,
) {
    var review by remember(language) { mutableStateOf<List<SenseItem>?>(null) }
    var openId by rememberSaveable(language) { mutableStateOf<Long?>(null) }
    var deleting by remember { mutableStateOf<WordCard?>(null) }
    var exampleTarget by remember { mutableStateOf<ExampleTarget?>(null) }
    var editingCard by remember { mutableStateOf<WordCard?>(null) }
    var contextText by remember { mutableStateOf("") }
    var contextTranslation by remember { mutableStateOf("") }
    var contextError by remember { mutableStateOf("") }
    var contextSaving by remember { mutableStateOf(false) }
    var search by rememberSaveable(language) { mutableStateOf("") }
    val matches = remember(cards, search) { matchingCards(cards, search) }
    val counts = remember(matches) { WordFilter.entries.associateWith { f -> matches.count { f.accepts(it) } } }
    val filtered = remember(matches, filter) { matches.filter(filter::accepts) }

    review?.let { items ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            SenseReview(items) { review = null }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val low = maxHeight < 300.dp && maxWidth >= 450.dp
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
        ) {
            if (cards.isEmpty()) item { EmptyCards(low, onRead, onImport) }
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (cards.isNotEmpty()) Text(
                        "Словарь · ${cards.size} " + RussianText.plural(cards.size, "слово", "слова", "слов"),
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 8.dp)
                    )
                    if (onHanziStudy != null) TextButton(onClick = onHanziStudy) {
                        Text(if (language.startsWith("ja")) "Кандзи и кана" else "Иероглифы")
                    }
                }
            }
            if (cards.isNotEmpty()) {
                item {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text("Слово, транскрипция или перевод") },
                        leadingIcon = { Icon(LexiconIcons.Search, contentDescription = null) },
                        trailingIcon = {
                            if (search.isNotEmpty()) {
                                IconButton(onClick = { search = "" }) {
                                    Icon(LexiconIcons.Close, contentDescription = "Очистить поиск")
                                }
                            }
                        },
                        singleLine = true,
                        shape = CircleShape,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        WordFilter.entries.forEach { option ->
                            val selected = option == filter
                            val count = counts[option] ?: 0
                            FilterChip(
                                selected = selected,
                                onClick = { onFilter(option) },
                                label = { Text(option.title + " · " + count) },
                                shape = CircleShape,
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.inverseSurface,
                                    selectedLabelColor = MaterialTheme.colorScheme.inverseOnSurface
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = MaterialTheme.colorScheme.outline,
                                    selectedBorderColor = Color.Transparent
                                )
                            )
                        }
                    }
                }
                if (filtered.isNotEmpty()) item {
                    TextButton(onClick = { review = senseItems(filtered, examples) }) { Text("Проверить переводы") }
                }
                if (filter == WordFilter.LEARNED) item {
                    Text("Интервал узнавания от 30 дней. Слова с отметкой «Трудные» не учитываются.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 12.dp))
                }
                if (filter == WordFilter.HARD) item {
                    Text("Две ошибки за пять последних попыток одного навыка. Два успеха подряд снимают отметку. Учитываются ответы с версии 0.44.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 12.dp))
                }
                if (filtered.isEmpty()) {
                    item {
                        Text(
                            "Совпадений не найдено",
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                itemsIndexed(filtered, key = { _, card -> card.id }) { index, card ->
                    WordRow(card, rowShape(index, filtered.size), showDivider = index < filtered.lastIndex) {
                        openId = card.id
                    }
                }
            }
        }
    }

    val sheetCard = cards.firstOrNull { it.id == openId }
    if (sheetCard != null) {
        ModalBottomSheet(
            onDismissRequest = { openId = null },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            val contexts = examples.filter { it.cardId == sheetCard.id }.ifEmpty {
                listOf(
                    CardExample(
                        cardId = sheetCard.id,
                        example = sheetCard.example,
                        exampleTranslation = sheetCard.exampleTranslation
                    )
                )
            }
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) { speaker.stop() }
            androidx.compose.runtime.DisposableEffect(speaker, sheetCard.id) {
                onDispose { speaker.stop() }
            }
            WordDetails(
                card = sheetCard,
                speaker = speaker,
                contexts = contexts,
                onReview = { review = senseItems(listOf(sheetCard), contexts) },
                onSpeak = { speaker.speak(it, language) },
                onEdit = { editingCard = sheetCard },
                onAddExample = {
                    exampleTarget = ExampleTarget(sheetCard, null, canDelete = false)
                    contextText = ""
                    contextTranslation = ""
                    contextError = ""
                },
                onEditExample = { ex ->
                    exampleTarget = ExampleTarget(sheetCard, ex, canDelete = contexts.size > 1 && ex.id != 0L)
                    contextText = ex.example
                    contextTranslation = ex.exampleTranslation
                    contextError = ""
                },
                onDelete = { deleting = sheetCard }
            )
        }
    }

    editingCard?.let { card ->
        EditCardDialog(card = card, vm = vm, onClose = { editingCard = null })
    }

    exampleTarget?.let { target ->
        val card = target.card
        val editing = target.example
        AlertDialog(
            onDismissRequest = { if (!contextSaving) exampleTarget = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    (if (editing == null) "Новый пример · " else "Пример · ") + card.word,
                    style = MaterialTheme.typography.headlineSmall
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = contextText,
                        onValueChange = { contextText = it; contextError = "" },
                        label = { Text("Предложение на изучаемом языке") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = contextTranslation,
                        onValueChange = { contextTranslation = it; contextError = "" },
                        label = { Text("Перевод предложения") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (contextError.isNotEmpty()) {
                        Text(contextError, color = MaterialTheme.colorScheme.error)
                    }
                    if (editing != null && target.canDelete) {
                        TextButton(
                            enabled = !contextSaving,
                            onClick = {
                                contextSaving = true
                                vm.deleteExample(card.id, editing.id) { result ->
                                    contextSaving = false
                                    result.fold(
                                        onSuccess = { removed ->
                                            if (removed) exampleTarget = null
                                            else contextError = "У слова должен остаться хотя бы один пример."
                                        },
                                        onFailure = { error ->
                                            contextError = error.message ?: "Не удалось удалить пример."
                                        }
                                    )
                                }
                            }
                        ) {
                            Icon(
                                LexiconIcons.Trash,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Удалить этот пример", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !contextSaving &&
                        contextText.isNotBlank() && contextTranslation.isNotBlank(),
                    onClick = {
                        contextSaving = true
                        val onResult: (Result<Boolean>) -> Unit = { result ->
                            contextSaving = false
                            result.fold(
                                onSuccess = { saved ->
                                    if (saved) exampleTarget = null
                                    else contextError = "Такой пример уже есть у этого слова."
                                },
                                onFailure = { error ->
                                    contextError = error.message ?: "Не удалось сохранить пример."
                                }
                            )
                        }
                        if (editing == null) {
                            vm.addContext(card.id, contextText, contextTranslation, onResult)
                        } else {
                            vm.editExample(card.id, editing.id, contextText, contextTranslation, onResult)
                        }
                    }
                ) { Text(if (contextSaving) "Сохранение" else "Сохранить") }
            },
            dismissButton = {
                TextButton(enabled = !contextSaving, onClick = { exampleTarget = null }) {
                    Text("Отмена")
                }
            }
        )
    }

    deleting?.let { card ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Удалить слово?", style = MaterialTheme.typography.headlineSmall) },
            text = { Text(card.word + " — " + card.translation + ". Прогресс и примеры будут удалены.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(card.id)
                    deleting = null
                    openId = null
                }) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun WordRow(card: WordCard, shape: Shape, showDivider: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            val stacked = LocalDensity.current.fontScale > 1.3f
            val content: @Composable (Modifier) -> Unit = { meaningWidth ->
                Text(
                    card.word, fontFamily = WordFont, fontWeight = FontWeight.SemiBold,
                    fontSize = 22.sp, lineHeight = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = if (stacked) Modifier.fillMaxWidth() else Modifier.widthIn(min = 56.dp, max = 130.dp)
                )
                Column(meaningWidth) {
                    Text(card.translation, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (card.reading.isNotEmpty()) {
                        Text(
                            card.reading, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                ProgressDots(card.successfulReviews, hard = card.recentErrors() > 0)
            }
            val row = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
            if (stacked) {
                Column(row, verticalArrangement = Arrangement.spacedBy(6.dp)) { content(Modifier.fillMaxWidth()) }
            } else {
                Row(row, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    content(Modifier.weight(1f))
                }
            }
            if (showDivider) {
                HorizontalDivider(
                    Modifier.padding(start = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
            }
        }
    }
}

@Composable
private fun WordDetails(
    speaker: Speaker,
    card: WordCard,
    contexts: List<CardExample>,
    onReview: () -> Unit,
    onSpeak: (String) -> Unit,
    onEdit: () -> Unit,
    onAddExample: () -> Unit,
    onEditExample: (CardExample) -> Unit,
    onDelete: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(card.word, style = MaterialTheme.typography.displaySmall)
        if (card.reading.isNotEmpty()) {
            Text(card.reading, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(card.translation, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Normal)
        com.hanreader.app.images.CardPictureEditor(card)
        PracticeVoiceButton(card.word, card.reading, card.example, card.language, speaker)
        CardVoiceStatus(speaker)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SpeakButton("Слово", { onSpeak(card.word) })
            OutlinedButton(
                onClick = onEdit,
                modifier = Modifier.heightIn(min = 44.dp),
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                contentPadding = PaddingValues(horizontal = 16.dp)
            ) {
                Icon(LexiconIcons.Pen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Изменить")
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Overline("Примеры · " + contexts.size)
        TextButton(onClick = onReview) { Text("Проверить значения") }
        contexts.forEachIndexed { index, ctx ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(ctx.example, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Normal)
                    Text(
                        ctx.exampleTranslation,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { onSpeak(ctx.example) }) {
                    Icon(LexiconIcons.Volume, contentDescription = "Произнести пример " + (index + 1))
                }
                IconButton(onClick = { onEditExample(ctx) }) {
                    Icon(LexiconIcons.Pen, contentDescription = "Изменить пример " + (index + 1))
                }
            }
        }
        TextButton(onClick = onAddExample) {
            Icon(LexiconIcons.Plus, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Добавить пример")
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Overline("Прогресс")
        ProgressLine("Узнавание", card.successfulReviews, card.intervalDays, card.recognitionLapses)
        ProgressLine("Письмо", card.writingSuccessfulReviews, card.writingIntervalDays, card.writingLapses)
        AnswerHistory(card)
        WordPracticePanel(card)
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = onDelete) {
            Icon(
                LexiconIcons.Trash,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("Удалить слово", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun ProgressLine(title: String, successes: Int, intervalDays: Int, lapses: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                (if (intervalDays > 0) "интервал " + RussianText.days(intervalDays) else "ещё не повторялось") +
                    " · ошибок за всё время: " + lapses,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ProgressDots(successes, hard = lapses > 0)
    }
}

/** Which example the example dialog edits; example == null adds a new one. */
private data class ExampleTarget(val card: WordCard, val example: CardExample?, val canDelete: Boolean)

/** Edit word, transcription and translation; progress and examples stay. */
@Composable
private fun EditCardDialog(card: WordCard, vm: LexiconViewModel, onClose: () -> Unit) {
    var word by rememberSaveable(card.id) { mutableStateOf(card.word) }
    var reading by rememberSaveable(card.id) { mutableStateOf(card.reading) }
    var translation by rememberSaveable(card.id) { mutableStateOf(card.translation) }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("Изменить слово", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = word,
                    onValueChange = { word = it; error = "" },
                    label = { Text("Слово") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = WordFont),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = reading,
                    onValueChange = { reading = it; error = "" },
                    label = { Text("Транскрипция (необязательно)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = translation,
                    onValueChange = { translation = it; error = "" },
                    label = { Text("Перевод") },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Прогресс повторений и примеры сохранятся.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && word.isNotBlank() && translation.isNotBlank(),
                onClick = {
                    saving = true
                    vm.editCard(card, word, reading, translation) { result ->
                        saving = false
                        result.fold(
                            onSuccess = { saved ->
                                if (saved) onClose()
                                else error = "Слово с таким переводом уже есть в словаре."
                            },
                            onFailure = { error = it.message ?: "Не удалось сохранить." }
                        )
                    }
                }
            ) { Text(if (saving) "Сохранение" else "Сохранить") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onClose) { Text("Отмена") }
        }
    )
}

@Composable
private fun AnswerHistory(card: WordCard) {
    val answers = remember(card.practiceResults) { CardHistory.read(card.practiceResults) }
    var expanded by remember(card.id) { mutableStateOf(false) }
    com.hanreader.app.reader.SkillProfile(card, answers)
    val hard = remember(card.practiceResults) { CardHistory.difficulties(card.practiceResults) }
    if (hard.isNotEmpty()) {
        val names = answers.distinctBy { it.skill }.filter { it.skill in hard }.joinToString { it.title }
        Text("Трудно · $names", color = MaterialTheme.colorScheme.primary)
    }
    if (answers.isEmpty()) {
        Text("История ответов появится после следующего повторения.", style = MaterialTheme.typography.bodySmall)
        return
    }
    TextButton(onClick = { expanded = true }) { Text("История ответов · ${answers.size}") }
    if (expanded) {
        val format = remember { java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()) }
        AlertDialog(onDismissRequest = { expanded = false }, title = { Text("История ответов") }, text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                items(answers.size) { i ->
                    val row = answers[i]
                    val grade = row.grade?.label ?: when { row.known -> "Уже знаю"; row.correct -> "Помню"; else -> "Не помню" }
                    Text(format.format(java.util.Date(row.time)), style = MaterialTheme.typography.bodySmall)
                    val hints = if (row.hints > 0) " · подсказки ${row.hints}/4" else ""
                    Text("${row.title} · $grade$hints", modifier = Modifier.padding(bottom = 10.dp))
                }
            }
        }, confirmButton = { TextButton(onClick = { expanded = false }) { Text("Закрыть") } })
    }
}

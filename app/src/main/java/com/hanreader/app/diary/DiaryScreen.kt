package com.hanreader.app.diary

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hanreader.app.BookEntity
import java.text.DateFormat
import java.util.Date

@Composable
internal fun DiaryScreen(padding: PaddingValues, onOpen: (Long) -> Unit, vm: DiaryViewModel = viewModel()) {
    val entry by vm.draft.collectAsState()
    val books by vm.entries.collectAsState()
    val busy by vm.busy.collectAsState()
    val message by vm.message.collectAsState()
    val config by vm.ai.settings.config.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.flush() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            vm.flush()
        }
    }
    val draft = entry
    if (draft != null) {
        BackHandler { vm.closeEditor() }
        key(draft.id) {
            DiaryEditor(draft, vm, padding, busy, message, config.enabled && config.consent && config.hasKey, onOpen)
        }
    } else {
        DiaryLibrary(books, vm, padding, busy, message, onOpen)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiaryLibrary(books: List<BookEntity>, vm: DiaryViewModel, padding: PaddingValues,
                         busy: String?, message: String?, onOpen: (Long) -> Unit) {
    var removing by remember { mutableStateOf<BookEntity?>(null) }
    var showMistakes by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Дневник", style = MaterialTheme.typography.headlineSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = vm::newEntry, enabled = busy == null) { Text("Новая запись") }
                if (books.isNotEmpty()) OutlinedButton(onClick = { vm.readAll(onOpen) }, enabled = busy == null) {
                    Text("Читать все записи")
                }
            }
        }
        if (books.isEmpty()) item { Text("Здесь будут твои записи на изучаемом языке.") }
        (busy ?: message)?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }
        if (books.isNotEmpty()) item {
            TextButton(onClick = { showMistakes = !showMistakes }) {
                Text(if (showMistakes) "Скрыть статистику ошибок" else "Повторяющиеся ошибки")
            }
            if (showMistakes) {
                val mistakes by vm.mistakes.collectAsState()
                DiaryMistakeSummary(mistakes)
            }
        }
        items(books, key = { it.id }) { book ->
            HorizontalDivider()
            Text(book.title, style = MaterialTheme.typography.titleMedium)
            Text(remember(book.addedAt) { DateFormat.getDateInstance().format(Date(book.addedAt)) },
                style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { vm.readSaved(book, onOpen) }, enabled = busy == null) { Text("Читать") }
                TextButton(onClick = { vm.edit(book) }, enabled = busy == null) { Text("Редактировать") }
                TextButton(onClick = { removing = book }, enabled = busy == null) { Text("Удалить") }
            }
        }
    }
    removing?.let { book ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Удалить запись?") },
            text = { Text(book.title) },
            confirmButton = { TextButton(onClick = { removing = null; vm.delete(book) }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Отмена") } })
    }
}

@Composable
private fun DiaryMistakeSummary(mistakes: List<DiaryMistakeTrend>) {
    if (mistakes.isEmpty()) {
        Text("Здесь появятся ошибки, которые встретились в двух или более проверенных записях.",
            style = MaterialTheme.typography.bodySmall)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        mistakes.forEach { trend ->
            Column {
                Text(trend.kind.label, style = MaterialTheme.typography.titleSmall)
                Text("Записей с такой ошибкой: ${trend.entries}", style = MaterialTheme.typography.bodySmall)
                val (before, after) = trend.sample
                Text(if (after.isBlank()) "Убрать «$before»" else "«$before» → «$after»",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiaryEditor(entry: DiaryEntry, vm: DiaryViewModel, padding: PaddingValues, busy: String?,
                        message: String?, canAsk: Boolean, onOpen: (Long) -> Unit) {
    val ready = busy == null
    val translation = entry.translations.lastOrNull { it.source == entry.query.trim() && it.nativeLanguage == entry.nativeLanguage }
    val review = entry.currentReview
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showPreviousReview by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = vm::closeEditor, enabled = ready) { Text("К записям") }
            OutlinedButton(onClick = { vm.readEntry(onOpen) }, enabled = ready && entry.readingText.isNotBlank()) {
                Text("Читать запись")
            }
        }
        OutlinedTextField(entry.title, vm::title, Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true)
        NativeLanguagePicker(entry.nativeLanguage, ready, vm::nativeLanguage)
        OutlinedTextField(entry.query, vm::query, Modifier.fillMaxWidth(), label = { Text("Как это сказать?") }, maxLines = 4,
            supportingText = if (entry.query.trim().length > DiaryAi.MAX_QUERY) {
                { Text("Для перевода сократи фрагмент до ${DiaryAi.MAX_QUERY} символов.") }
            } else null)
        Text("Перевод, проверка и запрос естественного варианта отправляют текст в DeepSeek.", style = MaterialTheme.typography.bodySmall)
        if (!canAsk) Text("Для запросов включи Контекстный ИИ и сохрани ключ в настройках.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = vm::translate, enabled = ready && canAsk && entry.query.trim().length in 1..DiaryAi.MAX_QUERY) { Text("Перевести") }
        if (translation != null) TranslationResult(translation, ready, { clipboard.setText(AnnotatedString(it)) },
            { vm.addTranslation(translation, it) })

        OutlinedTextField(entry.original, vm::original, Modifier.fillMaxWidth(), label = { Text("Моя запись") },
            minLines = 6, maxLines = 14, supportingText = if (entry.original.length > DiaryAi.MAX_TEXT) {
                { Text("Весь текст сохранится. Проверка DeepSeek доступна для записей до ${DiaryAi.MAX_TEXT} символов.") }
            } else null)
        Button(onClick = vm::check, enabled = ready && canAsk && entry.original.isNotBlank() && entry.original.length <= DiaryAi.MAX_TEXT) {
            Text(if (entry.review == null) "Проверить" else "Проверить снова")
        }
        (busy ?: message)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (review != null) {
            ReviewResult(review, ready, vm::addWord, onNatural = if (canAsk) vm::requestNatural else null)
        } else if (entry.review != null) {
            TextButton(onClick = { showPreviousReview = !showPreviousReview }) {
                Text(if (showPreviousReview) "Скрыть предыдущую проверку" else "Предыдущая проверка")
            }
            if (showPreviousReview) {
                Text("Текст до редактирования", style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(entry.review.source) }
                ReviewResult(entry.review, ready, vm::addWord)
            }
        }

        val earlier = entry.translations.filterNot { it == translation }.asReversed()
        if (earlier.isNotEmpty()) {
            TextButton(onClick = { showHistory = !showHistory }) {
                Text(if (showHistory) "Скрыть переведённое" else "Переведённое (${earlier.size})")
            }
            if (showHistory) earlier.forEach { item ->
                HorizontalDivider()
                Text(item.source, style = MaterialTheme.typography.titleSmall)
                TranslationResult(item, ready, { clipboard.setText(AnnotatedString(it)) }, { vm.addTranslation(item, it) })
            }
        }
    }
}

@Composable
private fun NativeLanguagePicker(language: DiaryLanguage, enabled: Boolean, onSelect: (DiaryLanguage) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        TextButton(onClick = { expanded = true }, enabled = enabled) { Text("Родной язык · ${language.label}") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DiaryLanguage.entries.forEach { option ->
                DropdownMenuItem(text = { Text(option.label) }, onClick = { expanded = false; onSelect(option) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationResult(result: DiaryTranslation, ready: Boolean, onCopy: (String) -> Unit, onAdd: (String) -> Unit) {
    if (result.isSentence) {
        if (result.hints.isNotEmpty()) {
            Text("Подсказки для письма", style = MaterialTheme.typography.titleSmall)
            result.hints.forEach { hint ->
                Column {
                    Text("${hint.text} — ${hint.meaning}")
                    if (hint.reading.isNotBlank()) Text(hint.reading, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        var showTranslation by rememberSaveable(result) { mutableStateOf(false) }
        TextButton(onClick = { showTranslation = !showTranslation }) {
            Text(if (showTranslation) "Скрыть полный перевод" else "Показать полный перевод")
        }
        if (!showTranslation) return
    }
    (listOf(result.text) + result.alternatives).distinct().forEachIndexed { i, text ->
        SelectionContainer { Text(text, style = MaterialTheme.typography.titleMedium) }
        if (i == 0) {
            if (result.reading.isNotBlank()) Text(result.reading, style = MaterialTheme.typography.bodySmall)
            Text(result.explanation)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onCopy(text) }) { Text("Скопировать") }
            if (!result.isSentence) {
                TextButton(onClick = { onAdd(text) }, enabled = ready) { Text("Добавить в словарь") }
            }
        }
    }
}

@Composable
private fun ReviewResult(review: DiaryReview, ready: Boolean, onAdd: (DiaryWord) -> Unit,
                         onNatural: (() -> Unit)? = null) {
    HorizontalDivider()
    val rendered = remember(review) { review.render() }
    val highlight = MaterialTheme.colorScheme.secondaryContainer
    val highlightText = MaterialTheme.colorScheme.onSecondaryContainer
    Text("Минимальное исправление", style = MaterialTheme.typography.titleMedium)
    Text("Язык пояснений · ${review.nativeLanguage.label}", style = MaterialTheme.typography.bodySmall)
    SelectionContainer {
        Text(remember(rendered, highlight, highlightText) {
            buildAnnotatedString {
                append(rendered.text)
                rendered.highlights.forEach {
                    addStyle(SpanStyle(color = highlightText, background = highlight), it.first, it.last + 1)
                }
            }
        })
    }
    if (review.corrections.isEmpty()) {
        Text("Языковых ошибок не найдено.")
    } else {
        Text("Исправления", style = MaterialTheme.typography.titleMedium)
        review.corrections.forEach { correction ->
            val before = review.source.substring(correction.start, correction.end)
            val after = correction.replacement
            Text(if (after.isEmpty()) "Убрать «$before»" else "«$before» → «$after»",
                style = MaterialTheme.typography.titleSmall)
            Text(correction.explanation)
        }
    }
    val natural = review.naturalText
    var showNatural by rememberSaveable(review.source) { mutableStateOf(false) }
    if (natural == null) {
        onNatural?.let {
            OutlinedButton(onClick = { showNatural = true; it() }, enabled = ready) { Text("Запросить естественный вариант") }
        }
    } else {
        TextButton(onClick = { showNatural = !showNatural }) {
            Text(if (showNatural) "Скрыть естественный вариант" else "Естественный вариант")
        }
        if (showNatural) {
            if (natural == rendered.text.trim()) Text("Естественный вариант совпадает с исправленной записью.")
            else SelectionContainer { Text(natural) }
        }
    }
    if (review.style.isNotEmpty()) {
        Text("Советы по стилю", style = MaterialTheme.typography.titleMedium)
        review.style.forEach { Text(it) }
    }
    if (review.words.isNotEmpty()) {
        Text("Слова и выражения", style = MaterialTheme.typography.titleMedium)
        review.words.forEach { word ->
            Text("${word.text} · ${word.meaning}")
            TextButton(onClick = { onAdd(word) }, enabled = ready) { Text("Добавить в словарь") }
        }
    }
}

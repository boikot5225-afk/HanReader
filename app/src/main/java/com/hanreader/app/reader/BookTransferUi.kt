package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.WordFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun dueBookCount(language: String, progress: TransferProgress, now: Long): Int {
    val pending = progress.books.filterValues { it.due in 1..now }
    if (pending.isEmpty() || !historyEnabled()) return 0
    val context = LocalContext.current
    return key(language, pending, wordHistoryRevision) {
        produceState(0) {
            try {
                value = withContext(Dispatchers.IO) {
                    val dao = LexiconDatabase.get(context).wordHistoryDao()
                    pending.count { (id, state) -> state.resolve(dao, language, id) != null }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { value = 0 }
        }.value
    }
}

@Composable
internal fun BookTransferEntry(language: String, focus: Set<String>, progress: TransferProgress, now: Long, due: Int) {
    if (!historyEnabled()) return
    var open by remember(language, wordHistoryRevision) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text(if (due > 0) "Фразы из моих книг · к сроку $due" else "Фразы из моих книг")
    }
    if (!open) return
    val context = LocalContext.current
    val snapshot = remember { progress.books }
    var failed by remember { mutableStateOf(false) }
    val queue by produceState<BookQueue?>(null) {
        try {
            value = withContext(Dispatchers.IO) {
                bookQueue(LexiconDatabase.get(context).wordHistoryDao(), language, focus, snapshot, now)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val deck = queue
    var index by remember { mutableIntStateOf(0) }
    val pair = deck?.ready?.getOrNull(index)
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Фразы из моих книг") },
        text = {
            when {
                failed -> Text("Не удалось открыть историю встреч. Попробуй позже.")
                deck == null -> CircularProgressIndicator()
                pair == null -> {
                    val dueAt = deck.upcoming
                    if (dueAt != null) Text("Следующий повтор · " + dateOf(dueAt))
                    else Text("Нужны два разных предложения, где ты открывал одно слово с одинаковым чтением и переводом. Среди недавних встреч такой пары пока нет.")
                }
                else -> key(pair.id) {
                    BookTransferTask(language, pair, progress.books, deck.validIds + (progress.books.keys - snapshot.keys))
                }
            }
        },
        confirmButton = {
            if (index + 1 < (deck?.ready?.size ?: 0)) {
                TextButton(onClick = { index++ }) { Text("Другая пара") }
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Закрыть") } }
    )
}

@Composable
private fun BookQuote(example: BookExample) {
    Text(buildAnnotatedString {
        append(example.sentence)
        addStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold),
            example.focus.first, example.focus.last + 1)
    }, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun BookTransferTask(
    language: String, pair: BookPair, snapshot: Map<String, BookReview>, validIds: Set<String>
) {
    val context = LocalContext.current
    val weekly = remember { snapshot[pair.id]?.result == BookResult.ALONE }
    var expected by remember { mutableStateOf(snapshot) }
    var recalled by remember { mutableStateOf<Boolean?>(null) }
    var result by remember { mutableStateOf<BookReview?>(null) }
    var stale by remember { mutableStateOf(false) }
    // A reveal is not a grade. It postpones this pair to avoid scoring a just-seen answer.
    fun save(status: BookResult) {
        TransferStore.change(context, language) { data ->
            if (data.books != expected) {
                stale = true
                data
            } else {
                val review = pair.review(System.currentTimeMillis(), status)
                val updated = data.withBook(pair.id, review, validIds)
                if (updated.books[pair.id] == review) {
                    expected = updated.books
                    result = review
                } else stale = true
                updated
            }
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(result) { scroll.scrollTo(0) }
    Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val saved = result
        if (stale) {
            Text("Прогресс изменился. Открой упражнение заново.")
            return@Column
        }
        if (saved != null && saved.result != BookResult.VIEWED) {
            Text(when (saved.result) {
                BookResult.COMPLETED -> "На повторе вспомнил самостоятельно по самооценке."
                BookResult.DIFFERENT -> "Убрали эту пару без оценки."
                BookResult.ALONE -> "Вспомнил самостоятельно по самооценке. Повтор через неделю."
                else -> "Стоит повторить завтра."
            })
            if (!saved.finished) Text("Следующая встреча · " + dateOf(saved.due))
            Text("Эта практика не меняет карточки и не входит в статистику новых ситуаций.",
                style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Text(if (weekly) "Недельный повтор по знакомому примеру" else "Из прочитанного",
            style = MaterialTheme.typography.labelLarge)
        BookQuote(if (weekly) pair.later else pair.earlier)
        if (saved == null) {
            Text("Что здесь значит выделенное слово или выражение? Ответь про себя.")
            Text("После сверки следующая попытка не раньше завтра.", style = MaterialTheme.typography.bodySmall)
            fun reveal(alone: Boolean) {
                if (result != null || stale) return
                recalled = alone
                save(BookResult.VIEWED)
            }
            Button(onClick = { reveal(true) }) { Text("Вспомнил") }
            OutlinedButton(onClick = { reveal(false) }) { Text("Не помню") }
        } else {
            BookQuote(if (weekly) pair.earlier else pair.later)
            Text(listOf(pair.earlier.reading, pair.earlier.meaning).filter { it.isNotBlank() }.joinToString(" · "),
                color = MaterialTheme.colorScheme.primary)
            Text("Подсказки совпали. Подходит ли один и тот же смысл в обоих предложениях?")
            fun rate(status: BookResult) {
                if (result?.result == BookResult.VIEWED && !stale) save(status)
            }
            if (recalled == true) Button(onClick = {
                rate(if (weekly) BookResult.COMPLETED else BookResult.ALONE)
            }) { Text("Да, вспомнил верно") }
            OutlinedButton(onClick = { rate(BookResult.HELP) }) { Text("Да, нужна подсказка") }
            TextButton(onClick = { rate(BookResult.DIFFERENT) }) { Text("Смысл другой или перевод неверен") }
        }
    }
}

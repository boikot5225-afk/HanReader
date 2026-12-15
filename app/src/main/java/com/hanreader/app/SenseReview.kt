package com.hanreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hanreader.app.ai.*
import com.hanreader.app.reader.ZhEngine
import kotlinx.coroutines.*

/** A snapshot stays stable while accepted corrections change the dictionary and search results. */
@Composable
internal fun SenseReview(items: List<SenseItem>, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableIntStateOf(0) }
    val pages = remember(items) { items.chunked(CardSenseAi.BATCH) }
    val rows = pages.getOrNull(page).orEmpty()
    val list = rememberLazyListState()
    val local = remember { mutableStateMapOf<SenseItem, String>() }
    val checked = remember { mutableStateMapOf<SenseItem, SenseSuggestion?>() }
    val resolved = remember { mutableStateMapOf<SenseItem, String>() }
    var edit by remember { mutableStateOf<SenseItem?>(null) }
    var meaning by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val eligible = rows.filter { it !in resolved && it !in checked &&
        it.sentence.length <= 1200 && it.card.word.length <= 150 && it.card.translation.length <= 400 }
    LaunchedEffect(page) {
        list.scrollToItem(0)
        if (rows.firstOrNull()?.card?.language?.startsWith("zh") != true) return@LaunchedEffect
        try {
            val engine = ZhEngine.warmUp(context).await()
            for (item in rows) {
                val sense = withContext(Dispatchers.Default) { engine.contextSense(item.card.word, item.sentence) }
                if (sense != null && sense != item.card.translation) local[item] = sense
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "Локальный словарь сейчас недоступен." }
    }
    androidx.activity.compose.BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Значения в контексте", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onClose) { Text("Закрыть") }
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rows.isEmpty()) item { Text("Нет примеров с предложениями. Добавь пример к слову.") }
            if (eligible.isNotEmpty() && edit == null) item {
                Text("DeepSeek получит слова, переводы и предложения с этой страницы. Один запрос по тарифу API.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !pending, onClick = {
                    pending = true
                    message = ""
                    scope.launch {
                        try {
                            val result = ContextAi.get(context).repository.checkCards(eligible)
                            for (item in eligible) checked[item] = result[item]
                        } catch (e: CancellationException) { throw e }
                        catch (e: AiFailure) { message = e.userMessage }
                        catch (_: Exception) { message = "Проверка не удалась. Изменений нет." }
                        finally { pending = false }
                    }
                }) { Text(if (pending) "Проверка…" else "Проверить с DeepSeek · ${eligible.size}") }
            }
            if (message.isNotBlank()) item { Text(message, color = MaterialTheme.colorScheme.error) }
            items(rows, key = { "${it.card.id}:${it.context.id}" }) { item ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider()
                    Text("${item.card.word} · ${item.card.translation}", style = MaterialTheme.typography.titleMedium)
                    Text(item.sentence)
                    val status = resolved[item]
                    if (status != null) Text(status, color = MaterialTheme.colorScheme.primary)
                    else {
                        val ai = checked[item]
                        if (item in checked) {
                            Text(when {
                                ai == null -> "DeepSeek · перевод подходит"
                                ai.translation.isEmpty() -> "DeepSeek · нужно уточнить"
                                else -> "DeepSeek · ${ai.translation}"
                            }, color = MaterialTheme.colorScheme.primary)
                            if (ai != null) Text(ai.reason)
                        } else if (item !in eligible) Text("Слишком длинный пример для отправки.")
                        local[item]?.let { Text("По словарю · $it", color = MaterialTheme.colorScheme.primary) }
                        if (edit == item) {
                            var error by remember(item) { mutableStateOf("") }
                            val db = remember { LexiconDatabase.get(context) }
                            val split by produceState<Boolean?>(null, item, resolved.size) { value = db.cardDao().countExamples(item.card.id) > 1 }
                            OutlinedTextField(value = meaning, onValueChange = { meaning = it.take(240) },
                                label = { Text("Значение в этом примере") })
                            Text(if (split == true) "Пример перейдёт в отдельную карточку с этим значением. Если она уже есть, пример добавится к ней. Прогресс исходной карточки сохранится."
                                else "Перевод изменится. Расписание и история ответов сохранятся.")
                            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                            Row {
                                TextButton(enabled = !pending, onClick = { edit = null }) { Text("Отмена") }
                                TextButton(enabled = !pending && split != null && meaning.isNotBlank() && meaning.trim() != item.card.translation, onClick = {
                                    pending = true
                                    scope.launch {
                                        try {
                                            db.applySense(item, meaning, split)
                                            resolved[item] = "Сохранено · ${meaning.trim()}"
                                            edit = null
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: SenseConflict) { error = e.message.orEmpty() }
                                        catch (_: Exception) { error = "Не удалось сохранить значение." }
                                        finally { pending = false }
                                    }
                                }) { Text(if (split == true) "Отделить пример" else "Сохранить") }
                            }
                        } else Row {
                            TextButton(enabled = !pending && edit == null, onClick = {
                                meaning = ai?.translation?.takeIf { it.isNotEmpty() } ?: local[item] ?: item.card.translation
                                edit = item
                            }) { Text("Уточнить") }
                            TextButton(enabled = !pending, onClick = { resolved[item] = "Без изменений" }) { Text("Оставить") }
                        }
                    }
                }
            }
        }
        if (pages.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(enabled = edit == null && page > 0 && !pending, onClick = { page--; message = "" }) { Text("Назад") }
            Text("${page + 1} / ${pages.size}")
            TextButton(enabled = edit == null && page < pages.lastIndex && !pending, onClick = { page++; message = "" }) { Text("Дальше") }
        }
    }
}

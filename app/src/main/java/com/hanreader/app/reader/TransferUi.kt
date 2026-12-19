package com.hanreader.app.reader

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hanreader.app.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
internal fun rememberOutcomes(language: String): TransferProgress {
    val context = LocalContext.current
    val prefs = remember(context) { TransferStore.prefs(context) }
    var data by remember(prefs, language) { mutableStateOf(TransferStore.read(prefs, language)) }
    DisposableEffect(prefs, language) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == language) data = TransferStore.read(prefs, language)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        data = TransferStore.read(prefs, language)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return data
}

private fun ratio(hit: Int, tries: Int): String =
    if (tries == 0) "нет попыток" else "$hit из $tries · ${100L * hit / tries}%"

@Composable
internal fun OutcomesPanel(language: String) {
    val data = rememberOutcomes(language)
    val all = data.senses.values
    val totals = data.totals
    val delayed = all.filter { it.firstDelayed != 0 }
    val week = delayed.filter { it.firstGap in (6 * TRANSFER_DAY) until (9 * TRANSFER_DAY) }
    val attempts = all.sumOf { it.attempts }
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Понимание и перенос", style = MaterialTheme.typography.titleMedium)
            Text("События в учебных фразах · " + ratio(all.sumOf { it.events }, attempts))
            Text("Через 6–8 дней без помощи · " + ratio(week.count { it.firstDelayed == 1 }, week.size))
            Text("При первой встрече с новой фразой нужно вспомнить смысл самому и верно ответить на оба вопроса.",
                style = MaterialTheme.typography.bodySmall)
            if (expanded) {
                Text("Значение по выбору · " + ratio(all.sumOf { it.meanings }, attempts))
                Text("Оба ответа и самостоятельное припоминание · " + ratio(all.sumOf { it.independent }, attempts))
                Text("Попыток с помощью · ${all.sumOf { it.aided }}. Чтение · ${all.sumOf { it.readingHelp }}, значение · ${all.sumOf { it.meaningHelp }}, фраза · ${all.sumOf { it.phraseHelp }}")
                Text("Первые отложенные проверки за любой срок · " + ratio(delayed.count { it.firstDelayed == 1 }, delayed.size))
                Text("Своя фраза по самооценке · " + ratio(all.sumOf { it.used }, all.sumOf { it.produced }))
                HorizontalDivider()
                Text("В своих книгах", style = MaterialTheme.typography.titleSmall)
                Text("Порядок отрывков · " + ratio(totals.ordered, totals.orders))
                Text("Понял на слух по самооценке · " + ratio(totals.understood, totals.listens))
                Text("Повторных прослушиваний · ${totals.repeats}")
                Text("Пересказ по самооценке · ${totals.retellings}")
                Text("Факт · ${totals.fact}   Причина · ${totals.cause}   Следствие · ${totals.connection}")
                Text("Это результаты отдельных заданий. Доля знакомых слов в книгах считается отдельно.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { reset = true }) { Text("Очистить результаты практики") }
            }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Свернуть" else "Подробнее по навыкам") }
        }
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        title = { Text("Очистить практику этого языка?") },
        text = { Text("Исчезнут результаты и расписание «Второй встречи», оценки аудирования и пересказов. Карточки и книги сохранятся.") },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Отмена") } },
        confirmButton = { TextButton(onClick = {
            TransferStore.change(context, language) { TransferProgress() }
            reset = false
        }) { Text("Очистить") } })
}

internal fun TransferItem.matches(card: WordCard): Boolean =
    language == card.language && card.word.trim().lowercase() in keys &&
        (synonyms + meaning).any { it.equals(card.translation.trim(), ignoreCase = true) }

@Composable
internal fun SkillProfile(card: WordCard, answers: List<CardAnswer>) {
    val progress = rememberOutcomes(card.language)
    val transfer = TransferBank.forLanguage(card.language).singleOrNull { it.matches(card) }
    var expanded by remember(card.id) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Скрыть навыки" else "Что я уже умею") }
    if (!expanded) return
    fun recent(vararg skills: String): String {
        val samples = answers.filter { !it.known && it.skill in skills }.take(5)
        return ratio(samples.count { it.correct && it.hints == 0 && it.grade != RecallGrade.HELPED }, samples.size)
    }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("До пяти последних ответов по навыку", style = MaterialTheme.typography.bodySmall)
        Text("Значение · " + recent(ReviewMode.RECOGNITION.name, WordPracticeSkill.Meaning.name))
        Text("Произношение · " + recent(WordPracticeSkill.Pronunciation.name))
        Text("На слух · " + recent(WordPracticeSkill.Listening.name))
        Text("Письмо · " + recent(ReviewMode.WRITING.name))
        Text("Своя фраза · " + recent(WordPracticeSkill.Use.name))
        Text("В новой ситуации · " + when (transfer?.let { progress[it.id].firstDelayed }) {
            1 -> "самостоятельно"
            2 -> "ещё потренироваться"
            3 -> "с помощью"
            else -> "пока нет проверки"
        })
        if (transfer != null) TransferEntry(card.language, focus = setOf(card.word), only = transfer.id)
    }
}

private fun dateOf(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
internal fun TransferEntry(
    language: String, focus: Set<String> = emptySet(), only: String? = null,
    cards: List<WordCard> = emptyList(), sourceLabel: String = "в главе"
) {
    val bank = remember(language, only) { TransferBank.forLanguage(language).filter { only == null || it.id == only } }
    if (bank.isEmpty()) return
    val progress = rememberOutcomes(language)
    val due = bank.count { progress[it.id].due in 1..System.currentTimeMillis() }
    var show by remember(language) { mutableStateOf(false) }
    OutlinedButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Вторая встреча" + if (due > 0) " · пора повторить $due" else "")
    }
    if (!show) return
    val matched = remember(bank, focus, cards) {
        val keys = focus.mapTo(hashSetOf()) { it.lowercase() }
        bank.associate { item ->
            item.id to when {
                item.keys.any { it in keys } -> "Есть похожая форма $sourceLabel. Сверь смысл."
                cards.any(item::matches) -> "Совпало значение в карточке"
                else -> null
            }
        }
    }
    val context = LocalContext.current
    var selected by remember { mutableStateOf<TransferItem?>(null) }
    var trial by remember { mutableStateOf<Trial?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(selected) {
        while (selected == null) { now = System.currentTimeMillis(); delay(15_000) }
    }
    fun leave() { if (selected == null || only != null) show = false else selected = null }
    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = ::leave) { Text(if (selected == null || only != null) "Закрыть" else "← К списку") }
                    if (selected != null) TextButton(onClick = { show = false }) { Text("Завершить") }
                }
                val current = selected
                if (current == null) {
                    val ordered = bank.sortedWith(compareBy<TransferItem> {
                        val state = progress[it.id]
                        when { state.due in 1..now -> 0; state.due == 0L -> 1; else -> 2 }
                    }.thenByDescending { matched[it.id] != null }.thenBy { progress[it.id].due })
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Text("Вторая встреча", style = MaterialTheme.typography.headlineMedium)
                            Text("Учебные фразы без спойлеров. Выбери выражение, завтра попробуй другой пример. После самостоятельного ответа через неделю появится новая ситуация.")
                        }
                        items(ordered, key = { it.id }) { item ->
                            val state = progress[item.id]
                            val ready = state.due <= now
                            Panel(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(item.word, style = MaterialTheme.typography.titleLarge)
                                    matched[item.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    if (state.round == Round.INTRO) Text(item.meaning)
                                    else if (!ready) Text("Следующая встреча · " + dateOf(state.due))
                                    if (ready) OutlinedButton(onClick = {
                                        val time = System.currentTimeMillis()
                                        if (state.round == Round.INTRO) {
                                            trial = null
                                            selected = item
                                        } else TransferStore.change(context, language) { data ->
                                            val next = data[item.id].begin(time)
                                            if (next == null || data[item.id] != state) data else {
                                                trial = next
                                                selected = item
                                                data.update(item.id, next.state)
                                            }
                                        }
                                    }) { Text(when {
                                        state.round == Round.INTRO -> "Познакомиться"
                                        state.round == Round.DELAYED && !state.opened -> "Новая ситуация"
                                        else -> "Потренироваться"
                                    }) }
                                }
                            }
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                } else key(current.id) {
                    TransferSession(current, trial, ::leave)
                }
            }
        }
    }
}

@Composable
private fun Phrase(scene: TransferScene) {
    val start = scene.text.indexOf(scene.focus)
    Text(buildAnnotatedString {
        append(scene.text)
        if (start >= 0) addStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold),
            start, start + scene.focus.length)
    }, style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun TransferSession(item: TransferItem, trial: Trial?, leave: () -> Unit) {
    val context = LocalContext.current
    val scene = when (trial?.state?.round) {
        null -> item.first
        Round.DELAYED -> item.delayed
        Round.REVIEW -> if (trial.state.attempts % 2 == 0) item.practice else item.delayed
        else -> item.practice
    }
    var phase by remember { mutableIntStateOf(0) }
    var exposed by remember { mutableIntStateOf(0) }
    var shown by remember { mutableIntStateOf(0) }
    var recall by remember { mutableStateOf("") }
    var solo by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf("") }
    var event by remember { mutableStateOf("") }
    var completed by remember { mutableStateOf<SenseProgress?>(null) }
    var stale by remember { mutableStateOf(false) }
    var own by remember { mutableStateOf("") }
    var rated by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(phase) { scroll.scrollTo(0) }
    Column(Modifier.verticalScroll(scroll).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Overline(when {
            trial == null -> "Первое знакомство"
            phase == 3 -> "Разбор"
            trial.fresh && trial.state.round == Round.DELAYED -> "Новая ситуация"
            else -> "Тренировка"
        })
        Phrase(scene)
        if (trial == null) {
            Text(item.reading + "  ·  " + item.meaning, style = MaterialTheme.typography.titleMedium)
            Text(scene.translation)
            Text("Сравни", style = MaterialTheme.typography.titleSmall)
            Text(item.contrast)
            Button(onClick = {
                TransferStore.change(context, item.language) { p -> p.update(item.id, p[item.id].enroll(System.currentTimeMillis())) }
                leave()
            }, modifier = Modifier.fillMaxWidth()) { Text("Вернуться завтра") }
            TextButton(onClick = leave) { Text("Пропустить") }
            return@Column
        }
        if (stale) {
            Text("Прогресс изменился. Открой упражнение заново.")
            TextButton(onClick = leave) { Text("К списку") }
            return@Column
        }
        if (phase < 3) {
            for (aid in Aid.entries) {
                val visible = shown and aid.bit != 0
                TextButton(onClick = { shown = shown xor aid.bit; exposed = exposed or aid.bit }) {
                    Text((if (visible) "Скрыть " else "Показать ") + aid.label)
                }
                if (visible) Text(when (aid) {
                    Aid.MEANING -> item.meaning
                    Aid.READING -> item.word + " · " + item.reading
                    Aid.TRANSLATION -> scene.translation
                })
            }
            if (exposed != 0) Text("Помощь открывалась. Продолжай для практики.", style = MaterialTheme.typography.bodySmall)
        }
        when (phase) {
            0 -> {
                Text("Что значит выделенное выражение? Сформулируй своими словами.")
                OutlinedTextField(recall, { recall = it.take(400) }, label = { Text("Ответ для себя, по желанию") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 4)
                Button(onClick = { solo = true; phase = 1 }) { Text("Вспомнил смысл") }
                OutlinedButton(onClick = { solo = false; phase = 1 }) { Text("Догадываюсь или не помню") }
            }
            1 -> {
                Text(scene.question, style = MaterialTheme.typography.titleMedium)
                scene.choices.forEach { option ->
                    OutlinedButton(onClick = { if (phase == 1) { event = option; phase = 2 } },
                        modifier = Modifier.fillMaxWidth()) { Text(option) }
                }
            }
            2 -> {
                Text("Какой смысл подходит здесь?", style = MaterialTheme.typography.titleMedium)
                item.choices.forEach { option ->
                    OutlinedButton(onClick = {
                        if (phase == 2 && !stale) {
                            answer = option
                            val result = trial.answer(option == item.meaning, event == scene.correct, exposed, solo)
                            TransferStore.change(context, item.language) { data ->
                                if (data[item.id] != trial.state) { stale = true; data }
                                else {
                                    completed = result
                                    phase = 3
                                    data.update(item.id, result)
                                }
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(option) }
                }
            }
            3 -> {
                Text(scene.translation)
                if (recall.isNotBlank()) Text("Твоя формулировка · $recall")
                Text(if (answer == item.meaning) "Значение выбрано верно" else "Значение · ${item.meaning}. Твой выбор · $answer")
                Text(if (event == scene.correct) "Событие понято верно" else "По сюжету · ${scene.correct}. Твой выбор · $event")
                Text(if (exposed != 0) "Была помощь · " + Aid.entries.filter { exposed and it.bit != 0 }.joinToString { it.label }
                    else if (!solo) "Смысл угадан или не вспомнился" else "Без открытия помощи")
                Text("Следующая встреча · " + dateOf(completed!!.due), color = MaterialTheme.colorScheme.primary)
                Text(item.contrast)
                if (!rated) {
                    OutlinedTextField(own, { own = it.take(500) }, label = { Text("Своя фраза, по желанию") },
                        modifier = Modifier.fillMaxWidth(), maxLines = 5)
                    if (own.isNotBlank()) {
                        Text("Удалось передать тот же смысл? Самооценка сохраняется без текста.")
                        listOf(true, false).forEach { ok ->
                            TextButton(onClick = {
                                TransferStore.change(context, item.language) { data ->
                                    if (data[item.id] == completed) data.update(item.id, data[item.id].production(ok)) else data
                                }
                                rated = true
                            }) { Text(if (ok) "Да, удалось" else "Нужен пример") }
                        }
                    }
                }
                Button(onClick = leave) { Text("Готово") }
            }
        }
        if (phase < 3) TextButton(onClick = leave) { Text("Пропустить без оценки") }
    }
}

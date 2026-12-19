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
import kotlin.random.Random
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
    val phrases = all.sumOf { it.independentPhrases }
    var expanded by remember(language) { mutableStateOf(false) }
    var reset by remember(language) { mutableStateOf(false) }
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Понимание и перенос", style = MaterialTheme.typography.titleMedium)
            Text("Узнал значение среди вариантов · " + ratio(all.sumOf { it.meanings }, attempts))
            Text("Вспомнил до вариантов без помощи · " + ratio(all.sumOf { it.recalledAlone }, all.sumOf { it.recallTrials }))
            Text("Употребил выражение до примера · " + ratio(all.sumOf { it.usedTarget }, phrases))
            Text("Узнавание включает ответы с подсказкой. Припоминание и своя фраза — по самооценке.",
                style = MaterialTheme.typography.bodySmall)
            Text("Через 6–8 дней без помощи · " + ratio(week.count { it.firstDelayed == 1 }, week.size))
            Text("При первой встрече с новой фразой нужно вспомнить смысл самому и верно ответить на оба вопроса.",
                style = MaterialTheme.typography.bodySmall)
            if (expanded) {
                Text("Передал смысл до примера, в том числе другими словами · " + ratio(all.sumOf { it.expressed }, phrases))
                Text("Своя фраза после разбора по самооценке · " + ratio(all.sumOf { it.used }, all.sumOf { it.produced }))
                Text("События в учебных фразах · " + ratio(all.sumOf { it.events }, attempts))
                Text("Оба ответа и самостоятельное припоминание · " + ratio(all.sumOf { it.independent }, attempts))
                Text("Попыток с помощью · ${all.sumOf { it.aided }}. Чтение · ${all.sumOf { it.readingHelp }}, значение · ${all.sumOf { it.meaningHelp }}, фраза · ${all.sumOf { it.phraseHelp }}")
                Text("Первые отложенные проверки за любой срок · " + ratio(delayed.count { it.firstDelayed == 1 }, delayed.size))
                Text("Без ответа при первом открытии отложенной проверки · ${all.sumOf { it.skippedDelayed }}")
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
        if (transfer != null) Text("Для самостоятельной проверки вернись позже в «Учить → Вторая встреча».",
            style = MaterialTheme.typography.bodySmall)
    }
}

internal fun dateOf(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
internal fun TransferEntry(
    language: String, focus: Set<String> = emptySet(), only: String? = null,
    cards: List<WordCard> = emptyList(), sourceLabel: String = "в главе"
) {
    val bank = remember(language, only) { TransferBank.forLanguage(language).filter { only == null || it.id == only } }
    if (bank.isEmpty()) return
    val progress = rememberOutcomes(language)
    var now by remember(language) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(language) {
        while (true) { now = System.currentTimeMillis(); delay(15_000) }
    }
    val due = bank.count { progress[it.id].due in 1..now }
    val bookDue = if (only == null) dueBookCount(language, progress, now) else 0
    var show by remember(language, only) { mutableStateOf(false) }
    OutlinedButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Вторая встреча · к сроку ${due + bookDue}" + if (bookDue > 0) " (из книг $bookDue)" else "")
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
    var phraseState by remember { mutableStateOf<SenseProgress?>(null) }
    var confirm by remember { mutableStateOf<Pair<TransferItem, SenseProgress>?>(null) }
    fun start(item: TransferItem, state: SenseProgress) {
        if (selected != null) return
        if (state.round == Round.INTRO) {
            selected = item
            return
        }
        TransferStore.change(context, language) { data ->
            val next = data[item.id].begin(System.currentTimeMillis())
            if (next == null || data[item.id] != state) data else {
                trial = next
                selected = item
                data.update(item.id, next.state)
            }
        }
    }
    // The preview contains no exercise text. Dismissing it must not consume the first attempt.
    confirm?.let { (item, state) ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("Начать недельную проверку?") },
            text = { Text("После открытия фразы засчитается только первая попытка. Если выйти без ответа, останется тренировка. Можно отложить проверку.") },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Позже") } },
            confirmButton = { TextButton(onClick = {
                confirm = null
                start(item, state)
            }) { Text("Открыть фразу") } })
    }
    fun leave() {
        if (selected == null || only != null) show = false
        selected = null
        trial = null
        phraseState = null
    }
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
                    // Keep production out of the held-out week. Prefer a prompt not yet attempted.
                    val reviewed = ordered.filter { progress[it.id].round == Round.REVIEW }
                    val candidate = reviewed.filter { progress[it.id].canExpress(now) }
                        .minByOrNull { progress[it.id].independentPhrases }
                    val nextExpression = reviewed.minOfOrNull { progress[it.id].expressAfter }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Text("Вторая встреча", style = MaterialTheme.typography.headlineMedium)
                            Text("Учебный набор · ${bank.size} выражений. Завтра попробуй другой пример, через неделю после самостоятельного ответа проверь себя в новой ситуации.")
                        }
                        item {
                            if (candidate == null) Text(
                                if (nextExpression == null) "«Выразить мысль» откроется через сутки после первой недельной проверки."
                                else "«Выразить мысль» откроется ${dateOf(nextExpression)}. После разбора или просмотра примера даём себе сутки.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            else OutlinedButton(onClick = {
                                if (selected == null) {
                                    phraseState = progress[candidate.id]
                                    selected = candidate
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Выразить мысль") }
                        }
                        if (only == null) item { BookTransferEntry(language, focus, progress, now, bookDue) }
                        item { ContrastPractice(language) }
                        items(ordered, key = { it.id }) { item ->
                            val state = progress[item.id]
                            val ready = state.due <= now
                            Panel(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    // The production prompt should not be preceded by its target word.
                                    Text(if (state.round == Round.REVIEW) "Повторение №${bank.indexOf(item) + 1}" else item.word,
                                        style = MaterialTheme.typography.titleLarge)
                                    matched[item.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    if (state.round == Round.INTRO) Text(item.meaning)
                                    else if (!ready) Text("Следующая встреча · " + dateOf(state.due))
                                    if (state.skippedDelayed != 0) {
                                        Text("Первая проверка осталась без ответа. Дальше только тренировка.",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (ready) OutlinedButton(onClick = {
                                        if (state.round == Round.DELAYED && !state.opened) confirm = item to state
                                        else start(item, state)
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
                    val before = phraseState
                    if (before != null) IndependentPhrase(current, before, ::leave)
                    else TransferSession(current, trial, ::leave)
                }
            }
        }
    }
}

@Composable
private fun IndependentPhrase(item: TransferItem, before: SenseProgress, leave: () -> Unit) {
    val context = LocalContext.current
    val task = remember(item.id) { transferScenario(item.id) }
    var draft by remember { mutableStateOf("") }
    var exampleState by remember { mutableStateOf<SenseProgress?>(null) }
    var communicated by remember { mutableStateOf<Boolean?>(null) }
    var usedTarget by remember { mutableStateOf<Boolean?>(null) }
    var saved by remember { mutableStateOf(false) }
    var stale by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(exampleState, saved, stale) { scroll.scrollTo(0) }
    Column(Modifier.verticalScroll(scroll).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Overline("Выразить мысль")
        if (saved || stale) {
            Text(if (saved) "Самооценка сохранена. Текст ответа удалён."
                else "Прогресс изменился. Открой упражнение заново.")
            Button(onClick = leave) { Text("Готово") }
            return@Column
        }
        Text(task.prompt, style = MaterialTheme.typography.titleLarge)
        val shown = exampleState
        if (shown == null) {
            Text("Ответь на изучаемом языке вслух или напиши фразу. Текст не сохраняется. После сверки эту фразу можно повторить через сутки.")
            OutlinedTextField(draft, { draft = it.take(500) }, label = { Text("Своя фраза, по желанию") },
                modifier = Modifier.fillMaxWidth(), maxLines = 5)
            Button(onClick = check@{
                if (exampleState != null || stale) return@check
                // Seeing the answer starts the cooldown even if the user exits without rating it.
                TransferStore.change(context, item.language) { data ->
                    val now = System.currentTimeMillis()
                    if (data[item.id] != before || !before.canExpress(now)) {
                        stale = true
                        data
                    } else {
                        val stamped = before.copy(exampleShownAt = now)
                        exampleState = stamped
                        data.update(item.id, stamped)
                    }
                }
            }) {
                Text(if (draft.isBlank()) "Сказал вслух · сверить" else "Сверить с примером")
            }
        } else {
            if (draft.isNotBlank()) Text("Твоя фраза · $draft")
            Text("Один из вариантов", style = MaterialTheme.typography.labelLarge)
            Text(task.example, style = MaterialTheme.typography.titleLarge)
            Text("Получилось передать мысль своими словами?")
            PhraseRating(communicated, "Передал", "Не передал") { communicated = it }
            Text("Использовал выражение «${item.word}» в этом значении? Подойдёт и другая форма.")
            PhraseRating(usedTarget, "Использовал", "Не использовал") { usedTarget = it }
            Button(enabled = communicated != null && usedTarget != null, onClick = save@{
                if (saved || stale) return@save
                val meaning = communicated ?: return@save
                val target = usedTarget ?: return@save
                TransferStore.change(context, item.language) { data ->
                    if (data[item.id] != shown) { stale = true; data }
                    else {
                        saved = true
                        data.update(item.id, shown.phraseAttempt(meaning, target))
                    }
                }
                draft = ""
            }) { Text("Сохранить самооценку") }
        }
        TextButton(onClick = leave) { Text("Пропустить без оценки") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhraseRating(value: Boolean?, yes: String, no: String, choose: (Boolean) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = value == true, onClick = { choose(true) }, label = { Text(yes) })
        FilterChip(selected = value == false, onClick = { choose(false) }, label = { Text(no) })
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
internal fun TransferSession(item: TransferItem, trial: Trial?, leave: () -> Unit, chapter: RecallPrompt? = null) {
    val context = LocalContext.current
    // Older opened trials have no scenario version. Keep them in practice with their original scene.
    val fresh = remember(item.id, trial) {
        if (trial?.fresh == true && trial.state.round == Round.DELAYED) transferScenario(item.id) else null
    }
    val scene = when (trial?.state?.round) {
        null -> item.first
        Round.DELAYED -> fresh?.scene ?: item.delayed
        Round.REVIEW -> if (trial.state.attempts % 2 == 0) item.practice else item.delayed
        else -> item.practice
    }
    val meaning = fresh?.meaning ?: item.meaning
    val seed = trial?.now ?: 0L
    val events = remember(scene, seed) { scene.choices.shuffled(Random(seed xor scene.text.hashCode().toLong())) }
    val meanings = remember(item, fresh, seed) {
        (fresh?.choices ?: item.choices).shuffled(Random(seed xor item.id.hashCode().toLong()))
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
        fun submit() {
            if (completed != null || stale) return
            val result = trial.answer(answer == meaning, event == scene.correct, exposed, solo)
            TransferStore.change(context, item.language) { data ->
                if (data[item.id] != trial.state) { stale = true; data }
                else {
                    completed = result
                    phase = 3
                    data.update(item.id, result)
                }
            }
        }
        if (phase < 3) {
            for (aid in Aid.entries) {
                val visible = shown and aid.bit != 0
                TextButton(onClick = { shown = shown xor aid.bit; exposed = exposed or aid.bit }) {
                    Text((if (visible) "Скрыть " else "Показать ") + aid.label)
                }
                if (visible) Text(when (aid) {
                    Aid.MEANING -> meaning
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
                Button(onClick = { if (phase == 0) { solo = true; phase = 1 } }) { Text("Вспомнил") }
                OutlinedButton(onClick = { if (phase == 0) { solo = false; phase = 1 } }) { Text("Не помню") }
            }
            1 -> {
                Text(scene.question, style = MaterialTheme.typography.titleMedium)
                events.forEach { option ->
                    OutlinedButton(onClick = { if (phase == 1) { event = option; phase = 2 } },
                        modifier = Modifier.fillMaxWidth()) { Text(option) }
                }
            }
            2 -> {
                Text("Какой смысл подходит здесь?", style = MaterialTheme.typography.titleMedium)
                meanings.forEach { option ->
                    OutlinedButton(onClick = {
                        if (phase == 2 && !stale) {
                            answer = option
                            if (chapter != null) phase = 4 else submit()
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(option) }
                }
            }
            4 -> {
                // No answer, score or schedule is persisted until the reader confirms the sense.
                Text(scene.translation)
                Text("В книге", style = MaterialTheme.typography.titleSmall)
                Text(checkNotNull(chapter).sentence, fontFamily = WordFont)
                Text("В учебной фразе · $meaning")
                Text("Один и тот же смысл в обеих фразах?")
                Button(onClick = { submit() }) { Text("Да, тот же смысл") }
                TextButton(onClick = leave) { Text("Другой смысл или не уверен · без оценки") }
            }
            3 -> {
                Text(scene.translation)
                if (recall.isNotBlank()) Text("Твоя формулировка · $recall")
                Text(if (answer == meaning) "Значение выбрано верно" else "Значение · $meaning. Твой выбор · $answer")
                Text(if (event == scene.correct) "Событие понято верно" else "По сюжету · ${scene.correct}. Твой выбор · $event")
                Text(if (exposed != 0) "Была помощь · " + Aid.entries.filter { exposed and it.bit != 0 }.joinToString { it.label }
                    else if (!solo) "Смысл угадан или не вспомнился" else "Без открытия помощи")
                Text("Следующая встреча · " + dateOf(completed!!.due), color = MaterialTheme.colorScheme.primary)
                if (chapter != null) Text("Продолжить · Учить → Вторая встреча", style = MaterialTheme.typography.bodySmall)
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
                var results by remember { mutableStateOf(false) }
                TextButton(onClick = { results = !results }) {
                    Text(if (results) "Скрыть результаты" else "Результаты практики")
                }
                if (results) OutcomesPanel(item.language)
            }
        }
        if (phase < 3) TextButton(onClick = leave) { Text("Пропустить без оценки") }
    }
}

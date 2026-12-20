package com.hanreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.ContextAi
import com.hanreader.app.ai.LessonAi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class StudyAgain(val card: WordCard, val example: CardExample, val outcome: ReviewOutcome)

@Composable
internal fun rememberWordLesson(card: WordCard): MutableState<WordLesson?> {
    val context = LocalContext.current
    val state = remember(card.id, card.translation, card.word, card.language) { mutableStateOf(ChineseLessons.find(card)) }
    LaunchedEffect(state) {
        if (state.value == null) state.value = ContextAi.get(context).repository.savedLesson(card)
    }
    return state
}

/** Partial gloss only. Even a one-letter translation stays concealed until reveal. */
internal fun partialGloss(value: String, level: Int): String {
    val sense = value.substringBefore(';').substringBefore(',').trim().take(52)
    val letters = sense.count { it.isLetterOrDigit() }
    var left = when (level) {
        1 -> 0
        2 -> 1
        3 -> maxOf(1, letters / 3)
        else -> (letters + 1) / 2
    }.coerceAtMost((letters - 1).coerceAtLeast(0))
    return sense.map { if (it.isWhitespace() || it == '-') it else if (it.isLetterOrDigit() && left-- > 0) it else '•' }.joinToString("")
}

@Composable
internal fun LessonDetails(card: WordCard, state: MutableState<WordLesson?>, speaker: Speaker, study: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lesson = state.value
    var expanded by remember(state) { mutableStateOf(study) }
    var loading by remember(state) { mutableStateOf(false) }
    var failure by remember(state) { mutableStateOf("") }
    if (!expanded) {
        TextButton(onClick = { expanded = true }) {
            Text(if (lesson == null) "Как запомнить" else "Разбор и сочетания")
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        if (lesson != null) {
            if (lesson.generated) Overline("Разбор DeepSeek")
            Text(lesson.explanation, style = MaterialTheme.typography.bodyLarge)
            Overline("Сочетания")
            lesson.combinations.forEach { Text("${it.text} — ${it.translation}") }
            Overline("Примеры")
            lesson.examples.forEach { example ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(example.text, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
                        Text(example.translation, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { speaker.speak(example.text, card.language) }) {
                        Icon(LexiconIcons.Volume, contentDescription = "Озвучить ${example.text}")
                    }
                }
            }
        } else if (LessonAi.supported(card)) {
            Text("Для разбора DeepSeek получит язык, слово и перевод. Один запрос по тарифу API. Ответ сохранится на устройстве.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(enabled = !loading, onClick = {
                loading = true
                failure = ""
                scope.launch {
                    try { state.value = ContextAi.get(context).repository.lesson(card) }
                    catch (e: CancellationException) { throw e }
                    catch (e: AiFailure) { failure = e.userMessage }
                    catch (_: Exception) { failure = "Разбор пока недоступен." }
                    finally { loading = false }
                }
            }) { Text(if (loading) "Готовлю разбор…" else "Разобрать с DeepSeek") }
            if (failure.isNotEmpty()) Text(failure, color = MaterialTheme.colorScheme.error)
        } else Text("Для разбора выбери отдельное слово или короткое выражение.")
        if (!study) TextButton(onClick = { expanded = false }) { Text("Свернуть") }
    }
}

@Composable
internal fun StudyAgainScreen(review: StudyAgain, speaker: Speaker, onContinue: () -> Unit) {
    val card = review.card
    val lesson = rememberWordLesson(card)
    val repeated = remember(card) { CardLearning.recent(card).firstOrNull()?.correct == false }
    val usage = lesson.value?.examples?.firstOrNull()
    val gap = review.outcome.retryGap
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Overline(if (repeated) "Переучивание" else "Закрепление")
        CardVoiceStatus(speaker)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(card.word, style = MaterialTheme.typography.headlineLarge, fontFamily = WordFont)
            if (card.reading.isNotBlank()) Text(card.reading)
            Text(card.translation, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            val clip = if (!repeated && usage == null) shortContext(card, review.example.example) else null
            val sentence = if (!repeated && usage != null) usage.text else clip ?: review.example.example
            val translation = when {
                !repeated && usage != null -> usage.translation
                clip != null -> ""
                else -> review.example.exampleTranslation
            }
            if (hasVoiceExample(card.word, sentence)) {
                Text(sentence, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
                if (translation.isNotBlank()) Text(translation)
                SpeakButton("Фраза", { speaker.speak(sentence, card.language) })
            }
            LessonDetails(card, lesson, speaker, study = repeated)
        }
        val next = when {
            gap != null -> "Попробуй снова после $gap других карточек. Если занятие закончится раньше — ${review.outcome.interval}."
            review.outcome.days == 1 -> "Отложим до завтра. Дай слову время закрепиться."
            else -> "Следующая попытка ${review.outcome.interval}."
        }
        Text(next, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        BigButton("Продолжить", onClick = onContinue)
    }
}

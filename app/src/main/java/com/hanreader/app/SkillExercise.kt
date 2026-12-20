package com.hanreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay

@Composable
internal fun SkillExercise(
    task: SkillTask, speaker: Speaker, onSkip: () -> Unit,
    onGrade: (RecallGrade, Int) -> Unit
) = key(task.card.id, task.skill) {
    val card = task.card
    val audio = task.skill == WordPracticeSkill.Listening
    val recall = task.skill == WordPracticeSkill.Reverse
    val history = remember(task) { CardHistory.read(card.practiceResults).filter { it.skill == task.skill.name } }
    var revealed by rememberSaveable { mutableStateOf(false) }
    val phrase = task.phrase
    val steps = remember(task) {
        if (!audio && card.language.startsWith("en")) com.hanreader.app.en.EnglishPractice.hints(task) else emptyList()
    }
    var hints by rememberSaveable { mutableIntStateOf(0) }
    var input by rememberSaveable { mutableStateOf("") }
    var heard by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }
    var playbackFailed by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        speaker.stop()
        waiting = false
    }
    DisposableEffect(speaker) {
        speaker.stop()
        onDispose { speaker.stop() }
    }
    LaunchedEffect(waiting) {
        if (waiting) {
            delay(if (speaker.usesKokoro(card.language)) 120_000L else 15_000L)
            speaker.stop()
            waiting = false
            playbackFailed = true
        }
    }
    val canReveal = !audio || heard
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(task.skill.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onSkip) { Text("Пропустить") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).fillMaxWidth().padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(task.skill.prompt, textAlign = TextAlign.Center)
            if (audio) {
                OutlinedButton(enabled = speaker.readyFor(card.language) && !waiting, onClick = {
                    waiting = true
                    playbackFailed = false
                    speaker.listen(card.word, card.language) { success ->
                        waiting = false
                        if (success) heard = true else playbackFailed = true
                    }
                }) { Text(when { waiting -> "Воспроизведение…"; heard -> "Послушать ещё раз"; else -> "Прослушать" }) }
                if (!speaker.readyFor(card.language) || playbackFailed) {
                    Text(speaker.message.ifBlank { "Озвучка недоступна. Можно пропустить без оценки." },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else CardVoiceStatus(speaker)
            } else {
                Text(if (recall) card.translation else checkNotNull(task.gap),
                    fontFamily = WordFont, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            }
            if (!revealed) {
                if (steps.isNotEmpty()) steps.take(hints).forEach { hint ->
                    Text(hint, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
                } else if (hints > 0) Text(when {
                    audio -> card.reading.takeIf { it.isNotBlank() && !it.equals(card.word, true) }
                        ?: partialGloss(card.translation, 2)
                    recall -> partialGloss(task.answer, 2)
                    else -> card.translation
                }, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
                if (!audio) {
                    OutlinedTextField(input, onValueChange = { input = it.take(200) },
                        label = { Text("Мой ответ · необязательно") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            } else {
                HorizontalDivider()
                Text(task.answer, fontFamily = WordFont, style = MaterialTheme.typography.headlineMedium)
                if (phrase != null) {
                    Text(phrase, fontFamily = WordFont, style = MaterialTheme.typography.titleLarge)
                    task.phraseMeaning?.takeIf { it.isNotBlank() }?.let { Text(it, textAlign = TextAlign.Center) }
                } else {
                    if (!task.answer.equals(card.word, true)) Text(card.word, fontFamily = WordFont)
                    if (card.reading.isNotBlank()) Text(card.reading, style = MaterialTheme.typography.titleMedium)
                    if (!recall) Text(card.translation, textAlign = TextAlign.Center)
                }
                task.sentence?.let { Text(it, fontFamily = WordFont, textAlign = TextAlign.Center) }
                if (input.isNotBlank()) Text(if (WritingExercise.matches(input, task.answer)) "Ответ совпал"
                    else "Твой вариант · $input\nСравни с оригиналом и оцени ответ.",
                    textAlign = TextAlign.Center)
                if (!audio) SpeakButton(if (phrase == null) "Слово" else "Выражение", { speaker.speak(phrase ?: card.word, card.language) })
                task.sentence?.let { sentence -> SpeakButton("Фраза", { speaker.speak(sentence, card.language) }) }
                if (!audio) CardVoiceStatus(speaker)
                Text("Оценка относится только к этому навыку.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (revealed) {
            GradeChoices(hints, !submitted, label = { "через " + RussianText.duration(SkillPractice.interval(history, it)) }) {
                if (!submitted) {
                    submitted = true
                    onGrade(it, hints)
                }
            }
        } else {
            if (hints < steps.size.coerceAtLeast(1)) TextButton(enabled = canReveal, onClick = { hints++ }) {
                Text(if (steps.size > 1) "Подсказка $hints/${steps.size}" else "Подсказка")
            }
            BigButton("Показать ответ", enabled = canReveal, onClick = {
                focus.clearFocus()
                speaker.stop()
                waiting = false
                revealed = true
            })
        }
    }
}

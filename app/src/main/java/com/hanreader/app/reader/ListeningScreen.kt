package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hanreader.app.LexiconIcons
import com.hanreader.app.WordFont

/** Deliberately separate from the page. Even TalkBack cannot expose the sentence before a reveal. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ListeningScreen(
    reader: ReadAloud,
    practice: ListeningPractice,
    onReadHere: (Spoken) -> Unit,
    onAnswer: (Spoken, Boolean, Int) -> Unit
) {
    var voices by remember { mutableStateOf(false) }
    if (voices) ReaderVoiceSettings(reader) { voices = false }
    val index = practice.position
    // Playback can advance or restart before a click on this frame is delivered.
    fun stillCurrent() = reader.listening === practice && practice.position == index
    val mode = practice.mode
    val loop = practice.loop
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val gap = Arrangement.spacedBy(8.dp)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = reader::stop) { Icon(LexiconIcons.Back, "Вернуться к книге") }
                Text("Аудирование", Modifier.weight(1f).semantics { heading() }, style = typography.titleLarge)
                TextButton(onClick = { voices = true }) { Text("Голос") }
            }
            HorizontalDivider()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Раздел ${practice.current.chapter + 1} · фраза ${index + 1} из ${reader.total}",
                    style = typography.labelLarge, color = colors.onSurfaceVariant)
                Text(reader.bookSource, style = typography.labelMedium, color = colors.onSurfaceVariant)
                FlowRow(horizontalArrangement = gap) {
                    for (choice in ListeningMode.entries) FilterChip(
                        selected = mode == choice,
                        onClick = {
                            if (choice != mode) {
                                practice.select(choice)
                                reader.replaySentence()
                            }
                        },
                        label = { Text(choice.label) }
                    )
                }
                if (reader.message.isNotBlank()) Text(reader.message, color = colors.error, style = typography.bodyMedium)
                val instruction = when {
                    practice.reviewing && practice.visible -> "Сравни с тем, что услышал."
                    practice.reviewing && practice.finished -> "Повтор завершён. Можно свериться с текстом или продолжить."
                    practice.reviewing -> "Повтор без оценки. После фразы звук остановится."
                    reader.practicePause && mode == ListeningMode.ECHO -> "Теперь прочитай вслух"
                    loop != null -> "Повтор фраз ${loop.first + 1}–${loop.last + 1}"
                    practice.canAnswer -> "Что ты понял на слух? Скажи своими словами и сверься с текстом."
                    reader.sentenceFinished && practice.atEnd -> "Конец раздела"
                    mode == ListeningMode.ECHO -> "Слушай, затем читай вслух во время паузы."
                    mode == ListeningMode.CONTINUOUS -> "Слушай до конца раздела. Показ текста остановит звук."
                    practice.visible -> "Сравни с тем, что услышал."
                    practice.finished -> "Текст уже открывался в этом занятии. Можно свериться ещё раз."
                    else -> "Послушай фразу до конца. Оцени, удалось ли понять смысл."
                }
                Text(instruction, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = typography.titleMedium)
                if (practice.visible) {
                    Surface(color = colors.surfaceVariant, shape = MaterialTheme.shapes.large) {
                        Text(practice.current.text, Modifier.fillMaxWidth().padding(16.dp),
                            style = typography.titleLarge, fontFamily = WordFont)
                    }
                    practice.answer?.let { understood ->
                        Text(if (understood) "Твоя оценка · понял на слух" else "Твоя оценка · нужно разобрать",
                            color = colors.primary)
                    }
                    OutlinedButton(onClick = { if (stillCurrent()) reader.replayWithoutText(index) }) {
                        Text("Ещё раз без текста")
                    }
                    TextButton(onClick = { if (stillCurrent()) onReadHere(practice.current) }) {
                        Text("Читать отсюда в книге")
                    }
                } else {
                    if (practice.canAnswer) {
                        FlowRow(horizontalArrangement = gap) {
                            Button(onClick = { if (stillCurrent()) practice.answer(true, onAnswer) }) { Text("Понял") }
                            OutlinedButton(onClick = { if (stillCurrent()) practice.answer(false, onAnswer) }) { Text("Не понял") }
                        }
                    }
                    TextButton(onClick = {
                        if (stillCurrent()) {
                            if (reader.playing) reader.pause()
                            practice.reveal()
                        }
                    }) { Text("Показать текст без оценки") }
                    if (mode == ListeningMode.CHECK && !practice.reviewing) Text("Самооценка относится к этой фразе. Карточки не изменятся.",
                        style = typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (mode == ListeningMode.ECHO && !practice.reviewing) {
                    Text("Пауза для чтения", style = typography.labelLarge)
                    FlowRow(horizontalArrangement = gap) {
                        for (delay in ListeningPractice.DELAYS) FilterChip(selected = delay == practice.pause,
                            onClick = { practice.setDelay(delay) }, label = { Text("$delay с") })
                    }
                }
                HorizontalDivider()
                if (loop == null) {
                    Text("Повторять отрывок до отключения", style = typography.labelLarge)
                    FlowRow(horizontalArrangement = gap) {
                        for (count in 1..minOf(3, index + 1)) OutlinedButton(
                            onClick = { reader.repeatListening(count) }
                        ) { Text(if (count == 1) "Эту фразу" else "Последние $count") }
                    }
                } else {
                    OutlinedButton(onClick = reader::endListeningLoop) { Text("Завершить повтор") }
                }
                Text("Скорость · ${reader.voiceStatus}", style = typography.labelLarge)
                FlowRow(horizontalArrangement = gap) {
                    for (rate in ReadAloud.RATES) FilterChip(selected = rate == reader.rate,
                        onClick = { reader.changeRate(rate) }, label = { Text(speechRateLabel(rate)) })
                }
                Text("При выходе вернёшься на прежнее место в книге.", style = typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton(enabled = index > 0, onClick = reader::previous) {
                    Icon(LexiconIcons.SkipBack, "Предыдущая фраза")
                }
                IconButton(onClick = reader::replaySentence) { Icon(LexiconIcons.Repeat, "Ещё раз с начала фразы") }
                Button(onClick = reader::toggle, modifier = Modifier.weight(1f)) {
                    Text(when {
                        reader.playing -> "Пауза"
                        reader.canRetry -> "Повторить"
                        reader.sentenceFinished && practice.atEnd -> "С начала раздела"
                        reader.sentenceFinished -> "Дальше"
                        else -> "Продолжить"
                    })
                }
                IconButton(enabled = index + 1 < reader.total, onClick = reader::next) {
                    Icon(LexiconIcons.SkipForward, "Следующая фраза")
                }
            }
        }
    }
}

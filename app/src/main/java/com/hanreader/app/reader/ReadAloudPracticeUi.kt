package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import kotlinx.coroutines.delay
import java.util.Locale

internal fun speechRateLabel(rate: Float): String = String.format(Locale.ROOT, "%.1f×", rate)

internal fun sleepLabel(minutes: Int): String = when (minutes) {
    0 -> "Выкл."
    ReadAloud.SLEEP_CHAPTER -> "Конец главы"
    else -> "$minutes мин"
}

/** Minutes left on the sleep timer, refreshed while shown; null when it is off or set to the chapter's end. */
@Composable
internal fun sleepMinutesLeft(reader: ReadAloud): Int? {
    val at = reader.sleepAt ?: return null
    var now by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(at) {
        while (true) { now = SystemClock.uptimeMillis(); delay(15_000) }
    }
    return (((at - now).coerceAtLeast(0) + 59_999) / 60_000).toInt()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadAloudPracticeDialog(reader: ReadAloud, onDismiss: () -> Unit, onVoice: () -> Unit,
                                    onListening: (() -> Unit)? = null, voiceNav: VoiceNavigation? = null) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки озвучки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (voiceNav != null) VoiceNavigationActions(voiceNav, onDismiss)
                TextButton(onClick = onVoice) { Text("Выбрать голос") }
                if (onListening != null) TextButton(onClick = { onDismiss(); onListening() }) {
                    Text("Аудирование без текста")
                }
                if (reader.estimatedTracking) Text(
                    if (reader.estimatesSpeechWords) "Голос не сообщает, какое слово звучит. Подсветка слов приблизительная."
                    else "Пока нет точных меток голоса, выделяется фрагмент целиком.",
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (mode in SpeechMode.entries) {
                        FilterChip(selected = reader.mode == mode, onClick = { reader.changePractice(mode = mode) },
                            label = { Text(mode.title) })
                    }
                }
                if (reader.mode == SpeechMode.SINGLE) Text("После предложения нажми ▶, чтобы прочитать следующее.",
                    style = MaterialTheme.typography.bodySmall)
                else {
                    Text("Пауза между предложениями")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (seconds in ReadAloud.PAUSES) FilterChip(
                            selected = reader.pauseSeconds == seconds,
                            onClick = { reader.changePractice(pauseSeconds = seconds) },
                            label = { Text(if (seconds == 0) "Без паузы" else "$seconds с") }
                        )
                    }
                }
                FilterChip(
                    selected = reader.repeat,
                    onClick = reader::toggleRepeat,
                    label = { Text(if (reader.repeat) "Повтор предложения включён" else "Повторять предложение") }
                )
                Text("Сколько раз слушать предложение")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (count in ReadAloud.REPETITIONS) FilterChip(
                        selected = reader.repetitions == count,
                        onClick = { reader.changePractice(repetitions = count) },
                        label = { Text(if (count == 0) "Пока включён" else "$count раза") }
                    )
                }
                Text("Пауза перед повтором")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (seconds in ReadAloud.PAUSES) FilterChip(
                        selected = reader.repeatPauseSeconds == seconds,
                        onClick = { reader.changePractice(repeatPauseSeconds = seconds) },
                        label = { Text(if (seconds == 0) "Без паузы" else "$seconds с") }
                    )
                }
                Text("Скорость")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (rate in ReadAloud.RATES) FilterChip(
                        selected = reader.rate == rate, onClick = { reader.changeRate(rate) },
                        label = { Text(speechRateLabel(rate)) }
                    )
                }
                Text("Таймер сна")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val left = sleepMinutesLeft(reader)
                    for (minutes in ReadAloud.SLEEP) FilterChip(
                        selected = reader.sleepMinutes == minutes,
                        onClick = { reader.setSleep(minutes) },
                        label = { Text(if (minutes > 0 && reader.sleepMinutes == minutes && left != null) "$left из $minutes мин" else sleepLabel(minutes)) }
                    )
                }
                TextButton(onClick = { reader.replaySentence(); onDismiss() }) { Text("Прослушать предложение с начала") }
                val context = androidx.compose.ui.platform.LocalContext.current
                TextButton(onClick = {
                    reader.logState("ОТЧЁТ из настроек озвучки")
                    com.hanreader.app.shareTtsLog(context)
                }) { Text("Озвучка зависла? Отправить журнал") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } }
    )
}

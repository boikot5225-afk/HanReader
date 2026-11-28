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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale

internal fun speechRateLabel(rate: Float): String = String.format(Locale.ROOT, "%.1f×", rate)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadAloudPracticeDialog(reader: ReadAloud, onDismiss: () -> Unit, onVoice: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки озвучки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reader.estimatedTracking) Text("Подсветка слов приблизительная.",
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (mode in SpeechMode.entries) {
                        FilterChip(selected = reader.mode == mode, onClick = { reader.changePractice(mode = mode) },
                            label = { Text(mode.title) })
                    }
                }
                if (reader.mode != SpeechMode.CONTINUOUS) Text(
                    when {
                        reader.mode == SpeechMode.SINGLE -> "После предложения нажми ▶, чтобы прочитать следующее."
                        reader.repetitions == 0 -> "Предложение повторяется до паузы или остановки."
                        else -> "После всех повторов нажми ▶, чтобы прочитать следующее."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (reader.mode == SpeechMode.REPEAT) {
                    Text("Сколько раз слушать")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (count in ReadAloud.REPETITIONS) FilterChip(
                            selected = reader.repetitions == count,
                            onClick = { reader.changePractice(repetitions = count) },
                            label = { Text(if (count == 0) "До остановки" else "$count раза") }
                        )
                    }
                }
                if (reader.mode != SpeechMode.SINGLE) {
                    Text(if (reader.mode == SpeechMode.REPEAT) "Пауза между повторами" else "Пауза между предложениями")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (seconds in ReadAloud.PAUSES) FilterChip(
                            selected = reader.pauseSeconds == seconds,
                            onClick = { reader.changePractice(pauseSeconds = seconds) },
                            label = { Text(if (seconds == 0) "Без паузы" else "$seconds с") }
                        )
                    }
                }
                Text("Скорость")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (rate in ReadAloud.RATES) FilterChip(
                        selected = reader.rate == rate, onClick = { reader.changeRate(rate) },
                        label = { Text(speechRateLabel(rate)) }
                    )
                }
                TextButton(onClick = { reader.replaySentence(); onDismiss() }) { Text("Прослушать предложение с начала") }
                TextButton(onClick = onVoice) { Text("Выбрать голос") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Готово") } }
    )
}

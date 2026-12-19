package com.hanreader.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.random.Random

/** The answer is never rendered, even in accessibility text, before the first choice.
 * Perception is a separate task and does not grade the ability to pronounce a word. */
@Composable
internal fun ContrastRound(
    pair: SoundPair, language: String, speaker: Speaker,
    leave: () -> Unit, repeatWord: (Boolean) -> Unit, voice: String? = null
) = key(pair, language) {
    var round by remember { mutableIntStateOf(0) }
    var hits by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(round) {
        val second = remember { Random.nextBoolean() }
        val answer = if (second) pair.b else pair.a
        var ready by remember { mutableStateOf(false) }
        var chosen by remember { mutableStateOf<Boolean?>(null) }
        var busy by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf<Job?>(null) }
        var notice by remember { mutableStateOf("") }
        fun stop() {
            playing?.cancel()
            speaker.stop()
            busy = false
        }
        DisposableEffect(lifecycle, speaker) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) stop()
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                stop()
            }
        }
        AlertDialog(onDismissRequest = leave, title = { Text("Что прозвучало?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (chosen == null) "Послушай и выбери слово. Считается только первый ответ."
                        else "Сравни варианты на слух, затем произнеси слово сам.")
                    if (speaker.usesKokoro(language)) Text("Для образца Kokoro получит выбранное приложением слово.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled = !busy, onClick = {
                        if (busy) return@OutlinedButton
                        ready = false
                        busy = true
                        notice = ""
                        playing = scope.launch {
                            ready = speaker.playModel(answer, language, voice)
                            notice = speaker.message.ifBlank { if (ready) "" else "Не получилось воспроизвести. Попробуй ещё раз." }
                            busy = false
                        }
                    }) { Text(if (busy) "Воспроизведение…" else if (ready) "Ещё раз" else "Прослушать") }
                    if (notice.isNotEmpty()) Text(notice)
                    if (chosen == null) for (option in listOf(false, true)) {
                        OutlinedButton(enabled = ready && !busy && chosen == null, modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                if (ready && !busy && chosen == null) {
                                    chosen = option
                                    if (option == second) hits++
                                }
                            }) { Text(if (option) pair.b else pair.a, fontFamily = WordFont) }
                    }
                    if (chosen != null) {
                        Text(if (chosen == second) "Верно · $answer" else "Прозвучало · $answer",
                            style = MaterialTheme.typography.titleMedium)
                        Text(pair.focus)
                        for (option in listOf(false, true)) {
                            val sample = if (option) pair.b else pair.a
                            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                                if (busy) return@OutlinedButton
                                busy = true
                                notice = ""
                                playing = scope.launch {
                                    val ok = speaker.playModel(sample, language, voice)
                                    notice = speaker.message.ifBlank { if (ok) "" else "Не получилось воспроизвести." }
                                    busy = false
                                }
                            }) { Text("Слушать · $sample") }
                        }
                        Text("На слух · $hits из ${round + 1}. Оценка карточки не меняется.")
                        TextButton(enabled = !busy, onClick = { repeatWord(second) }) { Text("Повторить голосом") }
                    }
                }
            },
            confirmButton = {
                if (busy) TextButton(onClick = { stop() }) { Text("Остановить") }
                else if (chosen != null) Button(onClick = { round++ }) { Text("Ещё задание") }
            },
            dismissButton = { TextButton(onClick = leave) { Text("К паре") } })
    }
}

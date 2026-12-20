package com.hanreader.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.Kokoro
import com.hanreader.app.reader.bookLabel
import com.hanreader.app.reader.playKokoroAudio
import java.util.Locale
import kotlinx.coroutines.*

@Composable
internal fun PracticeVoiceButton(
    word: String, reading: String, sentence: String?, language: String, speaker: Speaker
) {
    var open by remember(word, language, sentence) { mutableStateOf(false) }
    OutlinedButton(onClick = { speaker.stop(); open = true }) { Text("Тренировать произношение") }
    if (open) PronunciationDialog(word, reading, sentence, language, speaker, onClose = { open = false })
}

private enum class Step(val label: String) {
    MODEL("Образец…"), MIC("Запись"), ANALYZE("Анализ…"), PLAY("Твоя запись…"), HEAR("Распознавание…")
}

@Composable
internal fun PronunciationDialog(
    word: String, reading: String, sentence: String?, language: String, speaker: Speaker,
    onClose: () -> Unit, onSkip: (() -> Unit)? = null, grade: ((RecallGrade) -> Unit)? = null,
    pair: SoundPair? = null, onNext: (() -> Unit)? = null, disambiguation: String? = null,
    delayedWord: String? = null
) {
    val example = sentence?.trim()?.takeIf { it != word && it.isNotBlank() && it.length <= 180 }
    var phrase by remember(word, example) { mutableStateOf(false) }
    var focusWord by remember(word, phrase, language) { mutableStateOf<String?>(null) }
    var listening by remember(pair, language) { mutableStateOf(false) }
    val app = LocalContext.current.applicationContext
    val info = Languages.ALL.firstOrNull { it.tag == language }
    val choice = info?.let { Kokoro.choice(app, it) }
    val configured = choice?.voice?.takeUnless { choice.mode == Kokoro.Mode.ANDROID }
    var voice by rememberSaveable(language, configured) { mutableStateOf(configured) }
    val voices = info?.let(Kokoro::voicesFor).orEmpty()
    val nextVoice = voice?.takeIf { voices.size > 1 }?.let { voices[(voices.indexOf(it) + 1) % voices.size] }
    if (pair != null && listening) {
        ContrastRound(pair, language, speaker, voice = voice, leave = { listening = false }, repeatWord = {
            phrase = it
            listening = false
        })
        return
    }
    // Survives switching to the example and back. A repeat cannot turn into
    // an unaided attempt just because the learner hid the prompt again.
    var helped by rememberSaveable(word, language) { mutableStateOf(false) }
    val ratingWord = grade != null && pair == null && !phrase && focusWord == null
    val target = focusWord ?: if (phrase && example != null) example else word
    val pronunciation = when {
        focusWord != null -> ""
        phrase -> pair?.second.orEmpty()
        else -> reading
    }
    // An isolated kanji may have several readings. Only use a complete kana
    // reading, never a gloss, IPA, example sentence or contrast label.
    val kana = reading.trim().takeIf { value ->
        language.startsWith("ja") && !phrase && focusWord == null && pair == null &&
            word.any { it in '一'..'鿿' } && value.length in 1..180 &&
            value.all { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヺ' || it == 'ー' } && value.any { it != 'ー' }
    }
    val modelText = kana ?: target
    val verifyReading = ratingWord && disambiguation != null && kana == null
    key(target, language, phrase, focusWord, reading, disambiguation) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val scope = rememberCoroutineScope()
        val canRecognize = remember { LocalDictation.available(app) }
        var diagnosis by remember { mutableStateOf<List<String>>(emptyList()) }
        var attempt by remember { mutableStateOf<RecallGrade?>(null) }
        var modelSpeed by remember { mutableFloatStateOf(1f) }
        var step by remember { mutableStateOf<Step?>(null) }
        var job by remember { mutableStateOf<Job?>(null) }
        var mic by remember { mutableStateOf<PracticeMic?>(null) }
        var clip by remember { mutableStateOf<ShortArray?>(null) }
        var wordCue by remember { mutableStateOf<WordCue.Hint?>(null) }
        var localCue by remember { mutableStateOf<LocalContrast.Result?>(null) }
        var trace by remember { mutableStateOf<VoiceTrace?>(null) }
        var model by remember { mutableStateOf<VoiceTrace?>(null) }
        var readingConfirmed by remember { mutableStateOf(false) }
        var heardModel by remember { mutableStateOf(false) }
        var check by remember { mutableStateOf<WordCheck?>(null) }
        var elapsed by remember { mutableIntStateOf(0) }
        var message by remember { mutableStateOf("") }
        var truncated by remember { mutableStateOf(false) }
        var attempts by remember { mutableIntStateOf(0) }
        var permissionPending by remember { mutableStateOf(false) }
        fun stop() {
            mic?.finish()
            mic = null
            job?.cancel()
            job = null
            step = null
            speaker.stop()
        }
        fun clearTake() {
            diagnosis = emptyList()
            attempt = null
            truncated = false
            clip = null
            trace = null
            localCue = null
            wordCue = null
            check = null
            message = ""
        }
        DisposableEffect(lifecycle, speaker) {
            speaker.stop()
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) stop()
                if (event == Lifecycle.Event.ON_STOP) clearTake()
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                stop()
                clearTake()
            }
        }
        fun launchStep(action: Step, run: suspend CoroutineScope.() -> Unit) {
            if (step != null) return
            message = ""
            step = action
            job = scope.launch {
                try {
                    run()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    message = when (action) {
                        Step.MIC -> "Не удалось записать голос. Проверь разрешение и доступность микрофона."
                        Step.HEAR -> "Распознавание на телефоне недоступно. Сравни записи на слух."
                        else -> "Звук недоступен. Попробуй ещё раз."
                    }
                } finally {
                    if (isActive) {
                        mic = null
                        step = null
                    }
                }
            }
        }
        fun record() {
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                message = "Микрофон разрешён. Нажми «Записать»."
                return
            }
            speaker.stop()
            clearTake()
            val session = PracticeMic()
            mic = session
            elapsed = 0
            launchStep(Step.MIC) {
                val samples = session.record(app) { elapsed = it }
                mic = null
                step = Step.ANALYZE
                val limited = session.limitReached
                val (result, cue, guidance) = withContext(Dispatchers.Default) {
                    val measured = SpeechAnalysis.practice(samples, language, target)
                    val local = if (pair != null && measured != null && !limited)
                        LocalContrast.assess(pair, samples, measured) else null
                    val detail = if (pair == null && !phrase && focusWord == null && delayedWord == null &&
                        measured != null && !limited) {
                        WordCue.guidance(language, target, pronunciation, samples, measured)
                    } else null
                    Triple(measured, local, detail)
                }
                if (result == null) {
                    message = "Не удалось выделить голос. Повтори ближе к микрофону в тихом месте."
                } else {
                    clip = samples
                    trace = result
                    attempts++
                    truncated = limited
                    localCue = cue
                    wordCue = guidance
                    if (ratingWord && !result.clipping && !truncated && result.timingReliable)
                        attempt = if (helped) RecallGrade.HELPED else RecallGrade.GOOD

                }
            }
        }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            permissionPending = false
            if (ok) record()
            else message = "Нет доступа к микрофону. Можно сравнить на слух или разрешить запись в настройках Android."
        }
        val idle = step == null && !permissionPending
        val sample = clip
        val mine = trace
        val confirmed = !verifyReading || readingConfirmed
        val reference = model.takeIf { confirmed }
        val canGrade = ratingWord && idle && heardModel && confirmed && attempt != null
        val reveal = !ratingWord || helped || heardModel
        fun hear(selected: String?) {
            launchStep(Step.MODEL) {
                if (ratingWord || phrase) helped = true
                heardModel = false
                readingConfirmed = false
                modelSpeed = speaker.rate.coerceIn(0.7f, 1.3f)
                model = null
                diagnosis = emptyList()
                voice = selected
                heardModel = speaker.playModel(modelText, language, selected)
                message = speaker.message
                if (!heardModel && message.isBlank()) message = "Образец недоступен. Повтори попытку."
                if (heardModel && selected != null && message.isBlank()) {
                    model = withContext(Dispatchers.Default) {
                        val bytes = withContext(Dispatchers.IO) { Kokoro.cachedClip(app, selected, modelText) }
                        bytes?.let(SpeechAnalysis::reference)
                    }
                }
            }
        }
        val scroll = rememberScrollState()
        AlertDialog(onDismissRequest = onClose,
            title = { Text(if (delayedWord != null) "Слово в новой фразе" else if (pair != null) "Похожие звуки" else "Произношение") },
            text = {
                Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (focusWord != null) TextButton(enabled = idle, onClick = { focusWord = null }) {
                        Text("Вернуться к фразе")
                    } else if (example != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!phrase, { phrase = false }, label = { Text(pair?.a ?: "Слово") }, enabled = idle)
                        FilterChip(phrase, { if (ratingWord) helped = true; phrase = true }, label = { Text(pair?.b ?: "Фраза") }, enabled = idle)
                    }
                    Text(target, fontFamily = WordFont,
                        style = if (delayedWord != null || phrase && pair == null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall)
                    if (ratingWord && disambiguation != null) Text("Значение · $disambiguation")
                    if (delayedWord != null) {
                        Text(when {
                            attempt != null -> "Сравни «$delayedWord» с образцом в новой фразе."
                            helped -> "Повтори фразу вслух. Обрати внимание на «$delayedWord»."
                            else -> "Прочитай фразу вслух без подсказки. Обрати внимание на «$delayedWord»."
                        })
                    } else if (reveal) {
                        if (pronunciation.isNotBlank()) Text(pronunciation)
                        Text(pair?.focus ?: SpeechAnalysis.tip(language, target, pronunciation),
                            style = MaterialTheme.typography.bodyMedium)
                    } else if (attempt == null) Text("Сначала произнеси слово по памяти.")
                    else Text("Теперь послушай образец и сравни с первой попыткой.")
                    if (pair != null) OutlinedButton(enabled = idle, onClick = { listening = true }) {
                        Text("Проверить на слух")
                    }
                    if (step != Step.MIC) {
                        Button(enabled = idle, modifier = Modifier.fillMaxWidth(), onClick = {
                            if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) record()
                            else {
                                permissionPending = true
                                permission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }) { Text(if (sample == null) "Записать" else "Записать заново") }
                    }
                    Text("До 12 с. Запись остаётся на телефоне до закрытия или сворачивания.",
                        style = MaterialTheme.typography.bodySmall)
                    if (ratingWord && sample == null && attempt == null) {
                        TextButton(enabled = idle, onClick = {
                            attempt = if (helped) RecallGrade.HELPED else RecallGrade.GOOD
                        }) { Text(if (helped) "Повторил вслух без записи" else "Произнёс вслух без записи") }
                    }
                    if (!reveal && attempt == null && delayedWord == null) TextButton(enabled = idle, onClick = { helped = true }) {
                        Text("Показать подсказку")
                    }
                    OutlinedButton(enabled = idle, modifier = Modifier.fillMaxWidth(), onClick = { hear(voice) }) {
                        Text("Образец · " + (choice?.copy(voice = voice)?.bookLabel() ?: "Android"))
                    }
                    if (nextVoice != null && heardModel) TextButton(enabled = idle, onClick = { hear(nextVoice) }) {
                        Text("Другой голос · " + nextVoice.substringAfter('_').replaceFirstChar { it.uppercase() })
                    }
                    if (voice != null && !heardModel)
                        Text(if (kana != null) "Для нового образца Kokoro получит чтение слова каной."
                            else "Для нового образца Kokoro получит только выбранный текст.", style = MaterialTheme.typography.bodySmall)
                    if (verifyReading && heardModel && !readingConfirmed) {
                        Text("У слова несколько чтений. Проверь образец. Если голос выбрал другое чтение, пропусти слово.")
                        OutlinedButton(enabled = idle, onClick = { readingConfirmed = true }) {
                            Text("В образце нужное чтение")
                        }
                    }
                    if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                    if (sample != null && mine != null) {
                        OutlinedButton(enabled = idle, modifier = Modifier.fillMaxWidth(), onClick = {
                            launchStep(Step.PLAY) {
                                if (withTimeoutOrNull(17_000) { playKokoroAudio(SpeechAnalysis.replay(sample)) } != true)
                                    message = "Не удалось воспроизвести запись."
                            }
                        }) { Text("Слушать себя · попытка $attempts") }
                        if (heardModel && confirmed) OutlinedButton(enabled = idle, modifier = Modifier.fillMaxWidth(), onClick = {
                            launchStep(Step.PLAY) {
                                if (speaker.playModel(modelText, language, voice)) {
                                    message = speaker.message
                                    delay(400)
                                    if (withTimeoutOrNull(17_000) { playKokoroAudio(SpeechAnalysis.replay(sample)) } != true)
                                        message = "Не удалось воспроизвести запись."
                                } else message = speaker.message.ifBlank { "Образец недоступен." }
                            }
                        }) { Text("Слушать подряд · образец и я") }
                        if (truncated) Text("Достигнут предел записи. Повтори короче и нажми «Стоп» до конца отсчёта.")
                        val showModel = reference?.takeUnless { mine.clipping || truncated || !mine.timingReliable || !it.timingReliable }
                        val syllable = language.startsWith("zh") && target.length == 1 && target[0] in '一'..'鿿'
                        VoiceGraph(mine, showModel, modelSpeed, syllable)
                        val cue = localCue
                        val hint = wordCue?.takeIf { reveal && confirmed && !truncated }
                        if (hint != null) Text(hint.text)
                        if (hint?.observed == true) {
                            Text("Проверен один признак. Сверь всё слово на слух.",
                                style = MaterialTheme.typography.bodySmall)
                        } else if (!truncated && (cue == null || mine.clipping || !mine.timingReliable)) {
                            // An ambiguous reading or a broken track cannot be
                            // resolved by comparing the endpoints to a TTS voice.
                            for (line in SpeechAnalysis.feedback(mine, showModel, single = false, speed = modelSpeed)) Text(line)
                        }
                        if (showModel != null && language.startsWith("zh")) {
                            val guidance = remember(target, mine, showModel) {
                                ConnectedTones.feedback(target, mine, showModel)
                            }
                            for (line in guidance) Text(line)
                        }
                        val usablePair = pair?.takeIf { !truncated && !mine.clipping && mine.timingReliable }
                        if (usablePair != null && cue != null) {
                            for (line in cue.lines(usablePair, phrase)) Text(line)
                            if (cue.closer == null) {
                                for (line in PhoneContrast.toneGuide(usablePair, phrase, mine)) Text(line)
                            } else Text("Проверен один признак. Сверь всё слово на слух.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        val contrastVoice = voice
                        val offerComparison = usablePair != null && cue?.allowReference != false
                        if (offerComparison && contrastVoice != null) {
                            Text("Для сравнения Kokoro получит только слова «${pair.a}» и «${pair.b}». Запись остаётся на телефоне.",
                                style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(enabled = idle, onClick = {
                                launchStep(Step.ANALYZE) {
                                    diagnosis = emptyList()
                                    try {
                                        diagnosis = withContext(Dispatchers.Default) {
                                            val (a, b) = withContext(Dispatchers.IO) {
                                                val first = Kokoro.audio(app, contrastVoice, pair.a) { isActive }
                                                ensureActive()
                                                first to Kokoro.audio(app, contrastVoice, pair.b) { isActive }
                                            }
                                            PhoneContrast.feedback(pair, phrase, sample, a, b)
                                        }
                                    } catch (cancel: CancellationException) {
                                        throw cancel
                                    } catch (error: Exception) {
                                        message = "Не удалось сравнить пару. " + Kokoro.failure(error).reason
                                    }
                                }
                            }) { Text("Сравнить звуки пары") }
                            for (line in diagnosis) Text(line)
                            if (diagnosis.isNotEmpty()) Text(
                                "Сравнение зависит от голоса и микрофона. Возможны ошибки. Проверь на слух.",
                                style = MaterialTheme.typography.bodySmall)
                        } else if (offerComparison && contrastVoice == null) {
                            Text("Сравнение с двумя образцами доступно при выборе Kokoro.")
                        }
                        if (!truncated && !mine.clipping && canRecognize) {
                            OutlinedButton(enabled = idle, onClick = {
                                launchStep(Step.HEAR) {
                                    val words = LocalDictation.hear(app, sample, language)
                                    check = words?.let { LocalDictation.compare(target, it, language) }
                                    if (words == null) message = "Не удалось разобрать запись. Проверь офлайн-пакет языка."
                                }
                            }) { Text("Сверить слова на телефоне") }
                            Text("Локальная служба Android получит запись. Если она не поддерживает файл, может включиться микрофон.",
                                style = MaterialTheme.typography.bodySmall)
                        } else if (!canRecognize) Text("Сверка слов требует Android 13+ с локальным распознаванием.",
                            style = MaterialTheme.typography.bodySmall)
                        check?.let { result ->
                            Text("Распознано · " + result.heard)
                            Text(when {
                                result.exact -> "Текст совпал."
                                result.review.isNotEmpty() -> "Послушай ещё раз · " + result.review.take(8).joinToString(" · ")
                                else -> "Распознано больше слов, чем в образце."
                            })
                            if (phrase && pair == null && focusWord == null &&
                                !language.startsWith("zh") && !language.startsWith("ja")) {
                                for (unit in result.review.distinct().take(3)) {
                                    TextButton(enabled = idle, onClick = { focusWord = unit }) {
                                        Text("Отработать отдельно · $unit")
                                    }
                                }
                            }
                            Text("Распознавание может ошибаться. Совпадение текста не оценивает отдельные звуки.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(enabled = idle, onClick = { clearTake() }) { Text("Удалить запись") }
                    }
                    if (grade != null && focusWord == null && idle) {
                        when {
                            phrase -> Text("Фраза для тренировки. Для самооценки вернись к слову.")
                            delayedWord != null && canGrade && attempt == RecallGrade.HELPED -> Text("Повтор с подсказкой. Результат хранится отдельно.")
                            delayedWord != null && canGrade -> Text("Удалось произнести слово в этой фразе самостоятельно?")
                            delayedWord != null -> Unit
                            sample == null && attempt == null && heardModel -> Text("Повтори слово вслух. Это практика с подсказкой.")
                            canGrade && attempt == RecallGrade.HELPED -> Text("С подсказкой · повторим слово позже.")
                            canGrade -> Text("Сравни с первой попыткой. Удалось произнести самостоятельно?")
                        }
                        if (canGrade) TextButton(onClick = onClose) { Text("Завершить тренировку") }
                    }
                }
            },
            confirmButton = {
                when {
                    step == Step.MIC -> Button(onClick = { mic?.finish() }) { Text("Стоп · $elapsed / 12 с") }
                    step != null -> TextButton(onClick = { stop() }) { Text("${step?.label} Отмена") }
                    onNext != null -> Button(onClick = onNext, enabled = idle) { Text("Следующая пара") }
                    canGrade -> Button(onClick = { attempt?.let { grade?.invoke(it) } }) {
                        Text(if (attempt == RecallGrade.HELPED) "С подсказкой" else "Удалось")
                    }
                    else -> TextButton(onClick = onClose) { Text("Закрыть") }
                }
            },
            dismissButton = {
                if (onNext != null && idle) TextButton(onClick = onClose) { Text("Назад") }
                else if (canGrade) TextButton(onClick = { grade?.invoke(RecallGrade.AGAIN) }) { Text("Повторить позже") }
                else if (onSkip != null && idle) TextButton(onClick = onSkip) { Text("Пропустить") }
            })
    }
}

@Composable
private fun VoiceGraph(mine: VoiceTrace, model: VoiceTrace?, speed: Float, syllable: Boolean) {
    val display = remember(mine, syllable) {
        if (syllable) mine.copy(pitch = LocalContrast.correctedPitch(mine.pitch)) else mine
    }
    val described = remember(mine, syllable) {
        if (syllable) MandarinTone.observe(mine)?.description else mine.movement
    }
    val own = MaterialTheme.colorScheme.primary
    val other = MaterialTheme.colorScheme.tertiary
    val baseline = MaterialTheme.colorScheme.outlineVariant
    fun time(trace: VoiceTrace, rate: Float = 1f) = String.format(Locale.ROOT, "%.2f с", trace.millis / (1000.0 * rate))
    Text("Высота голоса и ритм", style = MaterialTheme.typography.titleSmall)
    Text(if (mine.timingReliable) "Ты · ${time(mine)} · длинных пауз ${mine.pauses}"
        else "Шум мешает измерить длительность и паузы", color = own)
    if (model != null) Text("Образец · ${time(model, speed)} · $speed×", color = other)
    Canvas(Modifier.fillMaxWidth().height(100.dp).semantics {
        contentDescription = "Движение голоса · " + (described ?: "нет устойчивого контура") +
            (model?.movement?.let { ". Образец · $it" } ?: "")
    }) {
        val mid = size.height * 0.42f
        drawLine(baseline, Offset(0f, mid), Offset(size.width, mid))
        fun draw(t: VoiceTrace, color: androidx.compose.ui.graphics.Color, dashed: Boolean) {
            val dx = size.width / (t.pitch.size - 1).coerceAtLeast(1)
            fun y(value: Float) = mid * (1f - value.coerceIn(-10f, 10f) / 10f)
            for (i in 1 until t.pitch.size) {
                if (!dashed) drawLine(color.copy(alpha = .45f), Offset(i * dx, size.height),
                    Offset(i * dx, size.height * (1f - .14f * t.energy[i])), dx)
                val a = t.pitch[i - 1] ?: continue
                val b = t.pitch[i] ?: continue
                if (!dashed || i % 6 < 4)
                    drawLine(color, Offset((i - 1) * dx, y(a)), Offset(i * dx, y(b)), 2.dp.toPx())
            }
        }
        if (model != null) draw(model, other, true)
        draw(display, own, false)
    }
    Text("Линия — высота относительно своего голоса, столбики — громкость. " +
        (if (!mine.timingReliable) "" else if (model == null) "Для сравнения на графике нужен образец Kokoro до 12 с."
         else "Пунктир — Kokoro. Длительности приведены к одной ширине.") +
        (if (mine.timingReliable) " Паузы считаются от 0,3 с." else "") + " Это ориентир для сравнения на слух.",
        style = MaterialTheme.typography.bodySmall)
}

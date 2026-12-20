package com.hanreader.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hanreader.app.writing.RecallData
import com.hanreader.app.writing.LocalWritingScript
import com.hanreader.app.writing.WritingRecallInput
import com.hanreader.app.writing.WritingScript
import com.hanreader.app.writing.japaneseWritingPrompt
import com.hanreader.app.writing.WritingTraceInput
import com.hanreader.app.writing.rememberRecallData
import com.hanreader.app.reader.ZhEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Full-screen review session in one mode. Recognition and writing keep
 * independent schedules and share the daily quota for new words.
 */
@Composable
fun ReviewSession(
    mode: ReviewMode,
    cards: List<WordCard>,
    examples: List<CardExample>,
    language: String,
    speaker: Speaker,
    vm: LexiconViewModel,
    settings: LearningSettings,
    now: Long,
    onRated: () -> Unit,
    onExit: () -> Unit
) {
    val writingMode = mode == ReviewMode.WRITING
    val app = LocalContext.current.applicationContext
    LaunchedEffect(language, settings.mixedPractice, writingMode) {
        if (language.startsWith("en") && settings.mixedPractice && !writingMode)
            com.hanreader.app.en.EnEngine.warmUp(app)
    }
    // Stop speech when leaving the session as well as when changing cards.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { speaker.stop() }
    DisposableEffect(speaker) {
        onDispose { speaker.stop() }
    }
    val plan = ReviewQueue.build(cards, mode, now, dailyLimit = settings.dailyNewWords)
    var deferred by remember(mode, language) { mutableStateOf(emptySet<Long>()) }
    var senseCheck by remember(mode, language) { mutableStateOf<SenseItem?>(null) }
    var done by rememberSaveable(mode, language) { mutableIntStateOf(0) }
    var retries by remember(mode, language) { mutableStateOf(emptyMap<Long, Int>()) }
    var study by remember(mode, language) { mutableStateOf<StudyAgain?>(null) }
    var practiced by rememberSaveable(mode, language) { mutableStateOf(longArrayOf()) }
    var skillDone by rememberSaveable(mode, language) { mutableIntStateOf(0) }
    var pendingWord by rememberSaveable(mode, language) { mutableStateOf<String?>(null) }
    var extra by remember(mode, language) { mutableStateOf<SkillTask?>(null) }
    // Hold the next reading prompt (and its auto-speech) until the extra task is dismissed.
    val mixing = pendingWord != null
    LaunchedEffect(pendingWord, mode, language, settings.mixedPractice) {
        val previous = pendingWord ?: return@LaunchedEffect
        if (!settings.mixedPractice || writingMode) {
            pendingWord = null
            extra = null
            return@LaunchedEffect
        }
        val blockedIds = retries.keys + deferred + practiced.toList()
        val audioReady = speaker.readyFor(language)
        val turn = done / SkillPractice.EVERY - 1
        extra = withContext(Dispatchers.Default) {
            val excluded = cards.filter { it.id in blockedIds }.mapTo(mutableSetOf(previous)) { it.word }
            SkillPractice.choose(cards, examples, excluded, System.currentTimeMillis(), audioReady, turn)
        }
        if (extra == null) pendingWord = null
    }
    val due = CardLearning.queue(plan.due, cards, retries, done).filterNot { it.id in deferred }
    var skippedCard by remember(mode, language) { mutableStateOf<WordCard?>(null) }
    val skipped = skippedCard
    val current = skipped ?: due.firstOrNull()
    // Keep the answer on screen while Room removes the graded card from the queue.
    val skipSaving = skipped != null && cards.any { it.id == skipped.id && it.writingLapses == skipped.writingLapses }
    // Adding a reading example after revealing the answer must not replace the current question.
    val activeExample = current?.let { remember(it.id, language, mode) { ExampleSelection.choose(it, mode, examples) } }
    var hints by rememberSaveable(mode, language, current?.id) { mutableIntStateOf(0) }

    // Answer state resets for each next card.
    var revealed by remember(current?.id) { mutableStateOf(false) }
    var typed by remember(current?.id) { mutableStateOf("") }
    var checked by remember(current?.id) { mutableStateOf(false) }
    var handwritten by remember(current?.id) { mutableStateOf<Boolean?>(null) }
    var submitted by remember(language, current?.id) { mutableStateOf(false) }
    val writingAnswerShown = checked || skipped != null
    val writingScript = WritingScript.forLanguage(language)
    val recall = rememberRecallData(current?.word.orEmpty(), writingMode && current != null && writingScript != null,
        writingScript ?: WritingScript.CHINESE)
    val showRecallInput = !writingAnswerShown && (recall is RecallData.Ready || recall == RecallData.Loading)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // Do not speak a hidden sentence until the context hint or the answer is open.
    val reviewing = !mixing && !writingMode && current != null && study == null && senseCheck == null
    val lesson = if (reviewing) rememberWordLesson(checkNotNull(current)) else null
    val recovering = reviewing && remember(current?.id) {
        CardLearning.recent(checkNotNull(current)).firstOrNull()?.correct == false
    }
    val practice = if (reviewing) remember(current?.id, lesson?.value) {
        lesson?.value?.practiceExample(checkNotNull(current)) ?: if (recovering) {
            shortContext(checkNotNull(current), activeExample?.example.orEmpty())?.let { Usage(it, "") }
        } else null
    } else null
    val showContext = writingMode || hints >= (if (recovering) 1 else 2) || revealed
    val auto = settings.autoSpeech
    if (!mixing) {
        LaunchedEffect(speaker, current?.id, language, writingAnswerShown, auto, settings.speechRate,
            senseCheck != null, study != null) {
            speaker.stop()
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            if (current != null && (reviewing || writingMode && writingAnswerShown)) {
                speaker.rate = settings.speechRate
                if (writingMode) {
                    speaker.speakAutomatically(current.word, activeExample?.example ?: current.example, language, auto)
                } else if (auto == AutoSpeechMode.WORD || auto == AutoSpeechMode.BOTH) {
                    speaker.speakAutomatically(current.word, "", language, AutoSpeechMode.WORD)
                }
            }
        }
        // Revealing a hint or answer must not cancel a still-loading word.
        if (reviewing && showContext && (auto == AutoSpeechMode.BOTH || auto == AutoSpeechMode.EXAMPLE)) {
            LaunchedEffect(speaker, current.id, language, auto, settings.speechRate) {
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
                val sentence = practice?.text ?: activeExample?.example ?: current.example
                speaker.speakRevealedExample(current.word, sentence, language)
            }
        }
    }

    fun grade(card: WordCard, remembered: Boolean) {
        if (submitted) return
        submitted = true
        vm.rate(card, remembered, mode)
        done += 1
        onRated()
    }

    fun alreadyKnown(card: WordCard) {
        if (submitted) return
        submitted = true
        vm.markAlreadyKnown(card, mode)
        done += 1
        onRated()
    }

    study?.let { snapshot ->
        StudyAgainScreen(snapshot, speaker) { study = null }
        return
    }
    senseCheck?.let { item ->
        SenseReview(listOf(item)) { senseCheck = null }
        return
    }
    if (mixing) {
        val task = extra
        fun advance() {
            if (task != null) practiced += task.card.id
            pendingWord = null
            extra = null
        }
        androidx.activity.compose.BackHandler { advance() }
        if (task == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator()
            }
        } else {
            SkillExercise(task, speaker, onSkip = ::advance) { grade, used ->
                vm.gradeSkill(task, grade, used)
                skillDone++
                advance()
            }
        }
        return
    }
    val waiting = retries.count { (id, turn) -> turn > done && cards.any { it.id == id } }
    val total = done + due.size + (if (current == null) 0 else waiting) - if (skipSaving && due.any { it.id == skipped?.id }) 1 else 0
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 20.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onExit) {
                Icon(LexiconIcons.Close, contentDescription = "Завершить повторение")
            }
            ProgressBar(
                fraction = if (total == 0) 1f else done.toFloat() / total,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.width(12.dp))
            Text(
                if (current != null && skipped == null) "${done + 1} / $total" else "$done / $total",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        CardVoiceStatus(speaker, Modifier.padding(horizontal = 24.dp, vertical = 4.dp))

        if (current == null) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        LexiconIcons.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(36.dp)
                    )
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    if (done > 0) "Готово!" else "Пока нечего повторять",
                    style = MaterialTheme.typography.headlineMedium,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        deferred.isNotEmpty() -> "Повторено · $done. Пропущено без оценки · ${deferred.size}."
                        done > 0 -> "Повторено: $done " + RussianText.plural(done, "слово", "слова", "слов") + "."
                        plan.unseenTotal > 0 && plan.remainingNew == 0 ->
                            "Лимит новых слов на сегодня исчерпан. Плановые повторения остаются доступны."
                        else -> "В этом режиме сейчас нет карточек."
                    },
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (skillDone > 0) Text("Дополнительные задания · $skillDone")
                Spacer(Modifier.height(28.dp))
                BigButton("На главную", onClick = onExit)
            }
        } else {
            val exampleText = activeExample?.example ?: current.example
            val exampleTranslation = activeExample?.exampleTranslation ?: current.exampleTranslation
            val isNew = current.introducedAt == 0L
            val writingPrompt = when {
                !writingMode -> current.translation
                writingScript == WritingScript.CHINESE -> rememberChineseWritingPrompt(current, exampleText)
                writingScript == WritingScript.JAPANESE -> japaneseWritingPrompt(current)
                else -> current.translation
            }
            if (showRecallInput) HandwritingQuestion(current, language, writingPrompt, exampleText, isNew)
            Column(
                Modifier.weight(1f).verticalScroll(key(current.id) { rememberScrollState() })
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (!showRecallInput) Row(
                    Modifier.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Overline(when {
                        writingMode -> "Письмо"
                        current.id in retries -> "Закрепление"
                        else -> "Узнавание"
                    })
                    if (isNew) {
                        Pill(
                            "Новое слово",
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            content = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
                if (writingMode) {
                    if (showRecallInput) {
                        if (recall is RecallData.Ready) CompositionLocalProvider(LocalWritingScript provides
                            (writingScript ?: WritingScript.CHINESE)) {
                            WritingRecallInput(recall.characters) { remembered ->
                                if (!checked && !submitted) {
                                    handwritten = remembered
                                    checked = true
                                }
                            }
                        } else Text("Загружаю порядок черт…", style = MaterialTheme.typography.bodyMedium)
                    } else if (skipped == null && handwritten == null) {
                        WritingCard(
                            card = current,
                            language = language,
                            prompt = writingPrompt,
                            exampleText = exampleText,
                            exampleTranslation = exampleTranslation
                        )
                        if (recall == RecallData.Unavailable) {
                            Text("Для этого слова доступен ввод с клавиатуры.", style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(
                            value = typed,
                            onValueChange = { typed = it },
                            enabled = !checked && !submitted,
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("Твой ответ") },
                            isError = checked && !WritingExercise.matches(typed, current.word),
                            shape = RoundedCornerShape(18.dp),
                            textStyle = MaterialTheme.typography.headlineSmall,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                                disabledContainerColor = MaterialTheme.colorScheme.surface,
                                disabledTextColor = MaterialTheme.colorScheme.onSurface,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Text,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (typed.isNotBlank() && !checked && !submitted) checked = true
                                }
                            )
                        )
                    }
                    if (writingAnswerShown) {
                        WritingResult(
                            card = current,
                            typed = typed,
                            exampleText = exampleText,
                            skipped = skipped != null,
                            handwritten = handwritten,
                            onSpeakWord = { speaker.speak(current.word, language) },
                            onSpeakExample = { speaker.speak(exampleText, language) }
                        )
                        // «Не знаю»: trace the word to learn it; the card is already graded.
                        if (skipped != null && recall is RecallData.Ready) CompositionLocalProvider(LocalWritingScript provides
                            (writingScript ?: WritingScript.CHINESE)) { WritingTraceInput(recall.characters) }
                    }
                } else {
                    RecognitionCard(
                        card = current,
                        language = language,
                        exampleText = exampleText,
                        exampleTranslation = exampleTranslation,
                        revealed = revealed,
                        hints = hints,
                        showContext = showContext,
                        practice = practice,
                        lesson = lesson?.value,
                        onSpeakWord = { speaker.speak(current.word, language) },
                        onSpeakExample = { speaker.speak(practice?.text ?: exampleText, language) }
                    )
                    if (revealed) PracticeVoiceButton(current.word, current.reading,
                        practice?.text ?: exampleText, language, speaker)
                    if (revealed && lesson != null) LessonDetails(current, lesson, speaker)
                    if (revealed && activeExample != null && exampleText.isNotBlank() && exampleText != current.word) {
                        TextButton(onClick = {
                            retries = retries - current.id
                            senseCheck = SenseItem(current, activeExample)
                            deferred = deferred + current.id
                        }) { Text("Пропустить и проверить перевод") }
                    }
                }
                if ((writingMode && checked || !writingMode && revealed) && !submitted) {
                    ReadingExamplesPanel(current, examples, vm)
                }
            }

            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (writingMode) {
                    if (skipped != null) {
                        BigButton("Дальше", enabled = !skipSaving, onClick = {
                            typed = ""
                            submitted = false
                            skippedCard = null
                        })
                    } else if (!checked) {
                        if (!showRecallInput) BigButton(
                            "Проверить",
                            enabled = typed.isNotBlank() && !submitted,
                            onClick = { checked = true }
                        )
                        TextButton(
                            enabled = !submitted,
                            onClick = {
                                if (!checked && !submitted) {
                                    skippedCard = current
                                    grade(current, false)
                                    focus.clearFocus()
                                    keyboard?.hide()
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) { Text(if (showRecallInput) "Не знаю — обвести по образцу" else "Не знаю") }
                    } else if (handwritten ?: WritingExercise.matches(typed, current.word)) {
                        BigButton("Дальше", enabled = !submitted, onClick = { grade(current, true) })
                    } else {
                        BigButton(
                            "Дальше · повтор через 10 мин",
                            enabled = !submitted,
                            onClick = { grade(current, false) }
                        )
                        if (handwritten == null) TextButton(
                            enabled = !submitted,
                            onClick = { grade(current, true) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("Мой вариант тоже верный — засчитать") }
                    }
                } else if (!revealed) {
                    TextButton(enabled = hints < CardLearning.MAX_HINTS && !submitted,
                        onClick = { hints++ }) { Text("Подсказка $hints/4") }
                    BigButton("Показать перевод", enabled = !submitted, onClick = { revealed = true })
                } else {
                    RecallButtons(current, hints, now, due.size - 1, enabled = !submitted) { result ->
                        if (!submitted) {
                            submitted = true
                            val source = checkNotNull(activeExample)
                            vm.rateRecall(current, result, source.id)
                            done++
                            retries = (retries - current.id).let { queue ->
                                result.retryGap?.let { queue + (current.id to done + it) } ?: queue
                            }
                            if (result.grade == RecallGrade.AGAIN) study = StudyAgain(current, source, result)
                            else if (settings.mixedPractice && done % SkillPractice.EVERY == 0 &&
                                done / SkillPractice.EVERY <= SkillPractice.MAX_PER_SESSION) {
                                speaker.stop()
                                pendingWord = current.word
                            }
                            onRated()
                        }
                    }
                }
                if (isNew && !writingAnswerShown && (writingMode || hints == 0 && !revealed)) {
                    TextButton(
                        enabled = !submitted,
                        onClick = { alreadyKnown(current) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            "Уже знаю — проверить через 30 дней",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecognitionCard(
    card: WordCard,
    language: String,
    exampleText: String,
    exampleTranslation: String,
    revealed: Boolean,
    hints: Int,
    showContext: Boolean,
    practice: Usage?,
    lesson: WordLesson?,
    onSpeakWord: () -> Unit,
    onSpeakExample: () -> Unit
) {
    val size = wordFontSize(card.word)
    Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                card.word,
                fontFamily = WordFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = size,
                lineHeight = size * 1.2f,
                textAlign = TextAlign.Center
            )
            val sentence = practice?.text ?: exampleText
            val hasContext = hasVoiceExample(card.word, sentence)
            val contextVisible = hasContext && showContext
            val readingVisible = card.reading.isNotBlank() && (revealed || hints >= 2 || hints == 1 && !contextVisible)
            if (readingVisible) {
                Text(card.reading, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SpeakButton("Слово", onSpeakWord)
                if (contextVisible) SpeakButton("Фраза", onSpeakExample)
            }
            if (contextVisible) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (practice != null) Overline(when {
                    practice.translation.isBlank() -> "Фрагмент из текста"
                    lesson?.generated == true -> "Пример DeepSeek"
                    else -> "Учебный пример"
                })
                Text(highlighted(sentence, WritingExercise.occurrences(sentence, card.word, language),
                    SpanStyle(background = MaterialTheme.colorScheme.secondaryContainer, color = MaterialTheme.colorScheme.onSecondaryContainer)),
                    style = MaterialTheme.typography.titleLarge, fontFamily = WordFont, textAlign = TextAlign.Center)
            }
            if (!revealed && hints > 0) {
                if (hints >= 3 && lesson != null) {
                    Text(lesson.combinations.first().text, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
                }
                val available = (if (readingVisible) 1 else 0) + (if (contextVisible) 1 else 0)
                if (hints > available) {
                    Text(partialGloss(card.translation, hints), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
                if (hints == 4 && lesson != null) Text(lesson.explanation)
            }
            if (revealed) {
                Spacer(Modifier.height(10.dp))
                com.hanreader.app.images.CardPicture(card.id, height = 160.dp)
                Text(card.translation, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                if (practice != null) {
                    if (practice.translation.isNotBlank()) Text(practice.translation, textAlign = TextAlign.Center)
                    if (exampleText.isNotBlank() && exampleText != card.word && exampleText != practice.text) {
                        Overline("Исходный пример")
                        Text(exampleText, fontFamily = WordFont)
                    }
                }
                if (language.startsWith("zh")) {
                    val context = LocalContext.current
                    val sense by produceState<String?>(null, card.id, exampleText) {
                        try {
                            val engine = ZhEngine.warmUp(context).await()
                            value = withContext(Dispatchers.Default) { engine.contextSense(card.word, exampleText) }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { value = null }
                    }
                    if (sense != null && sense != card.translation) Text("Возможное значение здесь · $sense",
                        color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
                }
                Text(
                    exampleTranslation,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            } else {
                Text(
                    if (hints == 0) "Вспомни перевод, затем открой ответ" else "Ответ с подсказкой · $hints/4",
                    modifier = Modifier.padding(top = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun rememberChineseWritingPrompt(card: WordCard, example: String): String {
    val context = LocalContext.current
    return key(card.id, card.word, card.translation, example) {
        val prompt by produceState(card.translation) {
            if (example.isNotBlank()) try {
                val engine = ZhEngine.warmUp(context).await()
                value = withContext(Dispatchers.Default) { chineseWritingPrompt(card, example, engine) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Keep the saved translation if the dictionary is unavailable. */ }
        }
        prompt
    }
}

/** Use a local contextual sense only when the card still carries its dictionary translation. */
internal fun chineseWritingPrompt(card: WordCard, example: String, engine: ZhEngine): String {
    if (card.translation != engine.cardTranslation(card.word, card.reading) &&
        card.translation != engine.glossShort(card.word, card.reading)) return card.translation
    return engine.contextSense(card.word, example) ?: card.translation
}

@Composable
private fun HandwritingQuestion(card: WordCard, language: String, prompt: String, exampleText: String, isNew: Boolean) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Overline(if (isNew) "Письмо · новое слово" else "Письмо")
        Text(prompt, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        WritingExercise.cloze(exampleText, card.word, language)?.let { cloze ->
            Text(cloze, fontFamily = WordFont, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun WritingCard(
    card: WordCard,
    language: String,
    prompt: String,
    exampleText: String,
    exampleTranslation: String
) {
    // Do not show any unmasked target-language text before checking.
    val cloze = WritingExercise.cloze(exampleText, card.word, language)
    Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "Напиши слово",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            com.hanreader.app.images.CardPicture(card.id, height = 140.dp)
            Text(prompt, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(
                exampleTranslation,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (cloze != null) {
                Text(
                    cloze,
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = WordFont,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center
                )
            }
            Text(
                "Введи слово в той форме, в которой оно сохранено.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun WritingResult(
    card: WordCard,
    typed: String,
    exampleText: String,
    skipped: Boolean,
    handwritten: Boolean?,
    onSpeakWord: () -> Unit,
    onSpeakExample: () -> Unit
) {
    val correct = !skipped && (handwritten ?: WritingExercise.matches(typed, card.word))
    val wrong = if (correct || skipped || handwritten != null) emptySet() else WritingExercise.mismatches(typed, card.word)
    val answer = card.word.trim()
    val colors = MaterialTheme.colorScheme
    val (container, content) = when {
        skipped -> colors.secondaryContainer to colors.onSecondaryContainer
        correct -> colors.primaryContainer to colors.onPrimaryContainer
        else -> colors.errorContainer to colors.onErrorContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = container,
        contentColor = content
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!skipped && handwritten != false) {
                    Icon(
                        if (correct) LexiconIcons.Check else LexiconIcons.Wrong,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when {
                        skipped -> "Правильный ответ"
                        correct -> "Верно!"
                        handwritten == false -> "Написано с подсказкой"
                        wrong.size == 1 -> "Почти: ошибка в одном знаке"
                        else -> "Пока неверно"
                    },
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Text(
                if (wrong.isEmpty()) AnnotatedString(answer) else highlighted(
                    answer,
                    wrong.map { it..it },
                    SpanStyle(color = MaterialTheme.colorScheme.error, textDecoration = TextDecoration.Underline)
                ),
                fontFamily = WordFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 34.sp,
                lineHeight = 42.sp
            )
            if (card.reading.isNotEmpty()) Text(card.reading, style = MaterialTheme.typography.bodyLarge)
            Text(exampleText, fontFamily = WordFont, style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SpeakButton("Слово", onSpeakWord)
                if (hasVoiceExample(card.word, exampleText)) SpeakButton("Фраза", onSpeakExample)
            }
            if (skipped) Text("Повтор через 10 минут", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RecallButtons(card: WordCard, hints: Int, now: Long, others: Int, enabled: Boolean,
    onGrade: (ReviewOutcome) -> Unit) {
    val outcomes = remember(card, hints, now, others) {
        RecallGrade.entries.associateWith { grade ->
            val planned = CardLearning.plan(card, grade, hints, now)
            if ((planned.retryGap ?: 0) > others) planned.copy(retryGap = null) else planned
        }
    }
    GradeChoices(hints, enabled, label = { outcomes.getValue(it).label }) { onGrade(outcomes.getValue(it)) }
}

@Composable
internal fun GradeChoices(hints: Int, enabled: Boolean, label: (RecallGrade) -> String, onGrade: (RecallGrade) -> Unit) {
    val grades = if (hints > 0) RecallGrade.entries.take(2) else RecallGrade.entries
    for (pair in grades.chunked(2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (grade in pair) {
                val colors = MaterialTheme.colorScheme
                val (background, foreground) = when (grade) {
                    RecallGrade.AGAIN -> colors.errorContainer to colors.onErrorContainer
                    RecallGrade.HELPED -> colors.surfaceVariant to colors.onSurfaceVariant
                    RecallGrade.GOOD -> colors.primary to colors.onPrimary
                    RecallGrade.EASY -> colors.secondaryContainer to colors.onSecondaryContainer
                }
                GradeButton(grade.label, label(grade), background, foreground, enabled, Modifier.weight(1f)) {
                    onGrade(grade)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun GradeButton(
    title: String,
    hint: String,
    container: Color,
    content: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 60.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(hint, style = MaterialTheme.typography.labelMedium)
        }
    }
}

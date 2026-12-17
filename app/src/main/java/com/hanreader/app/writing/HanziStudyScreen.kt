package com.hanreader.app.writing

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.CardExample
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import com.hanreader.app.WordFont
import com.hanreader.app.WordSource
import com.hanreader.app.WritingExercise
import com.hanreader.app.ai.AI_LIMIT_MESSAGE
import com.hanreader.app.ai.AiFailure
import com.hanreader.app.ai.AiSettingsDialog
import com.hanreader.app.ai.ContextAi
import com.hanreader.app.ai.HanziAi
import com.hanreader.app.ai.HanziAiExplanation
import com.hanreader.app.ai.HanziAiPart
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.ZhEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

internal data class StudyResources(val graph: HanziComponents, val lexicon: SignLexicon, val profiles: Map<String, HanziProfile>,
    val radicals: HanziRadicals = HanziRadicals.EMPTY, val parts: Map<String, HanziPartProgress> = emptyMap(),
    val sources: List<WordSource> = emptyList())

internal data class HanziWordReview(
    val due: List<WordCard>,
    val speaker: Speaker,
    val autoSpeech: AutoSpeechMode,
    val onGrade: (WordCard, Boolean) -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HanziStudyScreen(
    initialSign: String? = null,
    cards: List<WordCard> = emptyList(),
    wordReview: HanziWordReview? = null,
    script: WritingScript = WritingScript.CHINESE,
    examples: List<CardExample> = emptyList(),
    bookIds: Set<Long> = emptySet(),
    onOpenPassage: (WordSource, String) -> Unit = { _, _ -> },
    onLexicalMiss: (WordCard) -> Unit = {},
    onClose: () -> Unit,
) {
    CompositionLocalProvider(LocalWritingScript provides script) {
        HanziStudyContent(initialSign, cards, wordReview, script, examples, bookIds, onOpenPassage, onLexicalMiss, onClose)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HanziStudyContent(
    initialSign: String?,
    cards: List<WordCard>,
    wordReview: HanziWordReview?,
    script: WritingScript,
    examples: List<CardExample>,
    bookIds: Set<Long>,
    onOpenPassage: (WordSource, String) -> Unit,
    onLexicalMiss: (WordCard) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val store = remember(context, script) { HanziProgressStore(context.applicationContext, script) }
    var loadError by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val resources by produceState<StudyResources?>(null, context, reload, script) {
        loadError = false
        try {
            val lexicon = if (script == WritingScript.JAPANESE) JaSignLexicon(KanjiTable.load(context))
                else ZhSignLexicon(ZhEngine.warmUp(context).await())
            value = StudyResources(HanziComponents.load(context, script), lexicon,
                withContext(Dispatchers.IO) { store.all() }, HanziRadicals.load(context, script), withContext(Dispatchers.IO) { store.parts() },
                LexiconDatabase.get(context).cardDao().sourcesByLanguage(script.languageTag))
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadError = true }
    }
    val loaded = resources
    if (loaded == null) {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            if (loadError) {
                Text("Не удалось открыть базу письма")
                TextButton(onClick = { reload++ }) { Text("Повторить") }
            } else CircularProgressIndicator()
            TextButton(onClick = onClose) { Text("Закрыть") }
        }
        return
    }
    val profiles = remember(loaded) { mutableStateMapOf<String, HanziProfile>().apply { putAll(loaded.profiles) } }
    val parts = remember(loaded) { mutableStateMapOf<String, HanziPartProgress>().apply { putAll(loaded.parts) } }
    val familiar = remember(cards) { cards.flatMap { it.word.studySigns() }.toSet() }
    val snapshot = profiles.toMap()
    val sentenceExamples = remember(examples, loaded.sources) { HanziSentenceExamples(examples, loaded.sources) }
    val candidates = remember(cards, snapshot, initialSign) { (listOfNotNull(initialSign) + savedSignOrder(cards, snapshot)).distinct() }
    var sign by remember(initialSign) { mutableStateOf(initialSign ?: candidates.firstOrNull().orEmpty()) }
    var findSign by remember { mutableStateOf("") }
    var queue by remember { mutableStateOf<List<HanziDrill>>(emptyList()) }
    var running by remember { mutableStateOf(false) }
    var scheduledSession by remember { mutableStateOf(false) }
    var showRadicals by remember { mutableStateOf(false) }
    var showKana by remember { mutableStateOf(false) }
    val addedCorrections = remember { mutableSetOf<HanziDrill>() }
    val independent = remember { mutableSetOf<String>() }
    var methodTotals by remember(loaded) { mutableStateOf(loaded.profiles.values.methodTotals()) }
    var earlierHelp by remember { mutableStateOf(emptySet<String>()) }
    var session by remember { mutableStateOf(HanziSession()) }
    var strict by rememberSaveable { mutableStateOf(false) }
    var completed by remember { mutableIntStateOf(0) }
    var sequence by remember { mutableIntStateOf(0) }
    var sessionLength by rememberSaveable { mutableStateOf(HanziSessionLength.Regular) }
    var practiceMode by rememberSaveable { mutableStateOf(HanziPracticeMode.Adaptive) }
    var activeMode by remember { mutableStateOf<HanziPracticeMode?>(null) }
    var showPracticeStats by rememberSaveable { mutableStateOf(false) }
    var sessionStart by remember { mutableLongStateOf(0L) }
    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    val sessionLimit = sessionLength.minutes?.times(60L)
    val drills = remember(loaded, familiar) { HanziDrills(loaded.graph, familiar, loaded.radicals, script, loaded.lexicon::clue) }
    fun save(key: String, profile: HanziProfile) {
        profiles[key] = profile
        store.save(key, profile)
    }
    fun savePart(part: String, value: HanziPartProgress) {
        if (parts[part] == value) return
        parts[part] = value
        store.savePart(part, value)
    }
    fun recordPart(part: String, passed: Boolean, sign: String?, now: Long, assisted: Boolean = false) =
        savePart(part, (parts[part] ?: HanziPartProgress()).record(passed, sign, now, assisted))
    fun prepare(tasks: List<HanziDrill>, mode: HanziPracticeMode?): List<HanziDrill> {
        if (mode == HanziPracticeMode.Plain) return tasks
        val available = tasks.filter(session::available)
        val first = available.firstOrNull() ?: return available
        if (first.type != HanziDrillType.MissingPart || first.parentSign != null) return available
        val component = first.region?.ids ?: loaded.graph[first.subject]?.parts?.getOrNull(first.part ?: -1)?.ids ?: return available
        if (!session.firstStudy(first.subject, component)) return available
        val nested = drills.nestedStudy(first.subject, component, parts) { part ->
            val progress = parts[part]
            (progress == null || progress.misses.isEmpty()) && (profiles[part]?.stage == LearningStage.Mastered ||
                (progress?.progress?.successes ?: 0) >= 2)
        }
        return nested.filter(session::available) + available
    }
    fun start(tasks: List<HanziDrill>, mode: HanziPracticeMode? = null) {
        val daily = mode != null
        if (tasks.isEmpty() && !daily) return
        focus.clearFocus()
        session = HanziSession()
        methodTotals = profiles.values.methodTotals()
        earlierHelp = profiles.filterValues(HanziProfile::needsEarlierHelp).keys.toSet()
        queue = prepare(tasks.distinct(), mode)
        completed = 0
        sequence++
        running = true
        scheduledSession = daily
        activeMode = mode
        sessionStart = SystemClock.elapsedRealtime()
        elapsedSeconds = 0L
        addedCorrections.clear()
        independent.clear()
    }
    LaunchedEffect(sessionStart, scheduledSession, sessionLimit, running, queue.isNotEmpty()) {
        if (!running || !scheduledSession || sessionLimit == null) return@LaunchedEffect
        while (elapsedSeconds < sessionLimit && queue.isNotEmpty()) {
            delay(1000)
            elapsedSeconds = (SystemClock.elapsedRealtime() - sessionStart) / 1000
        }
    }
    fun back() { if (running && wordReview == null) { running = false; queue = emptyList() } else onClose() }
    BackHandler { back() }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (running || wordReview != null) "Письмо" else if (script == WritingScript.JAPANESE) "Кандзи и кана" else "Иероглифы", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge)
                if (running && scheduledSession && queue.isNotEmpty() && completed > 0) {
                    TextButton(onClick = { queue = emptyList(); sequence++ }) { Text("Завершить") }
                } else TextButton(onClick = ::back) { Text(if (running && wordReview == null) "К знакам" else "Закрыть") }
            }
            if (running) {
                val task = queue.firstOrNull()
                // Only check admission once. A miss must leave this turn open for feedback and correction.
                val ready = remember(sequence) {
                    task == null || task.recheck || independent.containsAll(task.prerequisites)
                }
                if (task == null) {
                    Text(if (completed == 0) "Сегодня нет заданий на письмо" else "Выполнено заданий: $completed",
                        style = MaterialTheme.typography.titleMedium)
                    if (scheduledSession && completed > 0) {
                        val seconds = remember(sequence) { (SystemClock.elapsedRealtime() - sessionStart) / 1000 }
                        Text("Время занятия · %d:%02d".format(seconds / 60, seconds % 60))
                        Text("Знаки по последней попытке", style = MaterialTheme.typography.titleMedium)
                        for (state in SessionRecall.entries) Text("${state.label} · ${session.count(state)}")
                        TextButton(onClick = { showPracticeStats = true }) { Text("Запоминание знаков и компонентов") }
                    }
                    Button(onClick = ::back) { Text(if (wordReview == null) "К знакам" else "Готово") }
                } else if (!ready) {
                    // Leave the word due until each new sign can be recalled independently.
                    LaunchedEffect(sequence) {
                        queue = prepare(queue.drop(1), activeMode)
                        sequence++
                    }
                } else key(sequence) {
                    val turn = sequence
                    val turnStarted = remember { SystemClock.elapsedRealtime() }
                    fun effort() = (SystemClock.elapsedRealtime() - turnStarted).coerceIn(0L, 120_000L) /
                        task.required.size.coerceAtLeast(1)
                    val mode = activeMode
                    val guided = mode != HanziPracticeMode.Plain
                    val mistakes = remember { mutableMapOf<String, HanziMistake>() }
                    val recovery = remember { mutableStateMapOf<String, Recovery>() }
                    val recalled = remember { mutableSetOf<String>() }
                    val helped = remember { mutableSetOf<String>() }
                    var wordRemembered by remember { mutableStateOf<Boolean?>(null) }
                    val requested = remember { mutableStateListOf<HanziDrill>() }
                    val remaining = sessionLimit?.let { (it - elapsedSeconds).coerceAtLeast(0L) }
                    val timer = if (scheduledSession && remaining != null)
                        " · осталось %d:%02d".format(remaining / 60, remaining % 60) else ""
                    Text("Выполнено $completed$timer", style = MaterialTheme.typography.bodySmall)
                    if (scheduledSession && sessionLimit != null) {
                        LinearProgressIndicator(progress = { (elapsedSeconds.toFloat() / sessionLimit).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth())
                        if (elapsedSeconds >= sessionLimit) Text("Время вышло. Закончи текущее задание.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    val passage = task.sentence
                    val openPassage = passage?.let { exercise ->
                        exercise.source?.takeIf { it.bookId in bookIds }?.let { source ->
                            { onOpenPassage(source, exercise.sentence) }
                        }
                    }
                    DrillView(task, loaded, store, wordReview, drills, cards, guided, strict, snapshot,
                        recovery = { recovery[it] },
                        onDefer = if (guided && scheduledSession && task.answer.size == 1 &&
                            (task.card == null || script == WritingScript.CHINESE)) {
                            {
                                if (sequence == turn) {
                                    val sign = task.parentSign ?: task.subject
                                    session.defer(sign)
                                    val retrySkill = if (task.type.skill == HanziSkill.Dictation) HanziSkill.Dictation else HanziSkill.Memory
                                    save(sign, (profiles[sign] ?: HanziProfile()).reviewSoon(retrySkill, System.currentTimeMillis()))
                                    completed++
                                    queue = prepare(queue.drop(1), mode)
                                    sequence++
                                }
                            }
                        } else null,
                        mnemonic = { key -> profiles[key]?.mnemonic?.takeIf { it.isNotBlank() } ?: drills.mnemonic(key) },
                        saveMnemonic = { key, value -> save(key, (profiles[key] ?: HanziProfile()).copy(mnemonic = value)) },
                        openPassage = openPassage,
                        weakPart = { profiles[it]?.weakPart() },
                        onLexicalMiss = onLexicalMiss,
                        onComponentHint = { id ->
                            val previous = parts[id]
                            if (previous != null && previous.lastIndependent > 0)
                                savePart(id, previous.record(true, null, System.currentTimeMillis(), assisted = true))
                        },
                        onHint = { key, skill ->
                            val first = helped.add(key)
                            if (skill == HanziSkill.Memory) independent.remove(key)
                            val now = System.currentTimeMillis()
                            val profile = (profiles[key] ?: HanziProfile()).recordHint(skill, now)
                            val history = profile.practice.hint(now, mode, memoryCheck = first &&
                                skill == HanziSkill.Memory && !task.modelWasShown && !task.recheck && key !in mistakes)
                            val learning = if (first && skill == HanziSkill.Memory && !task.modelWasShown && key !in mistakes)
                                profile.learning.recall(false, profile.exposureGap(now), false) else profile.learning
                            save(key, profile.copy(practice = history, learning = learning))
                        },
                        onPractice = { tasks -> requested.addAll(tasks.filter { it !in requested }) },
                        onResult = result@{ outcome ->
                            val (key, skill, issue, part, similar, remark, assisted, stroke) = outcome
                            val now = System.currentTimeMillis()
                            // A component exercise contributes to the progress of the tested component.
                            if (task.type.component) {
                                if (outcome.practiceOnly) return@result
                                if (!outcome.uncertain) recordPart(key, issue == null, task.subject.takeIf { it != key }, now, assisted)
                                return@result
                            }
                            if (outcome.practiceOnly && key !in mistakes) return@result
                            if (issue != null) {
                                val mistake = HanziMistake(issue, skill, part, similar, now, stroke = stroke)
                                mistakes[key] = mistake
                                if (skill == HanziSkill.Memory) independent.remove(key)
                                if (scheduledSession && guided && (skill == HanziSkill.Memory || task.inPlace ||
                                        script == WritingScript.CHINESE && skill == HanziSkill.Dictation)) {
                                    recovery[key] = if (script == WritingScript.CHINESE)
                                        session.chineseMiss(key, mistake, task, outcome.practiceOnly)
                                    else session.miss(key, mistake, key in earlierHelp)
                                } else if (skill == HanziSkill.Memory) session.pending(key)
                            } else if (skill == HanziSkill.Memory && task.type != HanziDrillType.Order ||
                                script == WritingScript.CHINESE && skill == HanziSkill.Dictation) {
                                session.written(key, assisted || outcome.practiceOnly)
                            }
                            if (outcome.practiceOnly) {
                                if (issue == null) {
                                    recovery.remove(key)
                                    if (task.inPlace && script != WritingScript.CHINESE) mistakes.remove(key)
                                    else recovery[key] = Recovery.Feedback
                                }
                                return@result
                            }
                            var profile = profiles[key] ?: HanziProfile()
                            val timedLearning = profile.learning.time(effort(), profile.stage == LearningStage.New)
                            profile = profile.copy(learning = when {
                                skill == HanziSkill.Structure -> timedLearning.copy(
                                    structure = timedLearning.structure.add(issue == null && outcome.firstTry))
                                else -> timedLearning
                            })
                            if (task.recoveryTargets.isNotEmpty()) {
                                // Only the original submission changes mastery, lapse counts and the word grade.
                                val recovered = issue == null && !assisted && !outcome.uncertain
                                if (recovered && skill == HanziSkill.Memory) {
                                    recalled += key
                                    independent += key
                                }
                                save(key, profile.afterRecovery(skill, now, mode, key in task.recoveryTargets, recovered))
                                return@result
                            }
                            if (outcome.orderCorrect != null && skill == HanziSkill.Memory && !assisted) {
                                profile = profile.copy(technique = profile.technique.add(outcome.orderCorrect))
                            }
                            if (outcome.uncertain && !assisted && (skill == HanziSkill.Memory ||
                                    script == WritingScript.CHINESE && skill == HanziSkill.Dictation)) {
                                // A poor stroke match cannot establish forgetting.
                                val mistake = mistakes.getValue(key)
                                save(key, profile.reviewSoon(skill, now).copy(correction = mistake,
                                    mistakes = (listOf(mistake) + profile.mistakes).take(24),
                                    practice = profile.practice.expose(now, mode)))
                                return@result
                            }
                            if (assisted) {
                                val mistake = mistakes[key]
                                val updated = if (mistake == null || task.modelWasShown) profile else profile.copy(
                                    correction = mistake, mistakes = (listOf(mistake) + profile.mistakes).take(24))
                                save(key, updated.copy(practice = profile.practice.expose(now, mode),
                                    learning = updated.learning.taught(task.type)))
                                return@result
                            }
                            if (issue == null && skill == HanziSkill.Memory) {
                                recalled += key
                                independent += key
                            }
                            val updated = profile.record(skill, issue, part, similar, now, remark, stroke)
                            val history = if (skill == HanziSkill.Memory) {
                                val oldLevel = profile.skill(skill).successes
                                val duration = (SystemClock.elapsedRealtime() - turnStarted).coerceIn(0L, 60_000L) / task.required.size.coerceAtLeast(1)
                                updated.practice.check(now, mode, issue == null, duration, issue != null && oldLevel >= 2,
                                    oldLevel < 2 && updated.skill(skill).successes >= 2, retry = task.recheck)
                            } else updated.practice.expose(now, mode)
                            val learning = when {
                                skill == HanziSkill.Memory -> updated.learning.recall(issue == null, profile.exposureGap(now),
                                    updated.stage == LearningStage.Mastered)
                                skill == HanziSkill.Structure -> updated.learning.taught(task.type)
                                else -> updated.learning
                            }
                            val measured = updated.copy(practice = history, learning = learning)
                            val adjust = mode == HanziPracticeMode.Adaptive && skill == HanziSkill.Memory && issue == null &&
                                profile.skill(skill).due <= now
                            save(key, if (adjust) measured.adjustInterval(now) else measured)
                            when {
                                outcome.uncertain || issue == HandwritingIssue.Order -> Unit
                                task.inPlace && part != null -> recordPart(part, issue == null, key, now, assisted)
                                part != null && issue != null -> recordPart(part, false, key, now)
                                issue == null && skill == HanziSkill.Memory -> loaded.graph[key]?.let { entry ->
                                    entry.reliableComponents().forEach { id -> recordPart(id, true, key, now, assisted) }
                                }
                            }
                            if (task.type == HanziDrillType.KeyFamily && issue == null && !assisted) recordPart(task.subject, true, null, now)
                    }, onWordResult = { remembered ->
                        if (wordRemembered == null) {
                            wordRemembered = remembered
                            if (!task.recheck) task.card?.let { wordReview?.onGrade?.invoke(it, remembered) }
                        }
                    }, onNext = nextTask@{ checked ->
                        if (sequence != turn) return@nextTask
                        if (checked) completed++
                        if (checked && task.type in setOf(HanziDrillType.Study, HanziDrillType.Construct, HanziDrillType.Order,
                                HanziDrillType.Copy, HanziDrillType.Compare)) {
                            val exposed = task.contrast?.signs.orEmpty() + task.subject
                            for (sign in exposed.distinct()) {
                                val profile = profiles[sign] ?: if (sign == task.subject) HanziProfile() else continue
                                val learning = if (task.type == HanziDrillType.Construct) profile.learning else
                                    profile.learning.time(effort() / exposed.distinct().size, profile.stage == LearningStage.New)
                                save(sign, profile.copy(practice = profile.practice.expose(System.currentTimeMillis(), mode),
                                    learning = learning.taught(task.type)))
                            }
                        }
                        if (checked && task.type == HanziDrillType.Compare && requested.any { it.modelWasShown }) {
                            val sign = task.subject
                            save(sign, (profiles[sign] ?: HanziProfile()).reviewSoon(HanziSkill.Memory, System.currentTimeMillis()))
                        }
                        if (scheduledSession && sessionLimit != null &&
                            SystemClock.elapsedRealtime() - sessionStart >= sessionLimit * 1000) {
                            queue = emptyList()
                            sequence++
                            return@nextTask
                        }
                        val next = queue.drop(1).filterNot {
                            it.subject in recalled && !it.recheck && it.card == null &&
                                (it.type in setOf(HanziDrillType.Memory, HanziDrillType.Copy) ||
                                    guided && scheduledSession && it.wordLevel == WordLevel.Sign ||
                                    guided && scheduledSession && it.type in setOf(HanziDrillType.Study, HanziDrillType.Assemble, HanziDrillType.Construct,
                                        HanziDrillType.Compare, HanziDrillType.MissingPart,
                                        HanziDrillType.MissingStroke, HanziDrillType.Layout, HanziDrillType.PartAlone, HanziDrillType.Order))
                        }.toMutableList()
                        val corrections = mutableListOf<HanziDrill>()
                        if (checked && guided && !task.modelWasShown && (scheduledSession || task.canUseHints)) {
                            val allowed = writingTargets(profiles, cards) + task.answer.filter { profiles[it]?.goal != HanziGoal.Recognize }
                            for ((key, mistake) in mistakes) {
                                if (key !in allowed) continue
                                val profile = profiles[key] ?: HanziProfile()
                                val response = recovery[key] ?: Recovery.Target
                                if (response == Recovery.Defer) {
                                    val retrySkill = if (mistake.skill == HanziSkill.Dictation) mistake.skill else HanziSkill.Memory
                                    save(key, profile.reviewSoon(retrySkill, System.currentTimeMillis()))
                                    continue
                                }
                                if (response == Recovery.Feedback && !task.inPlace) continue
                                val followUps = when {
                                    response == Recovery.Relearn -> drills.intensiveSteps(key, profile.copy(correction = mistake))
                                    task.inPlace && script == WritingScript.CHINESE -> emptyList()
                                    task.inPlace && mistake.component != null -> {
                                        val isolated = drills.partAlone(key, task.part ?: -1)
                                        listOf(isolated ?: HanziDrill(HanziDrillType.Study, key), task)
                                    }
                                    mistake.issue == HandwritingIssue.Layout -> {
                                        val options = listOfNotNull(drills.construct(key, mistake.component), drills.layout(key, mistake.component))
                                        listOfNotNull(profile.preferred(options, methodTotals) ?: options.firstOrNull())
                                    }
                                    else -> drills.corrections(key, mistake, cards, allowed, profile, methodTotals)
                                        .filter { it != task && it !in addedCorrections }.take(2 - corrections.size)
                                }
                                corrections += followUps
                                addedCorrections += followUps
                                if (corrections.size >= 2) break
                            }
                        }
                        if (checked && task.type == HanziDrillType.MissingPart && mistakes.isEmpty() && task.parentSign == null &&
                            (script != WritingScript.CHINESE || !task.recheck)) {
                            requested += HanziDrill(HanziDrillType.Memory, task.subject, intensive = task.intensive)
                        }
                        if (checked && task.intensive && task.type == HanziDrillType.Memory && !task.recheck &&
                            (script != WritingScript.CHINESE || mistakes.isEmpty() && helped.isEmpty()) &&
                            next.isNotEmpty() && next.none { it.subject == task.subject && it.recheck }) {
                            next.add(minOf(3, next.size), task.copy(retry = HanziRetry.End))
                        }
                        val practice = if (checked) (requested + corrections.take(2)).distinct().filter {
                            it != task || task.inPlace && recovery[task.subject] in setOf(Recovery.Feedback, Recovery.Target)
                        } else emptyList()
                        // A copied sign comes back from memory a few tasks later; only that attempt counts.
                        if (checked && task.type == HanziDrillType.Copy) {
                            val memory = HanziDrill(HanziDrillType.Memory, task.subject)
                            if (memory !in next) next.add(minOf(3, next.size), memory)
                        }
                        val needsPractice = if (task.modelWasShown) next.isNotEmpty() && next.none { pending ->
                            !pending.modelWasShown && (pending.recheck || pending.type == HanziDrillType.Memory) &&
                                pending.required.any { pending.answer[it] == task.subject }
                        } else mistakes.isNotEmpty() || helped.isNotEmpty() || wordRemembered == false
                        val difficult = task.answer.any { it in earlierHelp || profiles[it]?.difficult == true }
                        val planned = when {
                            !checked || !guided -> next
                            script == WritingScript.CHINESE -> session.planChineseRetry(next, task, needsPractice,
                                difficult, practice, mistakes.keys + helped)
                            else -> scheduleHanziRetry(next, task, needsPractice, difficult, practice,
                                if (task.answer.any { it in earlierHelp }) HanziRetryIntervals(1..1, 3..5) else HanziRetryIntervals())
                        }
                        // A second distinct error site can appear after the initial daily queue was built.
                        val cycle = if (checked && scheduledSession && guided && !task.modelWasShown) mistakes.values.firstNotNullOfOrNull { miss ->
                            val part = miss.component ?: return@firstNotNullOfOrNull null
                            val progress = parts[part] ?: return@firstNotNullOfOrNull null
                            if (progress.misses.size < 2 || !session.firstStudy("transfer", part)) return@firstNotNullOfOrNull null
                            drills.transferCycle(part, progress, profiles)
                                .filter { session.available(it) && (script != WritingScript.CHINESE || it.subject !in mistakes) }
                                .ifEmpty { null }
                        }.orEmpty() else emptyList()
                        queue = prepare(drills.spaceTransfer(planned, cycle), mode)
                        sequence++
                    })
                }
            } else if (wordReview != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Строгая проверка порядка черт", Modifier.weight(1f))
                    Switch(checked = strict, onCheckedChange = { strict = it })
                }
                Text(if (strict) "При ошибке техники появится повторная попытка. Знание знака оценивается отдельно."
                    else "Порядок и направление черт проверяются как рекомендация.", style = MaterialTheme.typography.bodySmall)
                Text("Длительность", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (length in HanziSessionLength.entries) {
                        FilterChip(selected = length == sessionLength, onClick = { sessionLength = length },
                            label = { Text(length.label) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (mode in HanziPracticeMode.entries) FilterChip(selected = practiceMode == mode,
                        onClick = { practiceMode = mode }, label = { Text(mode.title) })
                }
                Button(onClick = {
                    start(drills.writingSession(wordReview.due, profiles, cards, System.currentTimeMillis(), parts, sentenceExamples,
                        practiceMode), mode = practiceMode)
                }) { Text("Начать письмо") }
                TextButton(onClick = { showPracticeStats = true }) { Text("Статистика письма") }
            } else {
                OutlinedTextField(value = findSign, onValueChange = { text ->
                    findSign = text.take(12)
                    script.signsOf(text).firstOrNull { loaded.graph[it] != null || Kana.clue(it) != null }?.let { sign = it }
                }, singleLine = true, label = { Text(if (script == WritingScript.JAPANESE) "Найти кандзи или кану" else "Найти иероглиф") },
                    modifier = Modifier.fillMaxWidth())
                LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(candidates, key = { it }) { candidate -> FilterChip(selected = candidate == sign, onClick = { sign = candidate; focus.clearFocus() },
                        label = { Text(candidate, fontFamily = WordFont, fontSize = 21.sp) }) }
                }
                val now = System.currentTimeMillis()
                val hardSigns = snapshot.filter { it.value.difficult }.keys.sortedBy { candidates.indexOf(it).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
                if (hardSigns.isNotEmpty()) FocusRow("Трудные знаки", hardSigns.map { it to it }) { sign = it; showRadicals = false }
                val weakParts = parts.filter { it.value.weak(now) }.entries.sortedByDescending { it.value.misses.size }.take(12)
                if (weakParts.isNotEmpty()) FocusRow("Слабые компоненты", weakParts.map { (part, progress) -> "$part ×${progress.misses.size}" to part }) { part ->
                    val sources = parts[part]?.misses.orEmpty()
                    val target = sources.firstNotNullOfOrNull { source ->
                        val stroke = profiles[source]?.mistakes?.firstOrNull { it.component == part }?.stroke
                        drills.targetedPart(source, part, stroke)
                    }
                    if (target != null) start(listOfNotNull(target, drills.transfer(part, target.subject)))
                    else sources.firstOrNull()?.let { sign = it; showRadicals = false }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = showRadicals, onClick = { showRadicals = !showRadicals; showKana = false; focus.clearFocus() },
                        label = { Text("Мои ключи") })
                    if (script == WritingScript.JAPANESE) FilterChip(selected = showKana,
                        onClick = { showKana = !showKana; showRadicals = false; focus.clearFocus() }, label = { Text("Кана") })
                    TextButton(onClick = { showPracticeStats = true }) { Text("Статистика") }
                }
                if (showKana) KanaPanel(Modifier.weight(1f).fillMaxWidth(), snapshot, onSelect = { sign = it; showKana = false },
                    onStart = { start(it) })
                else if (showRadicals) RadicalsPanel(Modifier.weight(1f).fillMaxWidth(), drills, familiar + writingTargets(snapshot, cards),
                    parts, onSelect = { sign = it; showRadicals = false }, onStart = { start(it) })
                else if (sign.isBlank()) Text("Здесь появятся иероглифы из сохранённых слов. Можно найти знак вручную.",
                    style = MaterialTheme.typography.bodyMedium)
                else key(sign) {
                    val relatedWords by produceState(emptyList<WordCard>(), sign, loaded.lexicon, cards) {
                        value = withContext(Dispatchers.Default) { loaded.lexicon.words(sign, cards) }
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        StructurePanel(sign, loaded, familiar, drills, onSelect = { sign = it })
                        val profile = profiles[sign] ?: HanziProfile()
                        MnemonicEditor(sign, profile.mnemonic.ifBlank { drills.mnemonic(sign).orEmpty() }) { value ->
                            save(sign, profile.copy(mnemonic = value))
                        }
                        val practicedParts = loaded.graph[sign]?.reliableComponents().orEmpty().mapNotNull { id ->
                            parts[id]?.let { id to it }
                        }
                        if (profile.goal != HanziGoal.Recognize && loaded.graph[sign] != null) {
                            val suggestion = remember(sign, profile, parts.toMap()) {
                                drills.recommend(sign, profile, parts, snapshot.values.methodTotals())
                            }
                            OutlinedButton(onClick = { start(suggestion) }) {
                                val next = suggestion.first()
                                val part = next.region?.ids ?: next.part?.let { loaded.graph[sign]?.parts?.getOrNull(it)?.ids }
                                Text(listOfNotNull("Рекомендация", next.type.title, part).joinToString(" · "))
                            }
                        }
                        ProfilePanel(sign, profile, store, cards, practicedParts, onAnalyze = {
                            start(drills.ladder(sign, profile, parts, System.currentTimeMillis()))
                        }) { updated -> save(sign, updated) }
                        HanziAiPanel(sign, loaded, drills, cards, familiar, snapshot,
                            onUse = { save(sign, (profiles[sign] ?: HanziProfile()).copy(mnemonic = it)) },
                            onSentences = { start(it) })
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val sentences = remember(drills, sign, cards, sentenceExamples) {
                                cards.asSequence().mapNotNull { drills.sentenceUse(sign, it, sentenceExamples) }
                                    .distinctBy { it.sentence?.sentence }.take(5).toList()
                            }
                            if (sentences.isNotEmpty()) OutlinedButton(onClick = { start(sentences) }) { Text("Из предложений") }
                            val construction = remember(drills, sign, profile) { drills.construct(sign, profile.weakPart()) }
                            if (construction != null) OutlinedButton(onClick = { start(listOf(construction)) }) { Text("Собрать знак") }
                            OutlinedButton(onClick = { start(listOf(HanziDrill(HanziDrillType.Memory, sign))) }) { Text("По памяти") }
                            OutlinedButton(onClick = { start(listOf(HanziDrill(HanziDrillType.Copy, sign))) }) { Text("Запомнить форму") }
                            val componentTasks = remember(drills, sign) { drills.components(sign) + listOfNotNull(drills.assemble(sign)) }
                            if (componentTasks.isNotEmpty()) OutlinedButton(onClick = { start(componentTasks) }) { Text("Компоненты") }
                            val positions = remember(drills, sign) { drills.positions(sign).ifEmpty { listOfNotNull(drills.layout(sign)) } }
                            if (positions.isNotEmpty()) OutlinedButton(onClick = { start(positions) }) { Text("Положение компонентов") }
                            val contrast = drills.contrast(sign)
                            if (contrast.isNotEmpty()) OutlinedButton(onClick = { start(contrast) }) { Text("Похожие знаки") }
                            val mistaken = remember(drills, sign, profile.mistakes) {
                                profile.mistakes.asSequence().filter { it.issue == HandwritingIssue.Confusion && !it.soft }
                                    .mapNotNull { drills.compare(sign, it.confusedWith) }.firstOrNull()
                            }
                            if (mistaken != null) OutlinedButton(onClick = { start(listOf(mistaken)) }) { Text("Сравнить по прошлой ошибке") }
                            val audio = drills.dictation(relatedWords)
                            if (audio.isNotEmpty()) OutlinedButton(onClick = { start(audio.take(12)) }) { Text("Диктант") }
                        }
                        val saved = relatedWords.filter { it.id != 0L }
                        val examples = relatedWords.filter { it.id == 0L }
                        for ((title, words) in listOf("В твоих словах" to saved, "Примеры со знаком" to examples)) {
                            if (words.isNotEmpty()) {
                                Text(title, style = MaterialTheme.typography.titleMedium)
                                words.forEach { word ->
                                    TextButton(onClick = {
                                        val contextual = drills.sentenceUse(sign, word, sentenceExamples, profile)
                                        val tasks = if (contextual != null) listOf(contextual)
                                            else if (word.word == sign) listOf(HanziDrill(HanziDrillType.Memory, sign, clue = word.translation))
                                            else drills.wordUse(sign, listOf(word))
                                        start(tasks)
                                    }) { Text("${word.word} · ${word.translation}", textAlign = TextAlign.Start) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (showPracticeStats) HanziPracticeStatsDialog(snapshot.values, parts.values) { showPracticeStats = false }
}

internal fun chineseWordsFor(sign: String, cards: List<WordCard>, engine: ZhEngine): List<WordCard> {
    val saved = cards.filter { sign in it.word }.distinctBy { it.word }.take(8)
    if (saved.size >= 8) return saved
    val dictionary = engine.dictionary
    val savedWords = saved.map { it.word }.toSet()
    val entries = (0 until dictionary.size).asSequence().map(dictionary::word).filter {
        it.length in 2..4 && sign in it && it !in savedWords && it.studySigns().size == it.length
    }.mapNotNull(dictionary::lookup).filter { it.hasDefinition }.sortedWith(
        compareBy<com.hanreader.app.zh.ZhEntry> { it.rank.takeIf { rank -> rank > 0 } ?: Int.MAX_VALUE }
            .thenByDescending { it.freq }.thenBy { it.word.length },
    ).take(8 - saved.size).map {
        WordCard(language = Languages.CHINESE.tag, word = it.word, reading = it.pinyin,
            translation = engine.cardTranslation(it.word, it.pinyin) ?: it.shortGloss(1), example = "", exampleTranslation = "")
    }.toList()
    return saved + entries
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StructurePanel(sign: String, resources: StudyResources, familiar: Set<String>, drills: HanziDrills, onSelect: (String) -> Unit) {
    val entry = resources.graph[sign]
    val model = rememberHanzi(sign)
    var selected by remember(sign) { mutableIntStateOf(-1) }
    val reading = resources.lexicon.clue(sign)
    Text(listOf(sign, reading).filter(String::isNotBlank).joinToString("  ·  "),
        style = MaterialTheme.typography.headlineMedium, fontFamily = WordFont)
    if (model != null) {
        val colors = componentColors()
        val map = entry?.strokeComponents?.takeIf { it.size == model.medians.size }.orEmpty()
        HanziDiagram(model, Modifier.size(156.dp)) { index ->
            val part = map.getOrNull(index)
            if (part != null && (selected < 0 || part == selected)) colors[part % colors.size]
            else MaterialTheme.colorScheme.onSurface.copy(alpha = if (selected < 0) 0.72f else 0.18f)
        }
    }
    if (entry == null) return
    Text(listOfNotNull(entry.structure?.label, entry.radical.takeIf(String::isNotBlank)?.let { radical ->
        listOfNotNull("Ключ $radical", resources.radicals[radical]?.name).joinToString(" — ")
    }).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
    if (entry.chiseFallback) Text("Разложение CHISE · разметки черт по компонентам нет",
        style = MaterialTheme.typography.bodySmall)
    if (entry.parts.isNotEmpty()) {
        val colors = componentColors()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            entry.parts.forEachIndexed { index, part ->
                val role = when (part.ids) {
                    entry.roles?.semantic -> "смысловой"
                    entry.roles?.phonetic -> "фонетический"
                    else -> null
                }
                val meaning = if (part.isKnown) drills.meaning(part.ids) else null
                FilterChip(selected = selected == index, onClick = { selected = if (selected == index) -1 else index },
                    label = { Text(listOfNotNull(part.ids, role, meaning).joinToString(" · "), color = colors[index % colors.size]) })
            }
        }
    }
    val activePart = entry.parts.getOrNull(selected)?.ids ?: entry.roles?.phonetic ?:
        sign.takeIf { resources.graph.graphicFamily(it, familiar).isNotEmpty() } ?: entry.parts.lastOrNull { it.isKnown }?.ids
    entry.parts.getOrNull(selected)?.takeIf { it.children.isNotEmpty() }?.let { part ->
        Text(part.children.joinToString(" + ") { it.ids }, style = MaterialTheme.typography.bodyMedium)
    }
    val shapeForms = resources.lexicon.script.positionalForms.entries.filter { (base, forms) ->
        base == sign || sign in forms || entry.parts.any { it.ids == base || it.ids in forms }
    }
    if (shapeForms.isNotEmpty()) Text("Позиционные формы · " + shapeForms.joinToString(" · ") { (base, forms) ->
        "$base → ${forms.entries.joinToString(" / ") { (form, place) -> "$form ($place)" }}"
    }, style = MaterialTheme.typography.bodySmall)
    val phonetic = entry.roles?.phonetic ?: sign.takeIf { resources.graph.phoneticFamily(it, familiar).isNotEmpty() }
    val phoneticMembers = phonetic?.let { resources.graph.phoneticFamily(it, familiar) }.orEmpty()
    if (phoneticMembers.isNotEmpty()) FamilyRow("Фонетическое семейство $phonetic", phoneticMembers.map { it.sign }, resources.lexicon::reading, onSelect)
    if (activePart != null) {
        val phoneticSigns = phoneticMembers.map { it.sign }.toSet()
        val graphic = resources.graph.graphicFamily(activePart, familiar).map { it.sign }.filter { it != sign && it !in phoneticSigns }
        if (graphic.isNotEmpty()) FamilyRow("Общий графический компонент $activePart", graphic.take(14), resources.lexicon::reading, onSelect)
    }
    val contrast = resources.lexicon.script.contrasts.firstOrNull { sign in it.signs }
    if (contrast != null) {
        Text("Похожие знаки", style = MaterialTheme.typography.titleSmall)
        Text(contrast.difference ?: "Красным выделены черты, которых нет у других знаков группы.",
            style = MaterialTheme.typography.bodyMedium)
        val samples = contrast.signs.map { rememberHanzi(it) }
        val loadedSamples = samples.filterNotNull()
        val marks = remember(contrast, loadedSamples.size) {
            if (loadedSamples.size == contrast.signs.size) contrast.marks.ifEmpty { contrastMarks(loadedSamples.associate { it.character to it.medians }) } else contrast.marks
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            samples.forEachIndexed { index, sample ->
                val other = contrast.signs[index]
                if (sample != null) {
                    val tint = MaterialTheme.colorScheme.error
                    val ink = MaterialTheme.colorScheme.onSurface
                    HanziDiagram(sample, Modifier.size(78.dp)) { if (it in marks[other].orEmpty()) tint else ink }
                }
            }
        }
        FamilyRow("Сравнить", contrast.signs, resources.lexicon::reading, onSelect)
    }
}

@Composable
internal fun FamilyRow(title: String, signs: List<String>, reading: (String) -> String?, onSelect: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        signs.forEach { other ->
            OutlinedButton(onClick = { onSelect(other) }) {
                Text(listOfNotNull(other, reading(other)?.takeIf(String::isNotBlank)).joinToString("  "))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfilePanel(sign: String, profile: HanziProfile, store: HanziProgressStore, cards: List<WordCard>,
    parts: List<Pair<String, HanziPartProgress>>,
    onAnalyze: () -> Unit, onChange: (HanziProfile) -> Unit) {
    val now = System.currentTimeMillis()
    Text("Профиль знака · ${profile.stage.label}", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = profile.goal == HanziGoal.Recognize, onClick = { onChange(profile.toggleGoal(HanziGoal.Recognize)) },
            label = { Text("Достаточно узнавать") })
        FilterChip(selected = profile.goal == HanziGoal.Write, onClick = { onChange(profile.toggleGoal(HanziGoal.Write)) },
            label = { Text("Хочу уметь писать") })
    }
    if (profile.goal == HanziGoal.Recognize) Text("В карточках слов этот знак будет показан, писать его не нужно.",
        style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = profile.recognized, onClick = { onChange(profile.copy(recognized = !profile.recognized)) },
            label = { Text(if (profile.recognized) "Узнаю при чтении" else "Отметить как знакомый") })
        FilterChip(selected = profile.hard, onClick = { onChange(profile.copy(hard = !profile.hard)) }, label = { Text("Мне трудно") })
    }
    if (profile.difficult) {
        Text(listOfNotNull("Трудный знак: в тренировке он идёт по шагам — смысл, компоненты, затем весь знак",
            profile.weakPart()?.let { "чаще всего забывается $it" }).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = onAnalyze) { Text("Разобрать по шагам") }
    }
    Text("Узнавание · " + recognitionStatus(sign, cards, profile.recognized, now).label, style = MaterialTheme.typography.bodyMedium)
    HanziSkill.entries.forEach { skill ->
        Text("${skill.title} · ${profile.skill(skill).status(now).label}", style = MaterialTheme.typography.bodyMedium)
    }
    if (parts.isNotEmpty()) Text(parts.joinToString(" · ") { (part, progress) ->
        "$part: ${progress.progress.status(now).label}"
    }, style = MaterialTheme.typography.bodySmall)
    for ((id, progress) in parts) {
        if (progress.misses.isNotEmpty()) Text("$id · закрепить в " + progress.misses.joinToString(" · "))
        if (progress.delayed.isNotEmpty()) Text("$id · " + progress.delayed.toSortedMap().entries.joinToString(" · ") {
            "${it.key} дн. — ${it.value.label()}"
        }, style = MaterialTheme.typography.bodySmall)
    }
    val recognition = remember(sign, cards) { recognitionCounts(sign, cards) }
    Text("Точность первых попыток", style = MaterialTheme.typography.titleSmall)
    AccuracyBar("Узнавание слов со знаком", recognition)
    AccuracyBar("Структура", profile.learning.structure)
    AccuracyBar("Компоненты во всех знаках", parts.fold(RecallCount()) { sum, item -> sum + item.second.accuracy })
    AccuracyBar("Письмо без подсказок", profile.learning.memory)
    AccuracyBar("Порядок и направление черт", profile.technique)
    Text("Проценты отражают записанные ответы. Узнавание слова даёт косвенную оценку знания знака.",
        style = MaterialTheme.typography.bodySmall)
    val due = profile.skill(HanziSkill.Memory).due
    if (due > 0L) Text("Следующая проверка письма · " + dueLabel(due, now), style = MaterialTheme.typography.bodySmall)
    profile.mistakes.take(5).forEach { mistake ->
        Text(listOfNotNull(mistake.skill.title, mistake.issue.label, mistake.component, mistake.confusedWith,
            "замечание".takeIf { mistake.soft }).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    }
    val savedInk by produceState(emptyList<List<StrokePoint>>(), sign) { value = withContext(Dispatchers.IO) { store.ink(sign) } }
    if (savedInk.isNotEmpty()) {
        Text("Последняя рукопись", style = MaterialTheme.typography.titleSmall)
        val ink = remember(savedInk) { FreeInk().apply { strokes.addAll(savedInk) } }
        FreeHanziPad(ink, Modifier.size(108.dp), enabled = false)
    }
}

@Composable
private fun AccuracyBar(label: String, count: RecallCount) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("$label · ${count.label()}", style = MaterialTheme.typography.bodySmall)
        if (count.checks > 0) LinearProgressIndicator(
            progress = { count.correct.toFloat() / count.checks }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun HanziPracticeStatsDialog(profiles: Collection<HanziProfile>, parts: Collection<HanziPartProgress>, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Статистика письма") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            IndependentWritingStats(profiles)
            Text("После любой встречи со знаком", style = MaterialTheme.typography.titleSmall)
            for (day in HanziLearning.checkpoints) {
                val total = profiles.fold(RecallCount()) { sum, p -> sum + p.learning.byDay.getOrDefault(day, RecallCount()) }
                AccuracyBar(if (day == 1) "Через сутки" else "Через $day дней", total)
            }
            Text("Учитывается первая проверка после указанного числа полных суток. Запрос подсказки считается пропуском.",
                style = MaterialTheme.typography.bodySmall)
            Text("Компоненты после самостоятельного написания", style = MaterialTheme.typography.titleSmall)
            for (day in listOf(1, 7, 30)) {
                val count = parts.fold(RecallCount()) { sum, part -> sum + part.delayed.getOrDefault(day, RecallCount()) }
                AccuracyBar(if (day == 1) "Через сутки" else "Через $day дней", count)
            }
            Text("Интервалы проверки · 20–36 часов, 6–8 дней и 27–33 дня.", style = MaterialTheme.typography.bodySmall)
            val times = profiles.mapNotNull { it.learning.masteredMillis }
            Text(if (times.isEmpty()) "Пока нет знаков, прослеженных от знакомства до освоения."
                else "До освоения в среднем ${times.average().toLong() / 1000} с занятий · знаков ${times.size}",
                style = MaterialTheme.typography.bodyMedium)
            val methods = profiles.methodTotals()
            if (methods.isNotEmpty()) {
                Text("После каких упражнений получается вспомнить", style = MaterialTheme.typography.titleSmall)
                Text("Показан результат следующей попытки по памяти после последнего упражнения. Сложность знаков может отличаться.",
                    style = MaterialTheme.typography.bodySmall)
                for ((type, count) in methods.entries.sortedByDescending { it.value.checks }) AccuracyBar(type.title, count)
            }
            HorizontalDivider()
            Text("Самостоятельные ответы после паузы между занятиями. Сравниваются ответы в одном режиме.",
                style = MaterialTheme.typography.bodySmall)
            for (mode in HanziPracticeMode.entries) {
                val total = profiles.fold(HanziPracticeStats()) { sum, profile ->
                    profile.practice.modes[mode]?.let { sum + it } ?: sum
                }
                Text(mode.title, style = MaterialTheme.typography.titleSmall)
                if (total.recall.checks == 0 && total.hints == 0) {
                    Text("Пока нет результатов")
                    continue
                }
                Text("Верно ${total.recall.correct} из ${total.recall.checks} · подсказок ${total.hints}",
                    style = MaterialTheme.typography.bodySmall)
                Text("Повторно забыто: ${total.lapses} · закреплений: ${total.advanced}", style = MaterialTheme.typography.bodySmall)
                if (total.millis > 0) {
                    val each = if (total.advanced == 0) "" else " · %.1f закрепления/мин".format(total.advanced * 60_000.0 / total.millis)
                    Text("Время ответов: ${total.millis / 1000} с$each", style = MaterialTheme.typography.bodySmall)
                }
                for (gap in HanziRetentionGap.entries) {
                    val count = total.retention[gap]
                    Text("${gap.label} · ${if (count == null || count.checks == 0) "пока нет проверок" else
                        "${100L * count.correct / count.checks}% · ${count.correct} из ${count.checks}"}",
                        style = MaterialTheme.typography.bodySmall)
                    if (count != null && count.checks > 0) LinearProgressIndicator(
                        progress = { (count.correct.toFloat() / count.checks).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Закрыть") } })
}

/** A row of signs or components to work on, under a short title. */
@Composable
private fun FocusRow(title: String, items: List<Pair<String, String>>, onClick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        items.forEach { (label, value) ->
            AssistChip(onClick = { onClick(value) }, label = { Text(label, fontFamily = WordFont, fontSize = 18.sp) })
        }
    }
}

private fun signCount(n: Int) = "$n " + when {
    n % 100 in 11..14 -> "знаков"
    n % 10 == 1 -> "знак"
    n % 10 in 2..4 -> "знака"
    else -> "знаков"
}

/** The radicals of the user's signs, most used first: name, signs with it and a short drill. */
@Composable
private fun RadicalsPanel(modifier: Modifier, drills: HanziDrills, signs: Set<String>, parts: Map<String, HanziPartProgress>,
    onSelect: (String) -> Unit, onStart: (List<HanziDrill>) -> Unit) {
    val radicals = remember(drills, signs) { drills.radicalsOf(signs) }
    if (radicals.isEmpty()) {
        Text("Ключи появятся, когда в словах будут иероглифы с разложением.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    val now = System.currentTimeMillis()
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Ключ обычно указывает на смысловую группу знака. Сначала ключи, которые чаще встречаются в твоих словах.",
                style = MaterialTheme.typography.bodySmall)
        }
        items(radicals, key = { it.first.form }) { (radical, members) ->
            val progress = parts[radical.form]
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${radical.form}   ${radical.name}", style = MaterialTheme.typography.titleMedium, fontFamily = WordFont)
                Text(listOf("ключ №${radical.number}", signCount(members.size),
                    (progress?.progress?.status(now) ?: HanziStatus.Unchecked).label).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    members.take(12).forEach { member ->
                        TextButton(onClick = { onSelect(member) }) { Text(member, fontFamily = WordFont, fontSize = 20.sp) }
                    }
                }
                OutlinedButton(onClick = { onStart(drills.radical(radical, members, progress)) }) { Text("Тренировать ключ") }
            }
        }
    }
}

/** The gojūon chart in hiragana or katakana: a sign opens its page, a row is drilled copy first, then from memory by its romaji. */
@Composable
private fun KanaPanel(modifier: Modifier, profiles: Map<String, HanziProfile>, onSelect: (String) -> Unit,
    onStart: (List<HanziDrill>) -> Unit) {
    var katakana by rememberSaveable { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val rows = remember(katakana) { Kana.rows.map { if (katakana) Kana.katakana(it) else it } + if (katakana) listOf("ー") else emptyList() }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !katakana, onClick = { katakana = false }, label = { Text("Хирагана") })
                FilterChip(selected = katakana, onClick = { katakana = true }, label = { Text("Катакана") })
            }
        }
        item {
            Text("Сначала обведи и перепиши ряд, затем напиши его по чтению. Порядок черт проверяется так же, как у иероглифов.",
                style = MaterialTheme.typography.bodySmall)
        }
        items(rows, key = { it }) { row ->
            val signs = row.map(Char::toString)
            val statuses = signs.map { profiles[it]?.skill(HanziSkill.Memory)?.status(now) ?: HanziStatus.Unchecked }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    signs.forEachIndexed { i, kana ->
                        val color = when (statuses[i]) {
                            HanziStatus.Confident -> MaterialTheme.colorScheme.primary
                            HanziStatus.Weak -> MaterialTheme.colorScheme.error
                            HanziStatus.Unchecked -> MaterialTheme.colorScheme.onSurface
                        }
                        TextButton(onClick = { onSelect(kana) }) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(kana, fontFamily = WordFont, fontSize = 24.sp, color = color)
                                Text(Kana.clue(kana)?.substringBefore(" · ").orEmpty().removePrefix("маленькое "),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Text("${statuses.count { it == HanziStatus.Confident }} из ${signs.size} уверенно",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    onStart(signs.map { HanziDrill(HanziDrillType.Copy, it, clue = Kana.clue(it).orEmpty()) } +
                        signs.shuffled().map { HanziDrill(HanziDrillType.Memory, it, clue = Kana.clue(it).orEmpty()) })
                }) { Text("Тренировать ряд") }
            }
        }
    }
}

private fun HanziStructureEntry.roleOf(part: String) = when (part) {
    roles?.semantic -> "смысловой"
    roles?.phonetic -> "фонетический"
    else -> null
}

/** «Разбор знака» in a session: meaning, parts with their roles and meanings, the user's words. Checked data only. */
@Composable
private fun MnemonicEditor(sign: String, formula: String, save: (String) -> Unit) {
    var editing by rememberSaveable(sign) { mutableStateOf(false) }
    var draft by rememberSaveable(sign) { mutableStateOf("") }
    if (formula.isNotBlank()) Text("Ассоциация · $formula", style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = { draft = formula; editing = true }) {
        Text(if (formula.isBlank()) "Добавить ассоциацию" else "Изменить ассоциацию")
    }
    if (editing) AlertDialog(onDismissRequest = { editing = false }, title = { Text("Моя ассоциация · $sign") },
        text = { Column {
            OutlinedTextField(value = draft, onValueChange = { draft = it.take(240) }, minLines = 2,
                label = { Text("Как запомнить написание") })
            TextButton(onClick = { save(""); editing = false }) { Text("Вернуть подсказку приложения") }
        } },
        confirmButton = { TextButton(enabled = draft.isNotBlank(), onClick = { save(draft.trim()); editing = false }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text("Отмена") } })
}

@Composable
private fun SignStudyCard(sign: String, resources: StudyResources, drills: HanziDrills, cards: List<WordCard>, familiar: Set<String>,
    formula: String?, save: (String) -> Unit) {
    val entry = resources.graph[sign]
    val model = rememberHanzi(sign)
    Text(listOf(sign, resources.lexicon.clue(sign)).filter(String::isNotBlank).joinToString("  ·  "),
        style = MaterialTheme.typography.headlineSmall, fontFamily = WordFont)
    MnemonicEditor(sign, formula.orEmpty(), save)
    val colors = componentColors()
    if (model != null) {
        val ink = MaterialTheme.colorScheme.onSurface
        val map = entry?.strokeComponents?.takeIf { it.size == model.medians.size }.orEmpty()
        var showOrder by remember(sign) { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showOrder) StrokeOrderAnimation(sign, Modifier.size(140.dp))
            else HanziDiagram(model, Modifier.size(140.dp)) { index -> map.getOrNull(index)?.let { colors[it % colors.size] } ?: ink }
            TextButton(onClick = { showOrder = !showOrder }) {
                Text(if (showOrder) "Показать части" else "Показать порядок черт")
            }
        }
    }
    if (entry != null) {
        Text(listOfNotNull(entry.structure?.label, entry.radical.takeIf(String::isNotBlank)?.let { radical ->
            listOfNotNull("Ключ $radical", resources.radicals[radical]?.name).joinToString(" — ")
        }).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        entry.parts.forEachIndexed { index, part ->
            if (!part.isKnown || entry.chiseFallback && !resources.graph.drawable(part.ids)) return@forEachIndexed
            val details = listOfNotNull(entry.structure?.slotLabels()?.getOrNull(index),
                entry.roleOf(part.ids) ?: "графическая часть", drills.meaning(part.ids)?.takeIf { it.isNotBlank() })
            Text("${part.ids}  " + details.joinToString(" · "), color = colors[index % colors.size],
                style = MaterialTheme.typography.bodyLarge, fontFamily = WordFont)
        }
        entry.roles?.phonetic?.let { phonetic ->
            val family = resources.graph.phoneticFamily(phonetic, familiar).map { it.sign }.filter { it != sign }.take(6)
            if (family.isNotEmpty()) Text("Звучат похоже: " + family.joinToString("  ") {
                listOfNotNull(it, resources.lexicon.reading(it)?.takeIf(String::isNotBlank)).joinToString(" ")
            }, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val words = remember(sign, cards) { cards.filter { sign in it.word && it.translation.isNotBlank() }.distinctBy { it.word }.take(5) }
    if (words.isNotEmpty()) {
        Text("В твоих словах", style = MaterialTheme.typography.titleSmall)
        words.take(2).forEach { Text("${it.word} · ${it.translation}", style = MaterialTheme.typography.bodyMedium) }
        words.firstOrNull { sign in it.example && it.example != it.word }?.let { example ->
            Text(example.example, fontFamily = WordFont, style = MaterialTheme.typography.bodyMedium)
            if (example.exampleTranslation.isNotBlank()) Text(example.exampleTranslation, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * DeepSeek for one sign, only on request: an explanation from the checked analysis, an optional
 * memory hint marked as invented, and dictation sentences from the user's words. Never used to grade.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HanziAiPanel(sign: String, resources: StudyResources, drills: HanziDrills, cards: List<WordCard>, familiar: Set<String>,
    profiles: Map<String, HanziProfile>, onUse: (String) -> Unit,
    inSession: Boolean = false, onSentences: (List<HanziDrill>) -> Unit) {
    val context = LocalContext.current
    val ai = remember(context) { ContextAi.get(context) }
    val c by ai.settings.config.collectAsState()
    val usage by ai.repository.usage.collectAsState()
    val scope = rememberCoroutineScope()
    val entry = resources.graph[sign]
    val known = entry?.parts?.filter { it.isKnown }.orEmpty()
    val partIds = known.map { it.ids }
    val script = resources.lexicon.script
    val words = remember(sign, cards) { cards.filter { sign in it.word && it.word.studySigns().isNotEmpty() }.distinctBy { it.word }.take(12) }
    val knownSigns = remember(cards, familiar) {
        cards.asSequence().filter { it.successfulReviews > 0 }.flatMap { it.word.studySigns().asSequence() }
            .toSet().takeIf { it.size >= 20 } ?: familiar
    }
    val focusPart = profiles[sign]?.weakPart()?.takeIf { id -> partIds.any { id in it } }
    val placement = entry?.structure?.slotLabels()?.takeIf { labels ->
        !entry.chiseFallback && labels.size == known.size && known.indices.all { entry.strokesFor(it).isNotEmpty() } &&
            known.all { part -> part.ids.length <= 12 }
    }
    val anchors = remember(sign, focusPart, profiles) {
        val components = focusPart?.let(::listOf) ?: partIds
        profiles.asSequence().filter { (other, profile) ->
            other != sign && profile.stage == LearningStage.Mastered &&
                resources.graph[other]?.reliableComponents()?.any { it in components } == true
        }.map { it.key }.sorted().take(3).toList()
    }
    fun payload(hint: Boolean) = HanziAi.explainPayload(sign,
        resources.lexicon.dictionaryReading(sign).orEmpty(),
        resources.lexicon.dictionaryGloss(sign).orEmpty(), entry?.structure?.label,
        entry?.radical?.takeIf(String::isNotBlank)?.let { r -> listOfNotNull(r, resources.radicals[r]?.name).joinToString(" — ") },
        known.map { HanziAiPart(it.ids, entry?.roles?.let { roles -> when (it.ids) {
            roles.semantic -> "semantic"
            roles.phonetic -> "phonetic"
            else -> null
        } }, drills.meaning(it.ids)) }, words.map { it.word }, hint, script.languageTag)
    fun hintPayload(index: Int, previous: String? = null) = HanziAi.personalize(payload(true),
        placement.orEmpty(), focusPart, anchors, index, previous)
    var variant by remember(sign, c.model, focusPart, anchors) { mutableIntStateOf(-1) }
    var explanation by remember(sign, c.model, focusPart, anchors) { mutableStateOf<HanziAiExplanation?>(null) }
    var details by rememberSaveable(sign) { mutableStateOf(false) }
    var mnemonicDiagram by rememberSaveable(sign) { mutableStateOf(false) }
    var loading by remember(sign) { mutableStateOf(false) }
    var error by remember(sign) { mutableStateOf<String?>(null) }
    var note by remember(sign) { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf(false) }
    val enabled = c.enabled && c.consent && c.hasKey
    LaunchedEffect(sign, c.model, focusPart, anchors) {
        if (placement != null) for (index in 2 downTo 0) {
            val saved = ai.repository.savedHanziExplanation(hintPayload(index), partIds) ?: continue
            variant = index
            explanation = saved
            return@LaunchedEffect
        }
        explanation = ai.repository.savedHanziExplanation(payload(false), partIds)
            ?: ai.repository.savedHanziExplanation(payload(true), partIds)?.copy(hint = null)
    }
    fun ask(block: suspend () -> Unit) {
        loading = true; error = null; note = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = (e as? AiFailure)?.userMessage ?: "Не удалось получить ответ DeepSeek." }
            finally { loading = false }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        explanation?.let { e ->
            Text("Разбор DeepSeek", style = MaterialTheme.typography.titleSmall)
            Text(e.meaning, style = MaterialTheme.typography.bodyMedium, maxLines = if (details) Int.MAX_VALUE else 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            e.hint?.let {
                Text("Мнемоника · придуманная ассоциация", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary)
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = if (details) Int.MAX_VALUE else 3,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (profiles[sign]?.mnemonic != it) {
                    TextButton(onClick = { onUse(it) }) {
                        Text(if (profiles[sign]?.mnemonic.isNullOrBlank()) "Использовать в подсказках" else "Заменить мою ассоциацию")
                    }
                } else Text("Сохранено для письма", style = MaterialTheme.typography.bodySmall)
                if (entry != null && entry.parts.count(HanziPart::isKnown) >= 2) {
                    TextButton(onClick = { mnemonicDiagram = !mnemonicDiagram }) {
                        Text(if (mnemonicDiagram) "Скрыть схему" else "Показать схему")
                    }
                    if (mnemonicDiagram) {
                        val model = rememberHanzi(sign)
                        val colors = componentColors()
                        val ink = MaterialTheme.colorScheme.onSurface
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (model != null) HanziDiagram(model, Modifier.size(88.dp)) { index ->
                                entry.strokeComponents.getOrNull(index)?.let { part -> colors[part % colors.size] } ?: ink
                            }
                            Column(Modifier.weight(1f)) {
                                entry.parts.forEachIndexed { index, part -> if (part.isKnown) {
                                    Text(listOfNotNull(part.ids, drills.meaning(part.ids), entry.roleOf(part.ids)).joinToString(" · "),
                                        color = colors[index % colors.size], style = MaterialTheme.typography.bodySmall)
                                } }
                            }
                        }
                    }
                }
            }
            if (details) {
                e.parts.forEach { (ids, text) -> Text("$ids — $text", style = MaterialTheme.typography.bodyMedium) }
                e.usage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text("Разбор DeepSeek может содержать ошибки. Роли компонентов берутся из словарной базы.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { details = !details }) { Text(if (details) "Свернуть разбор" else "Подробнее") }
        }
        when {
            !enabled -> TextButton(onClick = { settings = true }) { Text("Разбор с ИИ: настроить DeepSeek") }
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("DeepSeek отвечает…", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall)
            }
            else -> {
                val limited = usage.requests >= c.limit
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (explanation == null) OutlinedButton(enabled = !limited, onClick = {
                        ask { explanation = ai.repository.explainHanzi(payload(false), partIds) }
                    }) { Text("Разобрать с ИИ") }
                    if (placement != null && variant < 2) OutlinedButton(enabled = !limited && !loading, onClick = {
                        val next = variant + 1
                        ask {
                            explanation = ai.repository.explainHanzi(hintPayload(next, explanation?.hint), partIds)
                            variant = next
                        }
                    }) {
                        Text(when {
                            variant >= 0 -> "Другая ассоциация"
                            focusPart != null -> "Как запомнить $focusPart"
                            else -> "Подсказка для запоминания"
                        })
                    }
                    if (words.isNotEmpty()) OutlinedButton(enabled = !limited, onClick = {
                        ask {
                            val allowed = knownSigns + sign
                            val list = ai.repository.hanziSentences(HanziAi.sentencesPayload(sign, words.map { it.word to it.translation }, allowed, script.languageTag),
                                sign, words.map { it.word }, allowed)
                            onSentences(list.map { s ->
                                val (answer, given) = script.wordAnswer(s.word) ?: (s.word.studySigns() to emptySet())
                                HanziDrill(HanziDrillType.ContextAudio, answer.firstOrNull { it.studySigns().isNotEmpty() } ?: answer.first(), answer,
                                    clue = s.sentence.replaceFirst(s.word, "＿＿") + "\n" + s.translation, audio = s.sentence, given = given)
                            })
                            if (inSession) note = "Добавлено заданий: ${list.size} — после этого шага"
                        }
                    }) { Text("Диктант с ИИ") }
                }
                if (placement == null) Text("Для мнемоники не хватает проверенной разметки частей.",
                    style = MaterialTheme.typography.bodySmall)
                Text("По запросу DeepSeek получит знак, разбор и примеры слов. Для ассоциации — также трудную часть и до трёх знакомых знаков.",
                    style = MaterialTheme.typography.bodySmall)
                (error ?: note ?: if (limited) AI_LIMIT_MESSAGE else null)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    if (settings) AiSettingsDialog { settings = false }
}

private fun dueLabel(due: Long, now: Long): String {
    if (due <= now) return "сейчас"
    fun day(time: Long) = Calendar.getInstance().apply { timeInMillis = time }.let { it.get(Calendar.YEAR) * 400 + it.get(Calendar.DAY_OF_YEAR) }
    return when (day(due) - day(now)) {
        0 -> "сегодня, " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(due))
        1 -> "завтра"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(due))
    }
}

@Composable
internal fun componentColors(): List<Color> = MaterialTheme.colorScheme.let { listOf(it.primary, it.tertiary, it.secondary) }

@Composable
internal fun HanziDiagram(data: HanziCharacterData, modifier: Modifier, color: @Composable (Int) -> Color) {
    val colors = data.strokeShapes.indices.map { color(it) }
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier.clip(RoundedCornerShape(14.dp)).background(surface)) {
        drawWritingGrid(grid)
        data.strokeShapes.forEachIndexed { index, shape -> drawNormalizedShape(shape, colors[index]) }
    }
}

@Composable
internal fun rememberHanzi(sign: String): HanziCharacterData? {
    val context = LocalContext.current
    val script = LocalWritingScript.current
    val value by produceState<HanziCharacterData?>(null, context, sign, script) {
        try { value = HanziStrokeDataRepository.get(context, script).load(sign) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = null }
    }
    return value
}

internal fun signClue(sign: String, engine: ZhEngine): String {
    val dictionarySign = engine.searchForm(sign)
    return listOfNotNull(engine.reading(dictionarySign)?.takeIf(String::isNotBlank), engine.charGloss(dictionarySign))
        .joinToString(" · ")
}

private data class DrillModels(val answers: List<HanziCharacterData>, val similar: Map<String, List<HanziCharacterData>>)

/** One checked position: [similar] is the sign the handwriting turned out closer to. */
private data class DrillOutcome(val check: HandwritingCheck, val similar: String? = null, val skipped: Boolean = false)

private data class SignResult(val sign: String, val skill: HanziSkill, val issue: HandwritingIssue? = null,
    val part: String? = null, val similar: String? = null, val remark: HandwritingIssue? = null,
    val assisted: Boolean = false, val stroke: Int? = null, val orderCorrect: Boolean? = null,
    val uncertain: Boolean = false, val practiceOnly: Boolean = false, val firstTry: Boolean = true)

internal fun HandwritingCheck.affectedPart(entry: HanziStructureEntry?): Int? {
    if (entry == null || matching.isEmpty() || issue != HandwritingIssue.Shape) return null
    val group = entry.strokeComponents.indices.filterNot { it in matching }
        .map { entry.strokeComponents[it] }.distinct().singleOrNull() ?: return null
    return group.takeIf { entry.parts.getOrNull(it)?.isKnown == true }
}

private fun HandwritingCheck.singleMissingStroke(count: Int): Int? =
    if (issue == HandwritingIssue.Missing && matching.isNotEmpty()) (0 until count).singleOrNull { it !in matching } else null

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.DrillView(task: HanziDrill, resources: StudyResources, store: HanziProgressStore,
    review: HanziWordReview?, drills: HanziDrills, cards: List<WordCard>, guided: Boolean,
    strict: Boolean, profiles: Map<String, HanziProfile>, recovery: (String) -> Recovery?, mnemonic: (String) -> String?, saveMnemonic: (String, String) -> Unit,
    openPassage: (() -> Unit)?,
    onDefer: (() -> Unit)?,
    weakPart: (String) -> String?, onHint: (String, HanziSkill) -> Unit,
    onPractice: (List<HanziDrill>) -> Unit,
    onLexicalMiss: (WordCard) -> Unit,
    onComponentHint: (String) -> Unit,
    onResult: (SignResult) -> Unit, onWordResult: (Boolean) -> Unit,
    onNext: (Boolean) -> Unit) {
    val context = LocalContext.current
    val canUseHints = guided && task.canUseHints
    val construction = task.construction
    if (construction != null) {
        val model = if (task.subject == "暴" || construction.parts.any { it.length > 1 }) rememberHanzi(task.subject) else null
        Text(task.type.title, style = MaterialTheme.typography.titleMedium)
        val followUp = remember(task) { drills.afterConstruction(task) }
        HanziConstructor(construction, resources.lexicon.clue(task.subject), Modifier.weight(1f), model, resources.graph[task.subject],
            actionLabel = if (followUp.inPlace) "Восстановить компонент" else "Написать по памяти", onComplete = { firstTry ->
            onResult(SignResult(task.subject, HanziSkill.Structure, firstTry = firstTry))
            onPractice(listOf(followUp))
            onNext(true)
        }, onSkip = { onNext(false) })
        return
    }
    val comparison = task.contrast
    if (task.type == HanziDrillType.Compare && comparison != null) {
        val followUp = remember(task, drills) { drills.afterComparison(task) }
        Text(task.type.title, style = MaterialTheme.typography.titleMedium)
        HanziComparison(comparison, resources.lexicon,
            if (followUp.inPlace) "Допиши компонент" else "Написать по памяти") {
            onPractice(listOf(followUp))
            onNext(true)
        }
        return
    }
    if (task.type == HanziDrillType.Study) {
        val familiar = remember(cards) { cards.flatMap { it.word.studySigns() }.toSet() }
        Text(task.type.title, style = MaterialTheme.typography.titleMedium)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (task.clue.isNotBlank()) Text(task.clue)
            SignStudyCard(task.subject, resources, drills, cards, familiar, mnemonic(task.subject)) { saveMnemonic(task.subject, it) }
            HanziAiPanel(task.subject, resources, drills, cards, familiar, profiles,
                onUse = { saveMnemonic(task.subject, it) }, inSession = true, onSentences = onPractice)
        }
        Button(onClick = { onNext(true) }, modifier = Modifier.fillMaxWidth()) { Text("Дальше") }
        return
    }
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val required = task.required
    val models by produceState<DrillModels?>(null, task) {
        try {
            val repository = HanziStrokeDataRepository.get(context, resources.lexicon.script)
            val signs = required.map { task.answer[it] }
            val candidates = withContext(Dispatchers.Default) {
                signs.distinct().associateWith { sign ->
                    writingAlternatives(task, sign, resources.lexicon.script, resources.graph, resources.profiles.keys)
                }
            }
            val loaded = repository.loadAll(signs + candidates.values.flatten())
            val targets = signs.mapNotNull(loaded::get)
            if (targets.isEmpty() || targets.size != signs.size) failed = true else {
                val other = candidates.mapValues { (_, names) -> names.mapNotNull(loaded::get) }
                value = DrillModels(targets, other)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val speaker = review?.speaker ?: remember(context) { Speaker(context) }
    DisposableEffect(speaker) { onDispose { if (review == null) speaker.close() else speaker.stop() } }
    val prepared = models
    Text(task.wordLevel?.label ?: task.type.title, style = MaterialTheme.typography.titleMedium)
    val card = task.card
    val lexical = (card ?: task.vocabulary)?.takeIf { it.id > 0 && !task.recheck }
    var showWord by remember(task) { mutableStateOf(false) }
    if (showWord && lexical != null) {
        Text(lexical.word, fontFamily = WordFont, style = MaterialTheme.typography.headlineLarge)
        Text(listOf(lexical.reading, lexical.translation).filter(String::isNotBlank).joinToString(" · "))
        Text("Повторим слово отдельно. Оценка письма сохранена.")
        Button(onClick = { onNext(false) }) { Text("Следующее задание") }
        return
    }
    val cue by produceState(card?.translation.orEmpty(), card) {
        if (card != null && task.wordLevel == null && (card.example.isNotBlank() || resources.lexicon.script == WritingScript.JAPANESE)) {
            try { value = withContext(Dispatchers.Default) { resources.lexicon.cue(card) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { value = card.translation }
        }
    }
    if (card != null) {
        val prompt = when (task.wordLevel) {
            WordLevel.Sign, WordLevel.Reading -> listOf(card.reading, card.translation).filter(String::isNotBlank).joinToString(" · ")
            WordLevel.Context -> card.exampleTranslation.takeIf { card.word !in it }.orEmpty()
            WordLevel.Meaning -> card.translation
            null -> cue
        }
        if (prompt.isNotBlank()) Text(prompt, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        val cloze = when (task.wordLevel) {
            WordLevel.Context -> task.clue
            null -> WritingExercise.cloze(card.example, card.word, card.language)
            else -> null
        }
        cloze?.let {
            Text(it, modifier = Modifier.fillMaxWidth(), fontFamily = WordFont, textAlign = TextAlign.Center,
                maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
    if (prepared == null) {
        if (failed && card != null) {
            val handwritingUnavailable = resources.lexicon.script == WritingScript.CHINESE &&
                WritingScript.CHINESE.wordAnswer(card.word)?.first?.any {
                    profiles[it]?.goal != HanziGoal.Recognize && (task.answer.isNotEmpty() || resources.graph[it] == null)
                } == true
            if (handwritingUnavailable) {
                Text("Нет образца для проверки письма. Можно ввести слово без оценки или пропустить его.",
                    style = MaterialTheme.typography.bodySmall)
            }
            TypedSavedWord(card, speaker, review?.autoSpeech ?: AutoSpeechMode.OFF,
                onWordResult.takeUnless { handwritingUnavailable }, onNext)
        } else if (failed) {
            Text("Для этого задания не удалось загрузить черты.")
            TextButton(onClick = { onNext(false) }) { Text("Следующее задание") }
        } else CircularProgressIndicator()
        return
    }
    // position indexes the signs to write (task.required), not every sign of the word.
    var position by remember { mutableIntStateOf(0) }
    val timed = task.type == HanziDrillType.Copy || task.type == HanziDrillType.PartAlone
    var showing by remember { mutableStateOf(timed || task.type == HanziDrillType.Order) }
    var seconds by remember { mutableIntStateOf(3) }
    var results by remember { mutableStateOf<List<DrillOutcome>?>(null) }
    var checking by remember { mutableStateOf(false) }
    var guideNotice by remember { mutableStateOf(false) }
    var inkFailed by remember { mutableStateOf(false) }
    var tracing by remember { mutableStateOf(false) }
    var showOrder by remember { mutableStateOf(false) }
    val drafts = remember(task) { List(required.size) { FreeInk() } }
    val hints = remember { mutableStateMapOf<Int, HanziHint>() }
    val confirmed = remember { mutableStateMapOf<Int, DrillOutcome>() }
    val graded = remember { mutableSetOf<String>() }
    var usedAudioCue by remember { mutableStateOf(false) }
    val corrected = remember { mutableSetOf<Int>() }
    val editingAgain = remember { mutableSetOf<Int>() }
    val forgotten = remember { mutableSetOf<Int>() }
    val data = prepared.answers[position]
    val layoutPart = task.part.takeIf { task.inPlace }
    val structure = resources.graph[data.character]
    val strokes = (task.region?.strokes ?: task.stroke?.let(::listOf) ?: layoutPart?.let { structure?.strokesFor(it) }).orEmpty()
        .filter { it in data.medians.indices }
    val localized = layoutPart != null || task.stroke != null
    val guide = (if (localized) data.medians.indices.filterNot { it in strokes }.toSet() else emptySet()) +
        hints[position]?.strokes.orEmpty()
    val palette = componentColors()
    val guideColors = if (localized) guide.associateWith { MaterialTheme.colorScheme.onSurfaceVariant }
    else guide.mapNotNull { index -> structure?.strokeComponents?.getOrNull(index)?.let {
        index to palette[it % palette.size].copy(alpha = 0.38f)
    } }.toMap()
    val clue = when (task.type) {
        HanziDrillType.WordAudio -> listOf("Прослушай слово и напиши его", task.clue).filter(String::isNotBlank).joinToString("\n")
        HanziDrillType.SentenceAudio -> "Запиши услышанное предложение"
        HanziDrillType.ContextAudio -> task.clue
        HanziDrillType.Memory, HanziDrillType.Contrast, HanziDrillType.Copy, HanziDrillType.Order ->
            task.clue.ifBlank { resources.lexicon.clue(task.subject).ifBlank { "Напиши знак по памяти" } }
        HanziDrillType.MissingPart, HanziDrillType.Layout -> {
            val part = task.region?.ids ?: structure?.parts?.getOrNull(layoutPart ?: -1)?.ids.orEmpty()
            val label = if (task.subject == "暴" && part == "水") "нижнюю часть (5 черт)" else part
            "Напиши только $label в выделенной области. Готовые черты обводить не нужно."
        }
        HanziDrillType.Add -> listOf(resources.lexicon.clue(task.subject), task.clue, "Напиши получившийся знак")
            .filter(String::isNotBlank).joinToString("\n")
        HanziDrillType.PartAlone -> if (showing) task.clue else "Напиши компонент по памяти"
        HanziDrillType.Radical -> "${task.clue}\nНапиши этот ключ"
        HanziDrillType.KeyFamily -> "${task.clue}\nНапиши знаки по значениям"
        else -> task.clue
    }
    if (showing && timed) LaunchedEffect(seconds) {
        delay(seconds * 1000L)
        showing = false
    }
    val sentence = task.sentence
    if (sentence != null) {
        val passed = results?.getOrNull(position)?.check?.passed == true
        val revealed = passed || hints[position]?.level == HanziHintLevel.Full
        Text(if (revealed) sentence.sentence else sentence.masked,
            modifier = Modifier.fillMaxWidth().heightIn(max = 110.dp).verticalScroll(rememberScrollState()),
            fontFamily = WordFont, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        if (sentence.meaning.isNotBlank()) Text(sentence.meaning, Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        sentence.bookTitle?.takeIf { revealed || task.subject !in it }?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (passed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { speaker.speak(sentence.sentence, resources.lexicon.script.languageTag) },
                enabled = speaker.ready) { Text("Прослушать") }
            if (openPassage != null) TextButton(onClick = openPassage) { Text("Читать в книге") }
        }
    } else if (card == null && clue.isNotBlank()) Text(clue, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    if (card != null && results == null && !showing) {
        TextButton(onClick = {
            speaker.speak(card.word, card.language)
            if (task.wordLevel == WordLevel.Context || task.wordLevel == WordLevel.Meaning) usedAudioCue = true
        }, enabled = speaker.ready) {
            Text(if (usedAudioCue) "Повторить подсказку" else "Прослушать слово")
        }
    }
    if (task.audio != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { speaker.speak(task.audio, resources.lexicon.script.languageTag) }, enabled = speaker.ready) { Text("Прослушать") }
            if (task.contextAudio != null) OutlinedButton(onClick = { speaker.speak(task.contextAudio, resources.lexicon.script.languageTag) }, enabled = speaker.ready) {
                Text("Контекст")
            }
        }
        if (speaker.message.isNotBlank()) Text(speaker.message, style = MaterialTheme.typography.bodySmall)
    }
    if (showing) {
        if (timed) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(3, 5, 8).forEach { time ->
                    FilterChip(selected = seconds == time, onClick = { seconds = time }, label = { Text("$time с") })
                }
            }
        }
        PadArea(Modifier.weight(1f).fillMaxWidth()) { modifier ->
            if (task.type == HanziDrillType.Order ||
                task.type == HanziDrillType.PartAlone && structure?.parts?.isEmpty() == true)
                StrokeOrderAnimation(data.character, modifier)
            else {
                val color = MaterialTheme.colorScheme.onSurface
                HanziDiagram(data, modifier) { color }
            }
        }
        Button(onClick = { showing = false }) { Text("Скрыть образец") }
        return
    }
    val allPassed = results?.all { it.check.passed && !it.skipped } == true
    if (task.answer.size > 1) WordCells(task, required, position, revealed = allPassed || !canUseHints && results != null)
    val outcome = results?.getOrNull(position)
    val result = outcome?.check
    val ink = drafts[position]
    fun grade(comparisons: List<DrillOutcome>) {
        val bySign = comparisons.indices.filterNot { comparisons[it].skipped }.groupBy {
            when {
                card != null || task.type.skill == HanziSkill.Dictation || task.type == HanziDrillType.KeyFamily -> task.answer[required[it]]
                task.type.component -> task.answer.first()
                else -> task.subject
            }
        }
        for ((sign, indices) in bySign) {
            val practiceOnly = !graded.add(sign)
            val changed = if (practiceOnly) indices.filter { it in editingAgain } else indices
            if (changed.isEmpty()) continue
            val i = changed.firstOrNull { !comparisons[it].check.correctForm }
                ?: changed.firstOrNull { !comparisons[it].check.passed } ?: changed.first()
            val (result, similar) = comparisons[i]
            if ((timed || task.type == HanziDrillType.Order) && result.passed) continue
            val entry = resources.graph[sign]
            val part = when {
                result.issue == HandwritingIssue.Confusion -> drills.compare(sign, similar)?.part
                !localized && result.issue == HandwritingIssue.Shape -> result.affectedPart(entry)
                !localized && result.issue == HandwritingIssue.Missing -> result.missingComponent
                !localized && result.issue == HandwritingIssue.Layout -> result.drift?.component
                else -> task.part
            }
            // A small shift in the supplied writing box is advice, not a recurring weakness.
            val remark = if (result.issue == HandwritingIssue.Order) HandwritingIssue.Order else result.remarks.firstOrNull {
                !(localized && result.passed && it == HandwritingIssue.Layout && resources.lexicon.script == WritingScript.CHINESE)
            }
            val remarkPart = if (remark == HandwritingIssue.Layout && layoutPart == null) result.drift?.component else null
            val region = if (localized) task.region else if (result.issue == HandwritingIssue.Missing ||
                result.issue == HandwritingIssue.Shape) entry?.affectedRegion(result.matching) else null
            val component = region?.ids ?: entry?.parts?.getOrNull(part ?: remarkPart ?: -1)?.takeIf { it.isKnown }?.ids
            // A representative stroke disambiguates identical components (left and right 习 in 羽).
            val repeated = component != null && entry != null &&
                (entry.parts.count { it.ids == component } > 1 || entry.regions.count { it.ids == component } > 1)
            val stroke = if (repeated && part != null) region?.strokes?.firstOrNull() ?: entry?.strokesFor(part)?.firstOrNull()
                else if (localized) null else result.singleMissingStroke(prepared.answers[i].medians.size)
            onResult(SignResult(sign, task.type.skill, result.issue.takeUnless { result.correctForm }, component, similar, remark,
                task.modelWasShown || indices.any { it in hints }, stroke,
                orderCorrect = if (result.correctForm) result.issue != HandwritingIssue.Order && HandwritingIssue.Order !in result.remarks else null,
                uncertain = result.unclassified, practiceOnly = practiceOnly))
        }
        editingAgain.clear()
        if (card != null && !usedAudioCue && comparisons.none { it.skipped || it.check.unclassified }) {
            onWordResult(comparisons.all { it.check.correctForm } && hints.isEmpty() && corrected.isEmpty())
        }
        comparisons.forEachIndexed { index, outcome -> if (outcome.check.passed) confirmed[index] = outcome }
        results = comparisons
        position = comparisons.indexOfFirst { !it.skipped && !it.check.passed }.takeIf { it >= 0 }
            ?: comparisons.indexOfFirst { it.skipped }.coerceAtLeast(0)
    }
    fun checkAnswers() {
        if (checking || results != null) return
        checking = true
        val handwriting = drafts.map { it.strokes.toList() }
        val omitted = forgotten.toSet()
        scope.launch {
            val comparisons = withContext(Dispatchers.Default) {
                prepared.answers.mapIndexed { i, model ->
                    if (i in omitted || handwriting[i].isEmpty()) {
                        return@mapIndexed DrillOutcome(HandwritingCheck(HandwritingIssue.Recall), skipped = i !in omitted)
                    }
                    val entry = resources.graph[model.character]
                    val components = entry?.strokeComponents.orEmpty()
                    val genuine = if (localized) WholeHanziMatcher.checkPart(handwriting[i], model.medians, strokes, components, entry?.walkBendIndex)
                        else WholeHanziMatcher.check(handwriting[i], model.medians, components = components, walkBendIndex = entry?.walkBendIndex)
                    val similar = writingConfusion(model, handwriting[i], genuine, prepared.similar[model.character].orEmpty(),
                        resources.lexicon.script)
                    DrillOutcome(if (similar != null) genuine.copy(issue = HandwritingIssue.Confusion,
                        remarks = emptyList(), missingComponent = null) else genuine.judged(strict), similar)
                }
            }
            if (localized && comparisons.singleOrNull()?.check?.guideOnly == true) {
                ink.clear()
                guideNotice = true
                checking = false
                return@launch
            }
            guideNotice = false
            grade(comparisons)
            inkFailed = !withContext(Dispatchers.IO) {
                runCatching { handwriting.forEachIndexed { i, drawing ->
                    if (task.type.skill != HanziSkill.Structure) store.rememberInk(task.answer[required[i]], drawing)
                } }.isSuccess
            }
            checking = false
        }
    }
    fun forget() {
        if (checking || results != null || position in confirmed) return
        forgotten += position
        if (position < drafts.lastIndex) {
            position++
        } else checkAnswers()
    }
    fun askHint() {
        val index = position
        if (!canUseHints || index in confirmed || checking || hints[index]?.level == HanziHintLevel.Full) return
        val strokes = ink.strokes.toList()
        val entry = resources.graph[data.character]
        checking = true
        scope.launch {
            try {
                val check = result ?: withContext(Dispatchers.Default) {
                    WholeHanziMatcher.check(strokes, data.medians, components = entry?.strokeComponents.orEmpty(),
                        walkBendIndex = entry?.walkBendIndex)
                }
                val partIndex = check.missingComponent ?: weakPart(data.character)
                    ?.takeIf { check.issue == HandwritingIssue.Recall }
                    ?.let { name -> drills.targetedPart(data.character, name, profiles[data.character]?.correction?.stroke)?.part }
                val region = entry?.affectedRegion(check.matching) ?: if (check.issue == HandwritingIssue.Recall)
                    drills.targetedPart(data.character, weakPart(data.character), profiles[data.character]?.correction?.stroke)?.region
                else null
                val component = region?.let { it.ids to it.strokes.toSet() } ?: partIndex?.let { i ->
                    val strokesForPart = entry?.strokesFor(i).orEmpty().filter { it in data.medians.indices }.toSet()
                    entry?.parts?.getOrNull(i)?.takeIf { it.isKnown && strokesForPart.isNotEmpty() }?.ids?.let { it to strokesForPart }
                }
                val shape = entry?.structure?.let { "${it.operator} · ${it.label}" }
                val meaning = entry?.roles?.let { roles ->
                    drills.meaning(roles.semantic)?.let { "Смысловая подсказка · $it" }
                        ?: resources.lexicon.reading(roles.phonetic)?.takeIf(String::isNotBlank)?.let { "Фонетическая подсказка · $it" }
                } ?: resources.lexicon.clue(data.character).takeIf(String::isNotBlank)
                val formula = mnemonic(data.character)?.let { "Ассоциация · $it" }
                val hint = nextHanziHint(hints[index]?.level, shape, formula ?: meaning, component, data.medians.size, check)
                if (hint != null) {
                    if (hint.level == HanziHintLevel.Component) component?.first?.let(onComponentHint)
                    hints[index] = hint
                    onHint(data.character, task.type.skill)
                    results = null
                }
            } finally { checking = false }
        }
    }
    hints[position]?.let { hint ->
        Text("Подсказка ${hint.level.ordinal + 1}/${HanziHintLevel.entries.size} · ${hint.text}",
            style = MaterialTheme.typography.bodySmall)
    }
    if (tracing) {
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            WritingTraceInput(prepared.answers)
        }
    } else PadArea(Modifier.weight(1f).fillMaxWidth()) { modifier ->
        FreeHanziPad(ink, modifier, enabled = result == null && !checking && position !in confirmed,
            guide = data, shownStrokes = guide, guideColors = guideColors, target = strokes)
    }
    if (guideNotice && ink.strokes.isEmpty()) {
        Text("Готовая часть уже на месте. Впиши недостающие черты в цветную область.", style = MaterialTheme.typography.bodySmall)
    }
    if (outcome?.skipped == true) {
        Text("Знак пропущен · без оценки", style = MaterialTheme.typography.bodyMedium)
    } else if (result != null && !tracing) {
        if (card != null && allPassed) SavedWordAnswer(card, speaker, review?.autoSpeech ?: AutoSpeechMode.OFF)
        val entry = resources.graph[data.character]
        val targetParts = if (localized) strokes else data.medians.indices.toList()
        val contrast = outcome.similar?.let { drills.compare(data.character, it)?.contrast }
        val missing = when {
            contrast != null -> contrast.marks[data.character].orEmpty()
            result.issue == HandwritingIssue.Layout && !localized -> result.drift?.let { entry?.strokesFor(it.component) }.orEmpty().toSet()
            result.matching.isNotEmpty() && result.issue in setOf(HandwritingIssue.Missing, HandwritingIssue.Shape) ->
                targetParts.filterIndexed { i, _ -> i !in result.matching }.toSet()
            else -> emptySet()
        }
        val scheme = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HanziDiagram(data, Modifier.size(66.dp)) { index -> if (index in missing) scheme.error else scheme.onSurface }
            Column(Modifier.weight(1f)) {
                Text("${data.character} · ${resources.lexicon.clue(data.character)}", style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                val names = if (layoutPart != null) listOfNotNull(entry?.parts?.getOrNull(layoutPart)?.ids)
                    else entry?.parts?.map { it.ids }.orEmpty()
                val notes = result.remarks.map { remark ->
                    when (remark) {
                        HandwritingIssue.Layout -> layoutAdvice(result.drift, names) ?: "Сверь пропорции компонентов с образцом"
                        else -> remark.label
                    }
                }
                Text(when {
                    contrast != null -> contrast.difference ?: "Похоже на ${outcome.similar}. Сравни с образцом."
                    result.issue == HandwritingIssue.Layout -> layoutAdvice(result.drift, names) ?: "Сравни расположение частей"
                    result.issue == HandwritingIssue.Missing && missing.size == 1 -> "Пропущена черта №${missing.first() + 1}"
                    result.issue == HandwritingIssue.Missing && !localized && entry?.affectedRegion(result.matching) != null ->
                        "Проверь компонент ${entry.affectedRegion(result.matching)?.ids}"
                    result.issue == HandwritingIssue.Missing && result.missingComponent != null ->
                        "Проверь компонент ${names.getOrNull(result.missingComponent).orEmpty()}"
                    result.issue == HandwritingIssue.Shape && missing.size == 1 &&
                        entry?.walkBendIndex == missing.single() -> "В 辶 начни вправо, поверни вниз и плавно выведи черту вправо."
                    result.issue == HandwritingIssue.Shape && missing.isNotEmpty() -> "Сверь выделенные черты с образцом"
                    result.issue == HandwritingIssue.Order -> "Форма верная. Исправь порядок или направление черт."
                    result.issue == HandwritingIssue.Shape -> "Почерк не удалось распознать. Сравни с образцом."
                    result.issue != null -> result.issue.label
                    position in corrected -> "Исправлено · тренировочная попытка"
                    task.recoveryTargets.isNotEmpty() && position !in hints -> "Верно · повтор без новой оценки"
                    usedAudioCue -> "Верно с озвучкой · уровень слова сохранён"
                    position in hints -> "Написано с подсказкой"
                    task.modelWasShown -> "Верно после сравнения"
                    notes.isEmpty() -> "Верно"
                    else -> "Засчитано"
                }, style = MaterialTheme.typography.bodyMedium,
                    color = if (result.passed) scheme.primary else scheme.error)
                notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (HandwritingIssue.Order in result.remarks || result.issue == HandwritingIssue.Order) {
            TextButton(onClick = { showOrder = !showOrder }) { Text(if (showOrder) "Скрыть порядок черт" else "Показать порядок черт") }
            if (showOrder) StrokeOrderAnimation(data.character, Modifier.size(120.dp))
        }
        if (task.contrast != null && result.issue != null) task.contrast.difference?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (inkFailed) Text("Не удалось сохранить образец почерка", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (position > 0 && !tracing) TextButton(onClick = {
            position--
            if (results == null) forgotten.remove(position)
        }, enabled = !checking) { Text("Предыдущий знак") }
        if (result != null && position < drafts.lastIndex && !tracing) TextButton(onClick = { position++ }) { Text("Следующий знак") }
        if (result == null && position !in confirmed) {
            TextButton(onClick = { ink.strokes.removeLastOrNull() }, enabled = ink.strokes.isNotEmpty() && !checking) { Text("Отменить черту") }
            TextButton(onClick = { ink.clear() }, enabled = ink.strokes.isNotEmpty() && !checking) { Text("Очистить") }
        }
        // After a miss the sign can be traced over its model; this is practice only and is not graded.
        if (guided && !canUseHints && results?.any { !it.skipped && !it.check.passed } == true && !localized) {
            TextButton(onClick = { tracing = !tracing }) { Text(if (tracing) "Мой ответ" else "Обвести образец") }
        }
        val action = recovery(data.character)
        if (result != null && !result.passed && !tracing && guided && action in setOf(Recovery.Relearn, Recovery.Defer)) {
            Text(if (action == Recovery.Defer) "Отложим знак до следующего занятия." else "Вернёмся к разбору знака.",
                style = MaterialTheme.typography.bodySmall)
        } else if (result != null && !result.passed && !tracing && (guided || result.issue == HandwritingIssue.Order) &&
            (resources.lexicon.script != WritingScript.CHINESE || position !in corrected)) {
            OutlinedButton(enabled = !checking, onClick = {
                forgotten.remove(position)
                editingAgain += position
                if (!outcome.skipped) corrected += position
                if (result.issue != HandwritingIssue.Missing) ink.clear()
                results = null
                showOrder = false
            }) {
                Text(if (outcome.skipped) "Написать знак" else "Исправить сейчас")
            }
        }
        if (onDefer != null && result != null && !result.passed && !outcome.skipped && !tracing && action != Recovery.Defer) {
            TextButton(onClick = onDefer, enabled = !checking) { Text("Отложить знак до следующего занятия") }
        }
        if (canUseHints && result == null && position !in confirmed && hints[position]?.level != HanziHintLevel.Full) {
            TextButton(onClick = ::askHint, enabled = !checking) {
                Text(if (position in hints) "Следующая подсказка" else "Подсказка")
            }
            val formula = mnemonic(data.character)
            if (formula != null && (hints[position]?.level ?: HanziHintLevel.Structure) < HanziHintLevel.Meaning) {
                TextButton(enabled = !checking, onClick = {
                    hints[position] = HanziHint(HanziHintLevel.Meaning, "Ассоциация · $formula")
                    onHint(data.character, task.type.skill)
                }) { Text("Показать, как запомнить") }
            }
        }
    }
    if (lexical != null && results == null && !showing && graded.isEmpty() && hints.isEmpty() && forgotten.isEmpty()) {
        TextButton(enabled = !checking, onClick = {
            if (!showWord) {
                showWord = true
                onLexicalMiss(lexical)
            }
        }) { Text("Не вспомнил слово") }
    }
    val forgetLabel = if (lexical != null) "Забыл написание" else "Не вспомнил"
    if (results != null) {
        Button(onClick = { onNext(results.orEmpty().any { !it.skipped }) }, modifier = Modifier.fillMaxWidth()) {
            Text("Следующее задание")
        }
    } else if (position < drafts.lastIndex) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = ::forget, enabled = !checking && position !in confirmed) { Text(forgetLabel) }
            if (ink.strokes.isEmpty()) OutlinedButton(onClick = { position++ }, enabled = !checking,
                modifier = Modifier.weight(1f)) { Text("Пропустить знак") }
            else Button(onClick = { position++ }, enabled = !checking, modifier = Modifier.weight(1f)) { Text("Следующий знак") }
        }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = ::forget, enabled = !checking && position !in confirmed) { Text(forgetLabel) }
        if (ink.strokes.isEmpty()) OutlinedButton(onClick = {
            if (drafts.all { it.strokes.isEmpty() } && forgotten.isEmpty()) onNext(false) else checkAnswers()
        }, enabled = !checking, modifier = Modifier.weight(1f)) { Text("Пропустить знак") }
        else Button(onClick = ::checkAnswers, enabled = !checking, modifier = Modifier.weight(1f)) {
            Text(if (checking) "Проверяю…" else "Проверить")
        }
    }
}

/** The word as a row of cells: signs to recognise are shown, signs to write stay empty until checked. */
@Composable
private fun WordCells(task: HanziDrill, required: List<Int>, position: Int, revealed: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        task.answer.forEachIndexed { index, sign ->
            val written = required.indexOf(index)
            Surface(shape = RoundedCornerShape(6.dp), color = when {
                written == position -> scheme.primaryContainer
                written < 0 -> scheme.surface
                else -> scheme.surfaceVariant
            }) {
                Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                    Text(if (written < 0 || revealed) sign else "", fontFamily = WordFont,
                        color = if (written < 0) scheme.onSurfaceVariant else scheme.onSurface)
                }
            }
        }
        if (task.given.isNotEmpty()) Text("  серые знаки достаточно узнавать", style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant)
    }
}

@Composable
private fun TypedSavedWord(card: WordCard, speaker: Speaker, autoSpeech: AutoSpeechMode,
    onWordResult: ((Boolean) -> Unit)?, onNext: (Boolean) -> Unit) {
    var answer by remember(card.id) { mutableStateOf("") }
    var checked by remember(card.id) { mutableStateOf<Boolean?>(null) }
    val focus = LocalFocusManager.current
    fun submit(remembered: Boolean) {
        if (checked != null) return
        checked = remembered
        focus.clearFocus()
        onWordResult?.invoke(remembered)
    }
    if (checked == null) {
        OutlinedTextField(answer, { answer = it }, singleLine = true, label = { Text("Введи слово") },
            modifier = Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onWordResult == null) TextButton(onClick = { onNext(false) }) { Text("Пропустить") }
            TextButton(onClick = { submit(false) }) { Text("Не вспомнил") }
            Button(enabled = answer.isNotBlank(), onClick = { submit(WritingExercise.matches(answer, card.word)) }) {
                Text("Проверить")
            }
        }
    } else {
        SavedWordAnswer(card, speaker, autoSpeech)
        Text(if (checked == true) "Верно" else "Правильный ответ")
        Button(onClick = { onNext(true) }) { Text("Следующее задание") }
    }
}

@Composable
private fun SavedWordAnswer(card: WordCard, speaker: Speaker, autoSpeech: AutoSpeechMode) {
    LaunchedEffect(card.id, speaker.ready, autoSpeech) {
        if (speaker.ready) speaker.speakAutomatically(card.word, card.example, card.language, autoSpeech)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(card.word, fontFamily = WordFont, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = { speaker.speak(card.word, card.language) }, enabled = speaker.ready) { Text("Слово") }
        if (card.example.isNotBlank()) TextButton(
            onClick = { speaker.speak(card.example, card.language) }, enabled = speaker.ready,
        ) { Text("Фраза") }
    }
    if (speaker.message.isNotBlank()) Text(speaker.message, style = MaterialTheme.typography.bodySmall)
}

package com.hanreader.app.writing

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
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import com.hanreader.app.WordFont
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
    val radicals: HanziRadicals = HanziRadicals.EMPTY, val parts: Map<String, HanziPartProgress> = emptyMap())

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
    onClose: () -> Unit,
) {
    CompositionLocalProvider(LocalWritingScript provides script) {
        HanziStudyContent(initialSign, cards, wordReview, script, onClose)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HanziStudyContent(
    initialSign: String?,
    cards: List<WordCard>,
    wordReview: HanziWordReview?,
    script: WritingScript,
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
                withContext(Dispatchers.IO) { store.all() }, HanziRadicals.load(context, script), withContext(Dispatchers.IO) { store.parts() })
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
    val candidates = remember(cards, snapshot, initialSign) { (listOfNotNull(initialSign) + savedSignOrder(cards, snapshot)).distinct() }
    var sign by remember(initialSign) { mutableStateOf(initialSign ?: candidates.firstOrNull().orEmpty()) }
    var findSign by remember { mutableStateOf("") }
    var queue by remember { mutableStateOf<List<HanziDrill>>(emptyList()) }
    var running by remember { mutableStateOf(false) }
    var adaptive by remember { mutableStateOf(false) }
    var showRadicals by remember { mutableStateOf(false) }
    var showKana by remember { mutableStateOf(false) }
    val addedCorrections = remember { mutableSetOf<Pair<String, HanziSkill>>() }
    var completed by remember { mutableIntStateOf(0) }
    var sequence by remember { mutableIntStateOf(0) }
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
    fun recordPart(part: String, passed: Boolean, sign: String?, now: Long) =
        savePart(part, (parts[part] ?: HanziPartProgress()).record(passed, sign, now))
    fun start(tasks: List<HanziDrill>, daily: Boolean = false) {
        if (tasks.isEmpty() && !daily) return
        focus.clearFocus()
        queue = tasks.distinct()
        completed = 0
        sequence++
        running = true
        adaptive = daily
        addedCorrections.clear()
    }
    LaunchedEffect(loaded, wordReview != null) {
        if (wordReview != null) start(drills.writingSession(wordReview.due, profiles, cards, System.currentTimeMillis(), parts), daily = true)
    }
    fun back() { if (running && wordReview == null) { running = false; queue = emptyList() } else onClose() }
    BackHandler { back() }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (running || wordReview != null) "Письмо" else if (script == WritingScript.JAPANESE) "Кандзи и кана" else "Иероглифы", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = ::back) { Text(if (running && wordReview == null) "К знакам" else "Закрыть") }
            }
            if (running) {
                val task = queue.firstOrNull()
                if (task == null) {
                    Text(if (completed == 0) "Сегодня нет заданий на письмо" else "Выполнено заданий: $completed",
                        style = MaterialTheme.typography.titleMedium)
                    Button(onClick = ::back) { Text(if (wordReview == null) "К знакам" else "Готово") }
                } else key(sequence) {
                    val turn = sequence
                    val mistakes = remember { mutableMapOf<String, HanziMistake>() }
                    val recalled = remember { mutableSetOf<String>() }
                    var wordRemembered by remember { mutableStateOf<Boolean?>(null) }
                    val requested = remember { mutableStateListOf<HanziDrill>() }
                    Text("Выполнено $completed · осталось ${queue.size}", style = MaterialTheme.typography.bodySmall)
                    DrillView(task, loaded, store, wordReview, drills, cards,
                        ladder = { s -> drills.ladder(s, profiles[s] ?: HanziProfile(), parts, System.currentTimeMillis()) },
                        onPractice = { tasks -> requested.addAll(tasks.filter { it !in requested }) },
                        onResult = result@{ key, skill, issue, part, similar, remark ->
                        val now = System.currentTimeMillis()
                        // A component exercise rates the component; the sign it came from is only where it was missed.
                        if (task.type.component) {
                            recordPart(key, issue == null, task.subject.takeIf { it != key }, now)
                            return@result
                        }
                        if (issue != null) mistakes[key] = HanziMistake(issue, skill, part, similar, now)
                        else if (skill == HanziSkill.Memory) recalled += key
                        save(key, (profiles[key] ?: HanziProfile()).record(skill, issue, part, similar, now, remark))
                        when {
                            task.inPlace && part != null -> recordPart(part, issue == null, key, now)
                            part != null && issue == HandwritingIssue.Missing -> recordPart(part, false, key, now)
                            issue == null && skill == HanziSkill.Memory -> loaded.graph[key]?.parts?.forEach { p ->
                                parts[p.ids]?.let { savePart(p.ids, it.written(key)) }
                            }
                        }
                        if (task.type == HanziDrillType.KeyFamily && issue == null) recordPart(task.subject, true, null, now)
                    }, onWordResult = { remembered ->
                        if (wordRemembered == null) {
                            wordRemembered = remembered
                            if (!task.recheck) task.card?.let { wordReview?.onGrade?.invoke(it, remembered) }
                        }
                    }, onNext = nextTask@{ checked ->
                        if (sequence != turn) return@nextTask
                        val next = queue.drop(1).filterNot {
                            it.subject in recalled && it.type in setOf(HanziDrillType.Memory, HanziDrillType.Copy)
                        }.toMutableList()
                        // Practice the user asked for comes right away, before the planned tasks.
                        if (checked) next.addAll(0, requested.filter { it !in next && it != task })
                        val corrections = mutableListOf<HanziDrill>()
                        if (checked && adaptive) {
                            val allowed = writingTargets(profiles, cards) + task.answer.filter { profiles[it]?.goal != HanziGoal.Recognize }
                            for ((key, mistake) in mistakes) if (task.card != null || addedCorrections.add(key to mistake.skill)) {
                                if (key in allowed) corrections += drills.corrections(key, mistake, cards, allowed).filter { it != task }
                                if (corrections.size >= 2) break
                            }
                        }
                        // A copied sign comes back from memory a few tasks later; only that attempt counts.
                        if (checked && task.type == HanziDrillType.Copy) {
                            val memory = HanziDrill(HanziDrillType.Memory, task.subject)
                            if (memory !in next) next.add(minOf(3, next.size), memory)
                        }
                        if (checked) completed++
                        queue = if (task.card != null && wordRemembered != null) {
                            drills.afterWord(task, next, wordRemembered == true, corrections)
                        } else next.apply { addAll(minOf(1, size), corrections.distinct().filter { it !in this }.take(2)) }
                        sequence++
                    })
                }
            } else if (wordReview == null) {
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
                    val source = parts[part]?.misses?.firstOrNull { loaded.graph[it]?.parts?.any { p -> p.ids == part } == true }
                    val index = source?.let { loaded.graph[it]?.parts?.indexOfFirst { p -> p.ids == part } } ?: -1
                    val tasks = if (source == null) emptyList() else drills.partPractice(source, index) + listOfNotNull(drills.transfer(part, source))
                    if (tasks.isNotEmpty()) start(tasks) else source?.let { sign = it; showRadicals = false }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = showRadicals, onClick = { showRadicals = !showRadicals; showKana = false; focus.clearFocus() },
                        label = { Text("Мои ключи") })
                    if (script == WritingScript.JAPANESE) FilterChip(selected = showKana,
                        onClick = { showKana = !showKana; showRadicals = false; focus.clearFocus() }, label = { Text("Кана") })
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
                        ProfilePanel(sign, profile, store, cards, onAnalyze = {
                            start(drills.ladder(sign, profile, parts, System.currentTimeMillis()))
                        }) { updated -> save(sign, updated) }
                        HanziAiPanel(sign, loaded, drills, cards, familiar, onSentences = { start(it) })
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { start(listOf(HanziDrill(HanziDrillType.Memory, sign))) }) { Text("По памяти") }
                            OutlinedButton(onClick = { start(listOf(HanziDrill(HanziDrillType.Copy, sign))) }) { Text("Запомнить форму") }
                            val componentTasks = remember(drills, sign) { drills.components(sign) + listOfNotNull(drills.assemble(sign)) }
                            if (componentTasks.isNotEmpty()) OutlinedButton(onClick = { start(componentTasks) }) { Text("Компоненты") }
                            val positions = remember(drills, sign) { drills.positions(sign).ifEmpty { listOfNotNull(drills.layout(sign)) } }
                            if (positions.isNotEmpty()) OutlinedButton(onClick = { start(positions) }) { Text("Положение компонентов") }
                            val contrast = drills.contrast(sign)
                            if (contrast.isNotEmpty()) OutlinedButton(onClick = { start(contrast) }) { Text("Похожие знаки") }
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
                                        val tasks = if (word.word == sign) listOf(HanziDrill(HanziDrillType.Memory, sign, clue = word.translation))
                                        else drills.wordUse(sign, listOf(word))
                                        start(tasks)
                                    }) { Text("${word.word} · ${word.translation}", textAlign = TextAlign.Start) }
                                }
                            }
                        }
                    }
                }
            } else CircularProgressIndicator()
        }
    }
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
    onAnalyze: () -> Unit, onChange: (HanziProfile) -> Unit) {
    val now = System.currentTimeMillis()
    Text("Профиль знака", style = MaterialTheme.typography.titleMedium)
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
private fun SignStudyCard(sign: String, resources: StudyResources, drills: HanziDrills, cards: List<WordCard>, familiar: Set<String>) {
    val entry = resources.graph[sign]
    val model = rememberHanzi(sign)
    Text(listOf(sign, resources.lexicon.clue(sign)).filter(String::isNotBlank).joinToString("  ·  "),
        style = MaterialTheme.typography.headlineSmall, fontFamily = WordFont)
    val colors = componentColors()
    if (model != null) {
        val ink = MaterialTheme.colorScheme.onSurface
        val map = entry?.strokeComponents?.takeIf { it.size == model.medians.size }.orEmpty()
        HanziDiagram(model, Modifier.size(140.dp)) { index -> map.getOrNull(index)?.let { colors[it % colors.size] } ?: ink }
    }
    if (entry != null) {
        Text(listOfNotNull(entry.structure?.label, entry.radical.takeIf(String::isNotBlank)?.let { radical ->
            listOfNotNull("Ключ $radical", resources.radicals[radical]?.name).joinToString(" — ")
        }).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        entry.parts.forEachIndexed { index, part ->
            val details = listOfNotNull(entry.roleOf(part.ids), if (part.isKnown) drills.meaning(part.ids) else null)
            Text("${part.ids}  " + details.joinToString(" · ").ifBlank { "—" }, color = colors[index % colors.size],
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
        words.forEach { Text("${it.word} · ${it.translation}", style = MaterialTheme.typography.bodyMedium) }
    }
    Text("Посмотри, из чего состоит знак и что он значит. Дальше — компонент отдельно, на своём месте, потом весь знак.",
        style = MaterialTheme.typography.bodySmall)
}

/**
 * DeepSeek for one sign, only on request: an explanation from the checked analysis, an optional
 * memory hint marked as invented, and dictation sentences from the user's words. Never used to grade.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HanziAiPanel(sign: String, resources: StudyResources, drills: HanziDrills, cards: List<WordCard>, familiar: Set<String>,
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
    fun payload(hint: Boolean) = HanziAi.explainPayload(sign,
        resources.lexicon.dictionaryReading(sign).orEmpty(),
        resources.lexicon.dictionaryGloss(sign).orEmpty(), entry?.structure?.label,
        entry?.radical?.takeIf(String::isNotBlank)?.let { r -> listOfNotNull(r, resources.radicals[r]?.name).joinToString(" — ") },
        known.map { HanziAiPart(it.ids, entry?.roles?.let { roles -> when (it.ids) {
            roles.semantic -> "semantic"
            roles.phonetic -> "phonetic"
            else -> null
        } }, drills.meaning(it.ids)) }, words.map { it.word }, hint, script.languageTag)
    var explanation by remember(sign, c.model) { mutableStateOf<HanziAiExplanation?>(null) }
    var loading by remember(sign) { mutableStateOf(false) }
    var error by remember(sign) { mutableStateOf<String?>(null) }
    var note by remember(sign) { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf(false) }
    val enabled = c.enabled && c.consent && c.hasKey
    LaunchedEffect(sign, c.model) {
        explanation = ai.repository.savedHanziExplanation(payload(true), partIds) ?: ai.repository.savedHanziExplanation(payload(false), partIds)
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
            Text(e.meaning, style = MaterialTheme.typography.bodyMedium)
            e.parts.forEach { (ids, text) -> Text("$ids — $text", style = MaterialTheme.typography.bodyMedium) }
            e.usage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            e.hint?.let {
                Text("Придуманная подсказка для запоминания, а не происхождение знака:", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary)
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            Text("Ответ DeepSeek может ошибаться; роли компонентов выше — из проверенной базы.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    if (explanation?.hint == null) OutlinedButton(enabled = !limited, onClick = {
                        ask { explanation = ai.repository.explainHanzi(payload(true), partIds) }
                    }) { Text("Подсказка для запоминания") }
                    if (words.isNotEmpty()) OutlinedButton(enabled = !limited, onClick = {
                        ask {
                            val allowed = familiar + sign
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
private data class DrillOutcome(val check: HandwritingCheck, val similar: String? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.DrillView(task: HanziDrill, resources: StudyResources, store: HanziProgressStore,
    review: HanziWordReview?, drills: HanziDrills, cards: List<WordCard>, ladder: (String) -> List<HanziDrill>,
    onPractice: (List<HanziDrill>) -> Unit,
    onResult: (String, HanziSkill, HandwritingIssue?, String?, String?, HandwritingIssue?) -> Unit, onWordResult: (Boolean) -> Unit,
    onNext: (Boolean) -> Unit) {
    val context = LocalContext.current
    if (task.type == HanziDrillType.Study) {
        val familiar = remember(cards) { cards.flatMap { it.word.studySigns() }.toSet() }
        Text(task.type.title, style = MaterialTheme.typography.titleMedium)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SignStudyCard(task.subject, resources, drills, cards, familiar)
            HanziAiPanel(task.subject, resources, drills, cards, familiar, inSession = true, onSentences = onPractice)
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
            val targets = signs.mapNotNull { repository.load(it) }
            if (targets.isEmpty() || targets.size != signs.size) failed = true else {
                val other = if (task.type.skill == HanziSkill.Memory) signs.distinct().associateWith { sign ->
                    val contrast = task.contrast ?: resources.lexicon.script.contrasts.firstOrNull { sign in it.signs }
                    val curated = contrast?.signs.orEmpty().filter { it != sign }
                    val candidates = (curated + resources.graph.similarCandidates(sign, resources.profiles.keys)).distinct().take(14)
                    candidates.mapNotNull { repository.load(it) }
                } else emptyMap()
                value = DrillModels(targets, other)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val speaker = review?.speaker ?: remember(context) { Speaker(context) }
    DisposableEffect(speaker) { onDispose { if (review == null) speaker.close() else speaker.stop() } }
    val prepared = models
    Text(task.type.title, style = MaterialTheme.typography.titleMedium)
    val card = task.card
    val cue by produceState(card?.translation.orEmpty(), card) {
        if (card != null && (card.example.isNotBlank() || resources.lexicon.script == WritingScript.JAPANESE)) {
            try { value = withContext(Dispatchers.Default) { resources.lexicon.cue(card) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { value = card.translation }
        }
    }
    if (card != null) {
        Text(cue, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        WritingExercise.cloze(card.example, card.word, card.language)?.let {
            Text(it, modifier = Modifier.fillMaxWidth(), fontFamily = WordFont, textAlign = TextAlign.Center,
                maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
    if (prepared == null) {
        if (failed && card != null) {
            TypedSavedWord(card, speaker, review?.autoSpeech ?: AutoSpeechMode.OFF, onWordResult, onNext)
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
    var inkFailed by remember { mutableStateOf(false) }
    var tracing by remember { mutableStateOf(false) }
    var showOrder by remember { mutableStateOf(false) }
    val drafts = remember(task) { List(required.size) { FreeInk() } }
    val data = prepared.answers[position]
    val layoutPart = task.part.takeIf { task.inPlace }
    val structure = resources.graph[task.subject]
    val strokes = layoutPart?.let { structure?.strokesFor(it) }.orEmpty().filter { it in data.medians.indices }
    val guide = if (layoutPart != null) data.medians.indices.filterNot { it in strokes }.toSet() else emptySet()
    val palette = componentColors()
    val guideColors = guide.mapNotNull { index -> structure?.strokeComponents?.getOrNull(index)?.let {
        index to palette[it % palette.size].copy(alpha = 0.38f)
    } }.toMap()
    val clue = when (task.type) {
        HanziDrillType.WordAudio -> listOf("Прослушай слово и напиши его", task.clue).filter(String::isNotBlank).joinToString("\n")
        HanziDrillType.SentenceAudio -> "Запиши услышанное предложение"
        HanziDrillType.ContextAudio -> task.clue
        HanziDrillType.Memory, HanziDrillType.Contrast, HanziDrillType.Copy, HanziDrillType.Order ->
            task.clue.ifBlank { resources.lexicon.clue(task.subject).ifBlank { "Напиши знак по памяти" } }
        HanziDrillType.MissingPart -> listOf(resources.lexicon.clue(task.subject), task.clue,
            "Допиши недостающий компонент на его место").filter(String::isNotBlank).joinToString("\n")
        HanziDrillType.Add -> listOf(resources.lexicon.clue(task.subject), task.clue, "Напиши получившийся знак")
            .filter(String::isNotBlank).joinToString("\n")
        HanziDrillType.PartAlone -> if (showing) task.clue else "${task.clue}\nНапиши компонент по памяти"
        HanziDrillType.Radical -> "${task.clue}\nНапиши этот ключ"
        HanziDrillType.KeyFamily -> "${task.clue}\nНапиши знаки по значениям"
        else -> task.clue
    }
    if (showing && timed) LaunchedEffect(seconds) {
        delay(seconds * 1000L)
        showing = false
    }
    if (card == null && clue.isNotBlank()) Text(clue, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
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
            if (task.type == HanziDrillType.Order) StrokeOrderAnimation(task.subject, modifier)
            else {
                val color = MaterialTheme.colorScheme.onSurface
                HanziDiagram(data, modifier) { color }
            }
        }
        Button(onClick = { showing = false }) { Text("Скрыть образец") }
        return
    }
    if (task.answer.size > 1) WordCells(task, required, position, revealed = results != null)
    val outcome = results?.getOrNull(position)
    val result = outcome?.check
    val ink = drafts[position]
    fun forget() {
        if (checking || results != null) return
        if (card != null) onWordResult(false)
        else {
            val signs = when {
                task.type.skill == HanziSkill.Dictation || task.type == HanziDrillType.KeyFamily -> required.map { task.answer[it] }.distinct()
                task.type.component -> listOf(task.answer.first())
                else -> listOf(task.subject)
            }
            for (sign in signs) onResult(sign, task.type.skill, HandwritingIssue.Recall, structure?.parts?.getOrNull(task.part ?: -1)?.ids, null, null)
        }
        results = required.map { DrillOutcome(HandwritingCheck(HandwritingIssue.Recall)) }
        position = 0
    }
    if (tracing) {
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            WritingTraceInput(prepared.answers)
        }
    } else PadArea(Modifier.weight(1f).fillMaxWidth()) { modifier ->
        FreeHanziPad(ink, modifier, enabled = result == null && !checking, guide = data, shownStrokes = guide, guideColors = guideColors)
    }
    if (result != null && !tracing) {
        if (card != null) SavedWordAnswer(card, speaker, review?.autoSpeech ?: AutoSpeechMode.OFF)
        val entry = resources.graph[data.character]
        val targetParts = if (layoutPart != null) strokes else data.medians.indices.toList()
        val missing = if (result.passed || result.issue == HandwritingIssue.Missing && result.matching.isEmpty()) emptySet()
            else targetParts.filterIndexed { i, _ -> i !in result.matching }.toSet()
        val scheme = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HanziDiagram(data, Modifier.size(66.dp)) { index -> if (index in missing) scheme.error else scheme.onSurface }
            Column(Modifier.weight(1f)) {
                Text("${data.character} · ${resources.lexicon.clue(data.character)}", style = MaterialTheme.typography.titleSmall)
                val names = if (layoutPart != null) listOfNotNull(entry?.parts?.getOrNull(layoutPart)?.ids)
                    else entry?.parts?.map { it.ids }.orEmpty()
                val notes = result.remarks.map { remark ->
                    when (remark) {
                        HandwritingIssue.Layout -> layoutAdvice(result.drift, names) ?: "Сверь пропорции компонентов с образцом"
                        else -> remark.label
                    }
                }
                Text(when {
                    result.issue == HandwritingIssue.Confusion && outcome?.similar != null -> "Не засчитано · получился ${outcome?.similar}"
                    result.issue != null -> "Не засчитано · ${result.issue.label}"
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
        if (!result.passed && !task.type.component && layoutPart == null) {
            val sign = data.character
            val weak = entry?.parts?.getOrNull(result.missingComponent ?: -1)?.takeIf { it.isKnown }
            val practice = remember(sign, weak, result) {
                when (result.issue) {
                    HandwritingIssue.Missing -> result.missingComponent?.takeIf { weak != null }
                        ?.let { drills.partPractice(sign, it) }.orEmpty()
                        .ifEmpty { listOf(HanziDrill(HanziDrillType.Copy, sign)) }
                    HandwritingIssue.Recall, HandwritingIssue.Confusion -> if (entry != null) ladder(sign) else emptyList()
                    else -> emptyList()
                }
            }
            var added by remember(sign, result) { mutableStateOf(false) }
            if (practice.isNotEmpty()) OutlinedButton(enabled = !added, onClick = { added = true; onPractice(practice) }) {
                Text(when {
                    added -> "Добавлено после этого задания"
                    weak != null && practice.first().type != HanziDrillType.Copy -> "Потренировать ${weak.ids}"
                    result.issue == HandwritingIssue.Missing -> "Повторить знак"
                    else -> "Разобрать $sign по шагам"
                })
            }
        }
    }
    if (inkFailed) Text("Не удалось сохранить образец почерка", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (position > 0 && !tracing) TextButton(onClick = { position-- }, enabled = !checking) { Text("Предыдущий знак") }
        if (result != null && position < drafts.lastIndex && !tracing) TextButton(onClick = { position++ }) { Text("Следующий знак") }
        if (result == null) {
            TextButton(onClick = { ink.strokes.removeLastOrNull() }, enabled = ink.strokes.isNotEmpty() && !checking) { Text("Отменить черту") }
            TextButton(onClick = { ink.clear() }, enabled = ink.strokes.isNotEmpty() && !checking) { Text("Очистить") }
        }
        // After a miss the sign can be traced over its model; this is practice only and is not graded.
        if (results?.any { !it.check.passed } == true && layoutPart == null) {
            TextButton(onClick = { tracing = !tracing }) { Text(if (tracing) "Мой ответ" else "Обвести образец") }
        }
    }
    if (results != null) {
        Button(onClick = { onNext(true) }, modifier = Modifier.fillMaxWidth()) { Text("Следующее задание") }
    } else if (position < drafts.lastIndex) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = ::forget) { Text("Не вспомнил") }
            Button(onClick = { position++ }, modifier = Modifier.weight(1f)) {
                Text(if (ink.strokes.isEmpty()) "Пропустить знак" else "Следующий знак")
            }
        }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = ::forget, enabled = !checking) { Text("Не вспомнил") }
        Button(onClick = {
            if (checking || results != null) return@Button
            checking = true
            val handwriting = drafts.map { it.strokes.toList() }
            scope.launch {
                val comparisons = withContext(Dispatchers.Default) {
                    prepared.answers.mapIndexed { i, model ->
                        val components = resources.graph[model.character]?.strokeComponents.orEmpty()
                        val genuine = if (layoutPart != null) WholeHanziMatcher.checkPart(handwriting[i], model.medians, strokes, components)
                            else WholeHanziMatcher.check(handwriting[i], model.medians, components = components)
                        val similar = WholeHanziMatcher.closerAlternative(handwriting[i], genuine, prepared.similar[model.character].orEmpty())
                        DrillOutcome(if (similar != null) genuine.copy(issue = HandwritingIssue.Confusion,
                            remarks = emptyList(), missingComponent = null) else genuine, similar)
                    }
                }
                val bySign = comparisons.indices.groupBy {
                    when {
                        card != null || task.type.skill == HanziSkill.Dictation || task.type == HanziDrillType.KeyFamily ->
                            task.answer[required[it]]
                        task.type.component -> task.answer.first()
                        else -> task.subject
                    }
                }
                // Copying right after the model, or after the stroke order animation, is not recall:
                // a success there only lets the sign come back later as a real memory task.
                val prompted = timed || task.type == HanziDrillType.Order
                for ((sign, indices) in bySign) {
                    val i = indices.firstOrNull { !comparisons[it].check.passed } ?: indices.first()
                    val (result, similar) = comparisons[i]
                    if (prompted && result.passed) continue
                    val entry = resources.graph[sign]
                    val missingPart = if (result.issue == HandwritingIssue.Missing && layoutPart == null) result.missingComponent else task.part
                    val remark = result.remarks.firstOrNull()
                    val remarkPart = if (remark == HandwritingIssue.Layout && layoutPart == null) result.drift?.component else null
                    val component = entry?.parts?.getOrNull(missingPart ?: remarkPart ?: -1)?.takeIf { it.isKnown }?.ids
                    onResult(sign, task.type.skill, result.issue, component, similar, remark)
                }
                if (card != null) onWordResult(comparisons.all { it.check.passed })
                inkFailed = !withContext(Dispatchers.IO) {
                    runCatching { handwriting.forEachIndexed { i, drawing ->
                        if (task.type.skill != HanziSkill.Structure) store.rememberInk(task.answer[required[i]], drawing)
                    } }.isSuccess
                }
                results = comparisons
                position = comparisons.indexOfFirst { !it.check.passed }.coerceAtLeast(0)
                checking = false
            }
        }, enabled = !checking && drafts.any { it.strokes.isNotEmpty() }, modifier = Modifier.weight(1f)) {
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
    onWordResult: (Boolean) -> Unit, onNext: (Boolean) -> Unit) {
    var answer by remember(card.id) { mutableStateOf("") }
    var checked by remember(card.id) { mutableStateOf<Boolean?>(null) }
    val focus = LocalFocusManager.current
    fun submit(remembered: Boolean) {
        if (checked != null) return
        checked = remembered
        focus.clearFocus()
        onWordResult(remembered)
    }
    if (checked == null) {
        OutlinedTextField(answer, { answer = it }, singleLine = true, label = { Text("Введи слово") },
            modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

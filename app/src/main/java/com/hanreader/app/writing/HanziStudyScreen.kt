package com.hanreader.app.writing

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hanreader.app.Speaker
import com.hanreader.app.WordCard
import com.hanreader.app.WordFont
import com.hanreader.app.lang.Languages
import com.hanreader.app.reader.ZhEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private data class StudyResources(val graph: HanziComponents, val engine: ZhEngine, val profiles: Map<String, HanziProfile>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HanziStudyScreen(initialSign: String? = null, cards: List<WordCard> = emptyList(), onClose: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val store = remember(context) { HanziProgressStore(context.applicationContext) }
    var loadError by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val resources by produceState<StudyResources?>(null, context, reload) {
        loadError = false
        try {
            value = StudyResources(HanziComponents.load(context), ZhEngine.warmUp(context).await(),
                withContext(Dispatchers.IO) { store.all() })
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
    val starter = listOf("湖", "请", "未", "末", "己", "已", "解", "议")
    val familiar = remember(cards) { cards.flatMap { it.word.studySigns() }.toSet() }
    val candidates = (listOfNotNull(initialSign) + profiles.keys + familiar.take(40) + starter).distinct()
    var sign by remember(initialSign) { mutableStateOf(initialSign ?: candidates.first()) }
    var findSign by remember { mutableStateOf("") }
    var queue by remember { mutableStateOf<List<HanziDrill>>(emptyList()) }
    var running by remember { mutableStateOf(false) }
    var adaptive by remember { mutableStateOf(false) }
    val addedCorrections = remember { mutableSetOf<Pair<String, HanziSkill>>() }
    var completed by remember { mutableIntStateOf(0) }
    var sequence by remember { mutableIntStateOf(0) }
    val drills = remember(loaded, familiar) { HanziDrills(loaded.graph, familiar) }
    fun save(key: String, profile: HanziProfile) {
        profiles[key] = profile
        store.save(key, profile)
    }
    fun start(tasks: List<HanziDrill>, daily: Boolean = false) {
        if (tasks.isEmpty()) return
        focus.clearFocus()
        queue = tasks.distinct()
        completed = 0
        sequence++
        running = true
        adaptive = daily
        addedCorrections.clear()
    }
    fun back() { if (running) { running = false; queue = emptyList() } else onClose() }
    BackHandler { back() }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (running) "Тренировка письма" else "Китайское письмо", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = ::back) { Text(if (running) "К знакам" else "Закрыть") }
            }
            if (running) {
                val task = queue.firstOrNull()
                if (task == null) {
                    Text("Выполнено заданий: $completed", style = MaterialTheme.typography.titleMedium)
                    Button(onClick = ::back) { Text("К знакам") }
                } else key(sequence) {
                    val turn = sequence
                    val mistakes = remember { mutableMapOf<String, HanziMistake>() }
                    Text("Выполнено $completed · осталось ${queue.size}", style = MaterialTheme.typography.bodySmall)
                    DrillView(task, loaded, store, onResult = { key, skill, issue, part, similar ->
                        val now = System.currentTimeMillis()
                        if (issue != null) mistakes[key] = HanziMistake(issue, skill, part, similar, now)
                        save(key, (profiles[key] ?: HanziProfile()).record(skill, issue, part, similar, now))
                    }, onNext = nextTask@{ checked ->
                        if (sequence != turn) return@nextTask
                        val next = queue.drop(1).toMutableList()
                        if (checked && adaptive) {
                            val allowed = profiles.filterValues { it.goal == HanziGoal.Write }.keys
                            for ((key, mistake) in mistakes) if (addedCorrections.add(key to mistake.skill)) {
                                val corrections = drills.corrections(key, mistake, cards, allowed)
                                    .filter { it != task && it !in next }.take(2)
                                next.addAll(minOf(1, next.size), corrections)
                                if (next.size >= 24) break
                            }
                        }
                        if (checked && task.type == HanziDrillType.Copy && next.size >= 3) {
                            val memory = HanziDrill(HanziDrillType.Memory, task.subject)
                            if (memory !in next) next.add(3, memory)
                        }
                        if (checked) completed++
                        queue = next
                        sequence++
                    })
                }
            } else {
                val currentProfiles = profiles.toMap()
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) {
                    while (true) { delay(30_000L); now = System.currentTimeMillis() }
                }
                val daily = remember(drills, currentProfiles, cards, now) { drills.daily(currentProfiles, cards, now) }
                Button(onClick = { start(daily, daily = true) }, enabled = daily.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (daily.isEmpty()) "Ежедневная тренировка" else "Ежедневная тренировка · ${daily.size}")
                }
                if (daily.isEmpty()) Text(if (profiles.values.none { it.goal == HanziGoal.Write })
                    "Отметь знаки, которые хочешь уметь писать." else "На сегодня заданий по расписанию нет.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = findSign, onValueChange = { text ->
                    findSign = text.take(12)
                    text.studySigns().firstOrNull { loaded.graph[it] != null }?.let { sign = it }
                }, singleLine = true, label = { Text("Найти иероглиф") }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    candidates.forEach { candidate -> FilterChip(selected = candidate == sign, onClick = { sign = candidate; focus.clearFocus() },
                        label = { Text(candidate, fontFamily = WordFont, fontSize = 21.sp) }) }
                }
                key(sign) {
                    val relatedWords by produceState(emptyList<WordCard>(), sign, loaded.engine, cards) {
                        value = withContext(Dispatchers.Default) { wordsFor(sign, cards, loaded.engine) }
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        StructurePanel(sign, loaded, familiar, onSelect = { sign = it })
                        val profile = profiles[sign] ?: HanziProfile()
                        ProfilePanel(sign, profile, store) { updated -> save(sign, updated) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { start(listOf(HanziDrill(HanziDrillType.Memory, sign))) }) { Text("По памяти") }
                            OutlinedButton(onClick = { start(listOf(HanziDrill(HanziDrillType.Copy, sign))) }) { Text("Запомнить форму") }
                            val componentTasks = remember(drills, sign) { drills.components(sign) + listOfNotNull(drills.assemble(sign)) }
                            if (componentTasks.isNotEmpty()) OutlinedButton(onClick = { start(componentTasks) }) { Text("Компоненты") }
                            val positions = remember(drills, sign) { drills.positions(sign) }
                            if (positions.isNotEmpty()) OutlinedButton(onClick = { start(positions) }) { Text("Положение компонентов") }
                            val contrast = drills.contrast(sign)
                            if (contrast.isNotEmpty()) OutlinedButton(onClick = { start(contrast) }) { Text("Похожие знаки") }
                            val audio = drills.dictation(relatedWords)
                            if (audio.isNotEmpty()) OutlinedButton(onClick = { start(audio.take(12)) }) { Text("Диктант") }
                        }
                        if (relatedWords.isNotEmpty()) {
                            Text("Знак в словах", style = MaterialTheme.typography.titleMedium)
                            relatedWords.forEach { word ->
                                TextButton(onClick = { start(drills.wordUse(sign, listOf(word))) }) {
                                    Text("${word.word} · ${word.translation}", textAlign = TextAlign.Start)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun wordsFor(sign: String, cards: List<WordCard>, engine: ZhEngine): List<WordCard> {
    val saved = cards.filter { it.word != sign && sign in it.word }.distinctBy { it.word }.take(8)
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
private fun StructurePanel(sign: String, resources: StudyResources, familiar: Set<String>, onSelect: (String) -> Unit) {
    val entry = resources.graph[sign]
    val model = rememberHanzi(sign)
    var selected by remember(sign) { mutableIntStateOf(-1) }
    val reading = signClue(sign, resources.engine)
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
    Text(listOfNotNull(entry.structure?.label, entry.radical.takeIf(String::isNotBlank)?.let { "Ключ $it" })
        .joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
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
                FilterChip(selected = selected == index, onClick = { selected = if (selected == index) -1 else index },
                    label = { Text(listOfNotNull(part.ids, role).joinToString(" · "), color = colors[index % colors.size]) })
            }
        }
    }
    val activePart = entry.parts.getOrNull(selected)?.ids ?: entry.roles?.phonetic ?:
        sign.takeIf { resources.graph.graphicFamily(it, familiar).isNotEmpty() } ?: entry.parts.lastOrNull { it.isKnown }?.ids
    entry.parts.getOrNull(selected)?.takeIf { it.children.isNotEmpty() }?.let { part ->
        Text(part.children.joinToString(" + ") { it.ids }, style = MaterialTheme.typography.bodyMedium)
    }
    val shapeForms = positionalForms.entries.filter { (base, forms) ->
        base == sign || sign in forms || entry.parts.any { it.ids == base || it.ids in forms }
    }
    if (shapeForms.isNotEmpty()) Text("Позиционные формы · " + shapeForms.joinToString(" · ") { (base, forms) ->
        "$base → ${forms.entries.joinToString(" / ") { (form, place) -> "$form ($place)" }}"
    }, style = MaterialTheme.typography.bodySmall)
    val phonetic = entry.roles?.phonetic ?: sign.takeIf { resources.graph.phoneticFamily(it, familiar).isNotEmpty() }
    val phoneticMembers = phonetic?.let { resources.graph.phoneticFamily(it, familiar) }.orEmpty()
    if (phoneticMembers.isNotEmpty()) FamilyRow("Фонетическое семейство $phonetic", phoneticMembers.map { it.sign }, resources.engine, onSelect)
    if (activePart != null) {
        val phoneticSigns = phoneticMembers.map { it.sign }.toSet()
        val graphic = resources.graph.graphicFamily(activePart, familiar).map { it.sign }.filter { it != sign && it !in phoneticSigns }
        if (graphic.isNotEmpty()) FamilyRow("Общий графический компонент $activePart", graphic.take(14), resources.engine, onSelect)
    }
    val contrast = hanziContrasts.firstOrNull { sign in it.signs }
    if (contrast != null) {
        Text(contrast.difference, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            contrast.signs.forEach { other ->
                val sample = rememberHanzi(other)
                if (sample != null) {
                    val tint = MaterialTheme.colorScheme.error
                    val ink = MaterialTheme.colorScheme.onSurface
                    HanziDiagram(sample, Modifier.size(78.dp)) { if (it in contrast.marks[other].orEmpty()) tint else ink }
                }
            }
        }
        FamilyRow("Сравнить", contrast.signs, resources.engine, onSelect)
    }
}

@Composable
private fun FamilyRow(title: String, signs: List<String>, engine: ZhEngine, onSelect: (String) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        signs.forEach { other ->
            OutlinedButton(onClick = { onSelect(other) }) {
                Text(listOfNotNull(other, engine.reading(other)?.takeIf(String::isNotBlank)).joinToString("  "))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfilePanel(sign: String, profile: HanziProfile, store: HanziProgressStore, onChange: (HanziProfile) -> Unit) {
    Text("Профиль знака", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = profile.goal == HanziGoal.Recognize, onClick = { onChange(profile.copy(goal = HanziGoal.Recognize)) },
            label = { Text("Достаточно узнавать") })
        FilterChip(selected = profile.goal == HanziGoal.Write, onClick = { onChange(profile.copy(goal = HanziGoal.Write)) },
            label = { Text("Хочу уметь писать") })
    }
    FilterChip(selected = profile.recognized, onClick = { onChange(profile.copy(recognized = !profile.recognized)) },
        label = { Text(if (profile.recognized) "Узнаю при чтении" else "Отметить как знакомый") })
    HanziSkill.entries.forEach { skill ->
        val p = profile.skill(skill)
        Text("${skill.title} · " + when {
            p.attempts == 0 -> "не проверено"
            p.successes >= 2 && p.due > System.currentTimeMillis() -> "уверенно"
            else -> "требует повторения"
        }, style = MaterialTheme.typography.bodyMedium)
    }
    val due = profile.skill(HanziSkill.Memory).due
    if (due > 0L) Text("Следующая проверка письма · " + if (due <= System.currentTimeMillis()) "сейчас"
        else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(due)),
        style = MaterialTheme.typography.bodySmall)
    profile.mistakes.take(5).forEach { mistake ->
        Text(listOfNotNull(mistake.skill.title, mistake.issue.label, mistake.component, mistake.confusedWith).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall)
    }
    val savedInk by produceState(emptyList<List<StrokePoint>>(), sign) { value = withContext(Dispatchers.IO) { store.ink(sign) } }
    if (savedInk.isNotEmpty()) {
        Text("Последняя рукопись", style = MaterialTheme.typography.titleSmall)
        val ink = remember(savedInk) { FreeInk().apply { strokes.addAll(savedInk) } }
        FreeHanziPad(ink, Modifier.size(108.dp), enabled = false)
    }
}

@Composable
private fun componentColors(): List<Color> = MaterialTheme.colorScheme.let { listOf(it.primary, it.tertiary, it.secondary) }

@Composable
private fun HanziDiagram(data: HanziCharacterData, modifier: Modifier, color: @Composable (Int) -> Color) {
    val colors = data.strokeShapes.indices.map { color(it) }
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier.clip(RoundedCornerShape(14.dp)).background(surface)) {
        drawWritingGrid(grid)
        data.strokeShapes.forEachIndexed { index, shape -> drawNormalizedShape(shape, colors[index]) }
    }
}

@Composable
private fun rememberHanzi(sign: String): HanziCharacterData? {
    val context = LocalContext.current
    val value by produceState<HanziCharacterData?>(null, context, sign) {
        try { value = HanziStrokeDataRepository.get(context).load(sign) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = null }
    }
    return value
}

private fun signClue(sign: String, engine: ZhEngine): String {
    val dictionarySign = engine.searchForm(sign)
    return listOfNotNull(engine.reading(dictionarySign)?.takeIf(String::isNotBlank), engine.charGloss(dictionarySign))
        .joinToString(" · ")
}

private data class DrillModels(val answers: List<HanziCharacterData>, val similar: List<HanziCharacterData>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.DrillView(task: HanziDrill, resources: StudyResources, store: HanziProgressStore,
    onResult: (String, HanziSkill, HandwritingIssue?, String?, String?) -> Unit, onNext: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val models by produceState<DrillModels?>(null, task) {
        try {
            val repository = HanziStrokeDataRepository.get(context)
            val targets = task.answer.mapNotNull { repository.load(it) }
            if (targets.size != task.answer.size) failed = true else {
                val contrast = task.contrast ?: hanziContrasts.firstOrNull { task.subject in it.signs }
                val other = if (task.answer.size == 1 && task.type.skill == HanziSkill.Memory) {
                    val candidates = contrast?.signs?.filter { it != task.subject }
                        ?: resources.graph.similarCandidates(task.subject, resources.profiles.keys)
                    candidates.mapNotNull { repository.load(it) }
                } else emptyList()
                value = DrillModels(targets, other)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val speaker = remember(context) { Speaker(context) }
    DisposableEffect(speaker) { onDispose { speaker.close() } }
    val prepared = models
    Text(task.type.title, style = MaterialTheme.typography.titleMedium)
    if (prepared == null) {
        if (failed) {
            Text("Для этого задания не удалось загрузить черты.")
            TextButton(onClick = { onNext(false) }) { Text("Следующее задание") }
        } else CircularProgressIndicator()
        return
    }
    var position by remember { mutableIntStateOf(0) }
    var showing by remember { mutableStateOf(task.type == HanziDrillType.Copy || task.type == HanziDrillType.Order) }
    var seconds by remember { mutableIntStateOf(3) }
    var results by remember { mutableStateOf<List<HandwritingCheck>?>(null) }
    var checking by remember { mutableStateOf(false) }
    var inkFailed by remember { mutableStateOf(false) }
    val drafts = remember(task) { List(task.answer.size) { FreeInk() } }
    val data = prepared.answers[position]
    val layoutPart = task.part.takeIf { task.type == HanziDrillType.Layout }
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
            signClue(task.subject, resources.engine).ifBlank { "Напиши знак по памяти" }
        HanziDrillType.MissingPart -> listOf(signClue(task.subject, resources.engine), task.clue).filter(String::isNotBlank).joinToString("\n")
        else -> task.clue
    }
    if (showing && task.type == HanziDrillType.Copy) LaunchedEffect(seconds) {
        delay(seconds * 1000L)
        showing = false
    }
    Text(clue, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    if (task.audio != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { speaker.speak(task.audio, Languages.CHINESE.tag) }, enabled = speaker.ready) { Text("Прослушать") }
            if (task.contextAudio != null) OutlinedButton(onClick = { speaker.speak(task.contextAudio, Languages.CHINESE.tag) }, enabled = speaker.ready) {
                Text("Контекст")
            }
        }
        if (speaker.message.isNotBlank()) Text(speaker.message, style = MaterialTheme.typography.bodySmall)
    }
    if (showing) {
        if (task.type == HanziDrillType.Copy) {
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
    if (drafts.size > 1) Text("Знак ${position + 1} из ${drafts.size}", style = MaterialTheme.typography.bodySmall)
    val result = results?.getOrNull(position)
    val ink = drafts[position]
    PadArea(Modifier.weight(1f).fillMaxWidth()) { modifier ->
        FreeHanziPad(ink, modifier, enabled = result == null && !checking, guide = data, shownStrokes = guide, guideColors = guideColors)
    }
    if (result != null) {
        val entry = resources.graph[data.character]
        val targetParts = if (layoutPart != null) strokes else data.medians.indices.toList()
        val missing = targetParts.filterIndexed { i, _ -> i !in result.matching }.toSet()
        val scheme = MaterialTheme.colorScheme
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HanziDiagram(data, Modifier.size(66.dp)) { index -> if (index in missing) scheme.error else scheme.onSurface }
            Column {
                Text("${data.character} · ${signClue(data.character, resources.engine)}", style = MaterialTheme.typography.titleSmall)
                Text(result.issue?.label ?: "Верно", style = MaterialTheme.typography.bodySmall)
                if (result.issue == HandwritingIssue.Layout) entry?.structure?.let {
                    Text(it.label, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (task.contrast != null && result.issue != null) Text(task.contrast.difference, style = MaterialTheme.typography.bodySmall)
    }
    if (inkFailed) Text("Не удалось сохранить образец почерка", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (position > 0) TextButton(onClick = { position-- }, enabled = !checking) { Text("Предыдущий знак") }
        if (position < drafts.lastIndex) TextButton(onClick = { position++ }, enabled = !checking) { Text("Следующий знак") }
        if (result == null) {
            TextButton(onClick = { ink.strokes.removeLastOrNull() }, enabled = ink.strokes.isNotEmpty() && !checking) { Text("Отменить черту") }
            TextButton(onClick = { ink.clear() }, enabled = ink.strokes.isNotEmpty() && !checking) { Text("Очистить") }
        }
    }
    if (results != null) {
        Button(onClick = { onNext(true) }, modifier = Modifier.fillMaxWidth()) { Text("Следующее задание") }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = {
            if (checking || results != null) return@TextButton
            val signs = if (task.type.skill == HanziSkill.Dictation) task.answer.distinct() else listOf(task.subject)
            for (sign in signs) onResult(sign, task.type.skill, HandwritingIssue.Recall, structure?.parts?.getOrNull(task.part ?: -1)?.ids, null)
            results = task.answer.map { HandwritingCheck(HandwritingIssue.Recall) }
            position = 0
        }, enabled = !checking) { Text("Не вспомнил") }
        Button(onClick = {
            if (checking || results != null) return@Button
            checking = true
            val handwriting = drafts.map { it.strokes.toList() }
            scope.launch {
                val comparisons = withContext(Dispatchers.Default) {
                    prepared.answers.mapIndexed { i, model ->
                        val genuine = WholeHanziMatcher.check(handwriting[i],
                            if (layoutPart != null) strokes.map { model.medians[it] } else model.medians, anchored = layoutPart != null,
                            components = if (layoutPart == null) resources.graph[model.character]?.strokeComponents.orEmpty() else emptyList())
                        val similar = WholeHanziMatcher.closerAlternative(handwriting[i], genuine, prepared.similar)
                        (if (similar != null) genuine.copy(issue = HandwritingIssue.Confusion) else genuine) to similar
                    }
                }
                val bySign = comparisons.indices.groupBy { if (task.type.skill == HanziSkill.Dictation) task.answer[it] else task.subject }
                for ((sign, indices) in bySign) {
                    val i = indices.firstOrNull { comparisons[it].first.issue != null } ?: indices.first()
                    val (result, similar) = comparisons[i]
                    val entry = resources.graph[sign]
                    val missingPart = task.part ?: if (result.issue == HandwritingIssue.Missing) entry?.parts?.indices?.firstOrNull { part ->
                        val expected = entry.strokesFor(part)
                        expected.isNotEmpty() && expected.none { it in result.matching }
                    } else null
                    onResult(sign, task.type.skill, result.issue, entry?.parts?.getOrNull(missingPart ?: -1)?.ids, similar)
                }
                inkFailed = !withContext(Dispatchers.IO) {
                    runCatching { handwriting.forEachIndexed { i, drawing ->
                        if (task.type.skill != HanziSkill.Structure) store.rememberInk(task.answer[i], drawing)
                    } }.isSuccess
                }
                results = comparisons.map { it.first }
                position = comparisons.indexOfFirst { it.first.issue != null }.coerceAtLeast(0)
                checking = false
            }
        }, enabled = !checking && drafts.any { it.strokes.isNotEmpty() }, modifier = Modifier.weight(1f)) {
            Text(if (checking) "Проверяю…" else "Проверить")
        }
    }
}

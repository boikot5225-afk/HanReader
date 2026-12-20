package com.hanreader.app.writing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont
import com.hanreader.app.reader.BookSearch
import com.hanreader.app.zh.Palladius
import java.text.Normalizer
import kotlin.random.Random

/** Compare the two displayed dictionary readings only. The shared part is historical evidence,
 * not evidence that the signs have the same pronunciation in current Mandarin. */
internal enum class FamilySound(val label: String) {
    Same("Совпадают слог и тон"), Tone("Тот же слог, другой тон"),
    Different("Другой слог"), Unknown("Чтение не сопоставлено"),
}

internal fun familySound(first: String, second: String): FamilySound {
    fun syllable(raw: String): String? {
        val s = Normalizer.normalize(raw.trim().lowercase(), Normalizer.Form.NFD).replace("u\u0308", "v")
        val marks = s.filterNot { it in 'a'..'z' }
        if (marks.length > 1 || marks.any { it !in "\u0304\u0301\u030c\u0300" }) return null
        return s.takeIf { Palladius.syllable(it) != null }
    }
    val a = syllable(first) ?: return FamilySound.Unknown
    val b = syllable(second) ?: return FamilySound.Unknown
    return when {
        a == b -> FamilySound.Same
        BookSearch.toneless(a) == BookSearch.toneless(b) -> FamilySound.Tone
        else -> FamilySound.Different
    }
}

/** A prompt is a complete sentence with a single, unambiguous gap. Its reading is the one
 * appropriate for this example, which can differ from the dictionary default (校, 空, 地). */
internal data class FamilyExample(val gap: String, val translation: String, val reading: String)

internal val familyExamples = mapOf(
    "晴" to FamilyExample("天放□了。", "Небо прояснилось.", "qíng"),
    "情" to FamilyExample("她的表□变了。", "Выражение её лица изменилось.", "qíng"),
    "请" to FamilyExample("□坐。", "Садитесь, пожалуйста.", "qǐng"),
    "清" to FamilyExample("杯里的水很□。", "Вода в стакане прозрачная.", "qīng"),
    "睛" to FamilyExample("她目不转□地看着我。", "Она смотрела на меня не отрывая глаз.", "jīng"),
    "猜" to FamilyExample("你□对了。", "Ты угадал.", "cāi"),
    "精" to FamilyExample("比赛很□彩。", "Матч был захватывающим.", "jīng"),
    "蜻" to FamilyExample("一只□蜓飞过来。", "Подлетела стрекоза.", "qīng"),
    "妈" to FamilyExample("我□在家。", "Моя мама дома.", "mā"),
    "吗" to FamilyExample("你忙□？", "Ты занят?", "ma"),
    "码" to FamilyExample("我忘了密□。", "Я забыл пароль.", "mǎ"),
    "蚂" to FamilyExample("地上有只□蚁。", "На земле муравей.", "mǎ"),
    "泡" to FamilyExample("我去□茶。", "Я пойду заварю чай.", "pào"),
    "跑" to FamilyExample("他每天□步。", "Он каждый день бегает.", "pǎo"),
    "饱" to FamilyExample("我吃□了。", "Я наелся.", "bǎo"),
    "炮" to FamilyExample("远处传来□声。", "Вдалеке раздался пушечный выстрел.", "pào"),
    "根" to FamilyExample("树□伸进了土里。", "Корни дерева уходят в землю.", "gēn"),
    "跟" to FamilyExample("请□我来。", "Идите за мной, пожалуйста.", "gēn"),
    "眼" to FamilyExample("他戴着□镜。", "На нём очки.", "yǎn"),
    "银" to FamilyExample("□行在哪儿？", "Где банк?", "yín"),
    "很" to FamilyExample("天□冷。", "Очень холодно.", "hěn"),
    "房" to FamilyExample("这是我的□间。", "Это моя комната.", "fáng"),
    "防" to FamilyExample("要预□感冒。", "Нужно беречься от простуды.", "fáng"),
    "放" to FamilyExample("把书□在桌上。", "Положи книгу на стол.", "fàng"),
    "访" to FamilyExample("我们去拜□老师。", "Мы идём навестить учителя.", "fǎng"),
    "校" to FamilyExample("学□就在前面。", "Школа прямо впереди.", "xiào"),
    "咬" to FamilyExample("他□了一口苹果。", "Он откусил кусок яблока.", "yǎo"),
    "饺" to FamilyExample("今天吃□子。", "Сегодня едим пельмени.", "jiǎo"),
    "郊" to FamilyExample("他们住在市□。", "Они живут в пригороде.", "jiāo"),
    "地" to FamilyExample("农民在种□。", "Крестьяне возделывают землю.", "dì"),
    "池" to FamilyExample("鱼在□塘里游。", "Рыбы плавают в пруду.", "chí"),
    "驰" to FamilyExample("马在草原上奔□。", "Лошадь скачет по степи.", "chí"),
    "红" to FamilyExample("他穿着□衣服。", "Он одет в красное.", "hóng"),
    "虹" to FamilyExample("雨后出现了彩□。", "После дождя появилась радуга.", "hóng"),
    "空" to FamilyExample("天□很蓝。", "Небо синее.", "kōng"),
    "江" to FamilyExample("船停在□边。", "Лодка остановилась у берега реки.", "jiāng"),
)

internal data class FamilyMember(
    val sign: String, val reading: String, val gloss: String, val alternatives: String,
    val semantic: String?, val componentLabel: String, val example: FamilyExample?,
)

internal data class FamilyQuestion(val answer: FamilyMember, val choices: List<FamilyMember>)

internal data class HanziFamily(val component: String, val members: List<FamilyMember>) {
    val focus get() = members.first()

    /** No grading or progress mutations. Unknown readings and machine glosses never serve as answer keys. */
    fun questions(seed: Int): List<FamilyQuestion> {
        val random = Random(seed)
        return members.mapNotNull { target ->
            if (target.example == null && target.semantic == null) return@mapNotNull null
            val others = members.filter { other ->
                other != target && (target.example != null || other.semantic != null && other.semantic != target.semantic)
            }.shuffled(random).sortedBy { familySound(target.reading, it.reading) }
            if (others.isEmpty()) return@mapNotNull null
            FamilyQuestion(target, (others.take(3) + target).shuffled(random))
        }.shuffled(random)
    }
}

internal fun hanziFamily(sign: String, resources: StudyResources, familiar: Set<String>): HanziFamily? {
    val lexicon = resources.lexicon as? ZhSignLexicon ?: return null
    val engine = lexicon.engine
    val structure = resources.graph[sign] ?: return null
    val component = structure.roles?.phonetic ?: sign
    val related = resources.graph.phoneticFamily(component, familiar)
    if (related.none { it.sign != sign }) return null
    val traditional = engine.searchForm(sign) != sign
    // Keep the chosen glyph, e.g. 請. Never put 请 and 請 on competing buttons.
    val peers = related.filter { it.sign != sign }.sortedWith(
        compareByDescending<HanziStructureEntry> { engine.searchForm(it.sign) in familyExamples }
            .thenByDescending { it.sign in familiar }
            .thenByDescending { traditional == (engine.searchForm(it.sign) != it.sign) }
            .thenByDescending { engine.dictionary.freq(engine.searchForm(it.sign)) },
    )
    val members = (listOf(structure) + peers).distinctBy { engine.searchForm(it.sign) }.take(9).map { entry ->
        val glyph = entry.sign
        val simple = engine.searchForm(glyph)
        val example = familyExamples[simple]?.let { sample ->
            // Convert the complete phrase first so contextual OpenCC rules still apply.
            if (traditional || simple != glyph) {
                val full = engine.script.toTraditional(sample.gap.replace("□", simple))
                val gap = sample.gap.indexOf('□')
                sample.copy(gap = full.replaceRange(gap, gap + simple.length, "□"))
            } else sample
        }
        val reading = example?.reading ?: lexicon.dictionaryReading(glyph).orEmpty()
        val gloss = engine.charGloss(simple, reading).orEmpty()
        val extra = engine.otherReadings(simple, reading).map { it.first }.filterNot { it == reading }
            .distinct().joinToString(", ")
        val semantic = entry.roles?.semantic
        val name = semantic?.let { resources.radicals[it]?.name ?: lexicon.dictionaryGloss(it) }
        FamilyMember(glyph, reading, gloss, extra, semantic, listOfNotNull(semantic, name).joinToString(" · "), example)
    }
    return if (members.size >= 2) HanziFamily(component, members) else null
}

@Composable
internal fun HanziFamilyLesson(
    sign: String, resources: StudyResources, familiar: Set<String>,
    onShow: (Set<String>) -> Unit = {}, onCopy: ((String) -> Unit)? = null,
) {
    val family = remember(sign, resources.graph, resources.lexicon, familiar) {
        hanziFamily(sign, resources, familiar)
    } ?: return
    var open by rememberSaveable(sign) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text("Изучить семейство ${family.component}") }
    if (!open) return
    // Freeze this set during the lesson even if showing it changes the caller's familiarity data.
    val lesson = remember(sign) { family }
    LaunchedEffect(lesson) {
        onShow(buildSet {
            add(lesson.component)
            lesson.members.forEach { member ->
                add(member.sign)
                member.semantic?.let { add(it) }
            }
        })
    }
    FamilyDialog(lesson, onClose = { open = false }, onCopy = onCopy)
}

@Composable
private fun FamilyDialog(family: HanziFamily, onClose: () -> Unit, onCopy: ((String) -> Unit)?) {
    var seed by rememberSaveable { mutableIntStateOf(Random.nextInt()) }
    var index by rememberSaveable { mutableIntStateOf(-1) }
    // Recognition feedback lives only in the dialog. A voluntary next round starts with missed signs.
    var missed by rememberSaveable { mutableStateOf("") }
    var priority by rememberSaveable { mutableStateOf("") }
    var completed by rememberSaveable { mutableStateOf(false) }
    val questions = remember(family, seed, priority) {
        family.questions(seed).sortedByDescending { it.answer.sign in priority }
    }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val question = questions.getOrNull(index)
    val selected = question?.choices?.firstOrNull { it.sign == picked }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (question == null) "Общая часть ${family.component}" else "Выбор знака · ${index + 1} / ${questions.size}") },
        text = {
            key(index, selected != null) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (question == null) {
                        if (completed) {
                            val count = questions.count { it.answer.sign !in missed }
                            Text("Верно с первой попытки · $count из ${questions.size}", style = MaterialTheme.typography.titleMedium)
                            if (missed.isNotEmpty()) Text("В новом круге начнём с ${missed.studySigns().joinToString(" · ")}.")
                        }
                        FamilyOverview(family)
                    } else FamilyQuiz(question, selected, onChoice = { choice ->
                        if (picked == null) {
                            picked = choice
                            if (choice != question.answer.sign) missed += question.answer.sign
                        }
                    }, onCopy = onCopy?.let { copy ->
                        { sign: String -> onClose(); copy(sign) }
                    })
                }
            }
        },
        confirmButton = {
            if (questions.isNotEmpty()) Button(enabled = question == null || selected != null, onClick = {
                picked = null
                when {
                    question == null -> {
                        priority = missed
                        missed = ""
                        seed = Random.nextInt()
                        index = 0
                        completed = false
                    }
                    index == questions.lastIndex -> {
                        index = -1
                        completed = true
                    }
                    else -> index++
                }
            }) {
                Text(when {
                    question == null -> "Потренироваться"
                    index == questions.lastIndex -> "К разбору"
                    else -> "Дальше"
                })
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Закрыть") } },
    )
}

@Composable
private fun FamilyOverview(family: HanziFamily) {
    FamilyMemberDetails(family.focus)
    Text("Сравни чтения с ${family.focus.sign}. В других словах знак может читаться иначе.",
        style = MaterialTheme.typography.bodyMedium)
    val groups = family.members.drop(1).groupBy { familySound(family.focus.reading, it.reading) }
    for (sound in FamilySound.entries) {
        val members = groups[sound] ?: continue
        Text(sound.label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        members.forEach { FamilyMemberDetails(it) }
    }
}

@Composable
private fun FamilyMemberDetails(member: FamilyMember) {
    Column {
        Text(listOf(member.sign, member.reading).filter(String::isNotBlank).joinToString(" ") +
            if (member.gloss.isBlank()) "" else " · ${member.gloss}", fontFamily = WordFont, style = MaterialTheme.typography.titleMedium)
        if (member.componentLabel.isNotBlank()) Text("Смысловая часть ${member.componentLabel}",
            style = MaterialTheme.typography.bodyMedium)
        if (member.alternatives.isNotBlank()) Text("Другие чтения · ${member.alternatives}",
            style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FamilyQuiz(question: FamilyQuestion, selected: FamilyMember?, onChoice: (String) -> Unit, onCopy: ((String) -> Unit)?) {
    val target = question.answer
    val example = target.example
    if (example == null) Text("У какого знака смысловая часть ${target.componentLabel}?")
    else {
        Text(example.gap, fontFamily = WordFont, style = MaterialTheme.typography.headlineSmall)
        Text(example.translation, style = MaterialTheme.typography.bodyLarge)
    }
    if (selected == null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            question.choices.forEach { choice ->
                OutlinedButton(onClick = { onChoice(choice.sign) }) {
                    Text(choice.sign, fontFamily = WordFont, style = MaterialTheme.typography.headlineSmall)
                }
            }
        }
        Text("Выбор знака тренирует узнавание. Прогресс письма сохраняется отдельно.", style = MaterialTheme.typography.bodySmall)
    } else {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val correct = selected.sign == target.sign
            Text(if (correct) "Верно" else "Нужен знак ${target.sign}", style = MaterialTheme.typography.titleMedium)
            if (example != null) Text(example.gap.replace("□", target.sign), fontFamily = WordFont, style = MaterialTheme.typography.titleLarge)
            FamilyMemberDetails(target)
            if (!correct) {
                Text(when (familySound(target.reading, selected.reading)) {
                    FamilySound.Same -> "Оба знака читаются ${target.reading}. Сравни смысловые части."
                    FamilySound.Tone -> "Слог тот же. Сравни тоны у ${target.sign} и ${selected.sign}."
                    FamilySound.Different -> "У ${selected.sign} другой слог, хотя один компонент совпадает."
                    FamilySound.Unknown -> "Сравни компоненты своего ответа с образцом."
                })
                FamilyMemberDetails(selected)
            }
            if (onCopy != null) OutlinedButton(onClick = { onCopy(target.sign) }) { Text("Написать по образцу · ${target.sign}") }
        }
    }
}

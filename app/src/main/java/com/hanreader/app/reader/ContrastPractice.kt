package com.hanreader.app.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hanreader.app.WordFont
import kotlin.random.Random

internal data class ContrastVariant(val expression: String, val outcome: String, val explanation: String)

internal class ContrastScene(
    val language: String,
    frame: String,
    val question: String,
    val variants: List<ContrastVariant>
) {
    val before = frame.substringBefore("［］")
    val after = frame.substringAfter("［］")

    init {
        require(frame == before + "［］" + after && "［］" !in after)
        require(variants.size == 3 && variants.distinctBy { it.expression }.size == 3)
        require(variants.distinctBy { it.outcome }.size == 3)
    }

    fun sentence(variant: ContrastVariant) = before + variant.expression + after
}

private val contrasts = listOf(
    ContrastScene("zh-CN", "会议原定下午三点开始。通知说，会议将［］开始。", "Во сколько начнётся совещание?", listOf(
        ContrastVariant("提前一小时", "В 14 часов", "tíqián yì xiǎoshí · на час раньше"),
        ContrastVariant("推迟一小时", "В 16 часов", "tuīchí yì xiǎoshí · на час позже"),
        ContrastVariant("按原计划", "В 15 часов", "àn yuán jìhuà · по первоначальному плану")
    )),
    ContrastScene("zh-CN", "小李在柜台［］那台相机。", "Что сделал Ли с фотоаппаратом?", listOf(
        ContrastVariant("买下了", "Купил", "mǎixià le · приобрёл"),
        ContrastVariant("租了", "Взял напрокат", "zū le · арендовал"),
        ContrastVariant("退掉了", "Вернул в магазин", "tuìdiào le · сдал обратно")
    )),
    ContrastScene("en-US", "Sam agreed to ［］ the dog.", "Что согласился сделать Сэм?", listOf(
        ContrastVariant("look after", "Присмотреть за собакой", "look after · заботиться о ком-то"),
        ContrastVariant("look for", "Поискать собаку", "look for · искать"),
        ContrastVariant("give away", "Отдать собаку", "give away · отдать кому-то даром")
    )),
    ContrastScene("en-US", "At the meeting, the board ［］ the proposal.", "Каков итог заседания?", listOf(
        ContrastVariant("approved", "Предложение приняли", "approve · одобрить"),
        ContrastVariant("rejected", "Предложение отклонили", "reject · отвергнуть"),
        ContrastVariant("deferred a decision on", "Решение отложили", "defer a decision · отложить решение")
    )),
    ContrastScene("es-ES", "En la biblioteca, Marta ［］ el libro.", "Что Марта сделала в библиотеке?", listOf(
        ContrastVariant("pidió prestado", "Попросила книгу на время", "pedir prestado · попросить взаймы"),
        ContrastVariant("devolvió", "Вернула книгу", "devolver · вернуть"),
        ContrastVariant("reservó", "Забронировала книгу", "reservar · забронировать")
    )),
    ContrastScene("es-ES", "En el correo, el profesor nos pide que ［］ el informe.", "Что преподаватель просит сделать с отчётом?", listOf(
        ContrastVariant("entreguemos", "Сдать", "entregar · передать, сдать"),
        ContrastVariant("corrijamos", "Исправить", "corregir · исправить"),
        ContrastVariant("imprimamos", "Распечатать", "imprimir · напечатать")
    )),
    ContrastScene("ja-JP", "駅で田中さんが切符を［］。", "Что произошло с билетом на станции?", listOf(
        ContrastVariant("買った", "Танака купил билет", "買った · かった · купил"),
        ContrastVariant("なくした", "Танака потерял билет", "なくした · потерял"),
        ContrastVariant("拾った", "Танака поднял билет", "拾った · ひろった · подобрал")
    )),
    ContrastScene("ja-JP", "この店では、パンの値段は［］。", "Что завтра будет с ценой на хлеб?", listOf(
        ContrastVariant("明日から上がります", "Станет выше", "上がります · あがります · повысится"),
        ContrastVariant("明日から下がります", "Станет ниже", "下がります · さがります · снизится"),
        ContrastVariant("明日も変わりません", "Останется прежней", "変わりません · かわりません · не изменится")
    ))
)

internal fun contrastScenes(language: String) = contrasts.filter { it.language == language }

/** The expression and the answer buttons have independent orders. No card or review state is involved. */
internal class ContrastRound private constructor(
    private val order: List<ContrastVariant>,
    val index: Int,
    val answers: List<String> = emptyList(),
    val choice: String? = null,
    val comparing: Boolean = false
) {
    constructor(scene: ContrastScene, random: Random = Random.Default) : this(scene.variants.shuffled(random), 0)

    val target get() = order[index]
    val correct get() = choice?.let { it == target.outcome }
    val last get() = index == order.lastIndex

    fun reveal(random: Random = Random.Default) = if (answers.isNotEmpty()) this
        else ContrastRound(order, index, order.map { it.outcome }.shuffled(random))

    fun choose(answer: String) = if (choice != null || answer !in answers) this
        else ContrastRound(order, index, answers, answer)

    fun advance(): ContrastRound = when {
        choice == null || comparing -> this
        last -> ContrastRound(order, index, answers, choice, comparing = true)
        else -> ContrastRound(order, index + 1)
    }
}

@Composable
internal fun ContrastPractice(language: String) {
    val scenes = remember(language) { contrastScenes(language) }
    if (scenes.isEmpty()) return
    var open by remember(language) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Контрастные ситуации")
    }
    if (!open) return
    Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
                var number by remember { mutableIntStateOf(0) }
                val scene = scenes[number]
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Ситуация ${number + 1} из ${scenes.size}", Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { open = false }) { Text("Закрыть") }
                }
                key(scene) {
                    ContrastExercise(scene) { number = (number + 1) % scenes.size }
                }
            }
        }
    }
}

@Composable
private fun ContrastSentence(scene: ContrastScene, variant: ContrastVariant) {
    Text(buildAnnotatedString {
        append(scene.sentence(variant))
        addStyle(SpanStyle(fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline),
            scene.before.length, scene.before.length + variant.expression.length)
    }, style = MaterialTheme.typography.headlineSmall, fontFamily = WordFont)
}

@Composable
private fun ContrastExercise(scene: ContrastScene, another: () -> Unit) {
    var round by remember { mutableStateOf(ContrastRound(scene)) }
    var draft by remember(round.index, round.comparing) { mutableStateOf("") }
    val scroll = rememberScrollState()
    LaunchedEffect(round.index, round.choice, round.comparing) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (round.comparing) {
            Text("Сравни три варианта", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text(scene.question)
            scene.variants.forEach { variant ->
                HorizontalDivider()
                ContrastSentence(scene, variant)
                Text(variant.outcome, style = MaterialTheme.typography.titleMedium)
                Text(variant.explanation)
            }
            OutlinedButton(onClick = { round = ContrastRound(scene) }) { Text("Повторить ситуацию") }
        } else {
            Text("Выражение ${round.index + 1} из ${scene.variants.size}", style = MaterialTheme.typography.labelLarge)
            ContrastSentence(scene, round.target)
            Text(scene.question, style = MaterialTheme.typography.titleMedium)
            when {
                round.answers.isEmpty() -> {
                    Text("Ответь про себя или запиши свою догадку. Сверишь её после выбора.")
                    OutlinedTextField(value = draft, onValueChange = { draft = it.take(300) },
                        label = { Text("Свой ответ · по желанию") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
                    Button(onClick = { round = round.reveal() }) { Text("Показать варианты") }
                }
                round.choice == null -> round.answers.forEach { answer ->
                    OutlinedButton(onClick = { round = round.choose(answer) }, modifier = Modifier.fillMaxWidth()) {
                        Text(answer)
                    }
                }
                else -> {
                    val right = round.correct == true
                    Text(if (right) "Верно" else "Смысл другой",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
                    if (draft.isNotBlank()) Text("Твоя догадка · ${draft.trim()}")
                    if (!right) Text("Твой выбор · ${round.choice}")
                    Text(round.target.outcome, style = MaterialTheme.typography.titleMedium)
                    Text(round.target.explanation)
                    Button(onClick = { round = round.advance() }) {
                        Text(if (round.last) "Сравнить все три" else "Заменить выражение")
                    }
                }
            }
        }
        TextButton(onClick = another) { Text("Другая ситуация") }
    }
}

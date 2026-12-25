package com.hanreader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hanreader.app.reader.reads
import org.json.JSONArray
import org.json.JSONObject

internal enum class WordPracticeSkill(val title: String, val prompt: String) {
    Meaning("Значение", "Вспомни значение слова."),
    Pronunciation("Произношение", "Произнеси слово вслух, затем сравни с озвучкой."),
    Listening("Понимание на слух", "Прослушай слово и вспомни его значение."),
    Reverse("Обратные карточки", "Вспомни слово по переводу."),
    Cloze("Слово в предложении", "Восстанови слово на месте пропуска."),
    Collocation("Словосочетания", "Восстанови пропущенную часть выражения."),
    DelayedPronunciation("Произношение через неделю", "Произнеси слово в новой фразе."),
    Use("Употребление", "Напиши своё предложение с этим словом."),
}

internal data class WordPracticeResult(val attempts: Int = 0, val remembered: Int = 0)

internal object WordPractice {
    fun read(value: String): Map<WordPracticeSkill, WordPracticeResult> {
        if (value.isBlank()) return emptyMap()
        val json = runCatching { JSONObject(value) }.getOrNull() ?: return emptyMap()
        return WordPracticeSkill.entries.mapNotNull { skill ->
            val counts = json.optJSONArray(skill.name) ?: return@mapNotNull null
            val attempts = counts.optInt(0).coerceAtLeast(0)
            skill to WordPracticeResult(attempts, counts.optInt(1).coerceIn(0, attempts))
        }.toMap()
    }

    // Kept alongside the other card counters, independent of its current SRS level.
    private const val RECOGNITION = "recognition"
    private fun stored(value: String) = runCatching { JSONObject(value) }.getOrNull() ?: JSONObject()

    fun recognition(value: String): WordPracticeResult {
        if (value.isBlank()) return WordPracticeResult()
        val data = stored(value).optJSONArray(RECOGNITION) ?: return WordPracticeResult()
        val attempts = data.optInt(0).coerceAtLeast(0)
        return WordPracticeResult(attempts, data.optInt(1).coerceIn(0, attempts))
    }

    fun recognize(value: String, remembered: Boolean): String {
        val before = recognition(value)
        if (before.attempts == Int.MAX_VALUE) return value
        return stored(value).put(RECOGNITION, JSONArray().put(before.attempts + 1)
            .put(before.remembered + if (remembered) 1 else 0)).toString()
    }

    fun grade(value: String, skill: WordPracticeSkill, remembered: Boolean): String {
        val previous = read(value)
        val counts = previous[skill] ?: WordPracticeResult()
        val attempts = (counts.attempts.toLong() + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val correct = (counts.remembered.toLong() + if (remembered) 1 else 0).coerceAtMost(attempts.toLong()).toInt()
        return stored(value).apply {
            for ((key, result) in previous + (skill to WordPracticeResult(attempts, correct))) {
                put(key.name, JSONArray().put(result.attempts).put(result.remembered))
            }
        }.toString()
    }

    fun hasContext(card: WordCard, sentence: String): Boolean {
        val occurrences = WritingExercise.occurrences(sentence, card.word, card.language)
        return occurrences.isNotEmpty() && sentence.indices.any { index ->
            sentence[index].isLetter() && occurrences.none { index in it }
        }
    }

    fun voiceExample(card: WordCard, contexts: List<CardExample>): String? {
        // Keep the original sentence. Stem similarity alone (casa / casi) is
        // insufficient evidence for a pronunciation exercise.
        val exact = if (card.language.startsWith("es")) {
            Regex("""(?<![\p{L}\p{M}])${Regex.escape(card.word)}(?![\p{L}\p{M}])""", RegexOption.IGNORE_CASE)
        } else null
        return (contexts.asSequence().filter { it.cardId == card.id }.map { it.example } + sequenceOf(card.example))
            .map { it.trim() }.firstOrNull {
                it.length in 2..180 && (exact == null || exact.containsMatchIn(it)) && hasContext(card, it)
            }
    }
}

@Composable
internal fun WordPracticePanel(card: WordCard) {
    val results = WordPractice.read(card.practiceResults)
    @Composable
    fun row(title: String, result: WordPracticeResult?) {
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(if (result == null || result.attempts == 0) "Ещё не проверялось" else "${result.remembered} из ${result.attempts}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Text("Понимание", style = MaterialTheme.typography.titleMedium)
    row("Узнавание", WordPractice.recognition(card.practiceResults))
    for (skill in listOf(WordPracticeSkill.Meaning, WordPracticeSkill.Listening)) row(skill.title, results[skill])
    Text("Активный словарь", style = MaterialTheme.typography.titleMedium)
    if (card.language.startsWith("en")) row(WordPracticeSkill.Collocation.title, results[WordPracticeSkill.Collocation])
    for (skill in listOf(WordPracticeSkill.Reverse, WordPracticeSkill.Cloze, WordPracticeSkill.Use,
        WordPracticeSkill.Pronunciation, WordPracticeSkill.DelayedPronunciation)) row(skill.title, results[skill])
}

@Composable
internal fun WordPracticeSession(cards: List<WordCard>, contexts: List<CardExample>, speaker: Speaker, onClose: () -> Unit,
    onGrade: (Long, WordPracticeSkill, Boolean) -> Unit, onSkillGrade: (SkillTask, RecallGrade, Int) -> Unit) {
    var skill by rememberSaveable { mutableStateOf<WordPracticeSkill?>(null) }
    var queue by rememberSaveable { mutableStateOf<LongArray?>(null) }
    var answered by rememberSaveable { mutableStateOf(0) }
    var skipped by rememberSaveable { mutableStateOf(0) }
    val mode = skill
    val english = cards.firstOrNull()?.language?.startsWith("en") == true
    val context = androidx.compose.ui.platform.LocalContext.current
    if (mode == null) {
        val tag = cards.firstOrNull()?.language ?: com.hanreader.app.lang.Languages.current.tag
        val pairs = remember(tag) { SoundPair.drills(tag) }
        var pairIndex by rememberSaveable(tag) { mutableStateOf(if (cards.isEmpty()) 0 else -1) }
        val pair = pairs.getOrNull(pairIndex)
        if (pair != null) {
            PronunciationDialog(pair.a, pair.first, pair.b, tag, speaker, onClose = { if (cards.isEmpty()) onClose() else pairIndex = -1 },
                pair = pair, onNext = { pairIndex = (pairIndex + 1) % pairs.size })
            return
        }
        AlertDialog(onDismissRequest = onClose, title = { Text("Навыки слов") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (english) Text("Восстанавливай части выражений из своих примеров. После ошибки повторится тот же пропуск.",
                    style = MaterialTheme.typography.bodySmall)
                val items = if (english) listOf(WordPracticeSkill.Collocation) + WordPracticeSkill.entries.filterNot {
                    it == WordPracticeSkill.Collocation
                } else WordPracticeSkill.entries.filterNot { it == WordPracticeSkill.Collocation }
                if (pairs.isNotEmpty()) OutlinedButton(onClick = { pairIndex = 0 },
                    modifier = Modifier.fillMaxWidth()) { Text("Произношение · похожие звуки") }
                for (item in items) OutlinedButton(onClick = { skill = item },
                    modifier = Modifier.fillMaxWidth()) { Text(item.title) }
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("Закрыть") } })
        return
    }
    if (mode == WordPracticeSkill.DelayedPronunciation) {
        DelayedSession(cards, contexts, speaker, onClose, onSkillGrade)
        return
    }
    val ids = queue
    if (ids == null) {
        LaunchedEffect(mode) {
            if (english && mode in SkillPractice.directions) {
                try { com.hanreader.app.en.EnEngine.warmUp(context.applicationContext).await() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { /* Saved expressions still work offline without dictionary analysis. */ }
            }
            queue = withContext(Dispatchers.Default) { SkillPractice.manualQueue(cards, contexts, mode) }
        }
        Text("Подбираем слова…")
        return
    }
    val card = ids.asSequence().mapNotNull { id -> cards.firstOrNull { it.id == id } }.firstOrNull()
    if (card == null) {
        val empty = answered + skipped == 0
        AlertDialog(onDismissRequest = onClose, title = { Text(if (empty) "Нет подходящих слов" else "Тренировка завершена") },
            text = { Text(when {
                empty && mode == WordPracticeSkill.Collocation -> "Сохрани выражение вместе с примером из книги, например look up в She looked it up."
                empty && mode == WordPracticeSkill.Cloze -> "Сохрани слово с предложением, в котором его можно скрыть."
                empty -> "Добавь в словарь слова с переводом."
                else -> "Проверено слов · $answered" + if (skipped > 0) "\nПропущено · $skipped" else ""
            }) }, confirmButton = { TextButton(onClick = onClose) { Text("Готово") } })
    } else key(card.id) {
        fun advance(skip: Boolean) {
            if (skip) skipped++ else answered++
            queue = ids.dropWhile { it != card.id }.drop(1).toLongArray()
        }
        if (mode in SkillPractice.directions) {
            val task = remember(card.id, mode) {
                val last = CardHistory.read(card.practiceResults).firstOrNull { it.skill == mode.name }
                SkillPractice.task(card, mode, contexts, last?.exampleId ?: 0L)
            }
            if (task == null) LaunchedEffect(card.id) { advance(true) }
            else SkillExercise(task, speaker, onSkip = { advance(true) }) { grade, hints ->
                onSkillGrade(task, grade, hints)
                advance(false)
            }
        } else if (mode == WordPracticeSkill.Pronunciation) {
            val example = remember(card.id, contexts, card.example) { WordPractice.voiceExample(card, contexts) }
            val ambiguous = remember(cards, card.word, card.reading, card.language) {
                cards.any { it.language == card.language && it.word == card.word && !it.reads(card.reading) }
            }
            PronunciationDialog(card.word, card.reading, example, card.language, speaker, onClose,
                disambiguation = card.translation.takeIf { ambiguous },
                onSkip = { advance(true) }, grade = { result ->
                    val source = contexts.firstOrNull { it.cardId == card.id && it.example.trim() == example }
                    onSkillGrade(SkillTask(card, mode, exampleId = source?.id ?: 0L), result, if (result == RecallGrade.HELPED) 1 else 0)
                    advance(false)
                })
        } else {
            val example = contexts.firstOrNull { it.cardId == card.id && WordPractice.hasContext(card, it.example) }?.example
                ?: card.example.takeIf { WordPractice.hasContext(card, it) }
            fun rate(remembered: Boolean) {
                onGrade(card.id, mode, remembered)
                advance(false)
            }
            WordPracticeDialog(card, example, mode, onClose = onClose, onGrade = ::rate)
        }
    }
}

@Composable
private fun WordPracticeDialog(card: WordCard, example: String?, skill: WordPracticeSkill,
    onClose: () -> Unit, onGrade: (Boolean) -> Unit) {
    var seen by rememberSaveable(card.id, skill) { mutableStateOf(false) }
    var sentence by rememberSaveable(card.id, skill) { mutableStateOf("") }
    var contextError by rememberSaveable(card.id, skill) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose, title = { Text(skill.title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(skill.prompt)
            Text(card.word, fontFamily = WordFont,
                style = MaterialTheme.typography.headlineSmall)
            if (skill == WordPracticeSkill.Use) {
                OutlinedTextField(sentence, onValueChange = { sentence = it.take(350); contextError = false },
                    modifier = Modifier.fillMaxWidth(), enabled = !seen, label = { Text("Моё предложение") },
                    minLines = 2, maxLines = 4, isError = contextError,
                    supportingText = if (contextError) ({ Text("Добавь слово и контекст в том же предложении.") }) else null)
            }
            if (seen) {
                if (card.reading.isNotBlank()) Text(card.reading)
                Text(card.translation)
                if (skill == WordPracticeSkill.Use && !example.isNullOrBlank()) {
                    Text("Пример", style = MaterialTheme.typography.labelLarge)
                    Text(example, fontFamily = WordFont)
                }
                Text("Оцени свой ответ", style = MaterialTheme.typography.bodySmall)
            }
        }
    }, confirmButton = {
        when {
            seen -> TextButton(onClick = { onGrade(true) }) { Text("Удалось") }
            else -> TextButton(onClick = {
                if (skill == WordPracticeSkill.Use && !WordPractice.hasContext(card, sentence)) contextError = true
                else seen = true
            }) { Text(if (skill == WordPracticeSkill.Use) "Сравнить" else "Показать ответ") }
        }
    }, dismissButton = {
        if (seen) TextButton(onClick = { onGrade(false) }) { Text("Не удалось") }
        else TextButton(onClick = onClose) { Text("Закрыть") }
    })
}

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

internal enum class WordPracticeSkill(val title: String, val prompt: String) {
    Meaning("Значение", "Вспомни значение слова."),
    Pronunciation("Произношение", "Произнеси слово вслух, затем сравни с озвучкой."),
    Listening("Понимание на слух", "Прослушай слово и вспомни его значение."),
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
}

@Composable
internal fun WordPracticePanel(card: WordCard) {
    val results = WordPractice.read(card.practiceResults)
    for (skill in WordPracticeSkill.entries) {
        val result = results[skill]
        Column {
            Text(skill.title, style = MaterialTheme.typography.bodyLarge)
            Text(if (result == null || result.attempts == 0) "Ещё не проверялось" else "${result.remembered} из ${result.attempts}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun WordPracticeSession(cards: List<WordCard>, contexts: List<CardExample>, speaker: Speaker, onClose: () -> Unit,
    onGrade: (Long, WordPracticeSkill, Boolean) -> Unit) {
    var skill by rememberSaveable { mutableStateOf<WordPracticeSkill?>(null) }
    var queue by rememberSaveable { mutableStateOf(LongArray(0)) }
    var answered by rememberSaveable { mutableStateOf(0) }
    val mode = skill
    if (mode == null) {
        AlertDialog(onDismissRequest = onClose, title = { Text("Навыки слов") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in WordPracticeSkill.entries) OutlinedButton(onClick = {
                    val pool = cards.filter { it.introducedAt != 0L }.ifEmpty { cards }
                    queue = pool.shuffled().sortedBy { WordPractice.read(it.practiceResults)[item]?.attempts ?: 0 }
                        .distinctBy { it.word }.take(5).map { it.id }.toLongArray()
                    skill = item
                }, modifier = Modifier.fillMaxWidth()) { Text(item.title) }
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("Закрыть") } })
    } else {
        val card = queue.asSequence().mapNotNull { id -> cards.firstOrNull { it.id == id } }.firstOrNull()
        if (card == null) {
            AlertDialog(onDismissRequest = onClose, title = { Text("Тренировка завершена") },
                text = { Text("Проверено слов: $answered") }, confirmButton = { TextButton(onClick = onClose) { Text("Готово") } })
        } else key(card.id) {
            val example = contexts.firstOrNull { it.cardId == card.id && WordPractice.hasContext(card, it.example) }?.example
                ?: card.example.takeIf { WordPractice.hasContext(card, it) }
            WordPracticeDialog(card, example, mode, speaker, onClose = onClose, onGrade = {
                onGrade(card.id, mode, it)
                answered++
                queue = queue.dropWhile { id -> id != card.id }.drop(1).toLongArray()
            })
        }
    }
}

@Composable
private fun WordPracticeDialog(card: WordCard, example: String?, skill: WordPracticeSkill, speaker: Speaker,
    onClose: () -> Unit, onGrade: (Boolean) -> Unit) {
    var seen by rememberSaveable(card.id, skill) { mutableStateOf(false) }
    var heard by rememberSaveable(card.id, skill) { mutableStateOf(false) }
    var sentence by rememberSaveable(card.id, skill) { mutableStateOf("") }
    var contextError by rememberSaveable(card.id, skill) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose, title = { Text(skill.title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(skill.prompt)
            if (skill != WordPracticeSkill.Listening || seen) Text(card.word, fontFamily = WordFont,
                style = MaterialTheme.typography.headlineSmall)
            if (skill == WordPracticeSkill.Use) {
                OutlinedTextField(sentence, onValueChange = { sentence = it.take(350); contextError = false },
                    modifier = Modifier.fillMaxWidth(), enabled = !seen, label = { Text("Моё предложение") },
                    minLines = 2, maxLines = 4, isError = contextError,
                    supportingText = if (contextError) ({ Text("Добавь слово и контекст в том же предложении.") }) else null)
            }
            if (skill == WordPracticeSkill.Listening || skill == WordPracticeSkill.Pronunciation) {
                OutlinedButton(enabled = speaker.ready, onClick = {
                    speaker.speak(card.word, card.language)
                    heard = true
                    if (skill == WordPracticeSkill.Pronunciation) seen = true
                }) { Text("Прослушать") }
                if (speaker.message.isNotBlank()) Text(speaker.message, style = MaterialTheme.typography.bodySmall)
            }
            if (seen) {
                if (card.reading.isNotBlank()) Text(card.reading)
                if (skill != WordPracticeSkill.Pronunciation) Text(card.translation)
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
            skill == WordPracticeSkill.Pronunciation -> Unit
            else -> TextButton(enabled = skill != WordPracticeSkill.Listening || heard, onClick = {
                if (skill == WordPracticeSkill.Use && !WordPractice.hasContext(card, sentence)) contextError = true
                else seen = true
            }) { Text(if (skill == WordPracticeSkill.Use) "Сравнить" else "Показать ответ") }
        }
    }, dismissButton = {
        if (seen) TextButton(onClick = { onGrade(false) }) { Text("Не удалось") }
        else TextButton(onClick = onClose) { Text("Закрыть") }
    })
}

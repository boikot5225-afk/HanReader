package com.hanreader.app.writing

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** Only the next memory test after a successful unaided attempt belongs here. */
@Composable
internal fun IndependentWritingStats(profiles: Collection<HanziProfile>) {
    Text("Удаётся ли снова написать знак?", style = MaterialTheme.typography.titleSmall)
    val results = HanziLearning.checkpoints.associateWith { day ->
        profiles.fold(WritingCheckpoint()) { sum, profile ->
            profile.practice.afterWriting[day]?.let { sum + it } ?: sum
        }
    }.filterValues { it.answers.checks > 0 }
    if (results.isEmpty()) {
        Text("После самостоятельного письма попробуй снова через сутки. Здесь появится результат первой попытки.",
            style = MaterialTheme.typography.bodySmall)
        return
    }
    for ((day, result) in results) {
        val title = when (day) {
            1 -> "Через 20–36 часов"
            7 -> "Через 6–8 дней"
            else -> "Через 27–33 дня"
        }
        val hints = if (result.withHint == 0) "" else " · с подсказкой ${result.withHint}"
        Text("$title · ${result.answers.label()}$hints", style = MaterialTheme.typography.bodyMedium)
    }
    Text("После успешного письма по памяти учитываем первую проверку. Подсказка входит в число попыток. " +
        "В успехи попадают только самостоятельные ответы.", style = MaterialTheme.typography.bodySmall)
}

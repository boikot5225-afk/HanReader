package com.hanreader.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.hanreader.app.lang.LanguageEngines
import com.hanreader.app.lang.Languages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
internal fun DelayedSession(
    cards: List<WordCard>, contexts: List<CardExample>, speaker: Speaker,
    onClose: () -> Unit, onGrade: (SkillTask, RecallGrade, Int) -> Unit
) {
    val app = LocalContext.current.applicationContext
    var tasks by remember { mutableStateOf<List<SkillTask>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var done by rememberSaveable { mutableStateOf(longArrayOf()) }
    var correct by rememberSaveable { mutableIntStateOf(0) }
    var skipped by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        try {
            val full = withContext(Dispatchers.Default) {
                val language = Languages.current
                val cjk = language == Languages.CHINESE || language == Languages.JAPANESE
                val engine = if (cjk && cards.any { it.language == language.tag &&
                        WordPracticeSkill.Pronunciation.name in it.practiceResults })
                    LanguageEngines.core(app).await() else null
                DelayedPronunciation.queue(cards, contexts, System.currentTimeMillis(), engine)
            }
            tasks = full
        } catch (e: CancellationException) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw e
            failed = true
        } catch (_: Exception) {
            failed = true
        }
    }
    val task = tasks?.firstOrNull { it.card.id !in done }
    if (task != null) {
        key(task.card.id, task.exampleId) {
            val card = cards.firstOrNull { it.id == task.card.id }
            if (card == null || !remember(task, card, contexts) {
                DelayedPronunciation.current(task, card, contexts, System.currentTimeMillis())
            }) {
                LaunchedEffect(task) { done += task.card.id; skipped++ }
            } else {
                PronunciationDialog(task.sentence!!, "", null, card.language, speaker, onClose,
                    delayedWord = card.word, onSkip = {
                        if (card.id !in done) {
                            done += card.id
                            skipped++
                        }
                    }, grade = { grade ->
                        if (card.id !in done) {
                            done += card.id
                            if (grade == RecallGrade.GOOD) correct++
                            onGrade(task, grade, if (grade == RecallGrade.HELPED) 1 else 0)
                        }
                    })
            }
        }
    } else {
        AlertDialog(onDismissRequest = onClose,
            title = { Text(WordPracticeSkill.DelayedPronunciation.title) },
            text = { Text(when {
                failed -> "Не удалось проверить примеры. Открой задание ещё раз."
                tasks == null -> "Подбираем фразы…"
                done.isEmpty() -> "Сначала произнеси слово без подсказки в «Произношении». Через семь дней здесь появится другая фраза из примеров этой карточки. Нужны два разных примера с самим словом."
                else -> "Самостоятельно · $correct из ${done.size - skipped}. Пропущено · $skipped. Сроки повторения карточек не изменились."
            }) }, confirmButton = { TextButton(onClick = onClose) { Text("Закрыть") } })
    }
}

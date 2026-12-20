package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hanreader.app.AutoSpeechMode
import com.hanreader.app.LexiconDatabase
import com.hanreader.app.Speaker
import com.hanreader.app.writing.HanziComponents
import com.hanreader.app.writing.HanziProgressStore
import com.hanreader.app.writing.HanziStudyScreen
import com.hanreader.app.writing.HanziWordReview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun BookWritingDialog(request: BookWritingRequest, speaker: Speaker, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var attempt by remember(request) { mutableIntStateOf(0) }
    val result by produceState<Result<BookWritingChoices>?>(null, request, attempt) {
        value = null
        value = try {
            val data = withContext(Dispatchers.IO) {
                val graph = HanziComponents.load(context)
                val profiles = HanziProgressStore(context).all()
                val previous = if (request.historyEnabled)
                    request.history(LexiconDatabase.get(context).wordHistoryDao()) else null
                request.choices(previous, profiles, System.currentTimeMillis()) { graph[it] != null }
            }
            Result.success(data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            val options = result?.getOrNull()
            val page = options?.page?.takeIf { it.cards.isNotEmpty() }
            val recent = options?.recent
            var selected by remember(options) { mutableStateOf<BookWritingSet?>(null) }
            val session = selected ?: listOfNotNull(page, recent).singleOrNull()
            val title = request.book.title.ifBlank { "Открытая книга" }
            if (session != null) {
                val source = if (session == page) "С этой страницы" else "Из прочитанного"
                // The sign trainer persists its own progress. Never rate or create a saved
                // word for a transient book exercise. Voice is available only on demand.
                val review = remember(session, speaker) {
                    HanziWordReview(session.cards, speaker, AutoSpeechMode.OFF, bookTitle = "$source · $title",
                        visibleBookSigns = request.visibleSigns) { _, _ -> }
                }
                HanziStudyScreen(cards = session.cards, examples = session.examples, wordReview = review, onClose = onClose)
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Письмо по книге", style = MaterialTheme.typography.headlineSmall)
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    when {
                        result == null -> CircularProgressIndicator()
                        options == null -> {
                            Text("Не удалось подготовить слова. Можно вернуться к чтению и попробовать позже.")
                            OutlinedButton(onClick = { attempt++ }) { Text("Повторить") }
                        }
                        page == null || recent == null ->
                            Text("Пока нет подходящих слов для письма. Открой страницу с китайским текстом. " +
                                "Знаки с целью «Достаточно узнавать» можно пропустить.")
                        else -> {
                            Text("Выбери отрывок для занятия. Можно писать слова сразу, без добавления в карточки.")
                            Button(modifier = Modifier.fillMaxWidth(), onClick = { selected = recent }) {
                                Text("Из прочитанного · слов ${recent.cards.size}")
                            }
                            Text("Эта страница и недавние встречи в этой книге до текущего места.",
                                style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { selected = page }) {
                                Text("Только эта страница · слов ${page.cards.size}")
                            }
                        }
                    }
                    TextButton(onClick = onClose) { Text("Вернуться к чтению") }
                }
            }
        }
    }
}

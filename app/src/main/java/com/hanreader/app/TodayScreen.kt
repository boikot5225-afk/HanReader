package com.hanreader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Russian: Locale = Locale.forLanguageTag("ru")

@Composable
fun TodayScreen(
    cards: List<WordCard>,
    settings: LearningSettings,
    now: Long,
    padding: PaddingValues,
    onStart: (ReviewMode) -> Unit,
    onShowHard: () -> Unit,
    onImport: () -> Unit,
    onRead: () -> Unit,
    onHanziStudy: (() -> Unit)? = null,
    onWordPractice: (() -> Unit)? = null,
    onReadingPractice: (() -> Unit)? = null,
) {
    val recognition = remember(cards, now, settings.dailyNewWords) {
        ReviewQueue.build(cards, ReviewMode.RECOGNITION, now, dailyLimit = settings.dailyNewWords)
    }
    val writing = remember(cards, now, settings.dailyNewWords) {
        ReviewQueue.build(cards, ReviewMode.WRITING, now, dailyLimit = settings.dailyNewWords)
    }
    val learned = remember(cards) { cards.count(WordFilter.LEARNED::accepts) }
    val hard = remember(cards) {
        cards.map { it to it.recentErrors() }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(3).map { it.first }
    }
    val summary = remember(recognition, cards, now) { recognitionSummary(recognition, cards, now) }
    val date = remember(now / 3_600_000L) {
        SimpleDateFormat("EEEE, d MMMM", Russian).format(Date(now))
            .replaceFirstChar { it.titlecase(Russian) }
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val low = maxHeight < 300.dp && maxWidth >= 450.dp
        val stack = maxWidth.value / LocalDensity.current.fontScale < 340f
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!low) Text(date, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            if (cards.isEmpty()) {
                EmptyCards(low, onRead, onImport)
            } else {
                HomeAction("Узнавание", summary, "Начать: карточки", low, enabled = recognition.due.isNotEmpty()) {
                    onStart(ReviewMode.RECOGNITION)
                }
            }
            if (low) Text(date, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            com.hanreader.app.reader.TransferEntry(settings.language, cards = cards)
            if (onReadingPractice != null && cards.isNotEmpty()) {
                OutlinedButton(onClick = onReadingPractice, modifier = Modifier.fillMaxWidth()) { Text("Слова в чтении") }
            }
            if (onWordPractice != null) {
                OutlinedButton(onClick = onWordPractice, modifier = Modifier.fillMaxWidth()) { Text(if (cards.isEmpty()) "Произношение · похожие звуки" else "Навыки слов") }
            }
            if (cards.isNotEmpty() || onHanziStudy != null) {
                OutlinedButton(
                    onClick = onHanziStudy ?: { onStart(ReviewMode.WRITING) },
                    enabled = onHanziStudy != null || writing.due.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(LexiconIcons.Pen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    val count = writing.due.size
                    Text(if (cards.isEmpty()) "Письмо" else "Письмо · $count " +
                        RussianText.plural(count, "карточка", "карточки", "карточек"))
                }
            }
            if (cards.isNotEmpty()) {
                val stats: @Composable (Modifier) -> Unit = { tile ->
                    StatTile(
                        title = "Новые сегодня",
                        value = recognition.introducedToday.toString(),
                        total = " / " + recognition.dailyLimit,
                        fraction = recognition.introducedToday.toFloat() / recognition.dailyLimit.coerceAtLeast(1),
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = tile
                    )
                    StatTile(
                        title = "Интервал от 30 дней",
                        value = learned.toString(),
                        total = " / " + cards.size,
                        fraction = learned.toFloat() / cards.size.coerceAtLeast(1),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = tile
                    )
                }
                if (stack) stats(Modifier.fillMaxWidth())
                else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { stats(Modifier.weight(1f)) }
                Text("Считаем интервал узнавания у слов без отметки «Трудные».",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (hard.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Трудные слова", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onShowHard) { Text("Все") }
                }
                Panel(Modifier.fillMaxWidth()) {
                    hard.forEachIndexed { index, card ->
                        DifficultWord(card, stack)
                        if (index < hard.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** This queue describes recognition only. Writing and contextual practice have their own schedules. */
internal fun recognitionSummary(plan: ReviewPlan, cards: List<WordCard>, now: Long): String {
    if (plan.due.isNotEmpty()) {
        val newCount = plan.due.count { it.introducedAt == 0L }
        val repeatCount = plan.due.size - newCount
        return "$newCount " + RussianText.plural(newCount, "новое", "новых", "новых") +
            " · $repeatCount " + RussianText.plural(repeatCount, "повторение", "повторения", "повторений")
    }
    if (plan.unseenTotal > 0 && plan.remainingNew == 0) return "Лимит новых слов на сегодня исчерпан."
    val nextDue = cards.asSequence().filter { it.introducedAt != 0L }
        .map { ReviewSchedule.dueAt(it, ReviewMode.RECOGNITION) }.filter { it > now }.minOrNull()
    return if (nextDue == null) "Сейчас нет карточек на узнавание."
        else "Следующее повторение через " + RussianText.duration(nextDue - now) + "."
}

@Composable
private fun DifficultWord(card: WordCard, stack: Boolean) {
    val padding = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
    val word: @Composable () -> Unit = {
        Text(
            card.word, fontFamily = WordFont, fontWeight = FontWeight.SemiBold,
            fontSize = 22.sp, lineHeight = 28.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = if (stack) Modifier.fillMaxWidth() else Modifier.widthIn(min = 56.dp, max = 112.dp)
        )
    }
    val meaning: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text(card.translation, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (card.reading.isNotEmpty()) {
                Text(card.reading, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val mistakes: @Composable () -> Unit = {
        val lapses = card.recentErrors()
        Pill(
            "$lapses " + RussianText.plural(lapses, "ошибка", "ошибки", "ошибок"),
            container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer
        )
    }
    if (stack) {
        Column(padding, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            word()
            meaning(Modifier.fillMaxWidth())
            mistakes()
        }
    } else {
        Row(padding, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            word()
            meaning(Modifier.weight(1f))
            mistakes()
        }
    }
}

@Composable
private fun StatTile(
    title: String,
    value: String,
    total: String,
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier
) {
    Panel(modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value + total, style = MaterialTheme.typography.titleLarge)
            ProgressBar(fraction, Modifier.fillMaxWidth(), color = color)
        }
    }
}

package com.hanreader.app.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hanreader.app.Panel
import com.hanreader.app.WordCard

/** A word in the cards, tapped in the text: where it stands, a quick review and its picture. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StudyWordPanel(
    cards: List<WordCard>,
    meaningHere: String,
    sentence: String,
    matched: WordCard?,
    recallOpportunity: Boolean,
    openedAt: Long,
    onAnswer: (WordCard, ReadingAnswer, Boolean, (String) -> Unit) -> Unit
) {
    val eligible = matched?.let { readingCard(listOf(it), meaningHere) }
    val card = eligible ?: run {
        if (cards.isNotEmpty()) Text("Есть карточки этого слова. Значение здесь неоднозначно, поэтому повтор пропущен.",
            style = MaterialTheme.typography.bodySmall)
        return
    }
    val now = remember(card.id, card.nextReviewAt) { System.currentTimeMillis() }
    var feedback by remember(card.id, meaningHere, sentence) { mutableStateOf<String?>(null) }
    var sending by remember(card.id, meaningHere, sentence) { mutableStateOf(false) }
    val options = readingChoices(card, now, recallOpportunity, openedAt)
    Panel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("В карточках · ${card.translation}", style = MaterialTheme.typography.titleSmall)
            when {
                feedback != null -> Text(feedback.orEmpty(), style = MaterialTheme.typography.bodySmall)
                options.isEmpty() -> Text(StudyStages.nextReview(card, now), style = MaterialTheme.typography.bodySmall)
                else -> {
                    if (ReadingAnswer.SOONER !in options) Text(
                        if (recallOpportunity) "Как ты понял слово до открытия словаря?" else "Если понадобилась помощь, отметь это для повтора.",
                        style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (choice in options) OutlinedButton(enabled = !sending, onClick = {
                            if (!sending && feedback == null) {
                                sending = true
                                onAnswer(card, choice, recallOpportunity) { feedback = it; sending = false }
                            }
                        }) { Text(choice.label) }
                    }
                }
            }
            com.hanreader.app.images.CardPictureEditor(card, sentence = card.example.ifBlank { sentence })
        }
    }
}

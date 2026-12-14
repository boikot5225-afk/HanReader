package com.hanreader.app.writing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.hanreader.app.WordFont

@Composable
internal fun HanziComparison(
    contrast: HanziContrast,
    lexicon: SignLexicon,
    nextLabel: String,
    onContinue: () -> Unit,
) {
    val target = contrast.signs[0]
    val confused = contrast.signs[1]
    val first = rememberHanzi(target)
    val second = rememberHanzi(confused)
    val marks = remember(contrast, first, second) {
        when {
            contrast.marks.isNotEmpty() -> contrast.marks
            first != null && second != null -> {
                val (left, right) = pairContrastMarks(first.medians, second.medians)
                mapOf(target to left, confused to right)
            }
            else -> emptyMap()
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ComparisonSign("Нужный знак", target, lexicon.clue(target), first, marks[target].orEmpty(), Modifier.weight(1f))
            ComparisonSign("Похожий знак", confused, lexicon.clue(confused), second, marks[confused].orEmpty(), Modifier.weight(1f))
        }
        contrast.difference?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (contrast.difference == null && marks.values.any { it.isNotEmpty() }) {
            Text("Сравни выделенные черты.", style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = onContinue, modifier = Modifier.fillMaxWidth()) { Text(nextLabel) }
    }
}

@Composable
private fun ComparisonSign(label: String, sign: String, clue: String, example: HanziCharacterData?, marks: Set<Int>, modifier: Modifier) {
    val color = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        if (example == null) Text(sign, fontFamily = WordFont, style = MaterialTheme.typography.headlineLarge)
        else HanziDiagram(example, Modifier.size(100.dp).semantics { contentDescription = "Образец $sign" }) { index ->
            if (index in marks) color.error else color.onSurface
        }
        Text(listOf(sign, clue).filter(String::isNotBlank).joinToString(" · "), fontFamily = WordFont,
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

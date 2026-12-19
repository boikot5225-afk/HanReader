package com.hanreader.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Keep the first action visible in short landscape windows, without shrinking the user's text. */
@Composable
internal fun HomeAction(
    title: String,
    detail: String,
    label: String,
    sideBySide: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val largeText = LocalDensity.current.fontScale > 1.5f
    var expanded by remember(title) { mutableStateOf(false) }
    var truncated by remember(title) { mutableStateOf(false) }
    val headline: @Composable () -> Unit = {
        val toggle = if (truncated || expanded) {
            Modifier.clickable(onClickLabel = if (expanded) "Свернуть" else "Показать название целиком") {
                expanded = !expanded
            }
        } else Modifier
        Text(
            title, modifier = Modifier.fillMaxWidth().then(toggle).semantics { heading() },
            style = if (largeText || sideBySide) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold, maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis, onTextLayout = { layout ->
                truncated = layout.lineCount > 0 && layout.isLineEllipsized(layout.lineCount - 1)
            }
        )
    }
    val description: @Composable () -> Unit = {
        Text(detail, modifier = Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val action: @Composable () -> Unit = {
        Button(
            onClick = onClick, enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape = RoundedCornerShape(14.dp), contentPadding = PaddingValues(10.dp)
        ) {
            Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }
    Panel(Modifier.fillMaxWidth()) {
        if (sideBySide) {
            Row(
                Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    headline()
                    if (!largeText) description()
                }
                Column(Modifier.weight(1f)) { action() }
            }
            if (largeText) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                description()
            }
        } else {
            Column(Modifier.padding(if (largeText) 12.dp else 18.dp)) {
                headline()
                description()
                Spacer(Modifier.height(if (largeText) 12.dp else 24.dp))
                action()
            }
        }
    }
}

@Composable
internal fun EmptyCards(sideBySide: Boolean, onRead: () -> Unit, onImport: () -> Unit) {
    HomeAction(
        "Словарь пока пуст",
        "Коснись слова в книге и сохрани его вместе с фразой. Можно без сети.",
        "К книгам", sideBySide, onClick = onRead
    )
    androidx.compose.material3.TextButton(onClick = onImport, modifier = Modifier.fillMaxWidth()) {
        Text("Перейти к импорту")
    }
}

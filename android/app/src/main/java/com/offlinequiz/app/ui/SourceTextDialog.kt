package com.offlinequiz.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.launch

@Composable
internal fun SourceTextDialog(text: String, selectedLines: Set<Int> = emptySet(), onDismiss: () -> Unit) {
    val lines = remember(text) { text.split(Regex("\r\n|\n|\r")) }
    val scope = rememberCoroutineScope()
    val first = selectedLines.minOrNull() ?: 1
    val last = selectedLines.maxOrNull() ?: first
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (first - 1).coerceIn(0, lines.lastIndex))
    Dialog(onDismissRequest = onDismiss) {
        GlassDialogPanel {
            Column(Modifier.padding(18.dp).fillMaxWidth().fillMaxHeight(.85f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("导入文字", style = MaterialTheme.typography.titleLarge)
                if (selectedLines.isNotEmpty()) Text("已高亮关联内容。", style = MaterialTheme.typography.bodySmall)
                if (last - first + 1 > selectedLines.size && selectedLines.isNotEmpty()) {
                    Row {
                        for (lineNo in listOf(first, last)) {
                            TextButton(onClick = { scope.launch { state.scrollToItem((lineNo - 1).coerceIn(0, lines.lastIndex)) } }) {
                                Text("第 $lineNo 行")
                            }
                        }
                    }
                }
                LazyColumn(state = state, modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    itemsIndexed(lines) { index, line ->
                        val selected = index + 1 in selectedLines
                        val color = MaterialTheme.colorScheme.primary
                        Row(Modifier.fillMaxWidth().background(if (selected) color.copy(alpha = .15f) else Color.Transparent,
                            RoundedCornerShape(10.dp)).padding(horizontal = 6.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${index + 1}", color = if (selected) color else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(40.dp))
                            SelectionContainer { Text(line.ifEmpty { " " }, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
                GlassActionButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("关闭") }
            }
        }
    }
}

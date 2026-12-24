package com.offlinequiz.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offlinequiz.app.model.PracticeResults
import com.offlinequiz.app.model.PracticeState

/** Only completed rounds are passed here. Looking at an answer cannot resubmit or edit it. */
@Composable
internal fun AnswerSheetDialog(state: PracticeState, close: () -> Unit) {
    val total = state.session.total
    val grid = rememberLazyGridState()
    val answers = remember(state) { state.answers.associateBy { it.position } }
    var index by rememberSaveable(state.session.id) { mutableIntStateOf(if (total == 1) 0 else -1) }
    fun back() { if (index >= 0 && total > 1) index = -1 else close() }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.padding(14.dp).widthIn(max = 560.dp)) {
            GlassDialogPanel {
                Column(Modifier.padding(16.dp).heightIn(max = 680.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (index < 0) "答题卡" else "本轮回看", Modifier.weight(1f),
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        TextButton(onClick = close) { Text("关闭") }
                    }
                    if (index < 0) {
                        Text("✓ 正确    × 错误    – 跳过    ? 不确定", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp))
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(52.dp), state = grid,
                            modifier = Modifier.weight(1f, fill = false),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(total) { position ->
                                val answer = answers[position]
                                val colors = MaterialTheme.colorScheme
                                val (symbol, tint) = when (answer?.result) {
                                    PracticeResults.CORRECT, PracticeResults.REMEMBERED ->
                                        if (answer.userAnswer.uncertain) "?" to colors.primary else "✓" to colors.secondary
                                    PracticeResults.INCORRECT, PracticeResults.FORGOTTEN -> "×" to colors.error
                                    else -> "–" to colors.onSurfaceVariant
                                }
                                val label = if (symbol == "?") "答对但不确定" else answer?.resultLabel.orEmpty()
                                Column(Modifier.glassSurface(16.dp).background(tint.copy(alpha = 0.12f))
                                    .clickable { index = position }.semantics { contentDescription = "第 ${position + 1} 题，$label" }
                                    .heightIn(min = 56.dp), verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${position + 1}", color = tint, fontWeight = FontWeight.Bold)
                                    Text(symbol, style = MaterialTheme.typography.labelMedium, color = tint)
                                }
                            }
                        }
                    } else {
                        PreviousQuestionView(Modifier.weight(1f), state.session.questions[index], answers[index], index, total)
                        if (total > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { index-- }, enabled = index > 0) { Text("上一题") }
                            TextButton(onClick = ::back) { Text("答题卡") }
                            TextButton(onClick = { index++ }, enabled = index + 1 < total) { Text("下一题") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RoundReplaceDialog(
    title: String, detail: String, enabled: Boolean,
    dismiss: () -> Unit, confirm: () -> Unit
) {
    Dialog(onDismissRequest = dismiss) {
        GlassDialogPanel {
            Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(detail, style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = dismiss) { Text("取消") }
                    WarmButton(onClick = confirm, enabled = enabled, modifier = Modifier.weight(1f)) {
                        Text(if (enabled) "确认重新开始" else "正在确认…")
                    }
                }
            }
        }
    }
}

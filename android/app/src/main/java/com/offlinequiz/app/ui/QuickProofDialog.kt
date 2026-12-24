package com.offlinequiz.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offlinequiz.app.ProofDraft
import com.offlinequiz.app.model.QuestionTypes
import com.offlinequiz.app.model.StoredQuestion

@Composable
internal fun QuickProofDialog(
    draft: ProofDraft, files: ProofFiles, hasEdit: Boolean, next: Int?,
    dismiss: () -> Unit, undo: () -> Unit, skip: (Int) -> Unit, confirm: (Int?) -> Unit
) {
    val q = draft.question
    val parts = remember(draft) { files.imported.sources.parts(q.sourceLines) }
    var discarding by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    var choosingType by remember { mutableStateOf(false) }
    fun close() {
        if (draft.dirty) discarding = true else dismiss()
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.imePadding().padding(12.dp).widthIn(max = 560.dp)) {
            GlassDialogPanel {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("校对 · 第 ${q.originalNumber ?: draft.index + 1} 题",
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { choosingType = true }) {
                            Text(if (q.type == QuestionTypes.UNKNOWN) "选择题型" else "${q.typeLabel}  ▾")
                        }
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val reasons = reviewReasonLabels(q.originalReviewReasons)
                        if (!hasEdit || !q.confirmed) {
                            if (reasons.isNotEmpty()) Text(reasons.joinToString("，"),
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        ProofSource(files, parts, draft)
                        OutlinedTextField(value = q.stem, onValueChange = draft.editor::updateStem,
                            label = { Text("题干") }, maxLines = 5, colors = glassFieldColors(),
                            modifier = Modifier.fillMaxWidth())
                        when {
                            q.isChoice -> QuickChoices(draft, q)
                            q.isTrueFalse -> TrueFalseEditor(q, draft.editor)
                            q.isFillBlank -> QuickBlanks(draft, q)
                            q.isShortAnswer -> OutlinedTextField(
                                value = q.referenceAnswer.orEmpty(), onValueChange = draft.editor::updateReferenceAnswer,
                                label = { Text("参考答案") }, minLines = 2, maxLines = 6,
                                colors = glassFieldColors(), modifier = Modifier.fillMaxWidth())
                        }
                        Spacer(Modifier.height(2.dp))
                    }
                    draft.message?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = ::close) { Text("取消") }
                        if (hasEdit) TextButton(onClick = { restoring = true }) { Text("还原") }
                        else if (next != null && !draft.dirty) TextButton(onClick = { skip(next) }) { Text("稍后") }
                        WarmButton(onClick = { confirm(next) }, modifier = Modifier.weight(1f)) {
                            Text(if (next != null) "确认并继续" else "确认")
                        }
                    }
                }
            }
        }
    }
    if (choosingType) QuestionTypeDialog(q.type, draft.editor) { choosingType = false }
    if (discarding) DiscardProofDialog(false, { discarding = false }, dismiss)
    if (restoring) DiscardProofDialog(true, { restoring = false }, undo)
}

@Composable
private fun QuickChoices(draft: ProofDraft, q: StoredQuestion) {
    var expanded by remember { mutableStateOf(q.options.size < 2 || q.options.any { it.key.isBlank() }) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (q.type == QuestionTypes.SINGLE_CHOICE) "点选正确项" else "点选所有正确项",
            modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "调整选项") }
    }
    if (expanded) {
        ChoiceEditor(q, draft.editor)
        return
    }
    q.options.forEachIndexed { index, option ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(
                selected = q.answers.any { it.trim().equals(option.key, ignoreCase = true) },
                onClick = { draft.editor.toggleChoiceAnswer(option.key) },
                label = { Text(option.key) }
            )
            OutlinedTextField(value = option.text, onValueChange = { draft.editor.updateOptionText(index, it) },
                placeholder = { Text("选项 ${option.key}") }, colors = glassFieldColors(), maxLines = 4,
                modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun QuickBlanks(draft: ProofDraft, q: StoredQuestion) {
    var expanded by remember { mutableStateOf(q.answers.isEmpty()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("填空答案", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "更多设置") }
    }
    if (expanded) {
        FillBlankEditor(q, draft.editor)
        return
    }
    q.answers.forEachIndexed { index, answer ->
        OutlinedTextField(value = answer, onValueChange = { draft.editor.updateBlankAnswer(index, it) },
            label = { Text("第 ${index + 1} 空") }, colors = glassFieldColors(), modifier = Modifier.fillMaxWidth())
        val alternatives = q.acceptableAnswers.getOrNull(index).orEmpty().filter { it.isNotBlank() }
        if (alternatives.isNotEmpty()) Text("也接受  ${alternatives.joinToString("、")}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun DiscardProofDialog(restore: Boolean, stay: () -> Unit, discard: () -> Unit,
                                all: Boolean = false) {
    Dialog(onDismissRequest = stay) {
        GlassDialogPanel {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(when {
                    restore -> "还原为最初的识别结果？"
                    all -> "离开后将丢失本次校对内容"
                    else -> "放弃这次修改？"
                }, style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = discard, modifier = Modifier.weight(1f)) {
                        Text(if (restore) "还原" else "放弃修改", color = MaterialTheme.colorScheme.error)
                    }
                    WarmButton(onClick = stay, modifier = Modifier.weight(1f)) { Text("继续校对") }
                }
            }
        }
    }
}

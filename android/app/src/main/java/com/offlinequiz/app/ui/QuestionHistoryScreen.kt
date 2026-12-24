package com.offlinequiz.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import com.offlinequiz.app.ui.WarmButton as Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offlinequiz.app.model.HistorySnapshotView
import com.offlinequiz.app.model.PracticeAnswerKinds
import com.offlinequiz.app.model.PracticeHistoryText
import com.offlinequiz.app.model.PracticeMastery
import com.offlinequiz.app.model.PracticeResults
import com.offlinequiz.app.model.QuestionHistoryRecord
import com.offlinequiz.app.model.QuestionTypes
import com.offlinequiz.app.viewmodel.QuestionHistoryViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuestionHistoryScreen(
    libraryId: String,
    questionId: String,
    onBack: () -> Unit,
    onEditQuestion: (String) -> Unit
) {
    val viewModel: QuestionHistoryViewModel = viewModel()
    val today = practiceDay()
    LaunchedEffect(libraryId, questionId, today) { viewModel.load(libraryId, questionId) }
    BackHandler { onBack() }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = { Text("题目历史") }
            )
        }
    ) { padding ->
        val history = viewModel.history?.takeIf { it.questionId == questionId }
        when {
            viewModel.loading && history == null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator()
            }
            viewModel.error != null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(viewModel.error ?: "题目历史读取失败")
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onBack) { Text("返回") }
                    Button(onClick = viewModel::retry) { Text("重试") }
                }
            }
            history == null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator()
            }
            else -> LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    val question = history.question
                    GlassPanel {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    question?.let {
                                        "当前题目 · " + QuestionTypes.label(it.type) +
                                            (it.originalNumber?.let { n -> " · 原编号 $n" } ?: "")
                                    } ?: "题目已不存在",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                                if (question != null) {
                                    TextButton(onClick = { onEditQuestion(question.id) }) { Text("校对题目") }
                                }
                            }
                            Text(
                                question?.stem ?: "题库中已没有这道题，以下保留当时的作答。",
                                style = MaterialTheme.typography.bodyLarge
                            )
                            question?.options?.forEach { option ->
                                Text(
                                    "${option.key}. ${option.text}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            history.stats?.let { stats ->
                                val colors = MaterialTheme.colorScheme
                                val state = when {
                                    stats.review?.uncertain == true -> "答对但不确定"
                                    stats.mastery is PracticeMastery.Due -> "待改正"
                                    stats.mastery is PracticeMastery.Passed ->
                                        if (stats.mastery.kind == PracticeAnswerKinds.AUTOMATIC) "上次答对" else "上次自评记得"
                                    else -> stats.mastery.label
                                }
                                Text(
                                    listOfNotNull(state, stats.review?.label(today.first)).joinToString(" · "),
                                    modifier = Modifier.padding(top = 4.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = when {
                                        stats.mastery.isDue -> colors.error
                                        stats.review != null -> colors.primary
                                        else -> colors.onSurfaceVariant
                                    }
                                )
                                Text(
                                    "正确 ${stats.totals.correct} · 错误 ${stats.totals.incorrect} · " +
                                        "跳过 ${stats.skipped} · 正确率 ${stats.totals.accuracyLabel}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                if (stats.contentChanged) {
                                    Text("题目已修改，旧作答保留当时的判分。",
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                val records = history.records
                if (records.isEmpty()) {
                    item {
                        Text(
                            "还没有作答记录。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    item {
                        Text(
                            "答题记录 · ${records.size} 条",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    items(records, key = { it.answer.id }) { record ->
                        HistoryRecordCard(
                            record = record,
                            showVersionWarning = history.question != null
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRecordCard(record: QuestionHistoryRecord, showVersionWarning: Boolean) {
    val answer = record.answer
    val snapshotView = remember(record) { HistorySnapshotView.of(record) }
    val shuffled = !record.referenceSnapshot?.optionOrder.isNullOrEmpty()
    var expanded by remember(answer.id) { mutableStateOf(shuffled) }
    val colors = MaterialTheme.colorScheme
    val skipped = answer.kind == PracticeAnswerKinds.SKIPPED
    val failed = answer.result == PracticeResults.INCORRECT || answer.result == PracticeResults.FORGOTTEN
    val tint = when {
        failed -> colors.error
        skipped -> colors.onSurfaceVariant
        answer.userAnswer.uncertain -> colors.primary
        else -> colors.secondary
    }
    GlassPanel(tint = tint.copy(alpha = 0.07f)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                PracticeHistoryText.kindLabel(answer.kind, answer.result) +
                    if (answer.userAnswer.uncertain) " · 不确定" else "",
                style = MaterialTheme.typography.labelLarge,
                color = tint,
                fontWeight = FontWeight.Bold
            )
            Text(formatTimestamp(answer.submittedAt), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
            if (!skipped) Text("你的答案 · " + snapshotView.userAnswer, style = MaterialTheme.typography.bodyMedium)
            record.referenceSnapshot?.let { AnswerHint(it, answer) }
            if (failed && snapshotView.available && record.currentContentVersion && !shuffled) {
                Text("参考答案 · " + snapshotView.referenceAnswer, style = MaterialTheme.typography.bodyMedium)
            }
            if (showVersionWarning && snapshotView.available && !record.currentContentVersion) {
                Text("这条记录使用修改前的题目。", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }

            if (snapshotView.available && (!record.currentContentVersion || shuffled)) {
                if (!record.currentContentVersion) {
                    Text(
                        "当时题目 · ${snapshotView.typeLabel}" + (snapshotView.originalNumber?.let { " · 原编号 $it" } ?: ""),
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold
                    )
                    Text(snapshotView.stem, style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                }
                if (expanded) {
                    if (snapshotView.options.isNotEmpty()) {
                        Text("当时的选项顺序", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        snapshotView.options.forEach { option ->
                            Text("${option.key}. ${option.text}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (!skipped) Text("当时参考答案 · " + snapshotView.referenceAnswer, style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(when {
                        expanded -> "收起"
                        record.currentContentVersion -> "查看当时的选项顺序"
                        skipped -> "查看当时的题目"
                        else -> "查看当时的题目与参考答案"
                    })
                }
            } else if (!snapshotView.available) {
                Text(
                    HistorySnapshotView.UNAVAILABLE_MESSAGE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

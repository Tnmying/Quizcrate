package com.offlinequiz.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.collectAsState
import com.offlinequiz.app.viewmodel.LibraryListViewModel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import com.offlinequiz.app.ui.WarmButton as Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offlinequiz.app.model.PracticeModes
import com.offlinequiz.app.model.PracticeQuestionStats
import com.offlinequiz.app.model.PracticeState
import com.offlinequiz.app.model.QuestionTypes
import com.offlinequiz.app.viewmodel.ActivePracticeState
import com.offlinequiz.app.viewmodel.WrongbookFilter
import com.offlinequiz.app.viewmodel.WrongbookViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WrongbookScreen(
    libraryId: String,
    onBack: () -> Unit,
    onOpenPractice: (String, PracticeState?) -> Unit,
    onOpenHistory: (String) -> Unit,
    onEditQuestion: (String) -> Unit
) {
    val viewModel: WrongbookViewModel = viewModel(key = "wrongbook-$libraryId")
    val libraryList: LibraryListViewModel = viewModel()
    val libraries by libraryList.libraries.collectAsState()
    val libraryName = libraries.firstOrNull { it.library.id == libraryId }?.library?.name
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    val keyword = query.trim()
    val visible = viewModel.visible
    val matches = remember(visible, keyword) { viewModel.matching(keyword) }
    val available = remember(matches) { matches.count { it.practicable } }
    var savedFilter by rememberSaveable { mutableStateOf(viewModel.filter.name) }
    LaunchedEffect(libraryId, practiceDay()) {
        viewModel.selectFilter(WrongbookFilter.valueOf(savedFilter))
        viewModel.load(libraryId)
    }
    val selectFilter: (WrongbookFilter) -> Unit = { filter ->
        savedFilter = filter.name
        viewModel.selectFilter(filter)
        scope.launch { list.scrollToItem(0) }
    }
    BackHandler {
        if (viewModel.tryLeaveScreen()) onBack()
    }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    LaunchedEffect(viewModel.startedPractice) {
        viewModel.startedPractice?.let { started ->
            viewModel.consumeStartedPractice()
            onOpenPractice(started.sessionId, started.initialState)
        }
    }

    val rePracticeEnabled = available > 0 && !viewModel.starting && !viewModel.loading &&
        viewModel.activePracticeState != ActivePracticeState.LOADING &&
        viewModel.activePracticeState != ActivePracticeState.FAILED

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            QuestionSearchTopBar(query, onQueryChange = {
                query = it
                list.requestScrollToItem(0)
            }) {
                if (keyword.isEmpty()) {
                    Text(libraryName?.let { "$it · 错题" } ?: "错题本", maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("“$keyword” · ${matches.size} 题", modifier = Modifier.weight(1f),
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        TextButton(onClick = { query = ""; list.requestScrollToItem(0) }) { Text("清除") }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        val report = viewModel.report
        when {
            viewModel.loading && report == null -> Column(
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
                Text(viewModel.error ?: "统计数据读取失败")
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { if (viewModel.tryLeaveScreen()) onBack() }, modifier = Modifier.weight(1f)) { Text("返回上一页") }
                    Button(onClick = viewModel::retry, modifier = Modifier.weight(1f)) { Text("重试") }
                }
            }
            report == null -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator()
            }
            else -> Column(Modifier.fillMaxSize().padding(padding)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        WrongbookFilter.TODAY to "今日 ${viewModel.today.size}",
                        WrongbookFilter.DUE to "待改正 ${viewModel.due.size}",
                        WrongbookFilter.ALL to "曾答错 ${viewModel.wrongbook.size}"
                    ).forEach { (filter, label) ->
                        GlassFilterButton(viewModel.filter == filter, { selectFilter(filter) }) { Text(label) }
                    }
                }
                if (viewModel.practiceLoadFailed) {
                    TextButton(onClick = viewModel::retryActivePractice) { Text("未能读取进度，点此重试") }
                }
                viewModel.activePractice?.let { active ->
                    GlassActionButton(
                        onClick = { if (viewModel.tryLeaveScreen()) onOpenPractice(active.id, null) },
                        enabled = !viewModel.starting,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    ) { ActionLabel(AppIcons.Play, "继续复习 · ${active.progressLabel}") }
                }
                if (available > 0) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { viewModel.startPractice(PracticeModes.SMART, keyword) },
                            enabled = rePracticeEnabled, modifier = Modifier.weight(1f)) {
                            Text("智能复习 $available 题")
                        }
                        listOf(PracticeModes.SEQUENTIAL, PracticeModes.RANDOM).forEach { mode ->
                            TextButton(onClick = { viewModel.startPractice(mode, keyword) },
                                enabled = rePracticeEnabled) { Text(PracticeModes.label(mode)) }
                        }
                    }
                }
                if (available < matches.size) {
                    Text("${matches.size - available} 题暂不可练习，点题目去校对",
                        Modifier.padding(horizontal = 18.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val showScroller = matches.size >= 12 && (list.canScrollBackward || list.canScrollForward)
                Row(Modifier.weight(1f).fillMaxWidth().padding(end = if (showScroller) 12.dp else 16.dp)) {
                    LazyColumn(
                        state = list, modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (matches.isEmpty()) item {
                            val next = report.overview.nextReviewDay?.minus(report.asOfDay)
                            val hint = when {
                                keyword.isNotEmpty() -> "没有符合搜索条件的题目"
                                viewModel.filter == WrongbookFilter.DUE -> "没有待改正的题目"
                                viewModel.filter == WrongbookFilter.ALL -> "还没有历史错题"
                                next == 1L -> "今天已完成，明天再来复习"
                                next != null -> "今天已完成，$next 天后再来复习"
                                else -> "今天没有需要复习的题目"
                            }
                            GlassCard {
                                Text(hint, style = MaterialTheme.typography.titleMedium)
                                if (keyword.isEmpty() && viewModel.filter == WrongbookFilter.TODAY) {
                                    Text("答错、看过答案或标为不确定的题，会根据之后的作答表现安排复习。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        items(matches, key = { it.questionId }) { stats ->
                            WrongbookRow(
                                stats, report.asOfDay, !viewModel.committing && !viewModel.starting,
                                onOpenHistory = {
                                    if (viewModel.tryLeaveScreen()) onOpenHistory(stats.questionId)
                                },
                                onReview = {
                                    if (stats.practicable) viewModel.reviewQuestion(stats.questionId)
                                    else if (viewModel.tryLeaveScreen()) onEditQuestion(stats.questionId)
                                }
                            )
                        }
                    }
                    if (showScroller) QuestionFastScroller(count = matches.size, list = list)
                }
            }
        }
    }

    viewModel.pendingStartMode?.let { mode ->
        val active = viewModel.activePractice
        val current = active?.let { "上次练到${it.progressLabel}。" } ?: "之前的复习已结束。"
        RoundReplaceDialog(
            title = if (active != null) "重新开始复习？" else "复习进度已变化",
            detail = "${current}开始${PracticeModes.label(mode)}复习将替换这轮进度，保留已提交的记录。其他练习可继续。",
            enabled = !viewModel.starting && !viewModel.committing,
            dismiss = viewModel::cancelPendingStart,
            confirm = viewModel::confirmStartPractice
        )
    }
}

@Composable
private fun WrongbookRow(
    stats: PracticeQuestionStats,
    today: Long,
    actionsEnabled: Boolean,
    onOpenHistory: () -> Unit,
    onReview: () -> Unit
) {
    GlassPanel {
        Column(Modifier.clickable(enabled = actionsEnabled, onClick = onReview)
            .padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${QuestionTypes.label(stats.type)} · 第 ${stats.originalNumber ?: stats.position + 1} 题",
                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                TextButton(onClick = onOpenHistory, enabled = actionsEnabled) { Text("历史") }
            }
            Text(stats.stemSummary, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val status = when {
                !stats.practicable -> "待校对"
                stats.mastery == com.offlinequiz.app.model.PracticeMastery.DueAfterEdit -> "题目已修改，需重练"
                else -> stats.review?.label(today) ?: stats.mastery.label
            }
            val detail = buildList {
                if (stats.historicalWrongCount > 0) add("错 ${stats.historicalWrongCount} 次")
                if (stats.review?.uncertain == true) add("不确定")
                add(status)
            }
            Text(detail.joinToString(" · "), Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (stats.mastery.isDue || !stats.practicable) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary)
        }
    }
}

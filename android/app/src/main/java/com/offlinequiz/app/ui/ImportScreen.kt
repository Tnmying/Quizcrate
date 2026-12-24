package com.offlinequiz.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.lazy.itemsIndexed
import com.offlinequiz.app.ui.WarmButton as Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.offlinequiz.app.ImportUiState
import com.offlinequiz.app.ImportViewModel
import com.offlinequiz.app.importing.ProofLine
import com.offlinequiz.app.importing.ProofPart
import com.offlinequiz.app.importing.ImportCorrections
import com.offlinequiz.app.model.QuestionTypes
import pdfprobe.Model

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
    sessionId: Int,
    initialUri: Uri?,
    onBack: () -> Unit,
    onSaved: (String) -> Unit
) {
    // A new import session gets a fresh ViewModel. This prevents a previous "Saved" state from
    // navigating to the old library before the newly selected source starts parsing.
    val viewModel: ImportViewModel = viewModel(key = "import-$sessionId")
    val state = viewModel.state
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) viewModel.importFiles(uris) }
    val select = { picker.launch(arrayOf("*/*")) }

    LaunchedEffect(initialUri) {
        if (initialUri != null && viewModel.state == ImportUiState.Idle) viewModel.importFiles(listOf(initialUri))
    }
    if (state is ImportUiState.Saved) {
        LaunchedEffect(state.libraryId) { onSaved(state.libraryId) }
    }

    var discard by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun leave(action: () -> Unit) {
        if (state is ImportUiState.Preview && state.corrections.isNotEmpty()) discard = action else action()
    }
    BackHandler { leave { viewModel.requestBack(onBack) } }
    discard?.let { action ->
        DiscardProofDialog(false, { discard = null }, { discard = null; action() }, all = true)
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("导入题库") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        bottomBar = {
            if (state is ImportUiState.Preview) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TextButton(onClick = { leave(viewModel::reset) }, modifier = Modifier.weight(1f)) {
                        Text(if (viewModel.inputText.isNotEmpty()) "修改原文" else "重新选择")
                    }
                    Button(
                        onClick = { viewModel.saveLibrary() },
                        modifier = Modifier.weight(1f)
                    ) { Text("保存到本地") }
                }
            }
        }
    ) { padding ->
        when (val current = state) {
            ImportUiState.Idle -> IdleImport(
                modifier = Modifier.padding(padding),
                viewModel = viewModel,
                onPick = select
            )
            ImportUiState.Parsing -> BusyImport(
                modifier = Modifier.padding(padding),
                title = viewModel.scanProgress ?: "正在本地识别题目…",
                detail = "内容只在本机处理，识别后可预览并保存。",
                cancel = viewModel::cancelParsing
            )
            ImportUiState.Saving -> BusyImport(
                modifier = Modifier.padding(padding),
                title = "正在保存题库…",
                detail = "正在保存来源内容并写入本地数据库。"
            )
            is ImportUiState.Error -> IdleImport(
                modifier = Modifier.padding(padding),
                viewModel = viewModel,
                error = current.message,
                onPick = select
            )
            is ImportUiState.Preview -> PreviewImport(
                modifier = Modifier.padding(padding),
                state = current,
                viewModel = viewModel
            )
            is ImportUiState.Saved -> BusyImport(
                modifier = Modifier.padding(padding),
                title = "题库已保存",
                detail = "正在打开题库…"
            )
        }
    }
}

@Composable
private fun IdleImport(modifier: Modifier, viewModel: ImportViewModel, error: String? = null, onPick: () -> Unit) {
    var showAdvanced by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(viewModel.inputText.isNotBlank()) }
    var showFormatGuide by remember { mutableStateOf(false) }
    if (showFormatGuide) ImportFormatGuideDialog { showFormatGuide = false }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            GlassPanel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("从文件或文字导入", style = MaterialTheme.typography.titleLarge)
                    Text("PDF（含扫描件）、图片、Word、Excel 等\n图片可多选，离线识别后可补充答案。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = onPick) { Text("选择文件") }
                        TextButton(onClick = { showPaste = !showPaste }) { Text(if (showPaste) "收起输入" else "粘贴题目") }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (viewModel.defaultType != "unknown" || viewModel.encoding == "GB18030") {
                        Text("已启用自定义识别设置", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showFormatGuide = true }) { Text("格式说明") }
                        TextButton(onClick = { showAdvanced = !showAdvanced }) { Text(if (showAdvanced) "收起高级选项" else "高级选项") }
                    }
                    if (showAdvanced) {
                        ImportChoice("识别方式", viewModel.defaultType, listOf(
                            "unknown" to "自动识别混合题型", "single_choice" to "无标记题目按单选识别",
                            "multiple_choice" to "无标记题目按多选识别", "true_false" to "无标记题目按判断识别",
                            "fill_blank" to "无标记题目按填空识别", "short_answer" to "无标记题目按简答识别"
                        )) { viewModel.defaultType = it }
                        ImportChoice("文字编码", viewModel.encoding, listOf("自动（UTF-8）" to "自动（UTF-8 / BOM / GB18030）", "GB18030" to "GB18030")) { viewModel.encoding = it }
                        Text("文件仅在本机处理。Word 和 Excel 请使用 DOCX、XLSX。", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (showPaste) item {
            GlassPanel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("或粘贴题目", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = viewModel.inputText,
                        onValueChange = { if (it.length <= 512 * 1024) viewModel.inputText = it },
                        label = { Text("题目原文或复制的表格") },
                        colors = glassFieldColors(),
                        placeholder = { Text("一、单选题\n1、哪项是水的化学式？\nA、H2O\nB、CO2\n答案：A") },
                        minLines = 6, maxLines = 12, modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = viewModel::importText, enabled = viewModel.inputText.isNotBlank()) { Text("识别并预览") }
                }
            }
        }
    }
}

@Composable
private fun ImportChoice(label: String, value: String, choices: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { expanded = true }, modifier = Modifier.glassSurface(16.dp)) {
            Text(choices.firstOrNull { it.first == value }?.second.orEmpty())
        }
        if (expanded) Dialog(onDismissRequest = { expanded = false }) {
            GlassDialogPanel {
                Column(Modifier.padding(18.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(label, style = MaterialTheme.typography.titleMedium)
                    choices.forEach { (key, title) ->
                        TextButton(onClick = { onSelect(key); expanded = false }, modifier = Modifier.fillMaxWidth()) {
                            Text((if (key == value) "✓ " else "") + title,
                                color = if (key == value) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BusyImport(modifier: Modifier, title: String, detail: String, cancel: (() -> Unit)? = null) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(title)
        Spacer(Modifier.height(6.dp))
        Text(
            detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (cancel != null) TextButton(onClick = cancel) { Text("取消识别") }
    }
}

@Composable
private fun PreviewImport(
    modifier: Modifier,
    state: ImportUiState.Preview,
    viewModel: ImportViewModel
) {
    val imported = state.imported
    val questions = imported.result.questions
    val files = ProofFiles(imported, viewModel.pdfFile, viewModel.answerPdfFile)
    val pending = remember(imported, state.corrections) { questions.indices.filter(state::needsReview) }
    val issues = imported.result.anomalies
    var onlyIssues by remember(imported) { mutableStateOf(false) }
    val filter = onlyIssues && (pending.isNotEmpty() || issues.isNotEmpty())
    var source by remember(imported) { mutableStateOf<ProofPart?>(null) }
    var supplement by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.addAnswers(uris)
    }
    source?.let { ProofViewer(files, it) { source = null } }
    viewModel.proof?.let { draft ->
        val next = if (draft.index in pending) pending.firstOrNull { it > draft.index }
            ?: pending.firstOrNull { it < draft.index } else null
        key(draft) {
            QuickProofDialog(draft, files, draft.index in state.corrections, next, viewModel::dismissProof,
                viewModel::undoProof, viewModel::openProof, viewModel::confirmProof)
        }
    }
    fun showSource(keys: Boolean) {
        source = ProofPart(listOf(ProofLine(keys, if (files.pages(keys) > 0) 1 else 0, null, null, "")))
    }
    if (supplement) AnswerDialog(
        state.answerFile,
        onDismiss = { supplement = false },
        pick = { supplement = false; picker.launch(arrayOf("*/*")) },
        apply = { supplement = false; viewModel.addAnswers(emptyList(), it) }
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            GlassPanel {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = viewModel.libraryName, onValueChange = viewModel::updateLibraryName, label = { Text("题库名称") },
                        colors = glassFieldColors(), singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Text("共 ${questions.size} 题 · 可练 ${questions.size - pending.size} 题",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(remember(imported, state.corrections) { typeSummary(state) }, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (imported.ocrPages > 0) Text(
                        "离线识别 ${imported.ocrPages} 页 · 请核对题数、选项和答案",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.answerFile != null) Text(
                        "补充答案 · ${imported.matchedAnswers} 题自动匹配 · ${state.answerFile}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (imported.matchedAnswers > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                    )
                    Row {
                        TextButton(onClick = { showSource(false) }) {
                            Text(if (files.paper != null) "查看原卷" else "查看原文")
                        }
                        TextButton(onClick = { supplement = true }) {
                            Text(if (state.answerFile == null) "补充答案" else "更换答案")
                        }
                        if (state.answerFile != null) {
                            TextButton(onClick = { showSource(true) }) { Text("查看答案") }
                        }
                    }
                    if (issues.isNotEmpty() || pending.isNotEmpty()) {
                        val summary = listOfNotNull(
                            "${pending.size} 题待校对".takeIf { pending.isNotEmpty() },
                            "${issues.size} 处提示".takeIf { issues.isNotEmpty() }
                        ).joinToString(" · ")
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(summary, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f))
                            if (pending.isNotEmpty()) TextButton(onClick = { viewModel.openProof(pending.first()) }) {
                                Text("开始校对")
                            }
                        }
                        if (pending.isNotEmpty()) Text("待校对的题也会保存，确认后再练习。", style = MaterialTheme.typography.bodySmall)
                    }
                    state.saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(if (filter) "需要核对" else "识别预览", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (pending.isNotEmpty() || issues.isNotEmpty()) {
                    TextButton(onClick = { onlyIssues = !filter }, modifier = Modifier.glassSurface(18.dp)) {
                        Text(if (filter) "查看全部" else "只看异常")
                    }
                }
            }
        }
        if (filter) {
            itemsIndexed(issues, key = { index, _ -> "issue-$index" }) { _, issue ->
                val row = imported.sources.issue(issue)
                GlassPanel(Modifier.clickable { source = ProofPart(listOf(row)) }) {
                    Text(issueLabel(issue, row), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        items(if (filter) pending.size else questions.size, key = { i -> if (filter) pending[i] else i }) { i ->
            val index = if (filter) pending[i] else i
            val edited = state.corrections[index]
            val question = edited ?: remember(imported, index) { ImportCorrections.original(imported, index) }
            GlassPanel(Modifier.clickable { viewModel.openProof(index) }) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val type = QuestionTypes.label(question.type)
                    val section = question.sectionTitle?.takeUnless { it == "未分节" || it.contains(type) }?.let { "$it · " }.orEmpty()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("$section$type · 第 ${question.originalNumber ?: index + 1} 题", Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (question.confirmed) "已确认" else "校对  ›", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    Text(question.stem, style = MaterialTheme.typography.bodyMedium)
                    if (question.isChoice || !question.confirmed) {
                        question.options.forEach { Text("${it.key}. ${it.text}", style = MaterialTheme.typography.bodySmall) }
                    }
                    val keyLines = question.sourceLines.filter(imported.sources::isAnswer)
                    val answer = if (question.isShortAnswer) question.referenceAnswer.orEmpty() else question.answers.joinToString("、")
                    val reference = "参考答案：${answer.ifBlank { "未识别" }}"
                    Text(if (keyLines.isEmpty()) reference else "$reference · 查看答案行",
                        modifier = if (keyLines.isEmpty()) Modifier else Modifier.clickable {
                            source = imported.sources.parts(keyLines).firstOrNull()
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    if (state.needsReview(index)) {
                        Text(reviewReasonLabels(question.originalReviewReasons).joinToString("，"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

internal fun issueLabel(issue: Model.Anomaly, row: ProofLine? = null): String {
    val location = row?.label ?: listOfNotNull("补充答案".takeIf { issue.supplement },
        issue.page?.takeIf { it > 0 }?.let { "第 $it 页" },
        issue.line?.let { "第 $it 行" }).joinToString(" ")
    val label = when (issue.type) {
        "missing_number" -> "${issue.section} · 缺少第 ${issue.number} 题，请确认是否为节选"
        "missing_range" -> "${issue.section} · 题号 ${issue.detail} 不连续，请核对原文"
        "duplicate_number" -> "${issue.section} · 第 ${issue.number} 题重复出现"
        "orphan_number" -> "孤立题号 ${issue.number}，请核对分页处"
        "unmatched_underline" -> "有下划线未匹配到文字"
        "unparsed_answer_table" -> "答案未匹配 · ${issue.detail.take(120)}"
        "document" -> issue.detail
        else -> "未归类 · ${issue.detail.take(120)}"
    }
    return listOf(location, label).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
private fun AnswerDialog(current: String?, onDismiss: () -> Unit, pick: () -> Unit, apply: (String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        GlassDialogPanel {
            Column(Modifier.padding(18.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("补充答案", style = MaterialTheme.typography.titleLarge)
                Text("按题号匹配。章节重号时，请在答案前写明章节。", style = MaterialTheme.typography.bodySmall)
                GlassActionButton(onClick = pick, modifier = Modifier.fillMaxWidth()) { Text("选择答案文件") }
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, minLines = 3, maxLines = 7,
                    label = { Text("或粘贴答案") }, placeholder = { Text("1.A  2.BC  3.对\n4-8 BCADB") },
                    colors = glassFieldColors(), modifier = Modifier.fillMaxWidth()
                )
                if (current != null) TextButton(onClick = { apply(null) }) { Text("移除已补充的答案") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                    Button(onClick = { apply(text) }, enabled = text.isNotBlank(), modifier = Modifier.weight(1f)) { Text("匹配答案") }
                }
            }
        }
    }
}

private fun typeSummary(state: ImportUiState.Preview): String {
    val counts = state.imported.result.questions.mapIndexed { i, q -> state.corrections[i]?.type ?: q.type }
        .groupingBy { it }.eachCount()
    return listOf(
        QuestionTypes.SINGLE_CHOICE,
        QuestionTypes.MULTIPLE_CHOICE,
        QuestionTypes.TRUE_FALSE,
        QuestionTypes.FILL_BLANK,
        QuestionTypes.SHORT_ANSWER,
        QuestionTypes.UNKNOWN
    ).mapNotNull { type ->
        counts[type]?.let { "${QuestionTypes.label(type)} $it" }
    }.joinToString(" · ")
}

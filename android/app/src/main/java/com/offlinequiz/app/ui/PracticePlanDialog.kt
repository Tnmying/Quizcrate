package com.offlinequiz.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offlinequiz.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PracticePlanDialog(
    eligible: List<StoredQuestion>,
    report: PracticeLibraryReport,
    active: PracticeSessionSummary?,
    onClose: () -> Unit,
    onStart: (PracticePlan, Set<String>, String?) -> Unit
) {
    var amount by rememberSaveable { mutableStateOf("20") }
    var other by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(PracticeModes.SMART) }
    var scope by rememberSaveable { mutableStateOf(PracticeScope.ALL) }
    var more by rememberSaveable { mutableStateOf(false) }
    var keyword by rememberSaveable { mutableStateOf("") }
    var first by rememberSaveable { mutableStateOf("") }
    var last by rememberSaveable { mutableStateOf("") }
    var types by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sections by rememberSaveable { mutableStateOf(listOf<String>()) }
    var shuffle by rememberSaveable { mutableStateOf(false) }

    val chapters = remember(eligible) { eligible.map { it.sectionTitle.orEmpty().trim() }.distinct() }
    val availableTypes = remember(eligible) { QuestionTypes.editable.filter { type -> eligible.any { it.type == type } } }
    val plan = PracticePlan(amount.toIntOrNull() ?: 0, mode, scope, sections.toSet(), types.toSet(),
        keyword, first.toIntOrNull(), last.toIntOrNull(), shuffle)
    val filters = types.size + sections.size + listOf(keyword, first, last).count { it.isNotBlank() } + if (shuffle) 1 else 0
    var planner by remember(eligible, report) { mutableStateOf<PracticePlanner?>(null) }
    LaunchedEffect(eligible, report) {
        planner = withContext(Dispatchers.Default) { PracticePlanner(eligible, report) }
    }
    var matches by remember(planner, plan) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(planner, plan) {
        val current = planner ?: return@LaunchedEffect
        matches = withContext(Dispatchers.Default) {
            current.matching(plan).mapTo(linkedSetOf()) { it.id }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.imePadding().padding(14.dp).widthIn(max = 520.dp)) {
            GlassDialogPanel {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("自定义练习", Modifier.weight(1f),
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        TextButton(onClick = onClose) { Text("取消") }
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        PlanLabel("题量")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("10", "20", "50", "100").forEach { preset ->
                                GlassFilterButton(!other && amount == preset, { amount = preset; other = false }) {
                                    Text(preset)
                                }
                            }
                            GlassFilterButton(other, { other = true }) { Text("自定") }
                        }
                        if (other) NumberField("练习题数", amount, { amount = it }, Modifier.fillMaxWidth())
                        PlanLabel("范围")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PracticeScope.entries.forEach { value ->
                                GlassFilterButton(value == scope, { scope = value }) { Text(value.label) }
                            }
                        }
                        PlanLabel("出题方式")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(PracticeModes.SMART, PracticeModes.SEQUENTIAL, PracticeModes.RANDOM).forEach { value ->
                                GlassFilterButton(mode == value, { mode = value }) { Text(PracticeModes.label(value)) }
                            }
                        }
                        if (mode == PracticeModes.SMART) Text("到期题优先，穿插新题和久未练习的题。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { more = !more }) {
                                Text(if (more) "收起筛选  ▴" else if (filters > 0) "筛选已生效 · $filters  ▾" else "章节、题型与更多  ▾")
                            }
                            Spacer(Modifier.weight(1f))
                            if (filters > 0) TextButton(onClick = {
                                types = emptyList()
                                sections = emptyList()
                                keyword = ""
                                first = ""
                                last = ""
                                shuffle = false
                            }) { Text("清除筛选") }
                        }
                        if (more) {
                            if (availableTypes.size > 1) {
                                PlanLabel("题型 · 可多选")
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    availableTypes.forEach { type ->
                                        val selected = type in types
                                        GlassFilterButton(selected, { types = if (selected) types - type else types + type }) {
                                            Text(QuestionTypes.label(type))
                                        }
                                    }
                                }
                            }
                            if (chapters.size > 1) {
                                PlanLabel("章节 · ${if (sections.isEmpty()) "全部" else "已选 ${sections.size}"}")
                                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
                                    items(chapters, key = { it }) { chapter ->
                                        ToggleRow(chapter.ifBlank { "未分章节" }, chapter in sections) {
                                            sections = if (it) sections + chapter else sections - chapter
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(keyword, { keyword = it }, label = { Text("题干或选项关键词") },
                                singleLine = true, colors = glassFieldColors(), modifier = Modifier.fillMaxWidth())
                            if (eligible.any { it.numberValue != null }) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    NumberField("起始原题号", first, { first = it }, Modifier.weight(1f))
                                    NumberField("结束原题号", last, { last = it }, Modifier.weight(1f))
                                }
                            }
                            if (eligible.any { it.isChoice }) {
                                ToggleRow("打乱选择题选项", shuffle) { shuffle = it }
                                if (shuffle) Text("检测到选项互相引用时保留原序。", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    val ids = matches
                    val count = (ids?.size ?: 0).coerceAtMost(plan.limit)
                    val detail = when {
                        !plan.valid -> "请检查题量和原题号范围"
                        ids == null -> "正在筛选…"
                        ids.isEmpty() -> "没有符合条件的可练题目"
                        active != null -> "将替换自定义练习进度（${active.progressLabel}），保留作答记录"
                        else -> "符合条件 ${ids.size} 题"
                    }
                    Text(detail, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = if (!plan.valid || ids?.isEmpty() == true) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                    WarmButton(onClick = { if (ids != null) onStart(plan, ids, active?.id) },
                        modifier = Modifier.fillMaxWidth(), enabled = count > 0 && plan.valid) {
                        Text(if (active != null) "替换并开始 $count 题" else "开始练习 $count 题")
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanLabel(label: String) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun NumberField(label: String, value: String, change: (String) -> Unit, modifier: Modifier) {
    OutlinedTextField(value, { raw -> if (raw.length <= 9 && raw.all { it in '0'..'9' }) change(raw) },
        label = { Text(label) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = glassFieldColors(), singleLine = true, modifier = modifier)
}

@Composable
private fun ToggleRow(label: String, selected: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox, onValueChange = change)
        .heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(selected, onCheckedChange = null)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

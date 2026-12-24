package com.offlinequiz.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

private data class FormatSection(val title: String, val body: String, val example: String? = null)

private val formatSections = listOf(
    FormatSection("支持哪些文件", "可选 PDF、图片、DOCX、XLSX、CSV、TSV、TXT、简单 Markdown、JSON 或 JSONL，也可以粘贴题目或表格。自动识别已有题目，不编造答案。"),
    FormatSection("扫描件和照片", "直接选择扫描 PDF、JPG、PNG、WebP 等图片。可多选图片，按系统返回顺序合成原卷。题号和选项请拍全，保持纸面平整、光线均匀。识别在本机完成。\n\n请对照原卷核对题数和答案，尤其是手写字、图形、公式和下划线。"),
    FormatSection("表格怎么导入", "一行一道题。表头可调整顺序，选项可分列或写在同一个“选项”格内。带表头的多个工作表可一起导入。", "题号\t题干\t选项A\t选项B\t答案\n1\t哪项为偶数？\t三\t二\tB"),
    FormatSection("推荐怎样整理", "一份文件可以混合单选、多选、判断、填空、简答，默认自动识别，无需先指定整库题型。\n\n推荐每题以题号开头，并加 [单选题] 等标记，识别会更稳。可用 1.、1、（1）、第1题；选项推荐 A.、B.、C.。参考答案另起一行写“答案：”或“正确答案：”。“我的答案”不会作为标准答案。"),
    FormatSection("单选题", "正确答案写一个选项字母。", "1.[单选题]2＋2 等于几？\nA.3\nB.4\n正确答案：B"),
    FormatSection("多选题", "正确答案写多个选项字母，如 AC 或 A、C。", "2.[多选题]下列哪些数是偶数？\nA.2\nB.3\nC.4\n正确答案：AC"),
    FormatSection("判断题", "推荐用“对 / 错”或“√ / ×”标注参考答案。", "3.[判断题]一周有七天。\n正确答案：对"),
    FormatSection("填空题", "用 ____ 或空括号 () 标出空位。不同空的答案按顺序用 || 分隔；同一空的可替换写法用反斜线 \\ 分隔，任一种都可判对。也支持 (1)、(2) 逐项列出答案。\n\n已有 PDF 可以使用下划线标出的答案；自行整理时推荐显式空位和答案。", "4.[填空题]一周有____天，一天有____小时。\n答案：7\\七||24\\二十四"),
    FormatSection("简答题", "题干与参考答案分开写，推荐答案单独成段。简答不自动判对，按参考答案自行评估。", "5.[简答题]写出一种节约用水的方法。\n参考答案：刷牙时关闭水龙头。"),
    FormatSection("试卷和答案分开了", "在预览中选择“补充答案”，另选文件或粘贴答案。支持带“题号”和“答案”列的表格、文末答案表和连续单选答案。章节重号时，应写明对应章节和题型。", "答案表\n1.B 2.AC 3.对\n4-8 BCADB"),
    FormatSection("JSON 题库", "支持题目数组、questions 数组或每行一题。选项按 A、B、C 排列，答案建议写字母。", """[{"question":"哪项为偶数？","options":["三","二"],"answer":"B"}]"""),
    FormatSection("文件整理与限制", "文件和图片合成的原卷各不超过 32 MB，图片一次最多 50 张。文字来源合计不超过 512 KB、20000 行。文本推荐 UTF-8，也支持带 BOM 的 UTF-16 和 GB18030。Word、表格和补充答案保留提取的文字，原文件请自行保管。"),
    FormatSection("怎样快速校对", "核对预览中的题数和答案。点“开始校对”逐题处理疑点，也可以点任意一道题。点原图可放大，采用备选或手动修改后仍需确认。\n\n点“保存到本地”才会写入题库。暂未确认的疑问题会保留，可稍后到题目管理中校对，确认前不参与练习。")
)

internal fun LazyListScope.importFormatGuideItems() {
    formatSections.forEach { section ->
        item {
            GlassPanel(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(section.title, style = MaterialTheme.typography.titleMedium)
                    Text(section.body, style = MaterialTheme.typography.bodyMedium)
                    section.example?.let { example ->
                        SelectionContainer {
                            Text(example, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ImportFormatGuideDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        GlassDialogPanel {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.85f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("支持格式与示例", style = MaterialTheme.typography.titleLarge)
                Text("以下是推荐格式，题型标记不是必填。长按示例可复制。", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { importFormatGuideItems() }
                GlassActionButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    }
}

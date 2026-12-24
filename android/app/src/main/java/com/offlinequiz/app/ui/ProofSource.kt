package com.offlinequiz.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.offlinequiz.app.ImportedPdf
import com.offlinequiz.app.ProofDraft
import com.offlinequiz.app.data.PdfPageRenderer
import com.offlinequiz.app.importing.ImportCorrections
import com.offlinequiz.app.importing.ProofPart
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The selected source decides the file. A missing answer image must never open a page of the exam. */
internal data class ProofFiles(val imported: ImportedPdf, val paper: File?, val keys: File?) {
    fun file(supplement: Boolean) = if (supplement) keys else paper
    fun pages(supplement: Boolean) = if (supplement) imported.sources.answerPages else imported.pageCount
}

@Composable
internal fun ProofViewer(files: ProofFiles, part: ProofPart, dismiss: () -> Unit) {
    val row = part.first
    val file = files.file(row.supplement)
    val archive = files.imported.sourceText
    if (file != null && (row.page > 0 || part.archived.isEmpty()) && file.isFile) {
        val pages = remember(files, row.supplement) { (1..files.pages(row.supplement)).toList() }
        PdfPageDialog(file, pages, part.area?.let { mapOf(row.page to it) }.orEmpty(), row.page,
            if (row.supplement) "补充答案" else "来源原卷", dismiss)
    } else if (archive != null && (row.supplement || row.page == 0)) {
        val selected = part.archived.ifEmpty {
            if (row.supplement) setOfNotNull(files.imported.sources.offset) else emptySet()
        }
        SourceTextDialog(archive, selected, dismiss)
    } else {
        androidx.compose.ui.window.Dialog(onDismissRequest = dismiss) {
            GlassDialogPanel {
                Column(Modifier.padding(16.dp)) {
                    Text("原页暂时无法打开，请核对源文件。")
                    TextButton(onClick = dismiss) { Text("关闭") }
                }
            }
        }
    }
}

@Composable
internal fun ProofSource(files: ProofFiles, parts: List<ProofPart>, draft: ProofDraft) {
    if (parts.isEmpty()) return
    var index by remember(parts) { mutableIntStateOf(0) }
    val part = parts[index]
    val row = part.first
    var enlarge by remember(part) { mutableStateOf(false) }
    if (enlarge) ProofViewer(files, part) { enlarge = false }
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().glassSurface(16.dp)
        .clickable { enlarge = true }.padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 32.dp)) {
            Text(part.label, Modifier.weight(1f), color = scheme.primary,
                style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (parts.size > 1) {
                TextButton(onClick = { index = (index + 1) % parts.size }) {
                    val other = parts[(index + 1) % parts.size].first
                    val label = if (other.supplement == row.supplement) "下一处" else if (other.supplement) "看答案" else "看原题"
                    Text("$label  ${index + 1}/${parts.size}", style = MaterialTheme.typography.labelMedium)
                }
            } else Text("展开", style = MaterialTheme.typography.labelMedium, color = scheme.primary)
        }
        val file = files.file(row.supplement)
        if (part.area != null && file != null && row.page > 0) {
            ProofCrop(file, part)
        } else {
            Text(part.lines.take(5).joinToString("\n") { it.text.take(300) }, maxLines = 4,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().background(scheme.primary.copy(alpha = .10f),
                    RoundedCornerShape(8.dp)).padding(8.dp))
        }
        if (row.alternative != null) {
            val change = remember(row, draft.question) { ImportCorrections.alternative(draft.question, row) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Reading("识别", row.text, row.alternative)
                    Reading("备选", row.alternative, row.text)
                }
                if (change != null && !draft.dirty) {
                    TextButton(onClick = { change(draft.editor) }) { Text("采用备选") }
                }
            }
        }
    }
}

@Composable
private fun ProofCrop(file: File, part: ProofPart) {
    var bitmap by remember(file, part) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(file, part) { mutableStateOf(false) }
    LaunchedEffect(file, part) {
        val image = withContext(Dispatchers.IO) {
            runCatching { PdfPageRenderer.renderMarked(file, part.first.page, part.area, detail = true) }.getOrNull()
        }
        bitmap = image
        failed = image == null
    }
    val image = bitmap
    if (image == null) {
        Text(if (failed) "原图暂不可用，点击查看来源" else "正在定位原图…",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 10.dp))
    } else {
        Image(image.asImageBitmap(), part.label, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().heightIn(max = 152.dp)
                .aspectRatio(image.width.toFloat() / image.height).clip(RoundedCornerShape(9.dp)))
    }
}

/** Highlight only the differing span, leaving enough context on either side of a long strip. */
@Composable
private fun Reading(name: String, value: String, other: String) {
    val start = value.commonPrefixWith(other).length
    val end = value.length - value.substring(start).commonSuffixWith(other.substring(start)).length
    val colors = MaterialTheme.colorScheme
    val mark = SpanStyle(color = colors.error, background = colors.error.copy(alpha = .10f), fontWeight = FontWeight.Bold)
    Text(buildAnnotatedString {
        append("$name  ")
        if (start > 14) append("…")
        append(value.substring(maxOf(0, start - 14), start))
        withStyle(mark) { append(value.substring(start, end).ifEmpty { "▏" }) }
        append(value.substring(end).take(14))
        if (value.length - end > 14) append("…")
    }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
}

package com.offlinequiz.app.importing

import com.offlinequiz.app.model.PageArea
import com.offlinequiz.app.model.SourceLineRef
import com.offlinequiz.app.model.StoredQuestion
import pdfprobe.Model

internal fun pageArea(line: Model.Line, page: Model.PageInfo, turn: Int, word: ScanRegion? = null): PageArea? {
    val w = page.width
    val h = page.height
    if (w <= 0f || h <= 0f) return null
    val left = word?.let { it.x - it.width / 2f } ?: line.x0
    val right = word?.let { it.x + it.width / 2f } ?: line.x1
    // PDF text metrics may cover only the x-height and stop at the baseline. Keep the
    // outline clear of capitals and descenders without changing the parser's line spacing.
    val em = if (word == null && line.glyphs.any { !it.font.isNullOrEmpty() })
        minOf(line.fontSize, (line.bottom - line.top) * 2f) else 0f
    val top = word?.let { it.y - it.height / 2f } ?: minOf(line.top, line.baseline - .88f * em)
    val bottom = word?.let { it.y + it.height / 2f } ?: maxOf(line.bottom, line.baseline + .16f * em)
    val area = PageArea((left / w).coerceIn(0f, 1f), (top / h).coerceIn(0f, 1f),
        (right / w).coerceIn(0f, 1f), (bottom / h).coerceIn(0f, 1f), turn)
    return area.takeIf { it.left < it.right && it.top < it.bottom }
}

internal data class ProofLine(
    val supplement: Boolean, val page: Int, val line: Int?, val archiveLine: Int?,
    val text: String, val area: PageArea? = null, val suspect: Boolean = false,
    val alternative: String? = null
) {
    val label: String get() = listOfNotNull(
        if (supplement) "补充答案" else if (page > 0) "原卷" else "原文",
        if (page > 0) "第 $page 页" else null, line?.let { "第 $it 行" }
    ).joinToString(" · ")
}

/** For a distant answer table or a second page, keep a separate target instead of one enormous box. */
internal data class ProofPart(val lines: List<ProofLine>) {
    val first = lines.first()
    val area = lines.mapNotNull { it.area }.reduceOrNull(PageArea::union)
    val archived = lines.mapNotNull { it.archiveLine }.toSet()
    val label: String get() = if (lines.size > 1 && lines.last().line != null)
        first.label.removeSuffix(" 行") + "–${lines.last().line} 行" else first.label
}

/** The parser stores supplemental lines in the text archive. Keep the physical page and line separately. */
class ReviewSources internal constructor(
    internal val offset: Int? = null,
    internal val answerPages: Int = 0,
    private val rows: Map<SourceLineRef, List<ProofLine>> = emptyMap(),
    private val archive: List<String> = emptyList(),
    private val headers: Map<Int, Int> = emptyMap()
) {
    internal fun isAnswer(ref: SourceLineRef) = offset != null && ref.page == 0 && ref.line > offset

    internal fun parts(refs: List<SourceLineRef>): List<ProofPart> {
        val result = mutableListOf<ProofPart>()
        var group = mutableListOf<ProofLine>()
        fun flush() {
            if (group.isNotEmpty()) {
                val risks = group.filter { it.suspect }
                if (risks.isEmpty() || risks.size == group.size && risks.all { it.alternative == null })
                    result += ProofPart(group)
                else risks.forEach { result += ProofPart(listOf(it)) }
                group = mutableListOf()
            }
        }
        for (ref in refs.distinct()) {
            val targets = rows[ref]
            if (targets != null && targets.size > 1) {
                // Two independent crops (often adjacent options) can share one printed line number.
                flush()
                targets.forEach { result += ProofPart(listOf(it)) }
                continue
            }
            val row = lookup(ref) ?: continue
            val last = group.lastOrNull()
            if (last != null && (last.supplement != row.supplement || last.page != row.page ||
                last.line != null && row.line != null && row.line !in last.line..last.line + 2 ||
                last.area != null && row.area != null && row.area.top - last.area.bottom > last.area.height * 4)) flush()
            group += row
        }
        flush()
        return result.sortedByDescending { it.first.suspect }
    }

    /** Save at most one mark per original page. No alternate OCR text or extra source images are persisted. */
    internal fun locate(q: StoredQuestion): StoredQuestion {
        if (q.sourcePages.isEmpty() || rows.isEmpty()) return q
        val targets = parts(q.sourceLines.filter { it.page > 0 }).filter { it.area != null }
        val marks = targets.filter { it.first.suspect }.ifEmpty { targets }
            .groupBy { it.first.page }.map { (page, group) ->
                val line = group.first().first.line ?: 0
                val areas = group.takeWhile { it.first.line == line }.mapNotNull { it.area }
                SourceLineRef(page, line) to areas.reduce(PageArea::union)
            }.toMap()
        return q.copy(sourceLines = q.sourceLines.map { ref ->
            marks[ref]?.let { ref.copy(area = it) } ?: ref
        })
    }

    internal fun lookup(ref: SourceLineRef): ProofLine? {
        rows[ref]?.firstOrNull()?.let { return it }
        if (ref.page > 0) return null
        val text = archive.getOrNull(ref.line - 1) ?: return null
        val answer = isAnswer(ref)
        return ProofLine(answer, 0, ref.line - if (answer) offset!! else 0, ref.line, text)
    }

    internal fun issue(issue: Model.Anomaly): ProofLine {
        val page = issue.page ?: 0
        issue.line?.let { n ->
            lookup(SourceLineRef(if (issue.supplement) 0 else page, n))?.let { return it }
        }
        return ProofLine(issue.supplement, page, issue.line,
            if (issue.supplement) headers[page] else null, "")
    }
}

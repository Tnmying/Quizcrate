package com.offlinequiz.app.importing

import com.offlinequiz.app.ImportedPdf
import com.offlinequiz.app.TextImportParser
import com.offlinequiz.app.backup.ANDROID_BACKUP_LIMITS
import com.offlinequiz.app.data.QuestionMapper
import com.offlinequiz.app.model.PracticeEligibility
import com.offlinequiz.app.model.SourceLineRef
import pdfprobe.Model
import pdfprobe.QuestionParser

/** A source line refers to page > 0 in the original PDF, or to a line of archived text on page 0. */
internal class QuestionDocument(
    val name: String,
    val text: String?,
    val geometry: Model.Geometry = Model.Geometry()
) {
    var ocrPages = 0
        private set
    private val turns = mutableMapOf<Int, Int>()
    private val risks = mutableMapOf<Model.Line, List<ScanWord>>()

    fun addScan(page: Int, scan: ScanPage, layer: Model.PageInfo? = null, native: List<Model.Glyph> = emptyList()) {
        // A page number or a solid logo can look like a lone digit. It cannot safely extend an earlier answer.
        val only = scan.words.singleOrNull()?.result?.text
        val isolated = layer == null && only != null && only.codePointCount(0, only.length) == 1
        turns[page] = scan.rotation
        ScanLayout.append(geometry, page, if (isolated) scan.copy(words = emptyList()) else scan, layer, native, risks)
        ocrPages++
        if (isolated) notice("这一页只识别到单个字符，未拼入前一题，请核对原卷", page = page)
        else if (scan.words.isEmpty()) notice("这一页未识别到文字，请核对原卷", page = page)
    }

    val hasText: Boolean get() = geometry.lines.any { !it.footer && it.text.isNotBlank() }

    fun requireText(answersOnly: Boolean = false) {
        if (answersOnly && !hasText && geometry.pages.isNotEmpty()) {
            // A completely unreadable key can still be inspected and transcribed by hand.
            val reported = notices.mapNotNull { it.page }.toSet()
            for (page in geometry.pages) if (page.number !in reported)
                notice("这一页未识别到答案，请核对答案页", page = page.number)
            return
        }
        require(hasText) {
            "未识别到文字。请使用清晰、完整的试卷，或粘贴题目。"
        }
        if (ocrPages > 0) numberPlainBlocks()
    }

    fun parse(defaultType: String, answers: QuestionDocument? = null): ImportedPdf {
        val extra = embeddedAnswers.toMutableList()
        val locations = mutableMapOf<SourceLineRef, List<ProofLine>>()
        val headers = mutableMapOf<Int, Int>()
        indexPages(locations)
        var offset = 0
        val archived = if (answers == null) text else {
            val prefix = (text?.let { "$it\n" } ?: "") + "【补充答案 · ${answers.name}】\n"
            offset = prefix.lineSequence().count() - 1
            // Archive page headers for later text review, including pages with no OCR output.
            // They must never enter the answer parser or affect the next question number.
            val archiveLines = mutableMapOf<Model.Line, Int>()
            val answerText = answers.text ?: run {
                val lines = answers.geometry.lines.groupBy { it.page }
                val body = mutableListOf<String>()
                for (page in answers.geometry.pages) {
                    body += "【补充答案 · 第 ${page.number} 页】"
                    headers[page.number] = offset + body.size
                    for (row in lines[page.number].orEmpty()) {
                        body += row.text
                        archiveLines[row] = offset + body.size
                    }
                }
                answers.indexPages(locations, archiveLines)
                body.joinToString("\n")
            }
            answers.geometry.lines.forEach { row ->
                if (!row.footer) extra += Model.Line().apply {
                    this.text = row.text
                    answerPage = row.page
                    lineNo = archiveLines[row] ?: (offset + row.lineNo)
                    lastLineNo = if (answers.text == null) lineNo else offset + row.lastLineNo
                    reviewReason = row.reviewReason
                    rowSection = row.rowSection
                    rowType = row.rowType
                    expectedStem = row.expectedStem
                }
            }
            TextImportParser.validate(prefix + answerText)
        }
        val result = QuestionParser.parse(geometry, defaultType, extra)
        require(result.questions.isNotEmpty()) {
            if (embeddedAnswers.isNotEmpty()) "这是一份答案表。请先选择试题，再在预览中补充答案。"
            else if (ocrPages > 0) "识别到文字，但未找到题号和题目。请检查拍摄范围或粘贴带题号的文字。"
            else "未找到题目。请检查题号，或在表格首行标明题干、选项、答案。"
        }
        require(result.questions.size <= ANDROID_BACKUP_LIMITS.maxQuestionsPerLibrary) { "题目超过 20000 道，请分批导入" }
        result.questions.forEachIndexed(::checkQuestion)
        result.anomalies.addAll(notices)
        val sources = ReviewSources(offset.takeIf { answers != null }, answers?.geometry?.pages?.size ?: 0,
            locations, archived?.lines().orEmpty(), headers)
        if (answers != null) {
            for (issue in result.anomalies) {
                if (issue.page != 0 || (issue.line ?: 0) <= offset) continue
                issue.supplement = true
                issue.page = sources.lookup(SourceLineRef(0, issue.line))?.page ?: 0
            }
            answers.notices.forEach { notice ->
                result.anomalies += Model.Anomaly().apply {
                    type = notice.type
                    detail = notice.detail.replace("原卷", "答案页")
                    supplement = true
                    page = notice.page
                    line = notice.line?.let { n -> (headers[notice.page] ?: offset) + n }
                }
            }
        }
        val matched = if (answers == null) 0 else result.questions.count { q ->
            !q.needsReview && q.sourceLines.any { it.page == 0 && it.line > offset }
        }
        return ImportedPdf(name, geometry.pages.size, text?.length ?: geometry.glyphCount,
            geometry.underlines.size, geometry.underlines.count { it.matched }, result, archived, matched,
            ocrPages + (answers?.ocrPages ?: 0), sources)
    }

    private fun indexPages(out: MutableMap<SourceLineRef, List<ProofLine>>, archived: Map<Model.Line, Int>? = null) {
        if (geometry.pages.isEmpty()) return
        val pages = geometry.pages.associateBy { it.number }
        for (line in geometry.lines) {
            val page = pages[line.page] ?: continue
            val key = archived?.get(line)
            val ref = if (key == null) SourceLineRef(line.page, line.lineNo) else SourceLineRef(0, key)
            val turn = turns[line.page] ?: ((360 - page.rotation % 360) % 360)
            fun target(word: ScanWord?) = ProofLine(archived != null, line.page, line.lineNo, key,
                word?.result?.text ?: line.text, pageArea(line, page, turn, word?.box),
                line.reviewReason != null, word?.result?.alternative)
            out[ref] = risks[line]?.map(::target) ?: listOf(target(null))
        }
    }

    private val notices = mutableListOf<Model.Anomaly>()
    private val embeddedAnswers = mutableListOf<Model.Line>()

    fun numberPlainBlocks() {
        val lines = geometry.lines
        if (lines.any { it.rowSection != null || PlainLayout.numbered.containsMatchIn(it.text) }) return
        PlainLayout.findStarts(lines.map { it.text }).forEachIndexed { n, i ->
            lines[i].text = "${n + 1}. ${PlainLayout.stripLabel(lines[i].text)}"
            lines[i].inferredNumber = true
        }
    }

    /** Use the same structural check as saved practice. Only unusually large records need a backup preflight. */
    private fun checkQuestion(index: Int, q: Model.Question) {
        val stored = QuestionMapper.fromParsed(q, index, "preview", q.id)
        if (!q.needsReview && !PracticeEligibility.isStructurallyPracticable(stored)) {
            q.reviewReasons += "structure_invalid"
            q.needsReview = true
        }
        require(ImportCorrections.fitsBackup(stored)) {
            "第 ${q.originalNumber} 题内容过长，请检查分题位置或拆分后再导入"
        }
    }

    fun notice(message: String, line: Int? = null, page: Int? = null) {
        notices += Model.Anomaly().apply { type = "document"; detail = message; this.line = line; this.page = page }
    }

    fun line(value: String, number: Int, end: Int = number, section: String? = null, warning: String? = null,
             inferred: Boolean = false, embedded: Boolean = false, type: String? = null, expectedStem: String? = null) {
        if (value.isBlank()) return
        val target = if (embedded) embeddedAnswers else geometry.lines
        target += Model.Line().apply {
            globalIndex = geometry.lines.size
            lineNo = number
            lastLineNo = end
            this.text = value
            rowSection = section
            reviewReason = warning
            rowType = type
            this.expectedStem = expectedStem
            inferredNumber = inferred
        }
    }

    companion object {
        fun fromText(text: String, name: String, answersOnly: Boolean = false): QuestionDocument {
            TextImportParser.validate(text)
            if (JsonInput.recognizes(name, text)) return JsonInput.read(text, name, answersOnly)
            val doc = QuestionDocument(name, text)
            if (!TableInput.readDelimited(doc, text, answersOnly)) {
                text.lineSequence().forEachIndexed { i, raw ->
                    doc.line(PlainLayout.clean(raw), i + 1, warning = if (raw.contains(MISSING_MEDIA)) "missing_media" else null)
                }
                if (!answersOnly) doc.numberPlainBlocks()
            }
            return doc
        }
    }
}

internal const val MISSING_MEDIA = "〔图片或公式〕"

/** Strip formatting around structural labels only. The archived text remains unchanged. */
internal object PlainLayout {
    val numbered = Regex("""^(?:[（(第]\s*)?[0-9０-９]{1,5}\s*[.．、）)题:：【\[［]""")
    private val spaceNumber = Regex("""^([0-9０-９]{1,5})(?:\t|[ \u3000]{2,})(?=(?:[【\[［]|.*[?？]))""")
    private val heading = Regex("""^#{1,6}\s+""")
    private val qNumber = Regex("""^(?:Q(?:uestion)?|题目)\s*([0-9０-９]{1,5})\s*[:：.．、]\s*""", RegexOption.IGNORE_CASE)
    private val bullet = Regex("""^[-*+]\s+(?=(?:[A-Za-zＡ-Ｚａ-ｚ][.．、)）:：]|[0-9０-９]+[.．、]|(?:正确答案|参考答案|答案|解析)[：:]))""")
    private val bold = Regex("""\*\*((?:[0-9０-９]+[.．、]|[A-Z][.、]|(?:正确答案|参考答案|标准答案|答案|解析)[：:]?).*?)\*\*""")
    private val tagFirst = Regex("""^([【\[［](?:单选|多选|判断|填空|简答|问答|单项选择|多项选择)题?[】\]］])\s*((?:第\s*)?[0-9０-９]+[.．、题])""")
    private val label = Regex("""^(?:题目|问题|Q)\s*[:：]\s*(?=\S)""", RegexOption.IGNORE_CASE)
    private val optionA = Regex("""^[AＡaａ][.．、)）:：]""")
    private val optionB = Regex("""^[BＢbｂ][.．、)）:：]""")
    private val answer = Regex("""^(?:答案|正确答案|参考答案|ANSWER)\s*[:：]""", RegexOption.IGNORE_CASE)

    fun stripLabel(text: String) = text.replaceFirst(label, "")

    fun clean(value: String): String {
        val line = value.trim().removePrefix("\uFEFF").trimStart()
        val plain = if (line.startsWith("#") || line.startsWith("-") || line.startsWith("*") || line.startsWith("+"))
            line.replace(heading, "").replace(bullet, "").replace(bold, "$1") else line
        return plain.replace(qNumber, "$1. ").replace(tagFirst, "$2$1").replace(spaceNumber, "$1. ")
    }

    /** Require a complete Aiken-style block or an explicit question label, never number arbitrary prose. */
    fun findStarts(lines: List<String>): Set<Int> {
        val starts = mutableSetOf<Int>()
        var last = -1
        for ((i, line) in lines.withIndex()) {
            if (line.isBlank()) continue
            if (label.containsMatchIn(line)) starts += i
            if (optionA.containsMatchIn(line) && last >= 0 && !answer.containsMatchIn(lines[last])) {
                val rest = lines.subList(i + 1, minOf(i + 30, lines.size)).takeWhile { it.isNotBlank() }
                if (rest.any(optionB::containsMatchIn) && rest.any(answer::containsMatchIn)) starts += last
            }
            last = i
        }
        return starts
    }
}

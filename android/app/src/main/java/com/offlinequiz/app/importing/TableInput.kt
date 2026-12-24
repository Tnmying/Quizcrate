package com.offlinequiz.app.importing

import pdfprobe.AnswerTableParser

/** A single mapping for pasted cells, CSV/TSV, Word tables and Excel worksheets. */
internal object TableInput {
    data class Row(val cells: List<String>, val line: Int, val end: Int = line, val warning: String? = null)

    private val option = Regex("""(?:(?:选项|备选项|答案选项|option|answer)([a-z]|[1-9]|1\d|2[0-6])|([a-z])(?:选项|项)?)(?:[.、])?""")
    private val optionPrefix = Regex("""^([A-Za-zＡ-Ｚａ-ｚ])[.．、)）:：]\s*""")
    private val questionPrefix = Regex("""^(?:第\s*)?([0-9０-９]{1,5})(?:[.．、](?![0-9０-９])|题[：:]?)\s*""")
    private val aligned = Regex(""":?-{2,}:?""")
    private val breakTag = Regex("""(?i)<br\s*/?>""")
    private val whitespace = Regex("""[\s\u3000_*]+""")
    private val media = Regex("""!\[[^]]*]\([^)]+\)|<img\b""", RegexOption.IGNORE_CASE)
    private val types = mapOf(
        "单选题" to listOf("单选题", "单选", "单项选择题", "单项选择", "singlechoice", "single", "radio"),
        "多选题" to listOf("多选题", "多选", "多项选择题", "多项选择", "multiplechoice", "multiple", "checkbox"),
        "判断题" to listOf("判断题", "判断", "是非题", "对错题", "truefalse", "true/false", "boolean", "judge"),
        "填空题" to listOf("填空题", "填空", "fillblank", "fillintheblank", "cloze"),
        "简答题" to listOf("简答题", "问答题", "简答", "问答", "名词解释", "shortanswer", "essay")
    )

    private fun key(s: String) = AnswerTableParser.ascii(s).removePrefix("\uFEFF").trim().lowercase()
        .replace(whitespace, "").removeSuffix("（必填）").removeSuffix("(必填)").trimEnd(':', '：')

    fun isFill(type: String) = key(type) in types.getValue("填空题")

    fun role(cell: String): String {
        val s = key(cell)
        return when (s) {
            "题干", "题目", "问题", "试题", "题目内容", "试题内容", "问题内容", "题干内容", "题目名称", "题干及选项",
            "question", "questiontext", "stem", "正面", "词条", "front", "term" -> "stem"
            "题型", "题目类型", "试题类型", "type", "questiontype" -> "type"
            "答案", "正确答案", "答案内容", "标准答案", "参考答案", "正确选项", "答案序号", "正确答案序号",
            "answer", "answers", "correctanswer", "correctanswers", "correctanswer(s)", "answerkey", "背面", "释义", "back", "definition" -> "answer"
            "我的答案", "学生答案", "考生答案", "作答", "我的作答", "个人答案", "youranswer", "myanswer" -> "personal"
            "题号", "序号", "编号", "number", "no", "no.", "questionnumber" -> "number"
            "章节", "所属章节", "章", "分组", "分类", "目录", "section", "chapter" -> "section"
            "选项", "备选项", "选项内容", "所有选项", "options", "choices" -> "options"
            "解析", "答案解析", "试题解析", "题目解析", "解题思路", "explanation", "analysis" -> "analysis"
            else -> {
                val token = option.matchEntire(s)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: return ""
                token.toIntOrNull()?.let { ('A' + (it - 1)).toString() } ?: token.uppercase()
            }
        }
    }

    private fun header(cells: List<String>, answersOnly: Boolean): List<String>? {
        val fields = cells.map(::role)
        val valid = ("number" in fields && ("answer" in fields || "personal" in fields)) ||
            (!answersOnly && "stem" in fields && fields.any { it in listOf("type", "answer", "options", "A", "number") })
        return fields.takeIf { valid }
    }

    fun readDelimited(doc: QuestionDocument, text: String, answersOnly: Boolean): Boolean {
        val ext = doc.name.substringAfterLast('.', "").lowercase()
        val lines = text.lineSequence().take(50).toList()
        val extTable = ext == "csv" || ext == "tsv"
        val delimiter = listOf('\t', ',', ';', '|').firstOrNull { sep ->
            lines.any { s ->
                sep in s && header(s.split(sep).map { it.trim(' ', '"', '\uFEFF') }, answersOnly) != null
            }
        } ?: when {
            ext == "tsv" || lines.count { '\t' in it } >= 2 -> '\t'
            ext == "csv" -> if (lines.sumOf { it.count { c -> c == ';' } } > lines.sumOf { it.count { c -> c == ',' } }) ';' else ','
            else -> return false
        }
        var rows = split(text, delimiter)
        if (delimiter == '\t' && lines.firstOrNull()?.trim()?.equals("#separator:tab", true) == true) {
            val cards = rows.dropWhile { it.cells.firstOrNull()?.startsWith('#') == true }
            if (cards.isNotEmpty() && cards.all { it.cells.size == 2 } && header(cards.first().cells, answersOnly) == null && !answersOnly) {
                rows = listOf(Row(listOf("Front", "Back"), 1)) + cards
            }
        }
        val firstHeader = rows.firstOrNull { header(it.cells, answersOnly) != null }
        if (!answersOnly && firstHeader != null && firstHeader.line > 1 && "stem" !in firstHeader.cells.map(::role)) {
            // A pasted paper may end with an answer spreadsheet. Do not discard the preceding questions.
            val prefix = text.lineSequence().take(firstHeader.line - 1).map(PlainLayout::clean).toList()
            if (prefix.any(PlainLayout.numbered::containsMatchIn)) prefix.forEachIndexed { i, value -> doc.line(value, i + 1) }
        }
        if (readRows(doc, rows, answersOnly)) return true
        if (extTable && !answersOnly) throw IllegalArgumentException("无法确定表格列。请加上“题干、选项 A、选项 B、答案”等表头。")
        return false
    }

    /** Quoted delimiters, escaped double quotes and embedded newlines keep their physical line numbers. */
    private fun split(text: String, delimiter: Char): List<Row> {
        val rows = mutableListOf<Row>()
        val field = StringBuilder()
        val cells = mutableListOf<String>()
        var line = 1
        var start = 1
        var quoted = false
        var closed = false
        var i = 0
        fun cell() {
            require(cells.size < 512) { "第 $start 行的列数过多，请检查分隔符" }
            cells += field.toString().trim()
            field.clear()
            closed = false
        }
        while (i <= text.length) {
            val eof = i == text.length
            var c = if (eof) '\n' else text[i]
            i++
            if (c == '\r') {
                if (text.getOrNull(i) == '\n') i++
                c = '\n'
            }
            if (quoted) {
                if (c == '"' && text.getOrNull(i) == '"') { field.append('"'); i++ }
                else if (c == '"') { quoted = false; closed = true }
                else { field.append(c); if (c == '\n') line++ }
            } else when {
                c == '"' && field.isEmpty() && delimiter != '|' && !closed -> quoted = true
                c == delimiter -> cell()
                c == '\n' -> {
                    cell()
                    if (cells.any { it.isNotBlank() }) rows += Row(cells.toList(), start, line)
                    cells.clear()
                    start = ++line
                }
                closed -> require(c.isWhitespace()) { "第 $start 行的引号后有多余内容，请检查表格" }
                else -> field.append(c)
            }
        }
        require(!quoted) { "第 $start 行的引号未闭合，请检查表格" }
        return rows
    }

    fun readRows(doc: QuestionDocument, rows: List<Row>, answersOnly: Boolean, sheet: String = ""): Boolean {
        if (rows.isEmpty()) return false
        val headerRow = rows.indexOfFirst { header(it.cells, answersOnly) != null }
        val pairs = headerRow < 0 && rows.all { row ->
            row.cells.size == 2 && row.cells.none(String::isBlank) &&
                (if (answersOnly) row.cells[0].matches(Regex("""[0-9０-９]{1,5}""")) else row.cells[0].endsWith("?") || row.cells[0].endsWith("？"))
        }
        if (headerRow < 0 && !pairs) return false
        var fields = if (pairs) listOf(if (answersOnly) "number" else "stem", "answer") else emptyList()
        var cards = pairs && !answersOnly
        var n = 0
        var section = ""
        for ((i, row) in rows.withIndex()) {
            if (i < headerRow) continue
            val next = header(row.cells, answersOnly)
            if (next != null && (i == headerRow || next == fields || "number" in next && "answer" in next && "stem" !in next)) {
                fields = next
                if (row.warning == "sheet_layout") throw IllegalArgumentException("第 ${row.line} 行包含合并的表头，请展开后再导入")
                cards = row.cells.any { key(it) in setOf("正面", "词条", "front", "term", "背面", "释义", "back", "definition") }
                require(fields.count { it == "stem" } <= 1 && fields.count { it == "number" } <= 1) {
                    "第 ${row.line} 行有重复的题干或题号列，请保留一列"
                }
                if ((answersOnly || "stem" !in fields) && "answer" !in fields) {
                    doc.notice("表中只有个人作答，已跳过。请使用标准答案列", row.line)
                    return true
                }
                continue
            }
            if (row.cells.filter(String::isNotBlank).all { aligned.matches(it) }) continue
            fun value(index: Int) = row.cells.getOrNull(index).orEmpty().replace(breakTag, " ").replace('\n', ' ').trim()
            fun get(role: String) = value(fields.indexOf(role))
            val keyTable = answersOnly || "stem" !in fields
            val group = get("section").ifBlank { if (keyTable) "" else sheet.ifBlank { "未分节" } }
            if (group != section) { n = 0; section = group }
            val stem = get("stem")
            val prefix = questionPrefix.find(stem)
            val id = AnswerTableParser.ascii(get("number").ifBlank { prefix?.groupValues?.get(1).orEmpty() })
            val validId = id.matches(Regex("""[0-9]{1,5}"""))
            val plainStem = if (prefix != null && key(prefix.groupValues[1]) == id) stem.substring(prefix.value.length) else stem
            val answers = fields.indices.filter { fields[it] == "answer" }.map(::value).filter(String::isNotBlank).distinct()
            var warning = row.warning
            if (row.cells.drop(fields.size).any(String::isNotBlank) || id.isNotEmpty() && !validId ||
                fields.filter { it.isNotEmpty() && it != "answer" }.let { it.size != it.distinct().size }) warning = "sheet_layout"
            if (answers.size > 1) warning = "conflicting_answers"
            var answer = answers.firstOrNull().orEmpty()
            val type = key(get("type"))
            val tag = types.entries.find { type in it.value }?.key ?: "简答题".takeIf { cards && type.isBlank() }
            if (tag == null && type !in listOf("", "选择题", "选择", "choice")) warning = "sheet_layout"
            if (tag == "填空题" && "||" !in answer && answer.contains('；')) answer = answer.replace("；", "||")
            if (keyTable) {
                if (!validId || answer.isBlank() || warning != null || MISSING_MEDIA in answer || media.containsMatchIn(answer)) {
                    doc.notice("答案行的题号、答案或列有异常，已跳过", row.line)
                } else doc.line("$id.$answer", row.line, row.end, group, embedded = !answersOnly, type = tag,
                    expectedStem = plainStem.takeIf(String::isNotBlank))
                continue
            }
            if (stem.isBlank()) {
                doc.notice("缺少题干，已保留原行", row.line)
                continue
            }
            if (prefix != null && validId && key(prefix.groupValues[1]) != id) warning = "sheet_layout"
            val options = sortedMapOf<String, String>()
            fields.forEachIndexed { column, role ->
                if (role.length == 1 && value(column).isNotBlank()) {
                    val raw = value(column)
                    val mark = optionPrefix.find(raw)
                    options[role] = if (mark != null && key(mark.groupValues[1]).uppercase() == role) raw.substring(mark.value.length) else raw
                }
            }
            var combined = get("options")
            if (combined.isNotEmpty() && options.isNotEmpty()) warning = "sheet_layout"
            if (combined.isNotEmpty() && options.isEmpty() && !optionPrefix.containsMatchIn(combined) && '|' in combined) {
                val values = combined.split('|')
                if (values.size in 2..26) values.forEachIndexed { j, v -> options[('A' + j).toString()] = v.trim() }
            }
            if (tag == "判断题" && options.size == 2 && options.values.mapNotNull(::truth).toSet().size == 2) {
                answer = options[AnswerTableParser.ascii(answer).uppercase()] ?: answer
                options.clear()
                combined = ""
            }
            if ((options.isNotEmpty() || combined.isNotEmpty()) && tag != null && tag !in listOf("单选题", "多选题")) {
                warning = "sheet_layout"
            }
            n++
            val number = if (validId) id else n.toString()
            val body = buildString {
                append(number).append('.')
                if (tag != null) append('[').append(tag).append(']')
                append(plainStem)
                for ((k, v) in options) append("\n$k. $v")
                if (options.isEmpty() && combined.isNotBlank()) append("\n$combined")
                if (answer.isNotBlank()) append("\n答案：$answer")
                if (get("analysis").isNotEmpty()) append("\n解析：").append(get("analysis"))
            }
            if (MISSING_MEDIA in body || media.containsMatchIn(body)) warning = "missing_media"
            doc.line(body, row.line, row.end, group, warning, inferred = !validId)
        }
        return true
    }

    private fun truth(value: String): Boolean? = when (key(value)) {
        "正确", "对", "true", "√" -> true
        "错误", "错", "false", "×" -> false
        else -> null
    }
}

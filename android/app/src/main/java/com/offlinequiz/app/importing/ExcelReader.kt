package com.offlinequiz.app.importing

/** Worksheet coordinates, not insertion order, determine option columns. Formulas are never evaluated. */
internal class ExcelReader(private val xml: Parts, private val output: OfficeText) {
    private val strings = mutableListOf<String>()
    private var cellCount = 0
    private var textSize = 0

    fun read() {
        if (xml.has("xl/sharedStrings.xml")) {
            val value = StringBuilder()
            var phonetic = false
            xml.read("xl/sharedStrings.xml", start = { tag, _ ->
                if (tag == "rPh") phonetic = true
            }, end = { tag, raw ->
                when (tag) {
                    "t" -> if (!phonetic) value.append(raw)
                    "rPh" -> phonetic = false
                    "si" -> {
                        require(strings.size < 100_000) { "共享文字过多，请分批导入" }
                        strings += value.toString()
                        value.clear()
                    }
                }
            })
        }
        val paths = mutableMapOf<String, String>()
        xml.read("xl/_rels/workbook.xml.rels", start = { tag, attrs ->
            if (tag == "Relationship" && attrs.attr("TargetMode") != "External") {
                val target = attrs.attr("Target")
                paths[attrs.attr("Id")] = if (target.startsWith('/')) target.drop(1) else "xl/" + target.removePrefix("./")
            }
        })
        val sheets = mutableListOf<Pair<String, String>>()
        xml.read("xl/workbook.xml", start = { tag, attrs ->
            if (tag == "sheet") {
                val name = attrs.attr("name")
                if (attrs.attr("state") in setOf("hidden", "veryHidden")) output.notice("已跳过隐藏工作表“$name”")
                else sheets += name to paths[attrs.attr("id")].orEmpty()
            }
        })
        require(sheets.isNotEmpty() && sheets.size <= 100) { "工作簿没有可读的工作表，或表数超过 100" }
        for ((name, path) in sheets) {
            require(path.matches(Regex("""xl/worksheets/[^/\\]+\.xml"""))) { "工作表链接无效，请另存为 XLSX 后重试" }
            readSheet(name, path)
        }
    }

    private fun readSheet(name: String, path: String) {
        val rows = mutableListOf<TableInput.Row>()
        var cells = mutableListOf<String>()
        var type = ""
        var col = 0
        var number = 0
        var warning: String? = null
        var phonetic = false
        var graphics = false
        val value = StringBuilder()
        xml.read(path, start = { tag, attrs ->
            when (tag) {
                "row" -> {
                    number = attrs.attr("r").toIntOrNull() ?: number + 1
                    warning = null
                    cells = mutableListOf()
                }
                "c" -> {
                    type = attrs.attr("t")
                    val key = attrs.attr("r").takeWhile { it in 'A'..'Z' }
                    col = if (key.isEmpty()) cells.size else key.fold(0) { n, c -> n * 26 + (c - 'A' + 1) } - 1
                    value.clear()
                }
                "rPh" -> phonetic = true
                "f" -> warning = "sheet_formula"
                "drawing", "picture" -> graphics = true
            }
        }, end = { tag, raw ->
            when (tag) {
                "rPh" -> phonetic = false
                "v", "t" -> if (!phonetic) value.append(raw)
                "c" -> if (value.isNotEmpty()) {
                    require(col in cells.size..511) { "工作表“$name”第 $number 行列号异常" }
                    val rawCell = value.toString()
                    val cell = when (type) {
                        "s" -> requireNotNull(rawCell.toIntOrNull()?.let(strings::getOrNull)) { "工作表文字索引无效" }
                        "b" -> when (rawCell) { "1" -> "TRUE"; "0" -> "FALSE"; else -> rawCell }
                        "e" -> rawCell.also { warning = "sheet_formula" }
                        else -> rawCell
                    }
                    textSize += cell.length
                    cellCount += col - cells.size + 1
                    require(cellCount <= 200_000 && textSize <= 524_288) { "工作簿内容过多，请分批导入" }
                    while (cells.size < col) cells.add("")
                    cells.add(cell.trim())
                }
                "row" -> if (cells.any { it.isNotEmpty() }) rows += TableInput.Row(cells, number, warning = warning)
            }
        })
        if (graphics) output.notice("工作表“$name”含图片，请对照原文件核对")
        output.table(if (graphics) rows.map { it.copy(warning = "missing_media") } else rows, name)
    }
}

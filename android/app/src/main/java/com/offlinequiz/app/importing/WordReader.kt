package com.offlinequiz.app.importing

/** Word stores list labels separately from paragraph text, and may split a label over several runs. */
internal class WordReader(private val xml: Parts, private val output: OfficeText) {
    private data class Level(var format: String = "decimal", var start: Int = 1)
    private val levels = mutableMapOf<Pair<String, Int>, Level>()
    private val lists = mutableMapOf<String, String>()
    private val overrides = mutableMapOf<Pair<String, Int>, Int>()
    private val styles = mutableMapOf<String, Pair<String, Int>>()
    private val counters = mutableMapOf<Pair<String, Int>, Int>()

    private fun readLists() {
        if (!xml.has("word/numbering.xml")) return
        var id = ""
        var level = 0
        var current: Level? = null
        xml.read("word/numbering.xml", start = { tag, attrs ->
            val v = attrs.attr("val")
            when (tag) {
                "abstractNum" -> id = attrs.attr("abstractNumId")
                "lvl" -> {
                    level = attrs.attr("ilvl").toIntOrNull() ?: 0
                    current = Level().also { levels[id to level] = it }
                }
                "start" -> current?.start = v.toIntOrNull() ?: 1
                "numFmt" -> current?.format = v
                "num" -> id = attrs.attr("numId")
                "abstractNumId" -> lists[id] = v
                "lvlOverride" -> level = attrs.attr("ilvl").toIntOrNull() ?: 0
                "startOverride" -> overrides[id to level] = v.toIntOrNull() ?: 1
            }
        }, end = { tag, _ -> if (tag == "lvl") current = null })
        if (!xml.has("word/styles.xml")) return
        var style = ""
        var num = ""
        xml.read("word/styles.xml", start = { tag, attrs ->
            when (tag) {
                "style" -> { style = attrs.attr("styleId"); num = ""; level = 0 }
                "numId" -> num = attrs.attr("val")
                "ilvl" -> level = attrs.attr("val").toIntOrNull() ?: 0
            }
        }, end = { tag, _ -> if (tag == "style" && num.isNotEmpty()) styles[style] = num to level })
    }

    private fun prefix(num: String, level: Int): String {
        if (num.isBlank() || num == "0") return ""
        val def = levels[lists[num].orEmpty() to level] ?: return ""
        val key = num to level
        val n = counters[key]?.plus(1) ?: overrides[key] ?: def.start
        counters[key] = n
        for (child in level + 1..8) counters.remove(num to child)
        return when (def.format) {
            "decimal", "decimalZero" -> "$n. "
            "upperLetter", "lowerLetter" -> if (n in 1..26) "${'A' + (n - 1)}. " else ""
            else -> ""
        }
    }

    fun read() {
        readLists()
        val paragraph = StringBuilder()
        val cell = mutableListOf<String>()
        val row = mutableListOf<String>()
        val table = mutableListOf<TableInput.Row>()
        var inTable = false
        var inCell = false
        var span = 1
        var merged = false
        var skipping = 0
        var num = ""
        var level = 0
        var style = ""
        var emphasis = false
        var marked = false
        xml.read("word/document.xml", start = { tag, attrs ->
            if (skipping > 0) skipping++
            else when (tag) {
                "del", "moveFrom", "pPrChange", "rPrChange" -> skipping = 1
                "drawing", "pict", "object", "oMath", "oMathPara", "sym", "altChunk" -> {
                    paragraph.append(MISSING_MEDIA)
                    skipping = 1
                }
                "tbl" -> {
                    require(!inTable) { "Word 含嵌套表格，请另存为文字 PDF 后重试" }
                    inTable = true
                    table.clear()
                }
                "tr" -> { row.clear(); merged = false }
                "tc" -> { inCell = true; cell.clear(); span = 1 }
                "gridSpan", "gridBefore" -> {
                    val count = attrs.attr("val").toIntOrNull() ?: 1
                    require(count in 0..512 && row.size + count <= 512) { "Word 表格列数异常" }
                    if (tag == "gridBefore") repeat(count) { row += "" } else span = count.coerceAtLeast(1)
                    if (span > 1) merged = true
                }
                "vMerge", "hMerge" -> merged = true
                "p" -> {
                    paragraph.clear()
                    num = ""
                    style = ""
                    level = 0
                    marked = false
                }
                "numId" -> num = attrs.attr("val")
                "ilvl" -> level = attrs.attr("val").toIntOrNull() ?: 0
                "pStyle" -> style = attrs.attr("val")
                "r" -> emphasis = false
                "color" -> if (attrs.attr("val").uppercase() in setOf("FF0000", "C00000")) emphasis = true
                "b" -> if (attrs.attr("val") !in listOf("false", "0", "off")) emphasis = true
                "tab" -> paragraph.append('\t')
                "br", "cr" -> paragraph.append('\n')
                "noBreakHyphen" -> paragraph.append('-')
            }
        }, end = { tag, raw ->
            if (skipping > 0) skipping--
            else when (tag) {
                "t" -> { paragraph.append(raw); if (emphasis && raw.isNotBlank()) marked = true }
                "p" -> {
                    val list = if (num.isNotEmpty()) num to level else styles[style]
                    val marker = list?.let { prefix(it.first, it.second) }.orEmpty()
                    val line = marker + paragraph.toString().trim()
                    if (inCell) cell += line else output.paragraph(line, marked)
                }
                "tc" -> {
                    require(row.size + span <= 512) { "Word 表格列数过多" }
                    row += cell.joinToString("\n")
                    repeat(span - 1) { row += "" }
                    inCell = false
                }
                "tr" -> table += TableInput.Row(row.toList(), table.size + 1, warning = if (merged) "sheet_layout" else null)
                "tbl" -> { output.table(table); inTable = false }
            }
        })
    }
}

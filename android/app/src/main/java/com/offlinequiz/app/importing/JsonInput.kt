package com.offlinequiz.app.importing

import com.offlinequiz.app.TextImportParser
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Small interchange subset. Reuse table mapping and keep each original record on its own source line. */
internal object JsonInput {
    private val fields = listOf("number", "section", "type", "stem", "options", "answer", "analysis") + ('A'..'Z').map { it.toString() }
    private val media = setOf("image", "images", "media", "audio", "video", "图片", "附件")
    private val starts = Regex("""^\s*(?:\[\s*)?\{\s*"[^"]+"\s*:""")

    fun recognizes(name: String, text: String) =
        name.substringAfterLast('.').lowercase() in setOf("json", "jsonl", "ndjson") || starts.containsMatchIn(text)

    fun read(text: String, name: String, answersOnly: Boolean): QuestionDocument {
        val records = try {
            val rows = text.lineSequence().filter(String::isNotBlank)
            if (name.endsWith(".jsonl", true) || name.endsWith(".ndjson", true) ||
                rows.take(2).toList().let { it.size == 2 && it.all { row -> row.trim().let { s -> s.startsWith('{') && s.endsWith('}') } } }) {
                rows.map { parse(it) as? JSONObject ?: throw JSONException("record") }.toList()
            } else {
                val root = parse(text)
                when (val array = if (root is JSONObject) root.optJSONArray("questions") ?: root else root) {
                    is JSONArray -> (0 until array.length()).map { array.getJSONObject(it) }
                    is JSONObject -> listOf(array)
                    else -> throw JSONException("array")
                }
            }
        } catch (_: JSONException) {
            throw IllegalArgumentException("JSON 结构无法识别。请使用题目对象数组，或每行一个对象。")
        }
        require(records.size in 1..20_000) { "题库为空或题数过多，请检查后分批导入" }
        val doc = QuestionDocument(name, TextImportParser.validate(records.joinToString("\n")))
        val mapped = records.mapIndexed { i, record -> map(record, i + 1) }
        val used = fields.indices.filter { index -> mapped.any { it.cells[index].isNotEmpty() } }
        val header = used.map(fields::get)
        require(if (answersOnly) "number" in header && "answer" in header else "stem" in header) {
            if (answersOnly) "请提供题号和标准答案字段" else "未找到题干字段，请使用 question、stem 或题干"
        }
        val rows = listOf(TableInput.Row(header, 0)) + mapped.map { row -> row.copy(cells = used.map(row.cells::get)) }
        require(TableInput.readRows(doc, rows, answersOnly)) { "请在题干之外提供选项、题型或答案字段" }
        return doc
    }

    private fun parse(raw: String): Any {
        // Avoid recursively decoding an unbounded structure with the platform JSON reader.
        var depth = 0
        var quoted = false
        var escape = false
        for (c in raw) when {
            escape -> escape = false
            quoted && c == '\\' -> escape = true
            c == '"' -> quoted = !quoted
            !quoted && (c == '[' || c == '{') -> require(++depth <= 16) { "JSON 层级过深" }
            !quoted && (c == ']' || c == '}') -> if (--depth < 0) throw JSONException("bracket")
            !quoted && c in "'/#" -> throw JSONException("unsupported syntax")
        }
        val tokener = JSONTokener(raw)
        return tokener.nextValue().also { if (tokener.nextClean() != '\u0000') throw JSONException("trailing data") }
    }

    private fun map(record: JSONObject, n: Int): TableInput.Row {
        val values = mutableMapOf<String, String>()
        var warning: String? = null
        fun put(field: String, value: Any?) {
            if (field !in fields || value == null || value == JSONObject.NULL) return
            if (value is JSONArray || value is JSONObject || values.containsKey(field)) warning = "sheet_layout"
            else values[field] = value.toString()
        }
        val keys = record.keys().asSequence().toList()
        val type = keys.firstOrNull { TableInput.role(it) == "type" }?.let { record.optString(it) }.orEmpty()
        for (key in keys) {
            val role = TableInput.role(key)
            val value = record.opt(key)
            when {
                key.lowercase() in media && !record.isNull(key) -> warning = "missing_media"
                role == "options" && value is JSONArray -> {
                    require(value.length() <= 26) { "第 $n 题的选项超过 26 个" }
                    for (i in 0 until value.length()) {
                        val item = value.opt(i)
                        val label = ('A' + i).toString()
                        if (item is JSONObject) {
                            val mark = item.optString("key", label).uppercase()
                            if (mark != label || !item.has("text")) warning = "sheet_layout"
                            put(label, item.opt("text"))
                        } else put(label, item)
                    }
                }
                role == "options" && value is JSONObject -> for (mark in value.keys()) {
                    val column = TableInput.role(mark)
                    if (column.length == 1) put(column, value.opt(mark)) else warning = "sheet_layout"
                }
                role == "answer" && value is JSONArray -> {
                    val parts = (0 until value.length()).map { value.opt(it) }
                    if (parts.any { it !is String }) warning = "sheet_layout"
                    put(role, parts.joinToString(if (TableInput.isFill(type)) "||" else "、"))
                }
                else -> {
                    if (role == "answer" && value is Number && !TableInput.isFill(type)) warning = "sheet_layout"
                    put(role, value)
                }
            }
        }
        return TableInput.Row(fields.map { values[it].orEmpty() }, n, warning = warning)
    }
}

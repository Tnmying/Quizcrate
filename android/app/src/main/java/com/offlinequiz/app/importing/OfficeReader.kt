package com.offlinequiz.app.importing

import com.offlinequiz.app.TextImportParser
import java.io.File
import java.io.StringReader
import java.nio.ByteBuffer
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Read only the local, bounded XML parts needed for questions. No extraction, macros or external links. */
internal object OfficeReader {
    fun read(file: File, name: String, answersOnly: Boolean = false): QuestionDocument =
        ZipFile(file).use { zip ->
            val xml = Parts(zip)
            val output = OfficeText()
            when {
                xml.has("word/document.xml") -> WordReader(xml, output).read()
                xml.has("xl/workbook.xml") -> ExcelReader(xml, output).read()
                else -> throw IllegalArgumentException("文件不是可识别的 DOCX 或 XLSX，请检查文件格式")
            }
            output.document(name, answersOnly)
        }
}

internal fun Attributes.attr(key: String): String =
    (0 until length).firstOrNull { getLocalName(it) == key }?.let { getValue(it) }.orEmpty()

internal class Parts(private val zip: ZipFile) {
    private var remaining = 16 * 1024 * 1024
    private val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }

    init {
        require(zip.size() <= 3000) { "文档内的资源数量过多，请分批导入" }
        val seen = HashSet<String>()
        for (entry in zip.entries()) require(seen.add(entry.name)) { "文档中有重复的资源名称" }
    }

    fun has(path: String) = zip.getEntry(path) != null

    fun read(path: String, start: (String, Attributes) -> Unit = { _, _ -> },
             end: (String, String) -> Unit = { _, _ -> }) {
        val part = requireNotNull(zip.getEntry(path)) { "文档缺少必要内容，请重新另存后导入" }
        val max = minOf(remaining, 8 * 1024 * 1024)
        require(part.size in 1..max.toLong()) { "文档内容过大或为空，请检查后分批导入" }
        val bytes = ByteArray(part.size.toInt())
        zip.getInputStream(part).use { input ->
            java.io.DataInputStream(input).readFully(bytes)
            require(input.read() == -1) { "文档内容长度异常" }
        }
        remaining -= bytes.size
        val encoding = if (bytes.size >= 2 && ((bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
                (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()))) Charsets.UTF_16 else Charsets.UTF_8
        val raw = encoding.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        require("<!DOCTYPE" !in raw && "<!ENTITY" !in raw && '\u0000' !in raw) { "不支持带外部声明的文档" }
        val handler = object : DefaultHandler() {
            private val chars = StringBuilder()
            private var depth = 0
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
                throw SAXException("不读取外部资源")
            override fun startElement(uri: String, local: String, qName: String, attrs: Attributes) {
                require(++depth <= 80) { "文档层级过多" }
                chars.clear()
                start(local, attrs)
            }
            override fun characters(ch: CharArray, from: Int, count: Int) {
                chars.append(ch, from, count)
            }
            override fun endElement(uri: String, local: String, qName: String) {
                end(local, chars.toString())
                chars.clear()
                depth--
            }
        }
        factory.newSAXParser().parse(InputSource(StringReader(raw)), handler)
    }
}

/** Preserve a readable transcript, including the original cells behind each mapped question. */
internal class OfficeText {
    private val lines = mutableListOf<String>()
    private val blocks = mutableListOf<(QuestionDocument, Boolean) -> Unit>()
    private var size = 0

    private fun archive(value: String): Int {
        size += value.length + 1
        require(size <= TextImportParser.MAX_BYTES + 1 && lines.size < TextImportParser.MAX_LINES) {
            "文档文字过多，请分批导入"
        }
        lines += value
        return lines.size
    }

    fun notice(value: String) { blocks += { doc, _ -> doc.notice(value) } }

    fun paragraph(value: String, marked: Boolean = false) {
        for (raw in value.lines()) {
            if (raw.isBlank()) continue
            val n = archive(raw)
            blocks += { doc, _ ->
                doc.line(PlainLayout.clean(raw), n, warning = if (MISSING_MEDIA in raw) "missing_media" else null)
                if (marked) doc.geometry.lines.lastOrNull()?.marked = true
            }
        }
    }

    fun table(rows: List<TableInput.Row>, sheet: String = "") {
        if (rows.isEmpty()) return
        if (sheet.isNotEmpty()) archive("【工作表 · $sheet】")
        val mapped = rows.map { row ->
            val n = archive(row.cells.joinToString("\t") { it.replace(Regex("[\r\n]+"), " ") })
            row.copy(line = n, end = n)
        }
        blocks += { doc, extra ->
            if (!TableInput.readRows(doc, mapped, extra, sheet)) {
                val before = doc.geometry.lines.size
                for (row in mapped) {
                    val v = row.cells.joinToString("\t") { it.trim() }
                    val reason = if (MISSING_MEDIA in v) "missing_media" else row.warning
                    doc.line(PlainLayout.clean(v), row.line, warning = reason)
                }
                if (sheet.isNotEmpty() && !extra && doc.geometry.lines.drop(before).none { PlainLayout.numbered.containsMatchIn(it.text) }) {
                    doc.notice("工作表“$sheet”缺少可识别的题干或表头，请核对", mapped.first().line)
                }
            }
        }
    }

    fun document(name: String, answersOnly: Boolean): QuestionDocument {
        val doc = QuestionDocument(name, TextImportParser.validate(lines.joinToString("\n")))
        for (block in blocks) block(doc, answersOnly)
        if (!answersOnly) doc.numberPlainBlocks()
        return doc
    }
}

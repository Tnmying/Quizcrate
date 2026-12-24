package com.offlinequiz.app

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.Charset
import com.offlinequiz.app.importing.QuestionDocument

/** Text input uses logical lines (page 0), without manufacturing PDF geometry. */
object TextImportParser {
    const val MAX_BYTES = 512 * 1024
    const val MAX_LINES = 20_000

    fun decode(input: InputStream, encoding: String = "自动（UTF-8）"): String {
        val bytes = input.readBytesLimited()
        val (charset, offset) = when {
            bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte() -> Charsets.UTF_8 to 3
            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> Charsets.UTF_16LE to 2
            bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> Charsets.UTF_16BE to 2
            encoding == "GB18030" -> Charset.forName("GB18030") to 0
            else -> Charsets.UTF_8 to 0
        }
        fun decodeStrictly(value: Charset): String? = try {
            value.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            null
        }
        val text = decodeStrictly(charset) ?: if (offset == 0 && encoding.startsWith("自动")) {
            // Older Windows spreadsheets often export Chinese CSV as GBK without a BOM.
            decodeStrictly(Charset.forName("GB18030"))?.takeIf { value -> value.any { it in '\u3400'..'\u9fff' } }
        } else null
        requireNotNull(text) { "无法读取文字编码，请另存为 UTF-8 后重新选择" }
        require(text.none { it < ' ' && it !in "\n\r\t\u000c" }) { "文件包含非文字内容，请检查文件格式" }
        return validate(text)
    }

    fun validate(text: String): String {
        require(text.isNotBlank()) { "文字内容不能为空" }
        require(!text.contains('\u0000')) { "内容包含非文字字符，请检查文件或文字编码" }
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "文字内容超过 512 KB，请分批导入" }
        require(Regex("\r\n|\n|\r").findAll(text).take(MAX_LINES).count() < MAX_LINES) { "文字行数超过 20000 行，请分批导入" }
        return text
    }

    fun parse(text: String, fileName: String = "粘贴文本.txt", defaultType: String = "unknown"): ImportedPdf =
        QuestionDocument.fromText(text, fileName).parse(defaultType)

    private fun InputStream.readBytesLimited(): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(output.size() + count <= MAX_BYTES) { "文件超过 512 KB，请分批导入" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}

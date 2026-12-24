package com.offlinequiz.app.importing

import com.offlinequiz.app.PdfBoxAndroidParser
import com.offlinequiz.app.TextImportParser
import java.io.File
import java.io.InputStream

internal object ImportFiles {
    const val MAX_FILE_BYTES = 32 * 1024 * 1024

    /** Display names supplied by other apps are only labels, never paths or storage keys. */
    fun displayName(raw: String): String = raw.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("""[:\p{Cc}]"""), "_").trim().take(120).ifBlank { "题库" }

    fun copy(input: InputStream, temp: File) {
        temp.outputStream().use { out ->
            val buf = ByteArray(16384)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                require(total <= MAX_FILE_BYTES) { "文件超过 32 MB，请分批导入" }
                out.write(buf, 0, n)
            }
            require(total > 0) { "所选文件为空" }
        }
    }

    /** Only the app-private draft is reused. Each selected URI is opened once, in picker order. */
    fun readDraft(draft: File, name: String, encoding: String, answersOnly: Boolean, count: Int,
                  scan: ScanOptions, open: (Int) -> InputStream): QuestionDocument {
        require(count in 1..50) { "请选择文件，图片一次最多选择 50 张" }
        scan.checkCancelled()
        open(0).use { copy(it, draft) }
        if (count == 1 && !isImage(signature(draft), name)) return read(draft, name, encoding, answersOnly, scan)
        return ImageImport.read(name, count, draft, scan, answersOnly) { index ->
            if (index > 0) open(index).use { copy(it, draft) }
            require(count == 1 || isImage(signature(draft), "")) { "多选仅支持图片，请将其他文件单独导入" }
            draft
        }
    }

    private fun signature(file: File): String = file.inputStream().use { stream ->
        val bytes = ByteArray(16)
        String(bytes, 0, stream.read(bytes).coerceAtLeast(0), Charsets.ISO_8859_1)
    }

    private fun isImage(magic: String, name: String): Boolean =
        magic.startsWith("\u00ff\u00d8\u00ff") || magic.startsWith("\u0089PNG") ||
            magic.startsWith("RIFF") && magic.startsWith("WEBP", 8) ||
            magic.startsWith("ftyp", 4) && magic.substring(8).take(4) in setOf("heic", "heix", "mif1", "avif") ||
            magic.startsWith("BM") && magic.getOrNull(6) == '\u0000' || magic.startsWith("GIF8") ||
            !magic.startsWith("%PDF-") && !magic.startsWith("PK\u0003\u0004") &&
            name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "bmp", "gif")

    fun read(file: File, name: String, encoding: String, answersOnly: Boolean, scan: ScanOptions): QuestionDocument {
        val magic = signature(file)
        val ext = name.substringAfterLast('.').lowercase()
        return when {
            magic.startsWith("%PDF-") -> PdfBoxAndroidParser.read(file, name, scan, answersOnly)
            isImage(magic, name) -> ImageImport.read(name, 1, null, scan, answersOnly) { file }
            magic.startsWith("PK\u0003\u0004") -> OfficeReader.read(file, name, answersOnly)
            magic.startsWith("\u00D0\u00CF\u0011\u00E0") || ext in setOf("doc", "xls", "wps", "et") ->
                throw IllegalArgumentException("请先将旧版或加密文档另存为无密码的 DOCX 或 XLSX")
            ext in setOf("pdf", "docx", "xlsx") -> throw IllegalArgumentException("文件内容与扩展名不符，请检查文件是否完整")
            else -> {
                val text = file.inputStream().use { TextImportParser.decode(it, encoding) }
                QuestionDocument.fromText(text, name, answersOnly)
            }
        }
    }
}

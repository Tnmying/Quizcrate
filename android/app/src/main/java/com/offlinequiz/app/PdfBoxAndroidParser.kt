package com.offlinequiz.app

import com.offlinequiz.app.importing.QuestionDocument
import com.offlinequiz.app.importing.ReviewSources
import com.offlinequiz.app.importing.ScanOptions
import com.offlinequiz.app.importing.ScanSession
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.io.IOException
import pdfprobe.Model

class PdfImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class ImportedPdf(
    val fileName: String,
    val pageCount: Int,
    val glyphCount: Int,
    val underlineCount: Int,
    val matchedUnderlineCount: Int,
    val result: Model.ParseResult,
    val sourceText: String? = null,
    val matchedAnswers: Int = 0,
    val ocrPages: Int = 0,
    val sources: ReviewSources = ReviewSources()
)

internal object PdfBoxAndroidParser {
    fun read(file: File, fileName: String, scan: ScanOptions, answersOnly: Boolean = false): QuestionDocument {
        val document = try {
            PDDocument.load(file)
        } catch (e: InvalidPasswordException) {
            throw PdfImportException("PDF 已加密，请先使用无密码副本", e)
        } catch (e: IOException) {
            throw PdfImportException("无法打开 PDF，请检查文件是否完整", e)
        }
        document.use {
            if (it.isEncrypted) throw PdfImportException("PDF 已加密，请先使用无密码副本")
            val source = QuestionDocument(fileName, null)
            ScanSession(scan).use { ocr ->
                AndroidPdfExtractor.extract(document, source, scan.checkCancelled) { page ->
                    ocr.pdfPage(file, page, document.numberOfPages)
                }
            }
            source.requireText(answersOnly)
            return source
        }
    }
}

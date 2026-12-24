package com.offlinequiz.app.importing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import androidx.core.graphics.createBitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Read one bitmap at a time. The private PDF contains rendered pages, not the camera's EXIF data. */
internal object ImageImport {
    fun read(name: String, count: Int, archive: File?, options: ScanOptions, answersOnly: Boolean,
             source: (Int) -> File): QuestionDocument {
        val doc = QuestionDocument(name, null)
        ScanSession(options).use { ocr ->
            PDDocument().use { pdf ->
                var bytes = 0L
                repeat(count) { index ->
                    val page = index + 1
                    options.checkCancelled()
                    options.progress(page, count)
                    val bitmap = decode(source(index), page)
                    try {
                        val scan = ocr.recognize(bitmap)
                        // The generated PDF already carries the orientation used during recognition.
                        doc.addScan(page, scan.copy(rotation = 0))
                        if (archive != null) {
                            bytes += append(pdf, bitmap, scan.rotation)
                            checkSize(bytes)
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
                options.checkCancelled()
                doc.requireText(answersOnly)
                if (archive != null) {
                    pdf.save(archive)
                    checkSize(archive.length())
                }
            }
        }
        return doc
    }

    private fun checkSize(bytes: Long) {
        require(bytes <= ImportFiles.MAX_FILE_BYTES) { "图片生成的原卷超过 32 MB，请分批导入" }
    }

    private fun decode(file: File, page: Int): Bitmap {
        val decoded = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                require(!info.isAnimated) { "第 $page 张是动图，请先另存为静态图片" }
                val w = info.size.width
                val h = info.size.height
                require(w > 0 && h > 0 && minOf(w, h) >= 40) { "第 $page 张图片尺寸过小，请选用清晰原图" }
                val scale = minOf(1.0, 12000.0 / maxOf(w, h), sqrt(5_000_000.0 / w / h))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
            }
        } catch (e: IOException) {
            throw IllegalArgumentException("第 $page 张图片无法读取，请检查文件或转为 JPG、PNG", e)
        }
        if (!decoded.hasAlpha() && decoded.config == Bitmap.Config.ARGB_8888) return decoded
        try {
            return createBitmap(decoded.width, decoded.height).also {
                it.eraseColor(Color.WHITE)
                Canvas(it).drawBitmap(decoded, 0f, 0f, null)
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun append(pdf: PDDocument, image: Bitmap, rotation: Int): Long {
        val scale = 900f / maxOf(image.width, image.height)
        val box = PDRectangle(image.width * scale, image.height * scale)
        val page = PDPage(box).apply { this.rotation = rotation }
        pdf.addPage(page)
        val jpeg = JPEGFactory.createFromImage(pdf, image, .91f)
        PDPageContentStream(pdf, page).use { it.drawImage(jpeg, 0f, 0f, box.width, box.height) }
        return jpeg.cosObject.length
    }
}

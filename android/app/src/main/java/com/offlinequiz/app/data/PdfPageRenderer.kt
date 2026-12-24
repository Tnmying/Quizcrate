package com.offlinequiz.app.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.offlinequiz.app.model.PageArea
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

class PdfRenderException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Renders exactly one source page with the platform PdfRenderer, then closes the page, renderer and
 * file descriptor. No whole-document render or cache is kept.
 */
object PdfPageRenderer {

    fun render(file: File, pageNumber: Int, targetWidth: Int = 1440): Bitmap =
        renderMarked(file, pageNumber, null, targetWidth = targetWidth)

    /** Render the requested part directly. No second full-size bitmap or changes to the original. */
    internal fun renderMarked(file: File, pageNumber: Int, area: PageArea?, detail: Boolean = false,
                              targetWidth: Int = if (detail) 1000 else 1440): Bitmap {
        if (!file.isFile || file.length() == 0L) throw PdfRenderException("原 PDF 私有副本不存在")
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var page: PdfRenderer.Page? = null
        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            if (pageNumber < 1 || pageNumber > renderer.pageCount) {
                throw PdfRenderException("原 PDF 中没有第 $pageNumber 页")
            }
            page = renderer.openPage(pageNumber - 1)
            val transform = Matrix().apply { setRotate((area?.turn ?: 0).toFloat()) }
            val bounds = RectF(0f, 0f, page.width.toFloat(), page.height.toFloat())
            transform.mapRect(bounds)
            val crop = if (detail && area != null) area.window(bounds.height() / bounds.width())
                else PageArea(0f, 0f, 1f, 1f)
            val w = bounds.width() * crop.width
            val h = bounds.height() * crop.height
            val scale = minOf(
                targetWidth / w, 12000f / h, sqrt(3_500_000f / w / h)
            )
            val width = (w * scale).roundToInt().coerceAtLeast(1)
            val height = (h * scale).roundToInt().coerceAtLeast(1)
            transform.postTranslate(-bounds.left - crop.left * bounds.width(), -bounds.top - crop.top * bounds.height())
            transform.postScale(width / w, height / h)
            val bitmap = createBitmap(width, height)
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, if (area == null) null else transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            if (area != null) {
                val mark = RectF((area.left - crop.left) / crop.width * width, (area.top - crop.top) / crop.height * height,
                    (area.right - crop.left) / crop.width * width, (area.bottom - crop.top) / crop.height * height)
                val pen = Paint(Paint.ANTI_ALIAS_FLAG)
                val border = (width / 380f).coerceAtLeast(1f)
                mark.inset(-border * 2, -maxOf(border, minOf(mark.height() * .14f, border * 4)))
                Canvas(bitmap).apply {
                    pen.color = Color.argb(42, 255, 193, 7)
                    drawRoundRect(mark, border * 2, border * 2, pen)
                    pen.style = Paint.Style.STROKE
                    pen.color = Color.argb(220, 235, 148, 8)
                    pen.strokeWidth = border
                    drawRoundRect(mark, border * 2, border * 2, pen)
                }
            }
            return bitmap
        } catch (e: PdfRenderException) {
            throw e
        } catch (e: Exception) {
            throw PdfRenderException("无法预览原页，该 PDF 可能不支持系统渲染", e)
        } finally {
            runCatching { page?.close() }
            runCatching { renderer?.close() }
            runCatching { descriptor?.close() }
        }
    }

}

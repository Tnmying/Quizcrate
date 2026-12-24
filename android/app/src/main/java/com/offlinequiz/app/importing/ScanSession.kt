package com.offlinequiz.app.importing

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import com.offlinequiz.app.PdfImportException
import java.io.Closeable
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class ScanOptions(
    val assets: AssetManager,
    val progress: (page: Int, total: Int) -> Unit = { _, _ -> },
    val checkCancelled: () -> Unit = {}
)

/** No native OCR sessions or PDF rasterizer are opened for a document with a usable text layer. */
internal class ScanSession(private val options: ScanOptions) : Closeable {
    private val engine = lazy { PaddleModel(options.assets) }
    private var renderer: PdfRenderer? = null

    fun pdfPage(file: File, page: Int, total: Int): ScanPage {
        options.progress(page, total)
        val pdf = renderer ?: run {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                PdfRenderer(fd).also { renderer = it }
            } catch (e: Exception) {
                fd.close()
                throw e
            }
        }
        pdf.openPage(page - 1).use { source ->
            require(source.width > 0 && source.height > 0) { "第 $page 页尺寸无效" }
            val limit = if (maxOf(source.width, source.height) > 2.5f * minOf(source.width, source.height)) 12000f else 2400f
            val scale = minOf(limit / maxOf(source.width, source.height), sqrt(5_000_000f / source.width / source.height))
            val w = (source.width * scale).roundToInt().coerceAtLeast(1)
            val h = (source.height * scale).roundToInt().coerceAtLeast(1)
            val bitmap = createBitmap(w, h)
            try {
                bitmap.eraseColor(Color.WHITE)
                source.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return recognize(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun recognize(image: Bitmap): ScanPage {
        options.checkCancelled()
        try {
            val model = engine.value
            val regions = model.detect(image, options.checkCancelled)
            val vertical = regions.count { it.height > 1.6f * it.width } >
                regions.count { it.width > 1.6f * it.height }
            val initial = if (vertical) 90 else 0
            val sample = regions.sortedByDescending { maxOf(it.width, it.height) }.take(3)
            fun read(region: ScanRegion, turn: Int, margin: Float = 1f): ScanResult {
                options.checkCancelled()
                return model.read(image, region, turn, margin)
            }
            val forward = sample.associateWith { read(it, initial) }
            // Compare the opposite direction only if the strongest strips were hard to read.
            val reverse = if (sample.isNotEmpty() && forward.values.map { it.confidence }.average() < .84)
                sample.associateWith { read(it, initial + 180) } else emptyMap()
            val flip = reverse.values.sumOf { it.confidence.toDouble() } >
                forward.values.sumOf { it.confidence.toDouble() } + .03 * sample.size
            val turn = if (flip) initial + 180 else initial
            val cache = if (flip) reverse else forward
            val upright = regions.map { it.turned(turn, image.width, image.height) }
            fun checked(region: ScanRegion, box: ScanRegion): ScanResult {
                val first = cache[region] ?: read(region, turn)
                if (!first.shouldRetry) return first
                return first.verified(ScanRegions.crowded(box, upright)) { margin -> read(region, turn, margin) }
            }
            val words = regions.mapIndexedNotNull { i, region ->
                val text = checked(region, upright[i])
                if (text.text.isBlank()) null else ScanWord(upright[i], text)
            }
            val width = if (vertical) image.height else image.width
            val height = if (vertical) image.width else image.height
            val merged = ScanRegions.reconcile(words) { box ->
                checked(box.turned((360 - turn) % 360, width, height), box)
            }
            return ScanPage(width, height, turn, merged)
        } catch (e: ai.onnxruntime.OrtException) {
            throw PdfImportException("本机无法完成离线文字识别，请换一张清晰图片或粘贴题目", e)
        } catch (e: LinkageError) {
            throw PdfImportException("此设备无法使用内置识别模型，请使用文字版文件", e)
        }
    }

    override fun close() {
        renderer?.close()
        if (engine.isInitialized()) engine.value.close()
    }
}

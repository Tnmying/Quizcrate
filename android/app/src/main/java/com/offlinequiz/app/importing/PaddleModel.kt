package com.offlinequiz.app.importing

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/** PP-OCRv6 on CPU. Assets are mapped from the installed APK and sessions live for one import. */
internal class PaddleModel(private val assets: AssetManager) : Closeable {
    private val env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR).apply { setTelemetry(false) }
    private val detector = lazy { session("det") }
    private val recognizer = lazy { session("rec") }
    private val labels by lazy {
        listOf("") + assets.open("ocr/labels.txt").bufferedReader().use { it.readLines() } + " "
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private fun session(name: String): OrtSession = assets.openFd("ocr/$name.onnx").use { fd ->
        FileInputStream(fd.fileDescriptor).use { stream ->
            val model = stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                options.setCPUArenaAllocator(false)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                env.createSession(model, options)
            }
        }
    }

    /** Overlap long screenshots at the seams and return coordinates in the single original page. */
    fun detect(image: Bitmap, checkCancelled: () -> Unit = {}): List<ScanRegion> {
        val vertical = image.height >= image.width
        val long = maxOf(image.width, image.height)
        val short = minOf(image.width, image.height)
        if (long < short * 2.5f) return detectTile(image)
        val count = (long + short * 2 - 1) / (short * 2)
        require(count <= 24 && short >= 64) { "长图过窄，请分段裁剪后再导入" }
        val result = mutableListOf<ScanRegion>()
        repeat(count) { i ->
            checkCancelled()
            val start = long * i / count
            val end = long * (i + 1) / count
            val from = maxOf(0, start - short / 6)
            val to = minOf(long, end + short / 6)
            val x = if (vertical) 0 else from
            val y = if (vertical) from else 0
            val tile = Bitmap.createBitmap(image, x, y, if (vertical) short else to - from,
                if (vertical) to - from else short)
            try {
                for (box in detectTile(tile)) {
                    val at = from + if (vertical) box.y else box.x
                    if (at >= start && at < end) result += box.copy(x = box.x + x, y = box.y + y)
                }
            } finally {
                tile.recycle()
            }
            require(result.size <= 600) { "文字区域过多，请分批导入" }
        }
        return result
    }

    private fun detectTile(image: Bitmap): List<ScanRegion> {
        val scale = 960f / maxOf(image.width, image.height)
        fun grid(n: Int) = (n * scale / 32).roundToInt().coerceIn(1, 30) * 32
        val w = grid(image.width)
        val h = grid(image.height)
        val input = image.scale(w, h)
        try {
            return run(detector.value, input, detection = true) { scores ->
                val map = FloatArray(w * h)
                scores.get(map)
                ScanRegions.find(map, w, h, image.width, image.height)
            }
        } finally {
            if (input !== image) input.recycle()
        }
    }

    /** Sample the oriented strip directly. Even a sideways photo needs no second full-size bitmap. */
    fun read(image: Bitmap, region: ScanRegion, rotation: Int, margin: Float = 1f): ScanResult {
        val sideways = rotation % 180 != 0
        val width = if (sideways) region.height else region.width
        val height = if (sideways) region.width else region.height
        val pixels = (48f * width / height).roundToInt().coerceIn(4, 2048)
        // Include a little space below the baseline for printed rules, outside the 48 px OCR input.
        val strip = createBitmap(pixels, 58)
        try {
            Canvas(strip).apply {
                drawColor(Color.WHITE)
                translate(pixels / 2f, 24f)
                scale(pixels / (width * margin), 48f / (height * margin))
                rotate(rotation - region.tilt)
                translate(-region.x, -region.y)
                drawBitmap(image, 0f, 0f, paint)
            }
            val ink = IntArray(pixels * strip.height)
            strip.getPixels(ink, 0, pixels, 0, 0, pixels, strip.height)
            val rules = PrintedRules.find(ink, pixels)
            // Keep the actual page intact. Isolate printed lines from the glyphs in the model input.
            for (rule in rules) if (!rule.empty && rule.y < 49) {
                val from = maxOf(0, rule.left - 1)
                val to = minOf(pixels, rule.right + 1)
                for (y in rule.y - 1..rule.y + 4)
                    strip.setPixels(ink, (rule.y - 2) * pixels + from, pixels, from, y, to - from, 1)
            }
            return run(recognizer.value, strip, detection = false) { decodeCtc(it, labels, maxOf(pixels, 320), rules) }
        } finally {
            strip.recycle()
        }
    }

    private inline fun <T> run(session: OrtSession, image: Bitmap, detection: Boolean, result: (FloatBuffer) -> T): T {
        val w = if (detection) image.width else maxOf(320, image.width)
        val h = if (detection) image.height else 48
        val plane = w * h
        val data = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val row = IntArray(image.width)
        // The supplied models expect BGR in channel-first order. Recognition padding stays at normalized zero.
        for (y in 0 until h) {
            image.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (x in row.indices) {
                val color = row[x]
                val i = y * w + x
                val b = color and 255
                val g = (color shr 8) and 255
                val r = (color shr 16) and 255
                if (detection) {
                    data.put(i, (b / 255f - .485f) / .229f)
                    data.put(plane + i, (g / 255f - .456f) / .224f)
                    data.put(plane * 2 + i, (r / 255f - .406f) / .225f)
                } else {
                    data.put(i, b / 127.5f - 1)
                    data.put(plane + i, g / 127.5f - 1)
                    data.put(plane * 2 + i, r / 127.5f - 1)
                }
            }
        }
        OnnxTensor.createTensor(env, data, longArrayOf(1, 3, h.toLong(), w.toLong())).use { input ->
            session.run(mapOf(session.inputNames.first() to input)).use { outputs ->
                return result((outputs[0] as OnnxTensor).floatBuffer)
            }
        }
    }

    override fun close() {
        if (recognizer.isInitialized()) recognizer.value.close()
        if (detector.isInitialized()) detector.value.close()
    }
}

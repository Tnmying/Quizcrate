package com.offlinequiz.app.importing

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** A detected strip in image pixels. Tilt is relative to the nearest horizontal/vertical axis. */
internal data class ScanRegion(
    val x: Float, val y: Float, val width: Float, val height: Float, val tilt: Float = 0f
) {
    fun turned(degrees: Int, w: Int, h: Int) = when (degrees) {
        90 -> ScanRegion(h - y, x, height, width, tilt)
        180 -> copy(x = w - x, y = h - y)
        270 -> ScanRegion(y, w - x, height, width, tilt)
        else -> this
    }
}

/** DB text probability map -> connected strips. Work on the bounded detector grid, never the camera resolution. */
internal object ScanRegions {
    private const val THRESHOLD = .22f

    /** Work in upright coordinates. A neighbour on another row should not shrink the reading area. */
    fun crowded(box: ScanRegion, regions: List<ScanRegion>): Boolean {
        val slope = tan(box.tilt * PI / 180).toFloat()
        return regions.any { other ->
            val dx = other.x - box.x
            val gap = abs(dx) - (box.width + other.width) / 2f
            abs(dx) > box.width * .35f && gap < box.height * .25f + box.width * .035f &&
                abs(other.y - box.y - dx * slope) < minOf(box.height, other.height) * .55f
        }
    }

    /** A glyph at a crop boundary can be read twice, e.g. "B.39" + "9 C.19".
     * Only a fresh read of the whole strip can resolve this. Never delete repeated digits by text alone. */
    fun reconcile(words: List<ScanWord>, read: (ScanRegion) -> ScanResult): List<ScanWord> {
        val out = mutableListOf<ScanWord>()
        for (word in words.sortedBy { it.box.x }) {
            val b = word.box
            val right = word.result.text.filterNot { it.isWhitespace() }
            // A shadow can yield a tiny, weak extra digit just outside an otherwise clear number.
            val fragment = right.length == 1 && word.result.uncertain
            val index = out.indexOfLast { left ->
                val a = left.box
                val h = minOf(a.height, b.height)
                val overlap = (a.width + b.width) / 2 - (b.x - a.x)
                val atBoundary = if (fragment) overlap >= -.15f * h else
                    overlap >= .15f * h && left.result.text.last() == right.first() && right.first().isLetterOrDigit()
                atBoundary && overlap <= 1.6f * h && abs(a.tilt - b.tilt) < 10f &&
                    abs(b.y - a.y - (b.x - a.x) * tan((a.tilt + b.tilt) * PI / 360)) < .35f * h
            }
            if (index < 0) { out += word; continue }
            val left = out[index]
            val a = left.box
            val x0 = a.x - a.width / 2
            val x1 = maxOf(b.x + b.width / 2, a.x + a.width / 2)
            val x = (x0 + x1) / 2
            val tilt = (a.tilt + b.tilt) / 2
            val y = a.y + (x - a.x) * tan(tilt * PI / 180).toFloat()
            val box = ScanRegion(x, y, x1 - x0, maxOf(a.height, b.height), tilt)
            val joined = read(box)
            val before = left.result.text.filterNot { it.isWhitespace() }
            val value = joined.text.filterNot { it.isWhitespace() }
            if (value == before + right || value == before + right.drop(1)) {
                // A partial crop cannot be offered as a replacement for the joined text.
                val original = listOf(left.result, word.result).singleOrNull { it.text == joined.text }
                out[index] = ScanWord(box, joined.copy(
                    disputed = joined.disputed || left.result.disputed || word.result.disputed,
                    alternative = joined.alternative ?: original?.alternative
                ))
            } else {
                out += word.copy(result = word.result.copy(disputed = true))
            }
        }
        return out
    }

    fun find(map: FloatArray, width: Int, height: Int, imageWidth: Int, imageHeight: Int): List<ScanRegion> {
        require(map.size == width * height)
        val queue = IntArray(map.size)
        val result = mutableListOf<ScanRegion>()
        val sx = imageWidth.toFloat() / width
        val sy = imageHeight.toFloat() / height
        for (start in map.indices) {
            if (map[start] < THRESHOLD) continue
            var count = 1
            var head = 0
            var score = map[start]
            map[start] = 0f
            queue[0] = start
            var xSum = 0.0
            var ySum = 0.0
            var xx = 0.0
            var yy = 0.0
            var xy = 0.0
            while (head < count) {
                val idx = queue[head++]
                val x = idx % width
                val y = idx / width
                xSum += x
                ySum += y
                xx += x * x
                yy += y * y
                xy += x * y
                for (row in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                    for (col in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                        val n = row * width + col
                        if (map[n] >= THRESHOLD) {
                            score += map[n]
                            map[n] = 0f
                            queue[count++] = n
                        }
                    }
                }
            }
            if (count < 10 || score < count * .45f) continue

            // Principal direction for deskew. Near-square components (often answer letters) have no stable axis.
            val ax = xx - xSum * xSum / count
            val ay = yy - ySum * ySum / count
            val cross = xy - xSum * ySum / count
            var angle = if (maxOf(ax, ay) > minOf(ax, ay) * 2) atan2(2 * cross, ax - ay) / 2 else 0.0
            if (angle > PI / 4) angle -= PI / 2
            if (angle < -PI / 4) angle += PI / 2
            if (abs(angle) < .007) angle = 0.0
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            var left = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (i in 0 until count) {
                val px = queue[i] % width + .5f
                val py = queue[i] / width + .5f
                val x = px * c + py * s
                val y = py * c - px * s
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
            val w = right - left + 1
            val h = bottom - top + 1
            if (minOf(w, h) < 2.5f || count < w * h * .23f) continue
            val pad = .74f * w * h / (w + h)
            val cx = (left + right) / 2
            val cy = (top + bottom) / 2
            result += ScanRegion((cx * c - cy * s) * sx, (cy * c + cx * s) * sy,
                (w + 2 * pad) * sx, (h + 2 * pad) * sy, Math.toDegrees(angle).toFloat())
            require(result.size <= 600) { "该页文字区域过多，请将长图或密集试卷分段导入" }
        }
        return result
    }
}

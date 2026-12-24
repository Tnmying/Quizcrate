package com.offlinequiz.app.model

/** Coordinates refer to the upright view. The turn is applied to the rendered page, never to the file. */
data class PageArea(
    val left: Float, val top: Float, val right: Float, val bottom: Float, val turn: Int = 0
) {
    val width get() = right - left
    val height get() = bottom - top

    /** Give short answers surrounding context without shrinking a long screenshot to fit the dialog. */
    fun window(aspect: Float): PageArea {
        val w = maxOf(width * 1.15f, .38f, height * aspect * 3f).coerceAtMost(1f)
        val h = maxOf(height * 1.45f, w / aspect * .24f).coerceAtMost(minOf(1f, w / aspect * .55f))
        val x = ((left + right - w) / 2f).coerceIn(0f, 1f - w)
        val y = (top - maxOf((h - height) / 2f, h * .06f)).coerceIn(0f, 1f - h)
        return PageArea(x, y, x + w, y + h, turn)
    }

    fun union(other: PageArea) = PageArea(minOf(left, other.left), minOf(top, other.top),
        maxOf(right, other.right), maxOf(bottom, other.bottom), turn)

    internal fun encode() = "$left,$top,$right,$bottom,$turn"

    companion object {
        internal fun decode(value: String): PageArea? {
            if (value.length !in 9..96) return null
            val parts = value.split(',')
            if (parts.size != 5) return null
            val (l, t, r, b) = parts.take(4).map { it.toFloatOrNull() ?: return null }
            val turn = parts[4].toIntOrNull() ?: return null
            if (!(l >= 0f && l < r && r <= 1f && t >= 0f && t < b && b <= 1f)) return null
            if (turn !in 0..270 || turn % 90 != 0) return null
            return PageArea(l, t, r, b, turn)
        }
    }
}

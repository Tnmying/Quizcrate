package com.offlinequiz.app.importing

/** Pixel evidence from an upright text crop, at the recognizer's 48 px line height. */
internal data class PrintedRule(val left: Int, val right: Int, val y: Int, val empty: Boolean)

internal object PrintedRules {
    fun find(pixels: IntArray, width: Int): List<PrintedRule> {
        if (width < 40) return emptyList()
        var light = 0
        var dark = 255
        var sum = 0
        for (i in pixels.indices) {
            val value = (pixels[i] shr 8) and 255
            light = maxOf(light, value)
            dark = minOf(dark, value)
            sum += value
        }
        if (light - dark < 30) return emptyList()
        val cut = (light + dark) / 2
        val inverted = sum / pixels.size < cut
        fun ink(x: Int, y: Int) = (((pixels[y * width + x] shr 8) and 255) < cut) != inverted
        val rules = mutableListOf<PrintedRule>()
        for (y in 33..52) {
            var x = 0
            while (x < width) {
                if (!ink(x, y)) { x++; continue }
                val left = x++
                while (x < width && ink(x, y)) x++
                val length = x - left
                if (length < 27 || length > width * .92f || rules.any { it.right > left && it.left < x }) continue
                // Exclude horizontal strokes inside letters, box borders and thick shadows.
                val inner = left + 2 until x - 2
                if ((1..4).none { dy -> inner.count { ink(it, y - dy) } <= length / 20 } ||
                    inner.count { ink(it, y + 5) } > length / 5) continue
                val occupied = inner.count { col -> (10..28).any { ink(col, it) } }
                if (occupied < length * .08f) rules += PrintedRule(left, x, y, true)
                else if (y >= 38 && occupied > length * .42f &&
                    (1..3).all { dy -> inner.count { ink(it, y - dy) } <= length / 20 }) {
                    rules += PrintedRule(left, x, y, false)
                }
            }
        }
        if (rules.none { !it.empty }) return rules
        // Only lines below the surrounding text baseline are underlines. A glyph's bottom stroke is not.
        val bottoms = (0 until width).mapNotNull { col ->
            if (rules.any { col in it.left until it.right }) null
            else (44 downTo 8).firstOrNull { ink(col, it) }
        }.sorted()
        val baseline = bottoms.getOrNull(bottoms.size * 4 / 5) ?: 35
        return rules.filter { it.empty || it.y >= baseline + 3 }
    }

    fun recover(result: ScanResult, centers: List<Float>, rules: List<PrintedRule>): ScanResult {
        if (rules.isEmpty() || result.text.isBlank()) return result
        var text = result.text
        var printedEndBlank = false
        val spans = mutableListOf<IntRange>()
        for (rule in rules.sortedByDescending { it.left }) {
            if (rule.empty) {
                val at = centers.count { it < (rule.left + rule.right) / 2f }
                var start = at
                var end = at
                while (start > 0 && text[start - 1] in "_＿— ") start--
                while (end < text.length && text[end] in "_＿— ") end++
                if (start > 0 && (start == end || text.substring(start, end).isNotBlank() || "填空" in text)) {
                    if (text.substring(end).trim() in listOf("", "。")) printedEndBlank = true
                    text = text.replaceRange(start, end, "____")
                }
            } else {
                val first = centers.indexOfFirst { it >= rule.left }
                val last = centers.indexOfLast { it < rule.right }
                if (first >= 0 && last >= first && result.text.substring(first, last + 1).any { it.isLetterOrDigit() }) {
                    spans += first..last
                }
            }
        }
        // Never combine two different offset systems after inserting a blank.
        return result.copy(text = text, underlined = if (text == result.text) spans.reversed() else emptyList(),
            printedEndBlank = printedEndBlank)
    }
}

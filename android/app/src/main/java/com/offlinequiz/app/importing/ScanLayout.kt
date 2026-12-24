package com.offlinequiz.app.importing

import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.tan
import pdfprobe.Model
import pdfprobe.PageLayout

internal data class ScanResult(
    val text: String, val confidence: Float, val weakest: Float,
    val underlined: List<IntRange> = emptyList(), val disputed: Boolean = false,
    val alternative: String? = null, val weakKey: Float? = null, val printedEndBlank: Boolean = false
) {
    val uncertain: Boolean get() = disputed || confidence < .86f || weakest < .52f ||
        (weakest < .76f && (answer.containsMatchIn(text) || critical.containsMatchIn(text))) ||
        (weakKey ?: if (text.any(::isKey)) weakest else 1f) < .76f

    private val missingEndBlank: Boolean get() = fillTag.containsMatchIn(text) &&
        '_' !in text && '＿' !in text && underlined.isEmpty() && !answer.containsMatchIn(text)
    val shouldRetry: Boolean get() = uncertain || text.isBlank() || missingEndBlank || sensitive.containsMatchIn(text)

    fun verified(crowded: Boolean = false, read: (Float) -> ScanResult): ScanResult {
        if (!shouldRetry) return this
        // Very little space separates some options. A wide retry can pick up the next label.
        val tight = if (crowded) 1.025f else 1.07f
        val wide = uncertain || text.isBlank() || missingEndBlank
        val retry = read(if (!wide) tight else if (crowded) 1.035f else 1.14f)
        val result = withRetry(retry)
        // Only a low-scoring character in two otherwise matching strips warrants a third pass.
        if (wide && text.isNotBlank() && retry.text.isNotBlank() && result.uncertain &&
            !result.disputed && minOf(confidence, retry.confidence) >= .94f) {
            return result.withRetry(read(tight))
        }
        return result
    }

    /** Confidence chooses the displayed transcription, never whether conflicting content may be graded. */
    fun withRetry(retry: ScanResult): ScanResult {
        if (retry.text.isBlank()) return this
        if (text.isBlank()) return retry
        val first = reading(text)
        val second = reading(retry.text)
        // A detector can stop at the last Han character. Restore only a real empty printed line
        // in the wider crop, within a tagged fill question, with identical preceding text.
        if (missingEndBlank && retry.printedEndBlank && !uncertain && !retry.uncertain &&
            second.endsWith("____") && first.removeSuffix(".").last() in '\u4e00'..'\u9fff' &&
            first.removeSuffix(".") == second.dropLast(4)) return retry
        val preferRetry = second.length >= first.length * .7 &&
            (retry.confidence > confidence + .04f || first == second && uncertain && !retry.uncertain)
        val best = if (preferRetry) retry else this
        if (first == second && !disputed && !retry.disputed) return best
        val other = if (first == second) alternative ?: retry.alternative else if (preferRetry) text else retry.text
        return best.copy(disputed = true, alternative = other)
    }

    companion object {
        // Fold only typesetting differences. NFKC would turn m² into m2 and erase the distinction.
        private fun reading(value: String) = buildString {
            var gap = false
            for ((index, raw) in value.withIndex()) {
                if (raw.isWhitespace()) { gap = true; continue }
                val c = if (raw in '！'..'～') raw - 0xfee0 else raw
                // A missing separator can merge two numbers or English words into a different answer.
                val option = c in 'A'..'Z' && value.getOrNull(index + 1)?.let { it in ".．、:：)）" } == true
                if (gap && !option && isToken(lastOrNull()) && isToken(c)) append(' ')
                gap = false
                append(c)
            }
            if (length > 1 && (last() == '。' || last() == '?') &&
                (get(length - 2) in '\u4e00'..'\u9fff' || get(length - 2) == '_')) {
                setLength(length - 1)
            }
        }

        private fun isToken(c: Char?) = c != null && (c.isDigit() || c in 'a'..'z' || c in 'A'..'Z')

        fun isKey(c: Char) = c.isDigit() || c in "不非无未否错除仅没勿禁√×✓✗✔✘±+＋−-－÷/=<>≤≥≠%％‰℃°²³^"

        private val fillTag = Regex("""[【\[［]填空(?:题)?[】\]］].""")
        // Check both directions. A first reading of "A. 05" or "哪项正确" may already have lost a mark.
        private val sensitive = Regex(
            """^\s*[0-9０-９]+\s*$|[0-9０-９][.．][0-9０-９]|[+\-−±×÷≤≥<>%=]\s*[0-9０-９]""" +
                """|[A-HＡ-Ｈ]\s*[.．、:：)）]\s*[0-9０-９]|(?:答案|(?i:answer))\s*[:：]?\s*[0-9０-９]""" +
                """|[不非未否]|正确|错误|符合|属于|包括|(?i:\b(?:not|except|never|correct|incorrect|true|false|without)\b)"""
        )
        private val critical = Regex("""(?i:\b(?:not|except|never|incorrect|false|without)\b)|[0-9０-９]\s*[a-zA-ZμΩ米克秒升元度]""")
        private val answer = Regex("""答案|(?i:answer)|[（(]\s*[A-Za-z√×]+[）)]|(?:^|\s)(?:\d{1,5}[.、．]\s*)?[A-Z√×对错]{1,8}(?:\s|$)""")
    }
}

/** CTC blank is 0. A blank between identical characters is significant, e.g. the two digits in 11. */
internal fun decodeCtc(scores: FloatBuffer, labels: List<String>, paddedWidth: Int = 320,
                       rules: List<PrintedRule> = emptyList()): ScanResult {
    check(scores.remaining() % labels.size == 0)
    val stride = paddedWidth.toFloat() / (scores.remaining() / labels.size).coerceAtLeast(1)
    val centers = mutableListOf<Float>()
    var step = 0
    var peak = 0
    val row = FloatArray(labels.size)
    var previous = -1
    var best = 0f
    var sum = 0f
    var count = 0
    var weakest = 1f
    var weakKey = 1f
    var dotScore = 1f
    val text = StringBuilder()
    fun emit() {
        if (previous <= 0) return
        val value = labels[previous]
        if (value.firstOrNull()?.isDigit() == true) weakKey = minOf(weakKey, dotScore)
        dotScore = if ((value == "." || value == "．") && text.lastOrNull()?.isDigit() == true) best else 1f
        if (rules.isNotEmpty()) repeat(value.length) { centers += (peak + .5f) * stride }
        text.append(value)
        if (value.isBlank()) return
        sum += best
        count++
        if (value.any { ScanResult.isKey(it) }) weakKey = minOf(weakKey, best)
        if (value.first().isLetterOrDigit() || value in "√×✓✗✔✘") weakest = minOf(weakest, best)
    }
    while (scores.hasRemaining()) {
        scores.get(row)
        var next = 0
        for (i in 1 until row.size) if (row[i] > row[next]) next = i
        if (next != previous) {
            emit()
            previous = next
            best = row[next]
            peak = step
        } else if (row[next] > best) {
            best = row[next]
            peak = step
        }
        step++
    }
    emit()
    val result = ScanResult(text.toString(), sum / count.coerceAtLeast(1), weakest, weakKey = weakKey)
    val restored = PrintedRules.recover(result, centers, rules)
    val trim = restored.text.trim()
    return if (trim == restored.text) restored else restored.copy(text = trim, underlined = emptyList())
}

internal data class ScanWord(val box: ScanRegion, val result: ScanResult)
internal data class ScanPage(val width: Int, val height: Int, val rotation: Int, val words: List<ScanWord>)

/** Keep page/line evidence in the same coordinate system as the shared PDF reading-order code. */
internal object ScanLayout {
    private val label = Regex("""^((?:[（(第]\s*)?[0-9０-９]{1,5}|[A-HＡ-Ｈ])\s+([.．、）)])""")
    private val blank = Regex("""(?<![A-Za-z0-9_])_(?![A-Za-z0-9_])""")
    private val heading = Regex("""^([一二三四五六七八九十]+)\s*[、.．]\s*(?=(单|多|判|填|简|问))""")
    private val fillSection = Regex("""^(?:[一二三四五六七八九十]+[、.．]\s*)?填空题""")
    private val answer = Regex("""^((?:正确|参考|标准)?答案)\s*[:：]\s*""")
    private val ambiguousOption = Regex("""(?:^|\s)[A-HＡ-Ｈ][.、．:：)）]\s*[-—–_]+(?:\s|$)""")
    private val refersToFigure = Regex("""如图所示|如[下右左上]图|[见读观据]图|下图中|图中所示|根据图示""")
    private val footer = Regex("""^(?:第\s*)?\d{1,4}\s*页(?:\s*[，,/]?\s*共\s*\d{1,4}\s*页)?$|^[-—]\s*\d{1,4}\s*[-—]$""")

    fun clean(text: String): String {
        val row = text.trim().replace(label, "$1$2").replace(heading, "$1、").replace(answer, "$1：")
        return if (row.contains("填空")) row.replace(blank, "____") else row
    }

    fun append(geometry: Model.Geometry, page: Int, scan: ScanPage, layer: Model.PageInfo? = null,
               native: List<Model.Glyph> = emptyList(), risks: MutableMap<Model.Line, List<ScanWord>>? = null) {
        // PageLayout uses PDF-point tolerances. Keep small text readable even on extremely tall screenshots.
        val scale = layer?.let { it.width / scan.width }
            ?: (900f / minOf(maxOf(scan.width, scan.height), 2 * minOf(scan.width, scan.height)))
        val scaleY = layer?.let { it.height / scan.height } ?: scale
        val info = Model.PageInfo().apply {
            number = page
            width = scan.width * scale
            height = scan.height * scaleY
        }
        val glyphs = mutableListOf<Model.Glyph>()
        val uncertain = mutableMapOf<Model.Glyph, ScanWord>()
        val ink = mutableMapOf<Model.Glyph, List<IntRange>>()
        val slopes = scan.words.filter { it.box.width > 3 * it.box.height }.map { it.box.tilt }.sorted()
        val slope = tan(Math.toRadians((slopes.getOrNull(slopes.size / 2) ?: 0f).toDouble())).toFloat()
        fun center(box: ScanRegion) = box.y - (box.x - scan.width / 2f) * slope
        var anchor: ScanRegion? = null
        for ((box, result) in scan.words.sortedBy { center(it.box) }) {
            if (result.text.isBlank()) continue
            val row = anchor
            if (row == null || abs(center(box) - center(row)) > .48f * minOf(row.height, box.height)) anchor = box
            val baseline = checkNotNull(anchor)
            val glyph = Model.Glyph().apply {
                text = result.text
                x = (box.x - box.width / 2) * scale
                width = box.width * scale
                height = box.height * scaleY
                fontSize = height
                this.baseline = (center(baseline) + baseline.height / 2) * scaleY
            }
            glyphs += glyph
            if (result.uncertain) {
                val dy = abs(tan(Math.toRadians(box.tilt.toDouble())) * box.width).toFloat()
                val region = ScanRegion(box.x * scale, box.y * scaleY, box.width * scale, (box.height + dy) * scaleY)
                uncertain[glyph] = ScanWord(region, result)
            }
            if (result.underlined.isNotEmpty()) ink[glyph] = result.underlined
        }
        val start = geometry.lines.size
        PageLayout.addPage(geometry, info, if (native.isEmpty()) glyphs else native + glyphs)
        val recognized = if (native.isEmpty()) null else glyphs.toHashSet()
        var fill = false
        for (i in start until geometry.lines.size) {
            val line = geometry.lines[i]
            if (recognized != null && line.glyphs.none { it in recognized }) {
                if (heading.containsMatchIn(line.text) || fillSection.containsMatchIn(line.text))
                    fill = fillSection.containsMatchIn(line.text)
                continue
            }
            val original = line.text
            line.text = clean(original)
            if (!line.footer && (line.top < info.height * .08f || line.baseline > info.height * .91f) &&
                footer.matches(line.text)) {
                line.footer = true
                geometry.footerLines++
            }
            val disputed = line.glyphs.mapNotNull { uncertain[it] }
            if (disputed.isNotEmpty()) risks?.put(line, disputed.sortedByDescending { it.result.disputed })
            if (disputed.isNotEmpty() || ambiguousOption.containsMatchIn(line.text))
                line.reviewReason = "ocr_uncertain"
            if (refersToFigure.containsMatchIn(line.text)) line.reviewReason = "missing_media"
            if (heading.containsMatchIn(line.text) || fillSection.containsMatchIn(line.text)) {
                fill = fillSection.containsMatchIn(line.text)
            }
            if (ink.isNotEmpty() && (fill || line.text.contains("填空题")) &&
                original == line.text && !line.text.contains("答案") && !line.text.contains("____")) {
                line.glyphs.singleOrNull()?.let { glyph ->
                    ink[glyph]?.let { addUnderlines(geometry, line, it) }
                }
            }
        }
        // A strip is one glyph for placement only. Count characters for the import summary.
        val extra = glyphs.sumOf { it.text.length - 1 }
        geometry.glyphCount += extra
        info.glyphCount += extra
    }

    /** Only keep printed answer spans in a fill section. A person must confirm them before grading. */
    private fun addUnderlines(geometry: Model.Geometry, line: Model.Line, spans: List<IntRange>) {
        val width = (line.x1 - line.x0) / line.text.length
        line.glyphs.clear()
        for (i in line.text.indices) line.glyphs += Model.Glyph().apply {
            text = line.text[i].toString()
            textStart = i
            textEnd = i + 1
            x = line.x0 + i * width
            this.width = width
        }
        for (span in spans) geometry.underlines += Model.Underline().apply {
            source = "ocr"
            page = line.page
            lineGlobal = line.globalIndex
            matched = true
            glyphStart = span.first
            glyphEnd = span.last
            x0 = line.x0 + span.first * width
            x1 = line.x0 + (span.last + 1) * width
            y = line.baseline
            rawText = line.text.substring(span)
            cleanText = rawText.trim()
        }
        line.reviewReason = "ocr_underline"
    }
}

package com.offlinequiz.app

import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import com.offlinequiz.app.importing.PlainLayout
import com.offlinequiz.app.importing.QuestionDocument
import com.offlinequiz.app.importing.ScanPage
import com.offlinequiz.app.importing.ScanWord
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import pdfprobe.Model
import pdfprobe.AnswerTableParser
import pdfprobe.PageLayout

/**
 * Android-side extractor. The pure Model/QuestionParser rules are shared with the
 * desktop probe; this file is the only place that touches PdfBox-Android graphics.
 */
object AndroidPdfExtractor {

    private val answerWithValue = Regex("""(?:答案|(?i:answer))\s*[:：]\s*\S""")
    private val answerHeading = Regex("""^(?:参考|正确|标准)?答案(?:表)?[：:]?$""")
    private val choices = Regex("""[AＡ][.．、:：)）].*[BＢ][.．、:：)）]""")

    internal fun extract(document: PDDocument, source: QuestionDocument,
                         checkCancelled: () -> Unit, recognize: (Int) -> ScanPage) {
        val geometry = source.geometry

        // One text pass for the whole paper, including original page numbers around blank pages.
        val collector = GlyphCollector(checkCancelled)
        collector.getText(document)
        for ((pageIndex, page) in document.pages.withIndex()) {
            checkCancelled()
            val pageNo = pageIndex + 1
            val crop = page.cropBox
            val info = Model.PageInfo()
            info.number = pageNo
            info.width = crop.width
            info.height = crop.height
            info.rotation = page.rotation

            val start = geometry.lines.size
            val underlineStart = geometry.underlines.size
            PageLayout.addPage(geometry, info, collector.pages.remove(pageNo).orEmpty())
            val graphics = PageGraphics(page, pageNo, info.height, geometry)
            graphics.processPage(page)
            val rows = geometry.lines.subList(start, geometry.lines.size)
            val native = rows.filterNot { it.footer }.joinToString("") { it.text }
            // A searchable heading such as “参考答案” alone does not make a scanned table searchable.
            val sparse = graphics.coverage > .15f && native.length < 80 && rows.none {
                !it.footer && (PlainLayout.numbered.containsMatchIn(it.text.trim()) || answerWithValue.containsMatchIn(it.text))
            }
            val garbled = native.isNotEmpty() && native.count { it == '�' || it in '\uE000'..'\uF8FF' } > native.length / 3
            val full = native.isBlank() && page.hasContents() || sparse || garbled
            val blocks = if (full || info.rotation != 0) emptyList() else graphics.isolatedImages(rows)
            if (full || blocks.isNotEmpty()) {
                val scan = try {
                    recognize(pageNo)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (full && e is PdfImportException) throw e
                    source.notice("本页无法识别，请对照原卷核对", page = pageNo)
                    graphics.markIllustrations()
                    continue
                }
                // For a mixed page use only image regions that add questions, keeping the text layer verbatim.
                val additional = if (full || scan.rotation != 0) emptyList()
                    else graphics.readBlocks(blocks, rows, scan, info)
                if (additional.isNotEmpty() || full && (native.isBlank() || garbled ||
                    scan.words.sumOf { it.result.text.length } > native.length)) {
                    val keep = if (full) emptyList() else rows.flatMap { it.glyphs }
                    geometry.glyphCount -= info.glyphCount
                    geometry.footerLines -= rows.count { it.footer }
                    rows.clear()
                    geometry.pages.removeAt(pageIndex)
                    if (full) {
                        geometry.underlines.subList(underlineStart, geometry.underlines.size).clear()
                        source.addScan(pageNo, scan)
                        continue
                    }
                    source.addScan(pageNo, scan.copy(words = additional), info, keep)
                }
            } else if (native.isBlank()) {
                source.notice("这一页没有文字，请核对原卷", page = pageNo)
            }
            graphics.markIllustrations()
        }

        geometry.textChars = geometry.completeText(false).replace(Regex("\\s"), "").length
        PageLayout.matchUnderlines(geometry)
    }


    private class GlyphCollector(private val checkCancelled: () -> Unit) : PDFTextStripper() {
        val pages = mutableMapOf<Int, MutableList<Model.Glyph>>()
        private var glyphs = mutableListOf<Model.Glyph>()

        override fun startPage(page: PDPage) {
            checkCancelled()
            super.startPage(page)
            glyphs = mutableListOf()
            pages[currentPageNo] = glyphs
        }

        init {
            sortByPosition = true
            setSuppressDuplicateOverlappingText(false)
        }

        override fun processTextPosition(text: TextPosition) {
            val glyph = Model.Glyph()
            glyph.text = text.unicode
            glyph.x = text.xDirAdj
            glyph.baseline = text.yDirAdj
            glyph.width = text.widthDirAdj
            glyph.height = text.heightDir
            glyph.fontSize = text.fontSizeInPt
            glyph.font = text.font?.name ?: ""
            glyphs.add(glyph)
        }
    }

    private class PageGraphics(
        page: PDPage,
        private val pageNo: Int,
        private val pageHeight: Float,
        private val geometry: Model.Geometry
    ) : PDFGraphicsStreamEngine(page) {

        private val crop = page.cropBox
        var coverage = 0f
            private set
        private val images = mutableListOf<RectF>()
        private val underlines = geometry.underlines
        private val pathLines = mutableListOf<LineCandidate>()
        private val pathRects = mutableListOf<RectCandidate>()
        private var current: PointF? = null
        private var subpathStart: PointF? = null

        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
            val x0 = min(p0.x, p2.x)
            val x1 = maxOf(p0.x, p2.x)
            val y0 = min(p0.y, p2.y)
            val y1 = maxOf(p0.y, p2.y)
            pathRects.add(RectCandidate(x0, x1, y0, y1))
            current = PointF(p0.x, p0.y)
            subpathStart = current
        }

        override fun drawImage(pdImage: PDImage) {
            val matrix = graphicsState.currentTransformationMatrix
            val a = matrix.transformPoint(0f, 0f)
            val b = matrix.transformPoint(1f, 1f)
            val area = abs(matrix.scaleX * matrix.scaleY - matrix.shearX * matrix.shearY)
            val portion = area / (crop.width * crop.height).coerceAtLeast(1f)
            coverage += portion
            // A page-sized background behind a searchable scan is not an inline illustration.
            if (portion > .8f) return
            images += RectF(minOf(a.x, b.x) - crop.lowerLeftX, crop.upperRightY - maxOf(a.y, b.y),
                maxOf(a.x, b.x) - crop.lowerLeftX, crop.upperRightY - minOf(a.y, b.y))
        }

        fun isolatedImages(rows: List<Model.Line>) = images.filter { box ->
            box.width() >= crop.width * .35f && box.width() * box.height() >= crop.width * crop.height * .08f &&
                rows.none { !it.footer && it.x1 > box.left && it.x0 < box.right &&
                    (it.top + it.baseline) / 2 in box.top..box.bottom }
        }

        fun readBlocks(blocks: List<RectF>, rows: List<Model.Line>, scan: ScanPage, page: Model.PageInfo): List<ScanWord> {
            val accepted = linkedSetOf<ScanWord>()
            for (box in blocks) {
                val words = scan.words.filter { box.contains(it.box.x * page.width / scan.width,
                    it.box.y * page.height / scan.height) }
                val lines = words.sortedBy { it.box.y }.map { it.result.text }
                val question = lines.any { PlainLayout.numbered.containsMatchIn(it) } &&
                    (lines.any(answerWithValue::containsMatchIn) || choices.containsMatchIn(lines.joinToString(" ")))
                val key = (lines.any(answerHeading::matches) ||
                    rows.lastOrNull { it.baseline < box.top }?.let { answerHeading.matches(it.text.trim()) } == true) &&
                    lines.any { AnswerTableParser.parse(it) != null || AnswerTableParser.parseRange(it) != null }
                if (question || key) {
                    accepted += words
                    images.remove(box)
                }
            }
            return accepted.toList()
        }

        fun markIllustrations() {
            for (box in images) PageLayout.markImage(geometry, box.left, pageHeight - box.bottom,
                box.right, pageHeight - box.top)
        }

        override fun clip(windingRule: Path.FillType) {
            // W does not paint; leave the path for a possible following paint operator.
        }

        override fun moveTo(x: Float, y: Float) {
            current = PointF(x, y)
            subpathStart = current
        }

        override fun lineTo(x: Float, y: Float) {
            val from = current
            if (from != null) pathLines.add(LineCandidate(from.x, from.y, x, y))
            current = PointF(x, y)
        }

        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            current = PointF(x3, y3)
        }

        override fun getCurrentPoint(): PointF? = current

        override fun closePath() {
            val from = current
            val start = subpathStart
            if (from != null && start != null && hypot(from.x - start.x, from.y - start.y) > 0.2f) {
                pathLines.add(LineCandidate(from.x, from.y, start.x, start.y))
                current = PointF(start.x, start.y)
            }
        }

        override fun endPath() {
            clearPath()
        }

        override fun strokePath() {
            val width = graphicsState.lineWidth
            val committed = HashSet<String>()
            for (line in pathLines) addLine(line, width, "stroke", committed)
            for (rect in pathRects) addRect(rect, width, "stroke-rect", committed)
            clearPath()
        }

        override fun fillPath(windingRule: Path.FillType) {
            val committed = HashSet<String>()
            for (rect in pathRects) addRect(rect, 0.0f, "fill-rect", committed)
            clearPath()
        }

        override fun fillAndStrokePath(windingRule: Path.FillType) {
            val width = graphicsState.lineWidth
            val committed = HashSet<String>()
            for (line in pathLines) addLine(line, width, "stroke", committed)
            for (rect in pathRects) addRect(rect, width, "stroke-rect", committed)
            clearPath()
        }

        override fun shadingFill(shadingName: COSName) {}

        private fun addLine(
            line: LineCandidate,
            width: Float,
            source: String,
            committed: MutableSet<String>
        ) {
            if (width <= 0.0f || width > 2.0f) return
            if (abs(line.y1 - line.y0) > 0.5f) return
            if (abs(line.x1 - line.x0) < 2.0f) return
            val x0 = min(line.x0, line.x1)
            val x1 = maxOf(line.x0, line.x1)
            val y = pageHeight - (line.y0 + line.y1) / 2.0f
            val key = String.format(Locale.ROOT, "L|%.2f|%.2f|%.2f", x0, x1, y)
            if (!committed.add(key)) return
            add(x0, x1, y, width, source)
        }

        private fun addRect(rect: RectCandidate, width: Float, source: String, committed: MutableSet<String>) {
            if (rect.y1 - rect.y0 > 2.0f) return
            if (rect.x1 - rect.x0 < 2.0f) return
            val y = pageHeight - (rect.y0 + rect.y1) / 2.0f
            val key = String.format(Locale.ROOT, "R|%.2f|%.2f|%.2f", rect.x0, rect.x1, y)
            if (!committed.add(key)) return
            add(rect.x0, rect.x1, y, width, source)
        }

        private fun add(x0: Float, x1: Float, y: Float, width: Float, source: String) {
            val underline = Model.Underline()
            underline.page = pageNo
            underline.x0 = x0
            underline.x1 = x1
            underline.y = y
            underline.lineWidth = width
            underline.source = source
            underlines.add(underline)
        }

        private fun clearPath() {
            pathLines.clear()
            pathRects.clear()
            current = null
            subpathStart = null
        }
    }

    private data class LineCandidate(
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float
    )

    private data class RectCandidate(
        val x0: Float,
        val x1: Float,
        val y0: Float,
        val y1: Float
    )
}

package com.offlinequiz.app

import org.junit.Assert.*
import org.junit.Test
import pdfprobe.Model
import pdfprobe.PageLayout
import pdfprobe.QuestionParser

class PageLayoutTest {
    private fun row(x: Int, y: Int, value: String) = value.mapIndexed { i, c ->
        Model.Glyph().also {
            it.x = x + i * 8f
            it.baseline = y.toFloat()
            it.text = c.toString()
            it.width = 8f
            it.height = 10f
            it.fontSize = 10f
        }
    }

    private fun page(vararg lines: List<Model.Glyph>) = Model.Geometry().also { geometry ->
        val info = Model.PageInfo().apply { number = 1; width = 600f; height = 800f }
        PageLayout.addPage(geometry, info, lines.flatMap { it })
    }

    @Test fun twoColumnsUnderAFullWidthHeadingPreserveRightHandEvidence() {
        val data = page(row(278, 40, "一、单选题"),
            row(32, 80, "1.甲？"), row(322, 80, "2.乙？"),
            row(32, 100, "A.左"), row(322, 100, "A.上"),
            row(32, 120, "B.右"), row(322, 120, "B.下"),
            row(32, 140, "答案：A"), row(322, 140, "答案：B"))
        val stroke = Model.Underline().apply { page = 1; x0 = 338f; x1 = 346f; y = 121f }
        data.underlines += stroke
        PageLayout.matchUnderlines(data)
        assertEquals("下", stroke.cleanText)
        assertEquals("B.下", data.lineByGlobal(stroke.lineGlobal).text)
        val questions = QuestionParser.parse(data).questions
        assertEquals(listOf("甲？", "乙？"), questions.map { it.stem })
        assertEquals(listOf("A", "B"), questions.flatMap { it.answers })
        assertTrue(questions.none { it.needsReview })
        PageLayout.markImage(data, 385f, 701f, 425f, 716f)
        val marked = QuestionParser.parse(data).questions
        assertFalse(marked.first().needsReview)
        assertTrue("missing_media" in marked.last().reviewReasons)
    }

    @Test fun horizontallySpacedOptionsAreNotTwoSeparateQuestions() {
        val data = page(row(32, 70, "1.请选择？"), row(32, 90, "A.甲"), row(326, 90, "B.乙"),
            row(32, 110, "C.丙"), row(326, 110, "D.丁"), row(32, 130, "答案：BD"))
        PageLayout.markImage(data, 420f, 780f, 445f, 795f)
        val q = QuestionParser.parse(data).questions.single()
        assertEquals(listOf("甲", "乙", "丙", "丁"), q.options.map { it.text })
        assertEquals(listOf("B", "D"), q.answers)
        assertFalse(q.needsReview)
    }
}

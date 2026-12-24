package com.offlinequiz.app

import com.offlinequiz.app.importing.OfficeReader
import com.offlinequiz.app.importing.QuestionDocument
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfficeImportTest {
    @get:Rule val temp = TemporaryFolder()

    private fun file(vararg parts: Pair<String, String>): File = temp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, body) in parts) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(body.toByteArray())
                zip.closeEntry()
            }
        }
    }

    private fun word(body: String, vararg others: Pair<String, String>): QuestionDocument {
        val input = file("word/document.xml" to """<w:document xmlns:w="urn:word"><w:body>$body</w:body></w:document>""", *others)
        return OfficeReader.read(input, "试卷.docx")
    }

    private fun p(value: String) = "<w:p><w:r><w:t>$value</w:t></w:r></w:p>"

    @Test fun numberedParagraphsAndLineBreaks() {
        val numbering = """<numbering xmlns:w="urn:word">
            <abstractNum w:abstractNumId="2">
              <lvl w:ilvl="0"><start w:val="3"/><numFmt w:val="decimal"/></lvl>
              <lvl w:ilvl="1"><numFmt w:val="upperLetter"/></lvl>
            </abstractNum><num w:numId="4"><abstractNumId w:val="2"/></num></numbering>"""
        fun item(s: String, level: Int) = """<w:p><w:pPr><w:numPr>
            <w:ilvl w:val="$level"/><w:numId w:val="4"/></w:numPr></w:pPr><w:r><w:t>$s</w:t></w:r></w:p>"""
        val body = item("第一题？", 0) + item("甲", 1) + item("乙", 1) + p("答案：A") +
            item("第二题？", 0) + item("左", 1) + item("右", 1) + p("答</w:t><w:t>案：B</w:t><w:br/><w:t>解析：右")
        val questions = word(body, "word/numbering.xml" to numbering).parse("unknown").result.questions
        assertEquals(listOf("3", "4"), questions.map { it.originalNumber })
        assertEquals(listOf("A", "B"), questions.flatMap { it.answers })
        assertTrue(questions.none { it.needsReview })
    }

    @Test fun wordTableAndSeparateAnswerFile() {
        fun tr(vararg values: String) = "<w:tr>" + values.joinToString("") { "<w:tc>${p(it)}</w:tc>" } + "</w:tr>"
        val body = "<w:tbl>" + tr("题号", "题目", "选项A", "选项B") + tr("1", "题目甲", "甲", "乙") +
            tr("2", "题目乙", "是", "否") + "</w:tbl>"
        val loaded = word(body).parse("unknown", QuestionDocument.fromText("题号\t答案\n2\tB\n1\tA", "表.tsv", true))
        assertEquals(listOf("A", "B"), loaded.result.questions.flatMap { it.answers })
        assertTrue(loaded.result.questions.none { it.needsReview })
        assertEquals("1\tA", loaded.sourceText!!.lines()[loaded.result.questions.first().sourceLines.last().line - 1])
    }

    @Test fun styleAndUnsupportedMediaNeverAutoPass() {
        val body = p("1.第一题") + p("A.甲") +
            """<w:p><w:r><w:rPr><w:color w:val="FF0000"/></w:rPr><w:t>B.乙</w:t></w:r></w:p>""" +
            """<w:p><w:r><w:t>2.看图</w:t><w:drawing/></w:r></w:p>""" + p("A.甲 B.乙") + p("答案：B")
        val qs = word(body).parse("unknown").result.questions
        assertEquals(2, qs.size)
        assertTrue(qs.all { it.needsReview })
        assertTrue("marked_style" in qs[0].reviewReasons)
        assertTrue("missing_media" in qs[1].reviewReasons)
    }

    @Test fun aikenParagraphsAndMergedWordCells() {
        val text = word(p("Which?") + p("A. up") + p("B. down") + p("ANSWER: B"))
        assertEquals("B", text.parse("unknown").result.questions.single().answers.single())
        fun cell(s: String) = "<w:tc>${p(s)}</w:tc>"
        val header = listOf("题号", "题干", "A", "B", "C", "答案").joinToString("") { cell(it) }
        val row = cell("1") + cell("题目") + "<w:tc><w:tcPr><w:gridSpan w:val=\"2\"/></w:tcPr>${p("左")}</w:tc>" + cell("右") + cell("A")
        val q = word("<w:tbl><w:tr>$header</w:tr><w:tr>$row</w:tr></w:tbl>").parse("unknown").result.questions.single()
        assertEquals(listOf("A", "C"), q.options.map { it.key })
        assertTrue(q.needsReview && "sheet_layout" in q.reviewReasons)
    }

    @Test fun workbookResolvesRelationshipsSharedStringsGapsAndFormulas() {
        fun sheet(question: String, answer: String) = """<worksheet><sheetData>
            <row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1" t="inlineStr"><is><t>A</t></is></c>
            <c r="D1" t="inlineStr"><is><t>B</t></is></c><c r="F1" t="s"><v>1</v></c></row>
            <row r="9"><c r="A9" t="inlineStr"><is><t>$question</t></is></c><c r="C9" t="s"><v>2</v></c>
            <c r="D9" t="s"><v>3</v></c><c r="F9">$answer</c></row>
            </sheetData></worksheet>"""
        val book = file(
            "xl/workbook.xml" to """<workbook xmlns:r="urn:relationships"><sheets>
                <sheet name="第一章" r:id="m"/><sheet name="第二章" r:id="n"/><sheet name="私人" state="hidden" r:id="z"/>
                </sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships>
                <Relationship Id="n" Target="worksheets/sheet1.xml"/>
                <Relationship Id="m" Target="/xl/worksheets/sheet4.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst><si><r><t>题</t></r><r><t>干</t></r></si><si><t>答案</t></si>
                <si><t>甲</t></si><si><t>乙</t></si></sst>""",
            "xl/worksheets/sheet1.xml" to sheet("第二题", "<f>1+1</f><v>2</v>"),
            "xl/worksheets/sheet4.xml" to sheet("第一题", "<v>1</v>")
        )
        val result = OfficeReader.read(book, "工作簿.xlsx").parse("unknown").result
        assertEquals(listOf("第一题", "第二题"), result.questions.map { it.stem })
        assertEquals(listOf("第一章", "第二章"), result.questions.map { it.sectionTitle })
        assertEquals(listOf("A", "B"), result.questions.flatMap { it.answers })
        assertFalse(result.questions.first().needsReview)
        assertTrue("sheet_formula" in result.questions.last().reviewReasons)
        assertTrue(result.anomalies.any { it.detail.contains("隐藏") })
    }

    @Test fun unknownPackageAndDoctypeRejected() {
        assertThrows(IllegalArgumentException::class.java) { OfficeReader.read(file("other" to "any"), "题库.docx") }
        val bad = file("word/document.xml" to "<!DOCTYPE doc><doc/>")
        assertThrows(IllegalArgumentException::class.java) { OfficeReader.read(bad, "文档.docx") }
    }

    @Test fun answerSheetBeforeQuestionsIsBoundByChapterAndNumber() {
        fun sheet(vararg rows: String) = "<worksheet><sheetData>" + rows.joinToString("") { row ->
            "<row>" + row.split(',').joinToString("") { "<c t=\"inlineStr\"><is><t>$it</t></is></c>" } + "</row>"
        } + "</sheetData></worksheet>"
        fun book(answers: String) = file(
            "xl/workbook.xml" to """<workbook xmlns:r="urn:r"><sheets><sheet name="答案表" r:id="a"/>
                <sheet name="第一章" r:id="b"/><sheet name="第二章" r:id="c"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="a" Target="worksheets/key.xml"/>
                <Relationship Id="b" Target="worksheets/q1.xml"/><Relationship Id="c" Target="worksheets/q2.xml"/></Relationships>""",
            "xl/worksheets/key.xml" to answers,
            "xl/worksheets/q1.xml" to sheet("题号,题目,A,B", "1,第一题,甲,乙"),
            "xl/worksheets/q2.xml" to sheet("题号,题目,A,B", "1,第二题,左,右")
        )
        val keyed = sheet("题号,章节,答案", "1,第二章,A", "1,第一章,B")
        val parsed = OfficeReader.read(book(keyed), "整卷.xlsx").parse("unknown")
        assertEquals(listOf("B", "A"), parsed.result.questions.flatMap { it.answers })
        assertTrue(parsed.result.questions.none { it.needsReview })
        assertEquals("1\t第一章\tB", parsed.sourceText!!.lines()[parsed.result.questions.first().sourceLines.last().line - 1])
        val duplicate = OfficeReader.read(book(sheet("题号,答案", "1,B")), "重复题号.xlsx").parse("unknown")
        assertEquals(2, duplicate.result.questions.size)
        assertTrue(duplicate.result.questions.all { it.answers.isEmpty() && it.needsReview })
    }
}

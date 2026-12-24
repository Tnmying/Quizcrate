package com.offlinequiz.app

import com.offlinequiz.app.importing.*
import java.nio.FloatBuffer
import org.junit.Assert.*
import org.junit.Test

class ScanLayoutTest {
    private fun page(vararg words: ScanWord) = ScanPage(1000, 1500, 0, words.toList())
    private fun word(text: String, y: Int, x: Int = 230, w: Int = 310, confidence: Float = 1f) =
        ScanWord(ScanRegion(x.toFloat(), y.toFloat(), w.toFloat(), 40f), ScanResult(text, confidence, confidence))

    @Test fun decodeBlanksBetweenRepeatedCharactersAndKeepWeakestLetter() {
        val scores = FloatBuffer.wrap(floatArrayOf(
            .01f, .95f, .04f,  .02f, .98f, .00f,  1f, 0f, 0f, .1f, .8f, .1f, .26f, .28f, .46f
        ))
        val text = decodeCtc(scores, listOf("", "1", "B"))
        assertEquals("11B", text.text)
        assertEquals(.46f, text.weakest, .001f)
        assertTrue(text.uncertain)
    }

    @Test fun separateInkFromPrintedEmptySlotsOnLightAndDarkPaper() {
        for (inverted in listOf(false, true)) {
            val paper = if (inverted) 0 else 0xFFFFFF
            val image = IntArray(200 * 58) { paper }
            fun ink(x: Int, y: Int) { image[y * 200 + x] = paper xor 0xFFFFFF }
            for (i in 48..119) ink(i, 40)
            for (i in 145..179) ink(i, 41)
            for (i in 150..174) ink(i, 22)
            val marks = PrintedRules.find(image, 200)
            assertEquals(2, marks.size)
            assertTrue(marks[0].empty)
            assertFalse(marks[1].empty)
            val value = ScanResult("共天", 1f, 1f)
            assertEquals("共____天", PrintedRules.recover(value, listOf(21f, 157f), marks).text)
        }
    }

    @Test fun preserveOrdinarySymbolsAndOnlyNormalizeStructuralSpaces() {
        assertEquals("4.[填空题]一天有____小时", ScanLayout.clean("4 .[填空题]一天有_小时"))
        assertEquals("A.x_y", ScanLayout.clean("A .x_y"))
        assertEquals("答案：A", ScanLayout.clean("答案 : A"))
        assertEquals("H2O 0/O 1/I 2.75", ScanLayout.clean("H2O 0/O 1/I 2.75"))
    }

    @Test fun aSecondCropMayFixPunctuationButNotSilentlyChangeAnAnswer() {
        fun retry(a: String, b: String) = ScanResult(a, .68f, .33f).withRetry(ScanResult(b, .99f, .98f))
        assertFalse(retry("答案 : A", "答案：A").uncertain)
        assertFalse(retry("2 .题目", "2.题目").uncertain)
        assertTrue(retry("答案：A", "答案：B").uncertain)
        assertTrue(retry("1.A 2.B", "1.B 2.B").uncertain)
        assertTrue(retry("答案：1.2", "答案：12").uncertain)
        assertTrue(retry("答案：-3", "答案：3").uncertain)
        assertTrue(retry("（√）", "（×）").uncertain)
        assertEquals("答案：AC", retry("答案：AC", "A").text)
    }

    @Test fun underlineCandidatesRequireReviewAndDoNotLeakIntoLaterChoices() {
        val doc = QuestionDocument("scan.pdf", null)
        fun ruled(s: String, y: Int, answer: String): ScanWord {
            val i = s.indexOf(answer)
            return word(s, y).copy(result = ScanResult(s, 1f, 1f, listOf(i until i + answer.length)))
        }
        doc.addScan(1, page(
            word("一、填空题", 110), ruled("1.植物需要阳光才能生长。", 175, "阳光"),
            word("二、单选题", 230), ruled("2.下列哪个数是偶数？", 290, "偶数"),
            word("A. 3 B. 4", 350), word("答案：B", 410)
        ))
        val qs = doc.parse("unknown").result.questions
        assertEquals(1, doc.geometry.underlines.size)
        assertEquals(listOf("阳光", "B"), qs.flatMap { it.answers })
        assertTrue(qs.first().needsReview && "ocr_underline" in qs.first().reviewReasons)
        assertTrue("____" in qs.first().stem)
        assertFalse(qs.last().needsReview)
    }

    @Test fun referToSourceInsteadOfGradingMissingFiguresAndUnclearStrokes() {
        val doc = QuestionDocument("scan.pdf", null)
        doc.addScan(1, page(
            word("1. 如图所示，阴影在哪一边？", 110), word("A. 左 B. 右", 170), word("答案：A", 225),
            word("2. 哪个数小？", 290), word("A. — B. 二", 350), word("答案：A", 410)
        ))
        val qs = doc.parse("unknown").result.questions
        assertTrue(qs.all { it.needsReview })
        assertTrue("missing_media" in qs[0].reviewReasons)
        assertTrue("ocr_uncertain" in qs[1].reviewReasons)
    }

    @Test fun detectorFindsOnlySolidStripsAndMapsAllRightAngles() {
        val map = FloatArray(200 * 100)
        for (x in 30..129) for (y in 20..39) map[y*200+x] = .98f
        map[12] = 1f
        val box = ScanRegions.find(map, 200, 100, 400, 200).single()
        assertEquals(160f, box.x, .001f)
        assertEquals(60f, box.y, .001f)
        assertEquals(140f, box.turned(90, 400, 200).x, .001f)
        assertEquals(240f, box.turned(180, 400, 200).x, .001f)
        assertEquals(60f, box.turned(270, 400, 200).x, .001f)
    }

    @Test fun onlyTheJointCropCanResolveRepeatedDigitsAtARegionBoundary() {
        val pieces = listOf(word("A.35 B.39", 180, 130, 200), word("9 C.19", 180, 280, 140))
        for (result in listOf("A.35 B.39 C.19", "A.35 B.399 C.19")) {
            val words = ScanRegions.reconcile(pieces) { ScanResult(result, .99f, .95f) }
            assertEquals(result, words.single().result.text)
        }
        val failed = ScanRegions.reconcile(pieces) { ScanResult("A.3 B.39 C.19", .99f, .95f) }
        assertTrue(failed.any { it.result.uncertain })
        val apart = listOf(pieces.first(), word("9 C.19", 240, 280, 140))
        assertEquals(apart, ScanRegions.reconcile(apart) { error("must not combine rows") })
        val shadow = listOf(word("B. 100", 240, 150, 200), word("1", 240, 255, 20, .36f))
        for (actual in listOf("B. 100", "B. 1001")) {
            val merged = ScanRegions.reconcile(shadow) { ScanResult(actual, .99f, .96f) }
            assertEquals(actual, merged.single().result.text)
        }
    }

    @Test fun alignSplitOptionsWithoutMixingColumnsOrPageFooters() {
        val doc = QuestionDocument("scan.pdf", null)
        doc.addScan(1, page(
            word("1. 甲？", 100), word("2. 乙？", 103, 740),
            word("B. 蓝", 161, 308, 110), word("A. 红", 160, 126, 110),
            word("A. 一 B. 二", 161, 740),
            word("答案：B", 220), word("答案：A", 224, 740, confidence = .62f),
            word("第 1 页 共 2 页", 1460, 500)
        ))
        doc.addScan(2, page(word("3. 丙？", 100), word("A. 上 B. 下", 160), word("答案：A", 200)))
        val qs = doc.parse("unknown").result.questions
        assertEquals(listOf("1", "2", "3"), qs.map { it.originalNumber })
        assertEquals(listOf("B", "A", "A"), qs.flatMap { it.answers })
        assertEquals(listOf(false, true, false), qs.map { it.needsReview })
        assertEquals(listOf(1, 1, 2), qs.flatMap { it.sourcePages })
        assertTrue(doc.geometry.lines.withIndex().all { it.index == it.value.globalIndex })
    }

    @Test fun provisionalKeysCannotSilentlyEnableGrading() {
        val main = QuestionDocument.fromText("1. 甲？\nA. 左 B. 右\n2. 乙？\nA. 一 B. 二", "q.txt")
        for (photo in listOf(
            page(word("1.A 2.B", 100, confidence = .6f)),
            page(word("题号 1 2", 100, confidence = .44f), word("答案 A B", 180))
        )) {
            val answers = QuestionDocument("key.png", null).apply { addScan(1, photo) }
            val imported = main.parse("unknown", answers)
            assertEquals(listOf("A", "B"), imported.result.questions.flatMap { it.answers })
            assertEquals(0, imported.matchedAnswers)
            assertTrue(imported.result.questions.all { it.needsReview && "ocr_uncertain" in it.reviewReasons })
        }
        val normal = main.parse("unknown", QuestionDocument.fromText("1.A 2.B", "key.txt", true))
        assertEquals(2, normal.matchedAnswers)
    }

    @Test fun aTitleAtTheTopOfTheNextPhotoCannotBecomePartOfAnAnswer() {
        val doc = QuestionDocument("sheets.pdf", null)
        for (i in 1..2) doc.addScan(i, page(
            word("生活常识练习", 160), word("一、单选题", 280), word("$i. 下列哪项正确？", 340),
            word("A. 甲 B. 乙", 400), word("答案：B", 460)
        ))
        val paper = doc.parse("unknown")
        assertEquals(listOf("B", "B"), paper.result.questions.flatMap { it.answers })
        assertEquals(listOf(1, 2), paper.result.questions.flatMap { it.sourcePages })
        assertTrue(paper.result.questions.none { it.needsReview })
        assertTrue(paper.result.anomalies.none { it.type == "unparsed_text" })
    }

    @Test fun denseLongScreenshotRetainsLineBreaksAndOptionGaps() {
        val doc = QuestionDocument("long.png", null)
        fun row(s: String, x: Int, y: Int, w: Int) =
            ScanWord(ScanRegion(x.toFloat(), y.toFloat(), w.toFloat(), 12f), ScanResult(s, 1f, 1f))
        doc.addScan(1, ScanPage(420, 12000, 0, listOf(
            row("1. 甲？", 80, 6100, 70), row("A. 甲", 65, 6118, 40), row("B. 乙", 125, 6118, 40),
            row("答案：B", 80, 6136, 70)
        )))
        assertEquals(listOf("1. 甲？", "A. 甲 B. 乙", "答案：B"), doc.geometry.lines.map { it.text })
        assertEquals(listOf("B"), doc.parse("unknown").result.questions.single().answers)
    }

    @Test fun anIsolatedDigitOnAnOtherwiseEmptyPageDoesNotAlterAnAnswer() {
        val source = QuestionDocument("scan", null)
        source.addScan(1, page(word("1. 甲？", 120), word("A. 左 B. 右", 180), word("答案：B", 240)))
        source.addScan(2, page(word("1", 120)))
        source.addScan(3, page(word("2. 乙？", 120), word("A. 前 B. 后", 180), word("答案：A", 240)))
        val parsed = source.parse("unknown")
        assertEquals(listOf("B", "A"), parsed.result.questions.flatMap { it.answers })
        assertEquals(listOf(1, 3), parsed.result.questions.flatMap { it.sourcePages })
        assertTrue(parsed.result.anomalies.any { it.page == 2 && it.type == "document" })
    }

    @Test fun anUnrecognizedPageDoesNotRenumberTheNextPage() {
        val source = QuestionDocument("photo", null)
        source.addScan(1, page())
        assertThrows(IllegalArgumentException::class.java) { source.requireText() }
        source.addScan(2, page(word("1. 题目？", 120), word("A. 甲 B. 乙", 160), word("答案：A", 200)))
        val result = source.parse("unknown")
        assertEquals(2, result.ocrPages)
        assertEquals(listOf(2), result.result.questions.single().sourcePages)
        assertTrue(result.result.anomalies.any { it.page == 1 })
    }
}

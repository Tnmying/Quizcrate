package com.offlinequiz.app

import com.offlinequiz.app.data.QuestionMapper
import com.offlinequiz.app.data.QuizJson
import com.offlinequiz.app.backup.ANDROID_BACKUP_LIMITS
import com.offlinequiz.app.backup.BackupException
import com.offlinequiz.app.backup.BackupJson
import com.offlinequiz.app.importing.*
import com.offlinequiz.app.model.*
import java.nio.FloatBuffer
import org.junit.Assert.*
import org.junit.Test
import pdfprobe.Model

class ProofreadingTest {
    private fun strong(text: String) = ScanResult(text, .99f, .99f)
    private fun retry(first: String, next: String) = ScanResult(first, .68f, .68f).withRetry(strong(next))
    private fun page(vararg rows: ScanResult) = ScanPage(1000, 1500, 0, rows.mapIndexed { i, row ->
        ScanWord(ScanRegion(360f, 125f + i * 80, 600f, 40f), row)
    })
    private fun paper(vararg rows: ScanResult) = QuestionDocument("demo.pdf", null).apply {
        addScan(1, page(*rows))
        requireText()
    }

    private fun checkReview(vararg rows: ScanResult) {
        val parsed = paper(*rows).parse("unknown").result
        val stored = QuestionMapper.fromParseResult(parsed, "bank") { "1" }.single()
        assertEquals(EligibilityStatus.NEEDS_REVIEW, PracticeEligibility.classify(stored))
        assertTrue("ocr_uncertain" in parsed.questions.single().reviewReasons)
    }

    @Test fun differentNumbersAfterStandaloneAnswerMarkerCannotBeGraded() {
        checkReview(strong("1. [填空题]一米有____厘米。"), strong("答案："), retry("100", "1000"))
    }

    @Test fun losingADecimalInAChoiceNeedsConfirmation() {
        checkReview(strong("1. 一半写成小数是？"), retry("A. 0.5", "A. 05"), strong("B. 0.6"), strong("答案：A"))
        checkReview(strong("1. 一半写成小数是？"), retry("A. 0.5 B. 0.6", "A. 05 B. 0.6"), strong("答案：A"))
    }

    @Test fun aMissingNegativeInTheStemBlocksPractice() {
        checkReview(retry("1. 下列哪项不正确？", "1. 下列哪项正确？"), strong("A. 甲 B. 乙"), strong("答案：A"))
    }

    @Test fun supplementalWarningsKeepTheirOriginalPage() {
        val main = paper(strong("1. 水果？"), strong("A. 苹果 B. 土豆"))
        val keys = paper(strong("参考答案"), strong("1.A"))
        keys.addScan(2, page())
        val imported = main.parse("unknown", keys)
        val issue = imported.result.anomalies.single { it.type == "document" }
        assertEquals(2, issue.page)
        assertTrue(issue.supplement)
        val location = imported.sources.issue(issue)
        assertTrue(location.supplement)
        assertEquals(2, location.page)
        assertTrue(imported.sourceText!!.lines()[location.archiveLine!! - 1].contains("第 2 页"))
    }

    @Test fun aPageOfKeysAfterAnEmptyPageKeepsTheActualPageAndSeparatePaperLocation() {
        val main = paper(strong("1. 水果？"), strong("A. 苹果 B. 土豆"))
        val keys = paper(strong("参考答案"))
        keys.addScan(2, page())
        keys.addScan(3, page(retry("1.B", "1.A"), strong("7.D")))
        val imported = main.parse("unknown", keys)
        val q = ImportCorrections.original(imported, 0)
        assertTrue(q.originalNeedsReview)
        val lines = q.sourceLines.mapNotNull(imported.sources::lookup)
        assertEquals(1, lines.first().page)
        assertFalse(lines.first().supplement)
        val row = lines.single { it.supplement }
        assertEquals(3, row.page)
        assertEquals(1, row.line)
        assertEquals("1.A", imported.sourceText!!.lines()[row.archiveLine!! - 1])
        assertEquals("1.B", row.alternative)
        assertTrue(row.suspect)
        val editor = ProofDraft(0, q.copy(answers = listOf("A")))
        val question = editor.question
        ImportCorrections.alternative(question, row)!!.invoke(editor.editor)
        assertEquals(listOf("B"), editor.question.answers)
        assertNull(ImportCorrections.alternative(question, row.copy(text = "2.A", alternative = "2.B")))
        assertNull(ImportCorrections.alternative(question, row.copy(text = "2.B 1.A", alternative = "2.B 1.B")))
        assertNotNull(row.area)
        val unused = imported.result.anomalies.first { it.type == "unparsed_answer_table" }
        assertTrue(unused.supplement)
        assertEquals(3, unused.page)
        assertEquals(2, imported.sources.issue(unused).line)
    }

    @Test fun preciseGradeOnlyAfterAValidatedManualCorrection() {
        val parsed = paper(strong("1. [填空题]一米有____厘米。"), strong("答案："), retry("100", "1000")).parse("unknown")
        val base = ImportCorrections.original(parsed, 0)
        val suggestion = ProofDraft(0, base)
        val row = parsed.sources.parts(base.sourceLines).first().first
        ImportCorrections.alternative(base, row)!!.invoke(suggestion.editor)
        assertEquals(listOf("100"), suggestion.question.answers)
        assertFalse(suggestion.question.confirmed)
        assertEquals(EligibilityStatus.NEEDS_REVIEW, PracticeEligibility.classify(suggestion.question))
        val draft = ProofDraft(0, base)
        draft.editor.updateBlankAnswer(0, "")
        assertNull(draft.confirmed())
        draft.editor.updateBlankAnswer(0, "100")
        val stored = ImportCorrections.commit(base, draft.confirmed()!!, 42L)
        assertTrue(stored.confirmed)
        assertEquals(42L, stored.editedAt)
        assertEquals(42L, stored.confirmedAt)
        assertEquals(listOf("1000"), stored.originalAnswers)
        assertEquals(listOf("1000"), parsed.result.questions.single().answers)
        assertEquals(EligibilityStatus.ELIGIBLE, PracticeEligibility.classify(stored))
        for (n in listOf("100", "1000")) {
            assertEquals(n == "100", PracticeJudge.judge(stored.toPracticeSnapshot(), PracticeUserAnswer(blankAnswers = listOf(n))))
        }
    }

    @Test fun oneTapEditRequiresAnExactFieldAndNeverInfersTheAnswerFromTheOptionText() {
        val parsed = paper(retry("1. 下列哪项不正确？", "1. 下列哪项正确？"),
            retry("A. 0.5 B. 0.6", "A. 05 B. 0.6"), strong("答案：A")).parse("unknown")
        val q = ImportCorrections.original(parsed, 0)
        val rows = parsed.sources.parts(q.sourceLines)
        val draft = ProofDraft(0, q)
        val stem = rows.first().first
        ImportCorrections.alternative(q, stem)!!.invoke(draft.editor)
        assertEquals("下列哪项不正确？", draft.question.stem)
        val option = rows[1].first
        ImportCorrections.alternative(q, option)!!.invoke(draft.editor)
        assertEquals(listOf("0.5", "0.6"), draft.question.options.map { it.text })
        assertEquals(listOf("A"), draft.question.answers)
        assertNull(ImportCorrections.alternative(q, option.copy(supplement = true)))
        assertNull(ImportCorrections.alternative(q, option.copy(alternative = "A. 0.5 B. 0.7")))
        assertNull(ImportCorrections.alternative(q, option.copy(text = "A. 05 B. 05", alternative = "A. 0.5 B. 05")))
    }

    @Test fun aReplacementKeyCannotOverwriteManualWorkOrConfirmAConflict() {
        val doc = QuestionDocument.fromText("1. 水果？\nA. 苹果 B. 土豆\n2. 天空？\nA. 蓝 B. 绿", "paper.txt")
        val first = doc.parse("unknown")
        val original = ImportCorrections.original(first, 0)
        val draft = ProofDraft(0, original)
        draft.editor.updateStem("哪一种是水果？")
        draft.editor.toggleChoiceAnswer("A")
        val edit = draft.confirmed()!!
        val agrees = doc.parse("unknown", QuestionDocument.fromText("1.A 2.A", "same.txt", true))
        assertTrue(ImportCorrections.rebase(mapOf(0 to edit), first, agrees).getValue(0).confirmed)
        val next = doc.parse("unknown", QuestionDocument.fromText("1.B 2.A", "keys.txt", true))
        val rebased = ImportCorrections.rebase(mapOf(0 to edit), first, next).getValue(0)
        assertFalse(rebased.confirmed)
        assertEquals(listOf("A"), rebased.answers)
        assertEquals("哪一种是水果？", rebased.stem)
        assertTrue(ImportCorrections.CHANGED_SOURCE in rebased.originalReviewReasons)
        val saved = ImportCorrections.commit(ImportCorrections.original(next, 0), rebased, 23L)
        assertEquals(EligibilityStatus.NEEDS_REVIEW, PracticeEligibility.classify(saved))
        assertEquals(listOf("B"), saved.originalAnswers)
        assertEquals(listOf("A"), saved.answers)
        assertNull(saved.confirmedAt)
        assertEquals(EligibilityStatus.ELIGIBLE, PracticeEligibility.classify(ImportCorrections.original(next, 1)))
    }

    @Test fun archiveRestoresOnlyValidatedMarksAndKeepsLegacyLineJson() {
        val doc = paper(retry("1. 哪项不正确？", "1. 哪项正确？"), strong("A. 甲 B. 乙"), strong("答案：A"))
        val parsed = doc.parse("unknown")
        val old = ImportCorrections.original(parsed, 0)
        val located = parsed.sources.locate(old)
        val focus = located.sourceLines.single { it.area != null }.area!!
        assertEquals(.06f, focus.left, .002f)
        assertEquals(.07f, focus.top, .002f)
        assertEquals(located.sourceLines, QuizJson.decodeSourceLines(QuizJson.encodeSourceLines(located.sourceLines)))
        val json = BackupJson.encodeQuestion(located)
        assertEquals(QuizJson.encodeSourceLines(old.sourceLines), json.getString("sourceLinesJson"))
        assertEquals(located, BackupJson.decodeQuestion(json, located.libraryId, ANDROID_BACKUP_LIMITS))
        json.remove("sourceMarks")
        assertEquals(old, BackupJson.decodeQuestion(json, old.libraryId, ANDROID_BACKUP_LIMITS))
        for (bad in listOf("0,0,NaN,1,0", "0,-1,1,1,90", "0,0,0,1,0", "0,0,1,1,1", "0,0,1,2,0")) {
            json.put("sourceMarks", org.json.JSONObject().put("0", bad))
            assertThrows(BackupException::class.java) { BackupJson.decodeQuestion(json, old.libraryId, ANDROID_BACKUP_LIMITS) }
        }
    }

    @Test fun aWeakDecimalOrSignDoesNotDisappearIntoAnOtherwiseStrongMean() {
        fun decoded(s: String, weak: Char): ScanResult {
            val labels = listOf("") + s.map { it.toString() }.distinct()
            val scores = FloatArray(labels.size * s.length)
            for ((index, c) in s.withIndex()) {
                scores[index * labels.size + labels.indexOf(c.toString())] = if (weak == c) .61f else .99f
            }
            return decodeCtc(FloatBuffer.wrap(scores), labels)
        }
        for ((s, weak) in listOf("0.52" to '.', "x≤20" to '≤', "3.25mg" to 'm', "此说法不正确" to '不')) {
            val output = decoded(s, weak)
            assertTrue(output.confidence > .86f)
            assertTrue(s, output.uncertain)
        }
        assertFalse(decoded("1.题干示例", '.').uncertain)
    }

    @Test fun disagreementIsNotClearedByAnotherCropOrByAWeakImprovement() {
        val value = ScanResult("100", .82f, .65f).withRetry(ScanResult("1000", .84f, .8f))
        assertTrue(value.disputed)
        assertEquals("100", value.text)
        assertEquals("1000", value.alternative)
        assertTrue(value.withRetry(strong("100")).uncertain)
        assertFalse(ScanResult("100", .96f, .6f).withRetry(strong("100")).uncertain)
    }

    @Test fun widenOnlySensitiveOrUncertainStripsAndDemandPrintedEvidenceForATrailingBlank() {
        for (s in listOf("100", "A. 0.5", "答案：-3", "答案：100", "1. 哪个说法不正确？", "1. [填空题]圆周率近似为"))
            assertTrue(s, strong(s).shouldRetry)
        assertFalse(strong("1. 请选择一种水果。").shouldRetry)
        val value = strong("1.[填空题]圆周率近似为")
        val wider = PrintedRules.recover(value, value.text.indices.map { 8f * it }, listOf(PrintedRule(150, 200, 40, true)))
        assertTrue(wider.printedEndBlank)
        assertEquals("1.[填空题]圆周率近似为____", value.withRetry(wider).text)
        assertFalse(value.withRetry(wider).uncertain)
        assertTrue(value.withRetry(strong(wider.text)).uncertain)
        assertTrue(value.withRetry(wider.copy(text = wider.text.replace("近似", "不近似"))).uncertain)
        assertTrue(strong("1.[填空题]数值为0.5").withRetry(wider.copy(text = "1.[填空题]数值为05____")).uncertain)
    }

    @Test fun missingBlanksCanBeFilledAndAChangedTypeCannotApproveAnInvalidTruthValue() {
        val parsed = TextImportParser.parse("1.[填空题]一米有____厘米。\n2.[判断题]现在是春天。")
        val first = ProofDraft(0, ImportCorrections.original(parsed, 0))
        assertNull(first.confirmed())
        first.editor.updateBlankAnswer(0, "100")
        first.editor.updateStem("一米有____厘米，____毫米。")
        assertNull(first.confirmed())
        first.editor.updateStem("一米有____厘米。")
        first.editor.removeBlank(1)
        assertEquals(listOf("100"), first.confirmed()!!.answers)
        first.editor.updateType(QuestionTypes.TRUE_FALSE)
        assertNull(first.confirmed())
        first.editor.setTrueFalse("√")
        assertNotNull(first.confirmed())
        first.editor.updateType(QuestionTypes.SHORT_ANSWER)
        first.editor.updateReferenceAnswer("一百厘米")
        assertEquals(listOf("一百厘米"), first.confirmed()!!.answers)
    }

    @Test fun weakDigitsOrUnitsAndDifferencesInSymbolsAreNotSafeSubstitutions() {
        assertTrue(ScanResult("100", .96f, .60f).uncertain)
        for ((first, next) in listOf("-3" to "3", "0.3" to "03", "12 mg" to "12 g", "2m²" to "2m2",
            "x≤0" to "x<0", "不是" to "是", "1/2" to "12", "10%" to "10", "A. Na" to "A. NA",
            "1 00" to "100", "now here" to "nowhere", "A. -1.23" to "A. 1.23", "0。2" to "02")) {
            assertTrue("$first -> $next", retry(first, next).uncertain)
        }
        for ((first, next) in listOf("答案 : A" to "答案：A", "2 .题目" to "2.题目", "Ａ． ０．５" to "A. 0.5",
            "哪种说法正确" to "哪种说法正确？", "此题填____。" to "此题填____",
            "A. 35 B. 0.11" to "A.35B. 0.11")) {
            assertFalse("$first -> $next", retry(first, next).uncertain)
        }
    }

    @Test fun tightSecondReadingCannotOverrideAnActualConflict() {
        val margins = mutableListOf<Float>()
        val value = strong("A. 0.5").verified { margin -> margins += margin; strong("A. 05") }
        assertTrue(value.disputed)
        assertEquals(listOf(1.07f), margins)
        val weak = ScanResult("A. H2O", .98f, .68f)
        val recovered = weak.verified { margin -> if (margin > 1.1f) weak else strong("A. H2O") }
        assertFalse(recovered.uncertain)
        val conflict = weak.verified { margin -> if (margin > 1.1f) weak else strong("A. H20") }
        assertTrue(conflict.disputed)
        assertEquals("A. H20", conflict.alternative)
    }

    @Test fun evenAConfidentFirstPassCanLoseADecimalSignOrNegation() {
        for ((first, second) in listOf("A. 05" to "A. 0.5", "B．12" to "B．-12",
            "1. 哪一项正确？" to "1. 哪一项不正确？", "2. Which is correct?" to "2. Which is not correct?")) {
            val result = strong(first).verified { strong(second) }
            assertTrue(first, result.uncertain)
            assertEquals(second, result.alternative)
        }
    }

    @Test fun adjacentOptionsWithSeparateDisagreementsEachGetTheirOwnCrop() {
        val doc = QuestionDocument("options.pdf", null)
        val scan = page(strong("1. 哪个数最小？"), strong("占位"), strong("答案：A"))
        val parts = listOf(
            ScanWord(ScanRegion(150f, 205f, 180f, 40f), retry("A. 0.5", "A. 05")),
            ScanWord(ScanRegion(370f, 205f, 180f, 40f), retry("B. -2", "B. 2"))
        )
        doc.addScan(1, scan.copy(words = listOf(scan.words.first()) + parts + scan.words.last()))
        doc.requireText()
        val imported = doc.parse("unknown")
        val q = ImportCorrections.original(imported, 0)
        assertTrue(q.originalNeedsReview)
        val all = imported.sources.parts(q.sourceLines)
        val targets = all.filter { it.first.suspect }
        assertEquals(targets, all.take(2))
        assertEquals(listOf("A. 0.5", "B. -2"), targets.mapNotNull { it.first.alternative })
        assertEquals(1, targets.map { it.first.line }.distinct().size)
        assertTrue(targets.first().area!!.right < targets.last().area!!.left)
        val saved = imported.sources.locate(q).sourceLines.mapNotNull { it.area }.single()
        assertEquals(targets.first().area!!.union(targets.last().area!!), saved)
    }

    @Test fun aJoinedStripMustNotSuggestReplacingTheWholeRowWithAFragment() {
        val left = ScanWord(ScanRegion(130f, 180f, 200f, 40f), strong("A.35 B.39"))
        val right = ScanWord(ScanRegion(280f, 180f, 140f, 40f), retry("9 C.10", "9 C.19"))
        val merged = ScanRegions.reconcile(listOf(left, right)) { strong("A.35 B.39 C.19") }.single()
        assertTrue(merged.result.disputed)
        assertNull(merged.result.alternative)
    }

    @Test fun adjacentLabelsLimitExpansionAndARepeatedDigitDisputeIsKept() {
        val a = ScanRegion(442f, 602f, 386f, 57f, -1.3f)
        val c = ScanRegion(680f, 597f, 124f, 49f, -1f)
        val crowded = ScanRegions.crowded(a, listOf(a, c))
        assertTrue(crowded)
        assertFalse(ScanRegions.crowded(a, listOf(a, c.copy(y = 651f))))
        val clean = strong("A. 35 B. 100").verified(crowded) { margin ->
            strong(if (margin >= 1.035f) "A. 35 B. 100 C" else "A. 35 B. 100")
        }
        assertFalse(clean.uncertain)
        val words = listOf(ScanWord(a, clean), ScanWord(ScanRegion(626f, 600f, 54f, 40f), ScanResult("0", .65f, .65f)))
        val joined = ScanRegions.reconcile(words) { clean.withRetry(strong("A. 35 B. 1000")) }.single()
        assertTrue(joined.result.uncertain)
        assertEquals("A. 35 B. 100", joined.result.text)
        assertEquals("A. 35 B. 1000", joined.result.alternative)
    }

    @Test fun anOverlongPastedCorrectionCannotBypassTheImportLimit() {
        val parsed = paper(strong("1. 请选择一项"), strong("A. 甲 B. 乙"), strong("答案：A")).parse("unknown")
        val draft = ProofDraft(0, ImportCorrections.original(parsed, 0))
        draft.editor.updateOptionText(0, "甲".repeat(90_000))
        assertNull(draft.confirmed())
        assertTrue(draft.message.orEmpty().contains("过长"))
        draft.editor.updateOptionText(0, "甲选项")
        assertNotNull(draft.confirmed())
    }

    @Test fun anAnswerGridCannotMixTheNumbersOnOnePageWithKeysFromAnother() {
        val base = QuestionDocument.fromText("1. 甲？\nA. 红 B. 蓝\n2. 乙？\nA. 一 B. 二", "题目.txt")
        val key = paper(strong("参考答案"), strong("题号 1 2"))
        key.addScan(2, page())
        key.addScan(3, page(strong("答案 B A")))
        val parsed = base.parse("unknown", key)
        assertEquals(0, parsed.matchedAnswers)
        assertTrue(parsed.result.questions.all { it.needsReview })
    }

    @Test fun crossLineMarksKeepBothHalvesAndDistantPageRegionsStaySeparate() {
        val map = (1..3).associate { n ->
            val y = listOf(.10f, .14f, .83f)[n - 1]
            SourceLineRef(1, n) to ProofLine(false, 1, n, null, "行$n",
                PageArea(.20f, y, .65f, y + .02f), suspect = n <= 2)
        }
        val parts = ReviewSources(rows = map.mapValues { listOf(it.value) }).parts(map.keys.toList())
        assertEquals(2, parts.size)
        assertEquals(.16f, parts.first().area!!.bottom, .001f)
        val end = parts.last().area!!.window(15f)
        assertTrue(end.top <= .83f && end.bottom >= .85f)
    }

    @Test fun nativePdfMarksLeaveRoomForCapitalsAndDescenders() {
        val page = Model.PageInfo().apply { width = 600f; height = 1000f }
        val line = Model.Line().apply {
            x0 = 100f; x1 = 200f; top = 180f; baseline = 200f; bottom = 200f; fontSize = 32f
            glyphs += Model.Glyph().apply { font = "Helvetica" }
        }
        val area = pageArea(line, page, 0)!!
        assertTrue(area.top < .175f && area.bottom > .203f)
        val seen = pageArea(line, page, 0, ScanRegion(160f, 190f, 80f, 20f))!!
        assertEquals(.18f, seen.top, .0001f)
        assertEquals(.20f, seen.bottom, .0001f)
        assertEquals(180f, line.top, 0f)
    }
}

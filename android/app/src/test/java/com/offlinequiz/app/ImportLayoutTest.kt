package com.offlinequiz.app

import com.offlinequiz.app.data.QuestionMapper
import com.offlinequiz.app.importing.QuestionDocument
import com.offlinequiz.app.model.QuestionValidator
import org.junit.Assert.*
import org.junit.Test

class ImportLayoutTest {
    private fun parse(text: String, answerText: String? = null) =
        QuestionDocument.fromText(text, "自制题.txt").parse("unknown", answerText?.let {
            QuestionDocument.fromText(it, "答案.txt", answersOnly = true)
        })

    private fun check(preview: ImportedPdf, vararg expected: String) {
        val rows = preview.result.questions
        assertEquals(expected.toList(), rows.map { it.answers.joinToString("") })
        assertTrue(rows.map { it.reviewReasons }.toString(), rows.none { it.needsReview })
        assertTrue(QuestionMapper.fromParseResult(preview.result, "lib") { "id" }.all { QuestionValidator.validate(it).isEmpty() })
    }

    private fun choice(n: Int) = "$n.哪项正确？\nA.甲 B.乙 C.丙 D.丁"

    @Test fun rangeMatchesNumbersNeverPositions() {
        val text = listOf(1, 2, 4, 5).joinToString("\n", transform = ::choice)
        val result = parse(text, "1–5 BCADB")
        check(result, "B", "C", "D", "B")
        assertTrue(result.result.anomalies.any { it.type == "missing_number" && it.number == 3 })
        assertTrue(result.result.anomalies.any { it.type == "unparsed_answer_table" && it.detail.contains("3") })
        assertEquals("1–5 BCADB", result.sourceText!!.lines()[result.result.questions.first().sourceLines.last().line - 1])
        assertTrue(parse(text, "1-5 BCDB").result.questions.all { it.answers.isEmpty() && it.needsReview })
        check(parse(text + "\n答案表：１～５ ＢＣＡＤＢ"), "B", "C", "D", "B")
    }

    @Test fun supplementCannotInsertQuestionsOrHideConflicts() {
        val text = "第一章\n${choice(1)}\n第二章\n${choice(1)}"
        assertTrue(parse(text, "1.A").result.questions.all { it.answers.isEmpty() && it.needsReview })
        check(parse(text, "第一章\n1.C\n第二章\n1.D"), "C", "D")
        val r = parse(choice(1) + "\n答案：B", "1.A\n2.[判断题]其他题\n我的答案：对").result
        assertTrue(r.questions.single().reviewReasons.contains("conflicting_answers"))
        assertEquals(listOf("B"), r.questions.single().answers)
    }

    @Test fun rowsAreMatchedByColumnNameAndEvidenceIsPreserved() {
        val text = "导入说明\n序号,答案,题干,选项B,选项A,我的答案,解析\n7,乙,\"问题,含\"\"引号\"\"\n和换行\",乙,甲,A,例题\n8,\"1,2\",多选,蓝,红,B,说明"
        val parsed = TextImportParser.parse(text, "题库.csv")
        check(parsed, "B", "AB")
        assertEquals(text, parsed.sourceText)
        assertEquals(listOf(3, 4), parsed.result.questions[0].sourceLines.map { it.line })
        assertEquals("问题,含\"引号\" 和换行", parsed.result.questions[0].stem)
        assertEquals(listOf("甲", "乙"), parsed.result.questions[0].options.map { it.text })
    }

    @Test fun tabsAndMixedCellTypes() {
        val rows = "题型\t题目\t选项\t正确答案\t我的答案\n" +
            "单选\t哪项是水？\tA.H2O B.CO2\tA\tB\n" +
            "判断\t天气晴朗。\t\t错\t对\n" +
            "填空\t____与____\t\t甲||乙\t甲\n" +
            "简答\t简述\t\t示例\t其他"
        check(parse(rows), "A", "×", "甲乙", "示例")
        val conflict = parse("题干,A,B,答案\n偶数,2,3,2").result.questions.single()
        assertTrue("index and value give different choices", conflict.needsReview)
        val other = parse("题干,A,B,我的答案\n偶数,2,3,A").result.questions.single()
        assertTrue(other.needsReview && other.answers.isEmpty())
    }

    @Test fun answerSpreadsheetWithoutQuestionColumn() {
        val source = "题号,题干,A,B\n1,第一道题,甲,乙\n2,第二道题,丙,丁"
        check(parse(source, "题号,我的答案,标准答案\n2,A,B\n1,B,A"), "A", "B")
    }

    @Test fun pastedAnswerSheetAndStemMismatchAreHandledIndependently() {
        check(parse(choice(1) + "\n" + choice(2) + "\n题号\t标准答案\n2\tB\n1\tA"), "A", "B")
        check(parse("题号,题干,A,B\n1,题目,甲,乙\n题号,答案\n1,B"), "B")
        check(parse(choice(1), "题号,题干,答案\n1,哪项正确？,B"), "B")
        val q = parse(choice(1), "题号,题干,答案\n1,哪项错误？,B").result.questions.single()
        assertTrue(q.needsReview && q.answers.isEmpty() && "different_answer_stem" in q.reviewReasons)
    }

    @Test fun compactBracketedMarkdownAndAikenLayouts() {
        check(parse("第1题：中文题？A.甲B.乙C.丙 答案：B 解析：原文\n2.题目（错）"), "B", "×")
        check(parse("1.问？\n（A）甲\n（B）乙\n【答案】B\n【解析】乙"), "B")
        check(parse("1.问？\nA.甲（正确答案）\nB.乙"), "A")
        check(parse("**1. 问题**\n- A. 甲\n- B. 乙\n**答案：** B"), "B")
        check(parse("Which?\nA. red\nB. blue\nANSWER: B\n\nNext?\nA) alpha\nB) beta\nANSWER: A"), "B", "A")
        check(parse("|题干|选项 A|选项 B|答案|\n|---|---|---|---|\n|题目|甲|乙|B|"), "B")
    }

    @Test fun spaceSeparatedOptionsAndSoloAnswerHeadings() {
        val data = parse("Q1: Which of the\nfollowing is blue?\nA Sky\nB Grass\n参考答案\nA")
        check(data, "A")
        assertEquals("Which of the following is blue?", data.result.questions.single().stem)
        check(parse("Question 2: 选择？\nA\t甲\nB\t乙\n正确答案：2.B"), "B")
        check(parse("题目3：请选择？\nA  甲\nB  乙\n答案\n3.B"), "B")
        val questions = choice(1) + "\n" + choice(2)
        for (label in listOf("答案", "答案：", "参考答案", "标准答案：", "正确答案")) {
            check(parse("$questions\n$label\n1.B 2.A"), "B", "A")
        }
        check(parse("1.字母____和____\n答案：\n(1)A\n(2)B"), "AB")
    }

    @Test fun termsInParenthesesArePreserved() {
        for (term in listOf("CPU", "ABC", "A")) {
            val stem = "术语（$term）表示什么？"
            val text = "1.$stem\nA.甲 B.乙 C.丙"
            val parsed = parse("$text\n答案：B")
            check(parsed, "B")
            assertEquals(stem, parsed.result.questions.single().stem)
            assertTrue(parse(text).result.questions.single().needsReview)
        }
        check(parse("1.字母组合（ABC）\nA.甲 B.乙 C.丙"), "ABC")
        val unclear = parse("1.比较（A）与（B）\nA.甲 B.乙").result.questions.single()
        assertTrue(unclear.needsReview && unclear.answers.isEmpty())
    }

    @Test fun compactLabelsAndPunctuationRespectActualOptions() {
        for (label in listOf("答案：B解析：乙对", "正确答案\nB", "答案为：B", "【答案】（B）", "答案：B。",
                "答案：B.乙", "答案：B（正确）", "我的答案\nA\n正确答案：B")) {
            val result = parse("1.（单选题，2分）测试\nA.甲 B.乙\n$label")
            check(result, "B")
            assertEquals("测试", result.result.questions.single().stem)
            assertEquals("乙", result.result.questions.single().options.last().text)
        }
        assertTrue(parse("1.问\nA.甲 B.乙\n答案：B.甲").result.questions.single().needsReview)
    }

    @Test fun windowsCsvFallsBackToChineseOnlyWhenUtf8Fails() {
        val csv = "题干,A,B,答案\r\n测试,甲,乙,A"
        val decoded = TextImportParser.decode(csv.byteInputStream(charset("GBK")))
        assertEquals(csv, decoded)
        check(parse(decoded), "A")
        assertThrows(IllegalArgumentException::class.java) {
            TextImportParser.decode((byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + csv.toByteArray(charset("GBK"))).inputStream())
        }
    }

    @Test fun excessiveGapsAreOneNotice() {
        val result = parse("1.甲（对）\n99999.乙（错）").result
        assertEquals("missing_range", result.anomalies.single().type)
    }

    @Test fun oversizedQuestionFieldCannotMakeAnOtherwiseValidLibraryUnbackable() {
        val source = "1.[简答题]题目\n参考答案：" + "甲".repeat(90_000)
        val error = assertThrows(IllegalArgumentException::class.java) { parse(source) }
        assertTrue(error.message.orEmpty().contains("第 1 题"))
        check(parse("1.题目（对）" + " ".repeat(300_000)), "√")
    }

    @Test fun jsonInterchangeUsesTableRulesAndKeepsSeparateSourceRecords() {
        val json = """{"questions":[
            {"number":"001","question":"第一题","options":["甲","乙"],"answer":"B"},
            {"number":2,"type":"multiple_choice","stem":"第二题","options":{"B":"乙","A":"甲","C":"丙"},"answers":["A","C"]},
            {"题号":3,"题干":"第三题","题型":"判断","答案":true},
            {"number":4,"question":"____和____","type":"fill_blank","answer":["春","秋"]},
            {"number":5,"type":"short_answer","question":"简答","answer":"例子"}
        ]}"""
        val parsed = parse(json)
        check(parsed, "B", "AC", "√", "春秋", "例子")
        assertEquals("001", parsed.result.questions.first().originalNumber)
        assertEquals(5, parsed.sourceText!!.lines().size)
        assertEquals(3, parsed.result.questions[2].sourceLines.single().line)
        val source = """{"number":1,"question":"题一","options":[{"key":"A","text":"东"},{"key":"B","text":"西"}]}
            {"number":2,"question":"题二","options":["红","蓝"]}"""
        check(parse(source, """[{"number":1,"answer":"A"},{"number":2,"answer":"B"}]"""), "A", "B")
    }

    @Test fun jsonUnknownIndexesMediaAndConflictsAreNotAutoAccepted() {
        for (extra in listOf(""""answer":1""", """"image":"a.png","answer":"B"""", """"answer":"A","answers":["B"]""")) {
            val row = """[{"question":"题目","options":["甲","乙"],$extra}]"""
            assertTrue(extra, parse(row).result.questions.single().needsReview)
        }
        for (bad in listOf("[{}]", "[{\"question\":\"未闭合\"}", "[".repeat(5000), "[] more")) {
            assertThrows(IllegalArgumentException::class.java) { TextImportParser.parse(bad, "bad.json") }
        }
    }

    @Test fun horizontalGridPreservesColumnsAndRejectsHoles() {
        val text = (1..3).joinToString("\n", transform = ::choice)
        val valid = parse("$text\n题号\t1\t2\t3\n答案\tA\tCD\tB")
        check(valid, "A", "CD", "B")
        assertEquals(listOf(1, 2, 7, 8), valid.result.questions[0].sourceLines.map { it.line })
        check(parse(text, "题号 1 2 3\n正确答案 A CD B"), "A", "CD", "B")
        for (bad in listOf("题号\t1\t2\t3\n答案\tA\t\tB", "题号 1 2 3\n答案 A B", "1-3 AC B")) {
            val result = parse(text, bad).result
            assertTrue(bad, result.questions.all { it.answers.isEmpty() && it.needsReview })
            assertTrue(bad, result.anomalies.isNotEmpty())
        }
    }

    @Test fun structuredSupplementSupportsFiveTypesAndConflictingAnswers() {
        val source = choice(1) + "\n" + choice(2) + "\n3.[判断题]题目\n4.[填空题]____和____\n5.[简答题]简述内容"
        val extra = "题号,标准答案\n2,AC\n1,乙\n3,对\n4,甲||乙\n5,简答参考"
        check(parse(source, extra), "B", "AC", "√", "甲乙", "简答参考")
        val conflict = parse(source + "\n答案：原答案", extra).result.questions.last()
        assertTrue(conflict.needsReview)
        assertEquals("原答案", conflict.referenceAnswer)
    }

    @Test fun tablesDoNotAccidentallyTreatARowAsAnotherHeader() {
        check(parse("题干,A,B,正确答案\n题目,甲,乙,A\n题目,甲,乙,B"), "A", "B")
        check(parse("题型,题目,A,B,标准答案\n判断,一周七天,错误,正确,B"), "√")
        check(parse("题干,选项,答案\n请选择,A.蓝 B.红,红"), "B")
        check(parse("题干,选项,答案\n请选择,A.car B.bus,bus"), "B")
    }

    @Test fun personalFieldsAreNeverAnswerKeys() {
        for (personal in listOf("我的答案", "你的答案", "本人答案", "考生答案", "学生答案", "已选答案", "我的作答", "用户答案",
            "我的 答案", "我选的答案", "学员答案", "错误答案", "Your answer")) {
            for (sep in listOf("\n", " ", "")) {
                val text = choice(1) + sep + personal + "：C"
                val q = parse(text).result.questions.single()
                assertTrue(text, q.needsReview && q.answers.isEmpty())
                assertEquals(text, "丁", q.options.last().text)
                check(parse("$text\n正确答案：B"), "B")
            }
        }
    }

    @Test fun personalBlocksAreIgnoredAndAKeyInAnExplanationNeedsReview() {
        for (personal in listOf("我的答案\n1.A", "我的答案：\n1.A", "题号,我的答案\n1,A")) {
            val parsed = parse(choice(1), personal)
            assertTrue(personal, parsed.result.questions.single().answers.isEmpty())
            assertEquals(0, parsed.matchedAnswers)
        }
        val mixed = parse(choice(1), "我的答案\n1.A\n正确答案\n1.B")
        check(mixed, "B")
        assertEquals(1, mixed.matchedAnswers)
        check(parse(choice(1) + "\n我的答案\n1.A\n参考答案\n1.B"), "B")
        val example = parse(choice(1) + "\n解析：例题的\n答案：A").result.questions.single()
        assertTrue("answer_after_analysis" in example.reviewReasons)
    }

    @Test fun supplementRequiresReliableNumbersAndSupportsTypeSelectors() {
        val rows = parse("题目,A,B\n选择题,甲,乙", "1.A")
        assertTrue("inferred_number" in rows.result.questions.single().reviewReasons)
        assertEquals(0, rows.matchedAnswers)
        val mixed = parse("单选题\n${choice(1)}\n判断题\n1.陈述", "题号,题型,答案\n1,单选,B\n1,判断,对")
        check(mixed, "B", "√")
        assertEquals(2, mixed.matchedAnswers)
        val invalid = parse(choice(1), "题号,答案\n1,A\n2,")
        assertEquals("2,", invalid.sourceText!!.lines()[invalid.result.anomalies.single().line - 1])
    }

    @Test fun frontAndBackAreSelfGradedEvenForEnglishAbbreviations() {
        val cards = parse("Front\tBack\n中央处理器\tCPU\n美国\tUSA")
        check(cards, "CPU", "USA")
        assertTrue(cards.result.questions.all { it.type == "short_answer" })
        check(parse("#separator:tab\n#html:false\n中央处理器\tCPU\n美国\tUSA"), "CPU", "USA")
        val labeled = parse("Q: 水的化学式？\n答案：H2O")
        assertEquals("水的化学式？", labeled.result.questions.single().stem)
    }

    @Test fun adjoiningOptionsKeepAllBracketsAndLabelsOutOfQuestionContent() {
        for (stem in listOf("1  请选择？", "1【单选题】请选择？", "1.请选择？")) {
            for (options in listOf("（A）甲（B）乙", "[A]甲[B]乙", "A.甲B.乙")) {
                for (key in listOf("答案：B", "\n答：B", "\n参考答案：1.B")) {
                    val preview = parse(stem + options + key)
                    check(preview, "B")
                    assertEquals("请选择？", preview.result.questions.single().stem)
                    assertEquals(listOf("甲", "乙"), preview.result.questions.single().options.map { it.text })
                }
            }
        }
    }
}

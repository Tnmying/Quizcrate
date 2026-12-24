package com.offlinequiz.app

import com.offlinequiz.app.backup.*
import com.offlinequiz.app.data.PracticeJson
import com.offlinequiz.app.model.*
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PracticePlanTest {
    private val zone = ZoneId.of("UTC")
    private val stock = List(60) { i ->
        practiceQuestion("q$i", position = i, stem = "测试题 $i").copy(
            sectionTitle = "第${i / 20}章", numberValue = i + 1
        )
    }
    private fun planner(
        pool: List<StoredQuestion> = stock,
        history: List<PracticeHistoryEntry> = emptyList()
    ) = PracticePlanner(PracticeEligibility.evaluate(pool).eligible,
        PracticeStatsCalculator.report(pool, history, zone = zone, today = 3), zone)

    @Test fun intersectSectionsTypesNumberRangeKeywordAndEligibility() {
        val pending = stock[0].copy(confirmed = false, originalNeedsReview = true, originalReviewReasons = listOf("unknown"))
        val p = planner(listOf(pending, stock[1], stock[1], stock[2].copy(numberValue = null), stock[23], stock[25]))
        val plan = PracticePlan(limit = 100, sections = setOf("第0章", "第1章"),
            types = setOf(QuestionTypes.SINGLE_CHOICE), firstNumber = 1, lastNumber = 24,
            keyword = "  乙 ", mode = PracticeModes.SEQUENTIAL)
        assertEquals(listOf("q1", "q23"), p.select(plan).map { it.id })
        assertEquals(listOf("q23"), p.matching(plan.copy(keyword = "题 23")).map { it.id })
        assertTrue(p.select(plan.copy(types = setOf(QuestionTypes.FILL_BLANK))).isEmpty())
        assertTrue(p.matching(plan.copy(firstNumber = 25)).isEmpty())
        assertTrue(p.select(plan.copy(limit = -1)).isEmpty())
        assertTrue(p.select(plan.copy(lastNumber = 1)).isEmpty())
    }

    @Test fun newMeansUnattemptedCurrentVersionAndScopesDoNotOverlapByAccident() {
        val pool = stock.take(5)
        val p = planner(pool, listOf(
            skipped(pool[0], 10), automaticIncorrect(pool[1], 12), automaticIncorrect(pool[2], 13),
            automaticCorrect(pool[2], 14), automaticCorrect(pool[3].copy(stem = "旧题干"), 11),
            automaticCorrect(pool[4], 12)
        ))
        fun ids(s: PracticeScope) = p.matching(PracticePlan(scope = s)).map { it.id }
        assertEquals(listOf("q0", "q3"), ids(PracticeScope.NEW))
        assertEquals(listOf("q1"), ids(PracticeScope.UNRESOLVED))
        assertEquals(listOf("q1", "q2"), ids(PracticeScope.TODAY))
        assertEquals(listOf("q1", "q2"), ids(PracticeScope.WRONG))
    }

    @Test fun smartMixFavorsDueItemsWithoutStarvingNewChaptersOrOlderMaterial() {
        val history = stock.take(25).mapIndexed { i, q -> automaticIncorrect(q, 100L + i) } +
            stock.drop(25).take(10).mapIndexed { i, q -> automaticCorrect(q, 100L + i) }
        val p = planner(history = history)
        val mixed = p.select(PracticePlan(limit = 10), Random(123))
        assertEquals(6, mixed.count { it.position < 25 })
        assertEquals(2, mixed.count { it.position in 25..34 })
        assertEquals(2, mixed.count { it.position >= 35 })
        assertEquals("q0", mixed.first().id)
        val diverse = planner().select(PracticePlan(limit = 9), Random(41))
        assertTrue(diverse.chunked(3).all { it.map { q -> q.sectionTitle }.distinct().size == 3 })
    }

    @Test fun smallSmartSetsRotatePastTodaysSkipsWithoutChangingTheDueDate() {
        val pool = stock.take(4)
        val day = 86_400_000L
        val base = listOf(automaticIncorrect(pool[0], 1), automaticIncorrect(pool[1], 2 * day))
        val history = base + listOf(skipped(pool[0], 3 * day), skipped(pool[2], 3 * day + 1))
        val report = PracticeStatsCalculator.report(pool, history, zone = zone, today = 3)
        val p = PracticePlanner(pool, report, zone)
        val today = PracticePlan(limit = 1, scope = PracticeScope.TODAY)
        assertEquals(2, report.overview.todayCount)
        assertEquals(0L, report.today.first { it.questionId == "q0" }.review!!.dueDay)
        assertEquals(listOf("q1"), p.select(today).map { it.id })
        assertEquals(listOf("q1", "q0"), p.select(today.copy(limit = 2)).map { it.id })
        assertEquals(listOf("q3"), p.select(today.copy(scope = PracticeScope.NEW)).map { it.id })
        assertEquals(listOf("q0"), p.select(today.copy(mode = PracticeModes.SEQUENTIAL)).map { it.id })
        val tomorrow = PracticeStatsCalculator.report(pool, history, zone = zone, today = 4)
        assertEquals(listOf("q0"), PracticePlanner(pool, tomorrow, zone).select(today).map { it.id })
        val allSkipped = history + skipped(pool[1], 3 * day + 2)
        assertEquals("q0", planner(pool, allSkipped).select(today).single().id)
        assertEquals("q1", planner(pool, allSkipped + skipped(pool[0], 3 * day + 3)).select(today).single().id)
        val updated = PracticeStatsCalculator.report(pool, history + automaticIncorrect(pool[0], 3 * day + 2),
            zone = zone, today = 3)
        assertNull(updated.questions.first { it.questionId == "q0" }.pendingSkipAt)
    }

    @Test fun largePoolsPreserveCountNoRepeatsAndRepeatableSeeds() {
        val pool = List(20_000) { i -> stock[i % stock.size].copy(id = "id$i", position = i) }
        val p = planner(pool.reversed())
        for (mode in listOf(PracticeModes.SMART, PracticeModes.RANDOM, PracticeModes.SEQUENTIAL)) {
            val plan = PracticePlan(limit = 530, mode = mode)
            val selected = p.select(plan, Random(827))
            assertEquals(530, selected.map { it.id }.distinct().size)
            assertEquals(selected, p.select(plan, Random(827)))
            if (mode == PracticeModes.SEQUENTIAL) assertEquals(pool.take(530), selected)
            else assertNotEquals(selected, p.select(plan, Random(826)))
            assertEquals(pool.size, p.select(plan.copy(limit = Int.MAX_VALUE)).map { it.id }.distinct().size)
        }
    }

    @Test fun presentationAndUncertaintyRoundTripWithoutChangingJudgeOrContent() {
        val raw = stock.first().toPracticeSnapshot()
        val shown = raw.copy(optionOrder = listOf("B", "A"))
        val draft = PracticeDraft(listOf("A"), uncertain = true)
        val submitted = draft.toUserAnswer()
        assertTrue(raw.canShuffle())
        assertTrue(shown.validOrder())
        assertTrue(PracticeJudge.judge(shown, submitted)!!)
        assertEquals(PracticeContentVersion.canonical(raw), PracticeContentVersion.canonical(shown))
        assertEquals("B", PracticeHistoryText.userAnswer(shown, submitted))
        assertEquals("B", PracticeHistoryText.referenceAnswer(shown))
        val record = QuestionHistoryRecord(automaticCorrect(stock.first(), 10).answer.copy(userAnswer = submitted), shown, true)
        assertEquals(listOf(HistorySnapshotOption("A", "乙"), HistorySnapshotOption("B", "甲")),
            HistorySnapshotView.of(record).options)
        assertEquals(listOf(shown), PracticeJson.decodeQuestions(PracticeJson.encodeQuestions(listOf(shown))))
        assertEquals(draft, PracticeJson.decodeDraft(PracticeJson.encodeDraft(draft)))
        assertEquals(submitted, PracticeJson.decodeUserAnswer(PracticeJson.encodeUserAnswer(submitted)))
        assertEquals(shown, BackupJson.decodeSnapshot(BackupJson.encodeSnapshot(shown), ANDROID_BACKUP_LIMITS))
        assertEquals(draft, BackupJson.decodeDraft(BackupJson.encodeDraft(draft), ANDROID_BACKUP_LIMITS))
        assertEquals(submitted, BackupJson.decodeUserAnswer(BackupJson.encodeUserAnswer(submitted), ANDROID_BACKUP_LIMITS))
    }

    @Test fun dependentOptionsAndInvalidPermutationsAreSafe() {
        val q = stock.first().toPracticeSnapshot()
        for (text in listOf("以上都对", "选项 A 和 B", "ＡＢ 两项", "前两项", "All of the above", "Neither A nor B", "甲")) {
            val special = q.copy(options = listOf(q.options.first(), QuizOption("B", text)))
            assertFalse(text, special.canShuffle())
            assertTrue(special.shufflingOptions(Random(8)).optionOrder.isEmpty())
        }
        val invalid = q.copy(optionOrder = listOf("A", "A"))
        assertFalse(invalid.validOrder())
        assertEquals(q.options, invalid.displayOptions())
        assertFalse(q.copy(stem = "选项Ａ中的词是").canShuffle())
    }

    @Test fun strictGradeAndPerPartFeedbackUseIdenticalRules() {
        val q = stock.first().toPracticeSnapshot()
        val multi = q.copy(type = QuestionTypes.MULTIPLE_CHOICE,
            options = q.options + QuizOption("C", "丙"), optionOrder = listOf("C", "A", "B"), answers = listOf("A", "B"))
        val wrong = automaticIncorrect(stock.first(), 0).answer
        val choice = wrong.copy(userAnswer = PracticeUserAnswer(listOf("a", "C")))
        assertFalse(PracticeJudge.judge(multi, choice.userAnswer)!!)
        assertEquals(listOf(MarkingPart("漏选 C"), MarkingPart("多选 A")), multi.markingParts(choice))
        val fill = q.copy(type = QuestionTypes.FILL_BLANK, answers = listOf("甲", "1.5", "不能"),
            acceptableAnswers = listOf(listOf("别名"), emptyList(), emptyList()))
        val response = wrong.copy(userAnswer = PracticeUserAnswer(blankAnswers = listOf(" 别名 ", "１．５", "能")))
        assertFalse(PracticeJudge.judge(fill, response.userAnswer)!!)
        assertEquals(listOf(MarkingPart("第 1 空 ✓", true), MarkingPart("第 2 空 ✓", true),
            MarkingPart("第 3 空 ✗")), fill.markingParts(response))
        assertTrue(fill.markingParts(response.copy(kind = PracticeAnswerKinds.SKIPPED)).isEmpty())
    }
}

package com.offlinequiz.app

import com.offlinequiz.app.model.*
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReviewScheduleTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val start = LocalDate.of(2026, 1, 1)
    private val q = practiceQuestion("题")
    private fun day(n: Int) = start.plusDays(n.toLong()).toEpochDay()
    private fun at(n: Int, hour: Int = 10) =
        start.plusDays(n.toLong()).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    private fun report(n: Int, vararg h: PracticeHistoryEntry) =
        PracticeStatsCalculator.report(listOf(q), h.toList(), zone = zone, today = day(n))
    private fun review(vararg history: PracticeHistoryEntry) = report(0, *history).questions.single().review!!

    @Test fun sameDayRetriesCannotAccelerateTheNextIndependentRecall() {
        val records = listOf(automaticIncorrect(q, at(0))) +
            (1..30).map { automaticCorrect(q, at(0) + it) }
        val corrected = report(0, *records.toTypedArray())
        assertTrue(corrected.today.isEmpty())
        assertTrue(corrected.due.isEmpty())
        assertEquals(day(1), corrected.overview.nextReviewDay)
        assertEquals(0, corrected.questions.single().review!!.independentPasses)
        val tomorrow = report(1, *records.reversed().toTypedArray())
        assertEquals(1, tomorrow.overview.todayCount)
        assertEquals(q.id, tomorrow.today.single().questionId)
        assertEquals(1, tomorrow.overview.wrongQuestionCount)
    }

    @Test fun successfulReviewsGrowAtDueDatesEarlyPracticeAndSkipsDoNotPostpone() {
        val history = mutableListOf(automaticIncorrect(q, at(0)), automaticCorrect(q, at(0, 11)))
        for ((n, interval) in listOf(1 to 3, 4 to 7, 11 to 14, 25 to 30, 55 to 60, 115 to 90, 205 to 90)) {
            history += automaticCorrect(q, at(n))
            history += automaticCorrect(q, at(n + 1))
            history += skipped(q, at(n + 2))
            val s = review(*history.toTypedArray())
            assertEquals(interval, s.interval)
            assertEquals(day(n + interval), s.dueDay)
            assertEquals("今日复习", s.label(day(n + interval)))
        }
    }

    @Test fun lapseOverridesSuccessAndRepeatedFailuresOnDifferentDaysSlowRecovery() {
        val h = arrayOf(automaticIncorrect(q, at(0)), automaticCorrect(q, at(1)), automaticIncorrect(q, at(1, 11)))
        val relapse = report(1, *h)
        assertEquals(0, relapse.today.single().review!!.interval)
        val s = review(*h, automaticIncorrect(q, at(1, 12)), automaticCorrect(q, at(1, 15)), automaticCorrect(q, at(2)))
        assertEquals(2, s.failureDays)
        assertEquals(2, s.interval)
        assertTrue(s.interval < review(automaticIncorrect(q, at(1)), automaticCorrect(q, at(2))).interval)
    }

    @Test fun selfRatingIsConservativeAndPeekImmediatelyRequiresReview() {
        val peek = historyEntry(q, PracticeAnswerKinds.PEEKED, PracticeResults.FORGOTTEN, at(1))
        assertEquals(1, report(1, automaticCorrect(q, at(0)), peek, skipped(q, at(1, 13))).today.size)
        assertEquals(2, review(peek, selfRemembered(q, at(2))).interval)
        assertEquals(3, review(peek, automaticCorrect(q, at(2))).interval)
        assertEquals(0, review(peek, selfRemembered(q, at(1, 12))).independentPasses)
    }

    @Test fun guessedCorrectStaysCorrectButGetsASeparateReview() {
        val guess = historyEntry(q, PracticeAnswerKinds.AUTOMATIC, PracticeResults.CORRECT, at(0),
            userAnswer = PracticeUserAnswer(listOf("A"), uncertain = true))
        val r = report(1, guess, automaticCorrect(q, at(0, 15)))
        assertEquals(0, r.wrongbook.size)
        assertEquals(2, r.overview.automaticCorrect)
        assertTrue(r.today.single().review!!.uncertain)
        assertEquals(1, r.reviewPool.size)
        assertEquals(day(4), review(guess, automaticCorrect(q, at(1))).dueDay)
        assertFalse(review(guess, automaticCorrect(q, at(1))).uncertain)
        assertEquals(0, report(90, automaticCorrect(q, at(0)), skipped(q, at(5))).reviewPool.size)
    }

    @Test fun staleSnapshotsCannotProveRecallAndBlockedQuestionsAreVisibleButNotCountedAsReady() {
        val old = q.copy(answers = listOf("B"))
        val h = listOf(automaticIncorrect(old, at(0)), automaticCorrect(old, at(1)))
        val blocked = q.copy(confirmed = false, originalNeedsReview = true, originalReviewReasons = listOf("unknown"))
        val r = PracticeStatsCalculator.report(listOf(blocked), h, zone = zone, today = day(1))
        assertEquals(PracticeMastery.DueAfterEdit, r.today.single().mastery)
        assertEquals(0, r.today.single().currentAttempts)
        assertEquals(0, r.overview.todayCount)
        val renewed = report(2, *h.toTypedArray(), automaticCorrect(q, at(2)))
        assertTrue(renewed.today.isEmpty())
        assertEquals(day(3), renewed.overview.nextReviewDay)
        assertEquals(0, renewed.questions.single().review!!.failureDays)
    }

    @Test fun localDatesSurviveSpringClockChangeAndLateNightEdits() {
        val ny = ZoneId.of("America/New_York")
        val date = LocalDate.of(2026, 3, 8)
        val t = date.atStartOfDay(ny).toInstant().toEpochMilli()
        val midnight = date.plusDays(1).atStartOfDay(ny).toInstant().toEpochMilli()
        assertEquals(23 * 3600000L, midnight - t)
        val r = PracticeStatsCalculator.report(listOf(q), listOf(
            automaticIncorrect(q, t), automaticCorrect(q, midnight - 1)
        ), zone = ny, today = ReviewSchedule.day(midnight, ny))
        assertEquals(1, r.today.size)
        assertEquals(date.plusDays(1).toEpochDay(), r.today.single().review!!.dueDay)
    }

    @Test fun agingOvercomesRecentFailureBonusAndRepeatedLapsesBreakTies() {
        val items = (0..2).map { practiceQuestion("q$it", position = it) }
        val r = PracticeStatsCalculator.report(items, listOf(
            automaticIncorrect(items[0], at(10)), automaticIncorrect(items[1], at(9)),
            automaticIncorrect(items[1], at(10)), automaticIncorrect(items[2], at(0)),
            automaticCorrect(items[2], at(0, 11))
        ), zone = zone, today = day(10))
        assertEquals(listOf("q2", "q1", "q0"), r.today.map { it.questionId })
        assertEquals(2, r.due.size)
        assertEquals(3, r.overview.todayCount)
    }
}

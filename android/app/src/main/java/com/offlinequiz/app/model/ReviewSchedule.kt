package com.offlinequiz.app.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A projection of the answer log, in local calendar days. No timers or mutable counters in the DB. */
data class ReviewSchedule(
    val dueDay: Long,
    val interval: Int,
    val failureDays: Int,
    val independentPasses: Int,
    val uncertain: Boolean
) {
    fun label(today: Long): String = when (val days = dueDay - today) {
        in Long.MIN_VALUE..-1L -> "逾期 ${-days} 天"
        0L -> "今日复习"
        1L -> "明天复习"
        else -> "${days} 天后复习"
    }

    // A new failure is urgent, but accumulated lateness can always outweigh that bounded bonus.
    internal fun priority(today: Long): Long {
        val late = (today - dueDay).coerceAtLeast(0)
        return late * 10 + (late * 20 / interval.coerceAtLeast(1)).coerceAtMost(40) +
            (failureDays - independentPasses / 2).coerceIn(0, 5) * 6 + (if (interval == 0) 18 else 0) +
            (if (uncertain) 8 else 0)
    }

    companion object {
        fun today(zone: ZoneId = ZoneId.systemDefault()): Long = LocalDate.now(zone).toEpochDay()
        internal fun day(time: Long, zone: ZoneId): Long =
            Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toEpochDay()

        fun order(today: Long) = compareByDescending<PracticeQuestionStats> {
            it.review?.priority(today) ?: Long.MIN_VALUE
        }.thenBy { it.review?.dueDay }
            .thenByDescending { it.currentErrors.coerceAtMost(3) }
            .thenBy { it.lastPracticeAt }.thenBy { it.position }.thenBy { it.questionId }
    }
}

/** Consume effective attempts in timestamp order, only for the current judging version. */
internal class ReviewTracker(private val zone: ZoneId) {
    private var failureDay: Long? = null
    private var lastAttemptDay: Long? = null
    private var failures = 0
    private var passes = 0
    private var interval = 0
    private var due: Long? = null
    private var uncertain = false
    private var hadUncertainty = false

    fun record(answer: PracticeStatsCalculator.Signal) {
        val day = ReviewSchedule.day(answer.submittedAt, zone)
        val firstToday = lastAttemptDay != day
        lastAttemptDay = day
        when {
            answer.result == PracticeResults.INCORRECT || answer.result == PracticeResults.FORGOTTEN ||
                answer.kind == PracticeAnswerKinds.PEEKED -> {
                if (failureDay != day) failures++
                failureDay = day
                passes = 0
                uncertain = false
                interval = 0
                due = day
            }
            answer.result == PracticeResults.CORRECT && answer.uncertain -> {
                hadUncertainty = true
                uncertain = true
                passes = 0
                interval = 1
                due = day + 1
            }
            answer.result == PracticeResults.CORRECT || answer.result == PracticeResults.REMEMBERED -> {
                // A same-day correction schedules a check but never counts as independent recall.
                if (interval != 0 && (!firstToday || day < (due ?: day))) return
                if (firstToday && due != null && failureDay != day) passes++
                uncertain = false
                val base = intervals[passes.coerceAtMost(intervals.lastIndex)]
                // Repeated lapses and unaided recall are distinct evidence. The penalty fades
                // after successful reviews, and is never multiplied by same-day retries.
                val penalty = (failures - 1 - passes / 2).coerceIn(0, 3)
                val weight = if (answer.kind == PracticeAnswerKinds.SELF_ASSESSMENT) 75 else 100
                interval = (base * weight / (100 + 30 * penalty)).coerceAtLeast(1)
                due = day + interval
            }
        }
    }

    fun finish(historicalWrong: Boolean, lastErrorAt: Long?): ReviewSchedule? {
        if (!historicalWrong && !hadUncertainty) return null
        val next = due ?: lastErrorAt?.let { ReviewSchedule.day(it, zone) } ?: return null
        return ReviewSchedule(next, interval, failures, passes, uncertain)
    }

    private companion object {
        val intervals = intArrayOf(1, 3, 7, 14, 30, 60, 90)
    }
}

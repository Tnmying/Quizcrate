package com.offlinequiz.app.model

import java.time.ZoneId
import kotlin.random.Random

enum class PracticeScope(val label: String) {
    ALL("全部"), NEW("未做"), TODAY("今日复习"), UNRESOLVED("待改正"), WRONG("曾答错")
}

data class PracticePlan(
    val limit: Int = 20,
    val mode: String = PracticeModes.SMART,
    val scope: PracticeScope = PracticeScope.ALL,
    val sections: Set<String> = emptySet(),
    val types: Set<String> = emptySet(),
    val keyword: String = "",
    val firstNumber: Int? = null,
    val lastNumber: Int? = null,
    val shuffleOptions: Boolean = false
) {
    val valid: Boolean get() = limit > 0 && (firstNumber ?: 0) >= 0 && (lastNumber ?: 0) >= 0 &&
        (firstNumber == null || lastNumber == null || firstNumber <= lastNumber) &&
        mode in listOf(PracticeModes.SMART, PracticeModes.SEQUENTIAL, PracticeModes.RANDOM)

    internal fun includesNumber(value: Int?): Boolean {
        if (value == null) return firstNumber == null && lastNumber == null
        return (firstNumber == null || value >= firstNumber) && (lastNumber == null || value <= lastNumber)
    }
}

/** Share exactly the same filters between the live count and the final eligibility check. */
class PracticePlanner(
    eligible: List<StoredQuestion>,
    report: PracticeLibraryReport,
    private val zone: ZoneId = ZoneId.systemDefault()
) {
    private val questions = eligible.distinctBy { it.id }.sortedWith(compareBy({ it.position }, { it.id }))
    private val stats = report.questions.associateBy { it.questionId }
    private val today = report.asOfDay
    private val rank = report.today.mapIndexed { i, stat -> stat.questionId to i }.toMap()

    fun matching(plan: PracticePlan): List<StoredQuestion> {
        if (!plan.valid) return emptyList()
        val term = plan.keyword.trim()
        return questions.filter { q ->
            (plan.types.isEmpty() || q.type in plan.types) &&
                (plan.sections.isEmpty() || q.sectionTitle.orEmpty().trim() in plan.sections) &&
                plan.includesNumber(q.numberValue) &&
                (term.isEmpty() || q.stem.contains(term, true) || q.options.any { it.text.contains(term, true) }) &&
                when (plan.scope) {
                    PracticeScope.ALL -> true
                    PracticeScope.NEW -> (stats[q.id]?.currentAttempts ?: 0) == 0
                    PracticeScope.TODAY -> q.id in rank
                    PracticeScope.UNRESOLVED -> stats[q.id]?.mastery?.isDue == true
                    PracticeScope.WRONG -> stats[q.id]?.historicalWrong == true
                }
        }
    }

    fun select(plan: PracticePlan, random: Random = Random.Default): List<StoredQuestion> {
        val pool = matching(plan)
        val limit = plan.limit.coerceIn(0, pool.size)
        if (limit == 0) return emptyList()
        return when (plan.mode) {
            PracticeModes.SEQUENTIAL -> pool.take(limit)
            PracticeModes.RANDOM -> pool.shuffled(random).take(limit)
            else -> smart(pool, limit, random)
        }
    }

    private fun smart(pool: List<StoredQuestion>, limit: Int, random: Random): List<StoredQuestion> {
        val due = mutableListOf<StoredQuestion>()
        val fresh = mutableListOf<StoredQuestion>()
        val older = mutableListOf<StoredQuestion>()
        val skipped = mutableListOf<StoredQuestion>()
        val later = mutableListOf<StoredQuestion>()
        for (q in pool) {
            val s = stats[q.id]
            when {
                s?.pendingSkipAt != null && ReviewSchedule.day(s.pendingSkipAt, zone) == today -> skipped.add(q)
                q.id in rank -> due.add(q)
                s?.lastCurrentAt == null -> fresh.add(q)
                s.review != null || ReviewSchedule.day(s.lastCurrentAt, zone) >= today -> later.add(q)
                else -> older.add(q)
            }
        }
        due.sortBy { rank[it.id] }
        older.sortBy { stats[it.id]?.lastCurrentAt }
        // Keep a skipped item due, but do not return it again and again in one-question drills.
        skipped.sortBy { stats[it.id]?.pendingSkipAt }
        // Fill spare places only after new, due and older material. Avoid early reviews when possible.
        later.sortWith(compareBy<StoredQuestion> { stats[it.id]?.review?.dueDay ?: Long.MAX_VALUE }
            .thenBy { stats[it.id]?.lastCurrentAt })

        val review = due.iterator()
        val unseen = interleave(fresh, random).iterator()
        val revisit = older.iterator()
        val deferred = skipped.iterator()
        val spare = later.iterator()
        return List(limit) { index ->
            // In mixed sets, reserve two positions in five for breadth. Unused slots flow back to due.
            when {
                index % 5 == 1 && unseen.hasNext() -> unseen.next()
                index % 5 == 4 && revisit.hasNext() -> revisit.next()
                review.hasNext() -> review.next()
                unseen.hasNext() -> unseen.next()
                revisit.hasNext() -> revisit.next()
                deferred.hasNext() -> deferred.next()
                else -> spare.next()
            }
        }
    }

    /** Random round robin without replacement. A long first chapter cannot monopolize a short drill. */
    private fun interleave(fresh: List<StoredQuestion>, random: Random): Sequence<StoredQuestion> = sequence {
        val chapters = fresh.shuffled(random).groupBy { it.sectionTitle.orEmpty().trim() }
        val queues = ArrayDeque(chapters.values.map { chapter ->
            val byType = ArrayDeque(chapter.groupBy { it.type }.values.map { it.iterator() })
            iterator {
                while (byType.isNotEmpty()) {
                    val type = byType.removeFirst()
                    yield(type.next())
                    if (type.hasNext()) byType.addLast(type)
                }
            }
        })
        while (queues.isNotEmpty()) {
            val chapter = queues.removeFirst()
            yield(chapter.next())
            if (chapter.hasNext()) queues.addLast(chapter)
        }
    }
}

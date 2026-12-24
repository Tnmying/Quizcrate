package com.offlinequiz.app

import com.offlinequiz.app.data.*
import com.offlinequiz.app.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PracticeRoundsTest {
    private val qs = List(7) { practiceQuestion("q$it", position = it, stem = "题干 $it") }
    private val bank = TestLibraryStore().apply {
        addLibrary(testLibrary(id = "lib"))
        qs.forEach(::addQuestion)
    }
    private val store = TestPracticeStore()
    private var clock = System.currentTimeMillis()
    private val repo = PracticeRepository(bank, store, clock = { ++clock })
    private fun StartPracticeOutcome.id() = (this as StartPracticeOutcome.Started).sessionId

    @Test fun customIsBoundedAndFrozenEvenWhenBankChangesAndAnotherRoundStarts() = runTest {
        val normal = repo.start("lib", PracticeModes.SEQUENTIAL).id()
        val config = PracticePlan(limit = 2, mode = PracticeModes.SEQUENTIAL, shuffleOptions = true)
        val custom = repo.startCustom("lib", config, setOf("q1", "q3", "q5"), random = Random(2)).id()
        val first = repo.loadState(custom)!!
        assertEquals(listOf("q1", "q3"), first.session.questions.map { it.questionId })
        bank.addQuestion(qs[1].copy(stem = "新内容", answers = listOf("B")))
        val wrong = repo.startWrongbook("lib", PracticeModes.SMART, listOf("q4")).id()
        val draft = PracticeDraft(listOf("A"), uncertain = true)
        assertEquals(DraftSaveOutcome.Saved, repo.saveDraft(custom, 0, draft, 1))
        val reopened = repo.loadState(custom)!!
        assertEquals(first.session.questions, reopened.session.questions)
        assertEquals(draft, reopened.session.draft)
        assertEquals("题干 1", reopened.currentQuestion!!.stem)
        assertEquals(setOf(normal, custom, wrong), repo.observeOpenRounds("lib").first().map { it.id }.toSet())
        assertTrue(repo.startCustom("lib", config, guard = RoundGuard("stale")) is StartPracticeOutcome.Failed)
        assertTrue(repo.startCustom("lib", config, emptySet(), RoundGuard(custom)) is StartPracticeOutcome.NoEligible)
        assertEquals(reopened, repo.loadState(custom))
        val response = repo.submitAutomatic(custom, 0, draft.toUserAnswer()) as SubmitPracticeOutcome.Recorded
        assertEquals(PracticeResults.CORRECT, response.answer.result)
        assertTrue(response.answer.userAnswer.uncertain)
        val replaced = repo.startCustom("lib", config, guard = RoundGuard(custom)).id()
        assertNotEquals(custom, replaced)
        assertEquals(PracticeStatuses.SUPERSEDED, store.sessions[custom]!!.status)
        assertEquals(1, store.historyForLibrary("lib").size)
        assertEquals(normal, repo.activeForSource("lib", PracticeSources.NORMAL)!!.id)
        assertEquals(wrong, repo.activeForSource("lib", PracticeSources.WRONGBOOK)!!.id)
    }

    @Test fun roundRetrySelectsOnlyThatSessionsMistakesOrSkipsUsingCurrentEligibleQuestions() = runTest {
        val original = repo.startCustom("lib", PracticePlan(limit = 5, mode = PracticeModes.SEQUENTIAL)).id()
        assertTrue(repo.retryCompleted(original, RetryGroup.SKIPPED) is StartPracticeOutcome.Failed)
        var state = repo.loadState(original)!!
        repeat(5) { i ->
            val outcome = when (i) {
                0 -> repo.submitAutomatic(original, i, PracticeUserAnswer(listOf("B")))
                1 -> repo.skip(original, i, PracticeUserAnswer(uncertain = true))
                2 -> repo.peek(original, i, PracticeUserAnswer(uncertain = true))
                3 -> repo.submitAutomatic(original, i, PracticeUserAnswer(listOf("A"), uncertain = true))
                else -> repo.submitAutomatic(original, i, PracticeUserAnswer(listOf("A")))
            } as SubmitPracticeOutcome.Recorded
            val updated = repo.afterSubmission(state, outcome.answer)!!
            assertEquals(repo.loadState(original), updated)
            state = (repo.advance(original, i, updated) as AdvancePracticeOutcome.Advanced).state
            assertEquals(repo.loadState(original), state)
        }
        assertEquals(2, state.summary.totals.incorrect)
        assertEquals(1, state.summary.skipped)
        assertEquals(2, state.summary.totals.correct)
        assertEquals(listOf(3), state.answers.filter { it.userAnswer.uncertain }.map { it.position })
        val mistake = repo.retryCompleted(original, RetryGroup.MISTAKES).id()
        assertEquals(listOf("q0", "q2"), store.sessions[mistake]!!.questions.map { it.questionId })
        assertTrue(repo.retryCompleted(original, RetryGroup.SKIPPED) is StartPracticeOutcome.Failed)
        val skipped = repo.retryCompleted(original, RetryGroup.SKIPPED, RoundGuard(mistake)).id()
        assertEquals(listOf("q1"), store.sessions[skipped]!!.questions.map { it.questionId })
        bank.addQuestion(qs[0].copy(answers = listOf("B")))
        bank.addQuestion(qs[2].copy(confirmed = false, originalNeedsReview = true, originalReviewReasons = listOf("missing")))
        val revised = repo.retryCompleted(original, RetryGroup.MISTAKES, RoundGuard(skipped)).id()
        val question = store.sessions[revised]!!.questions.single()
        assertEquals("q0", question.questionId)
        assertEquals(listOf("B"), question.answers)
        assertEquals(PracticeRoundCounts(), store.libraryStatsSnapshot("lib").rounds)
        assertEquals(5, store.answers(original).size)
        assertEquals(1, repo.observeOpenRounds("lib").first().size)
    }

    @Test fun switchingToSelfAssessmentDiscardsTheAutomaticConfidenceFlag() = runTest {
        bank.addQuestion(practiceQuestion("q0", type = QuestionTypes.FILL_BLANK, options = emptyList(),
            stem = "填空____", answers = listOf("A")))
        val id = repo.start("lib", PracticeModes.SEQUENTIAL).id()
        assertEquals(QuestionTypes.FILL_BLANK, store.sessions.getValue(id).questions.first().type)
        val reply = repo.submitSelfAssessment(id, 0, PracticeUserAnswer(blankAnswers = listOf("A"),
            uncertain = true), remembered = true) as SubmitPracticeOutcome.Recorded
        assertEquals(PracticeResults.REMEMBERED, reply.answer.result)
        assertFalse(reply.answer.userAnswer.uncertain)
        assertEquals(listOf("A"), reply.answer.userAnswer.blankAnswers)
    }

    @Test fun smartAndSequentialRespectScopeWhenRequestedCountExceedsPool() = runTest {
        val wrong = automaticIncorrect(qs[4], ++clock)
        store.addSession(practiceSession(wrong.answer.sessionId, listOf(qs[4]), status = PracticeStatuses.SUPERSEDED))
        store.addAnswer(wrong.answer, wrong.referenceSnapshot)
        val today = repo.startCustom("lib", PracticePlan(limit = 60, scope = PracticeScope.TODAY)).id()
        assertEquals(listOf("q4"), store.sessions[today]!!.questions.map { it.questionId })
        val plan = PracticePlan(limit = 60, scope = PracticeScope.NEW, mode = PracticeModes.SEQUENTIAL)
        val fresh = repo.startCustom("lib", plan, guard = RoundGuard(today)).id()
        assertEquals(qs.map { it.id } - "q4", store.sessions[fresh]!!.questions.map { it.questionId })
    }
}

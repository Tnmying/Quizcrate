package com.offlinequiz.app.data

import com.offlinequiz.app.model.PracticeAnswerKinds
import com.offlinequiz.app.model.PracticeDraft
import com.offlinequiz.app.model.PracticeEligibility
import com.offlinequiz.app.model.PracticeEligibilityReport
import com.offlinequiz.app.model.PracticeJudge
import com.offlinequiz.app.model.PracticeModes
import com.offlinequiz.app.model.PracticePhases
import com.offlinequiz.app.model.PracticePlan
import com.offlinequiz.app.model.PracticePlanner
import com.offlinequiz.app.model.PracticeScope
import com.offlinequiz.app.model.PracticeStatsCalculator
import com.offlinequiz.app.model.ReviewSchedule
import com.offlinequiz.app.model.shufflingOptions
import com.offlinequiz.app.model.PracticeQuestionSnapshot
import com.offlinequiz.app.model.PracticeRecordedAnswer
import com.offlinequiz.app.model.PracticeResultSummary
import com.offlinequiz.app.model.PracticeResults
import com.offlinequiz.app.model.PracticeSessionRecord
import com.offlinequiz.app.model.PracticeSessionSummary
import com.offlinequiz.app.model.PracticeSources
import com.offlinequiz.app.model.PracticeState
import com.offlinequiz.app.model.PracticeStatuses
import com.offlinequiz.app.model.PracticeUserAnswer
import com.offlinequiz.app.model.QuestionTypes
import com.offlinequiz.app.model.StoredQuestion
import com.offlinequiz.app.model.toPracticeSnapshot
import java.util.UUID
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow

/** A null expected id means the slot must still be empty at commit time. */
data class RoundGuard(val expectedId: String?)
enum class RetryGroup { MISTAKES, SKIPPED }
internal class RoundTooLarge : Exception()

sealed interface StartPracticeOutcome {
    data class Started(
        val sessionId: String,
        val total: Int,
        val initialState: PracticeState? = null
    ) : StartPracticeOutcome
    data class NoEligible(val report: PracticeEligibilityReport) : StartPracticeOutcome
    data class Failed(val message: String) : StartPracticeOutcome
}

sealed interface SubmitPracticeOutcome {
    data class Recorded(
        val answer: PracticeRecordedAnswer,
        val alreadyRecorded: Boolean
    ) : SubmitPracticeOutcome

    data class Rejected(val message: String) : SubmitPracticeOutcome
    data class Failed(val message: String) : SubmitPracticeOutcome
}

sealed interface AdvancePracticeOutcome {
    data class Advanced(val state: PracticeState) : AdvancePracticeOutcome
    data class Failed(val message: String) : AdvancePracticeOutcome
}

/**
 * Starts, resumes and records practice sessions. Answer snapshots are fixed at session creation, so
 * later question edits cannot silently change an existing result or an in-flight session.
 */
class PracticeRepository(
    private val libraryStore: LibraryStore,
    private val practiceStore: PracticeStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() }
) {

    fun observeActiveSession(libraryId: String): Flow<PracticeSessionSummary?> =
        practiceStore.observeActiveSession(libraryId)

    suspend fun activeSession(libraryId: String): PracticeSessionSummary? =
        practiceStore.activeSession(libraryId)

    fun observeOpenRounds(libraryId: String): Flow<List<PracticeSessionSummary>> =
        practiceStore.observeOpenRounds(libraryId)

    suspend fun activeForSource(libraryId: String, source: String): PracticeSessionSummary? =
        practiceStore.activeForSource(libraryId, source)

    fun eligibility(questions: List<StoredQuestion>): PracticeEligibilityReport =
        PracticeEligibility.evaluate(questions)

    suspend fun start(
        libraryId: String,
        mode: String,
        random: Random = Random.Default,
        guard: RoundGuard? = null
    ): StartPracticeOutcome = startSession(
        libraryId = libraryId,
        mode = mode,
        source = PracticeSources.NORMAL,
        restrictTo = null,
        guard = guard,
        random = random
    )

    /**
     * Starts a re-practice round restricted to the displayed questions. Only questions that pass
     * the normal practice eligibility rules right now are included, and their current content is
     * fixed as a snapshot at creation time (same rules as a normal round).
     */
    suspend fun startWrongbook(
        libraryId: String,
        mode: String,
        dueQuestionIds: Collection<String>,
        random: Random = Random.Default,
        guard: RoundGuard? = null
    ): StartPracticeOutcome = startSession(
        libraryId = libraryId,
        mode = mode,
        source = PracticeSources.WRONGBOOK,
        restrictTo = dueQuestionIds.toSet(),
        guard = guard,
        random = random
    )

    suspend fun startCustom(
        libraryId: String,
        plan: PracticePlan,
        visibleIds: Set<String>? = null,
        guard: RoundGuard = RoundGuard(null),
        random: Random = Random.Default
    ): StartPracticeOutcome = startSession(
        libraryId, plan.mode, PracticeSources.CUSTOM, visibleIds, random, guard, plan
    )

    suspend fun retryCompleted(
        sessionId: String,
        group: RetryGroup,
        guard: RoundGuard = RoundGuard(null)
    ): StartPracticeOutcome {
        val previous = loadState(sessionId)?.takeIf {
            it.session.status == PracticeStatuses.COMPLETED && it.session.phase == PracticePhases.COMPLETED
        } ?: return StartPracticeOutcome.Failed("本轮尚未完成或记录已变化")
        val ids = previous.answers.filter { answer ->
            val matches = when (group) {
                RetryGroup.MISTAKES -> answer.result == PracticeResults.INCORRECT || answer.result == PracticeResults.FORGOTTEN
                RetryGroup.SKIPPED -> answer.result == PracticeResults.SKIPPED
            }
            matches && previous.session.questions.getOrNull(answer.position)?.questionId == answer.questionId
        }.mapTo(linkedSetOf()) { it.questionId }
        return startSession(previous.session.libraryId, PracticeModes.SEQUENTIAL, PracticeSources.RETRY,
            ids, Random.Default, guard)
    }

    /** A separate one-question session; does not replace the user's unfinished full round. */
    suspend fun startSingleReview(libraryId: String, questionId: String): StartPracticeOutcome {
        return try {
            val question = libraryStore.question(questionId)
                ?: return StartPracticeOutcome.Failed("题目不存在，请刷新错题本")
            if (question.libraryId != libraryId) return StartPracticeOutcome.Failed("题目不属于当前题库")
            val history = practiceStore.historyForQuestion(libraryId, questionId)
            if (PracticeStatsCalculator.questionStats(question, history).review == null)
                return StartPracticeOutcome.Failed("这道题不在错题本中，请刷新后重试")
            val report = PracticeEligibility.evaluate(listOf(question))
            if (report.eligible.isEmpty()) return StartPracticeOutcome.NoEligible(report)
            val session = createSession(libraryId, PracticeModes.SEQUENTIAL, PracticeSources.SINGLE_REVIEW, report.eligible)
                ?: return StartPracticeOutcome.Failed("复习进度已变化，请刷新")
            StartPracticeOutcome.Started(
                session.id, session.total,
                PracticeState(session, session.currentQuestion, null, emptyList(),
                    PracticeResultSummary.fromAnswers(session.total, emptyList()))
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            StartPracticeOutcome.Failed("创建单题复习失败，请重试")
        }
    }

    private suspend fun startSession(
        libraryId: String,
        mode: String,
        source: String,
        restrictTo: Set<String>?,
        random: Random,
        guard: RoundGuard? = null,
        plan: PracticePlan? = null
    ): StartPracticeOutcome {
        if (mode != PracticeModes.SEQUENTIAL && mode != PracticeModes.RANDOM &&
            !(mode == PracticeModes.SMART && source in setOf(PracticeSources.CUSTOM, PracticeSources.WRONGBOOK))) {
            return StartPracticeOutcome.Failed("未知的练习模式")
        }
        if (plan?.valid == false) return StartPracticeOutcome.Failed("请检查题量和题号范围")
        return try {
            libraryStore.library(libraryId)
                ?: return StartPracticeOutcome.Failed("题库不存在，无法开始练习")
            val candidates = libraryStore.questions(libraryId).let { all ->
                all.filter { it.libraryId == libraryId && (restrictTo == null || it.id in restrictTo) }
            }
            val report = PracticeEligibility.evaluate(candidates)
            if (report.eligible.isEmpty()) return StartPracticeOutcome.NoEligible(report)
            val ordered = when {
                plan != null || mode == PracticeModes.SMART -> {
                    val zone = ZoneId.systemDefault()
                    val today = ReviewSchedule.day(clock(), zone)
                    val stats = if (mode != PracticeModes.SMART && plan?.scope == PracticeScope.ALL)
                        PracticeStatsCalculator.report(report.eligible, emptyList(), zone = zone, today = today)
                    else practiceStore.report(libraryId, report.eligible, zone, today)
                    PracticePlanner(report.eligible, stats, zone).select(
                        plan ?: PracticePlan(limit = report.eligible.size), random
                    )
                }
                mode == PracticeModes.RANDOM -> report.eligible.shuffled(random)
                else -> report.eligible.sortedWith(compareBy({ it.position }, { it.id }))
            }
            if (ordered.isEmpty()) return StartPracticeOutcome.NoEligible(report.copy(eligible = emptyList()))
            val session = createSession(libraryId, mode, source, ordered, guard, plan?.shuffleOptions == true, random)
                ?: return StartPracticeOutcome.Failed("练习进度已变化，请重新确认")
            StartPracticeOutcome.Started(session.id, session.total)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RoundTooLarge) {
            StartPracticeOutcome.Failed(if (source == PracticeSources.CUSTOM) "本轮内容过多，请减少题量或缩小筛选范围"
                else "本轮内容过多，请用自定义练习分批进行")
        } catch (e: Exception) {
            StartPracticeOutcome.Failed("创建练习失败，未写入任何会话")
        }
    }

    private suspend fun createSession(
        libraryId: String,
        mode: String,
        source: String,
        ordered: List<StoredQuestion>,
        guard: RoundGuard? = null,
        shuffle: Boolean = false,
        random: Random = Random.Default
    ): PracticeSessionRecord? {
        val now = clock()
        val session = PracticeSessionRecord(
            id = idFactory(),
            libraryId = libraryId,
            mode = mode,
            status = PracticeStatuses.ACTIVE,
            questions = ordered.map {
                val snapshot = it.toPracticeSnapshot()
                if (shuffle) snapshot.shufflingOptions(random) else snapshot
            },
            currentIndex = 0,
            phase = PracticePhases.ANSWERING,
            draft = PracticeDraft(),
            draftRevision = 0L,
            createdAt = now,
            updatedAt = now,
            completedAt = null,
            source = source
        )
        if (guard == null) practiceStore.createSession(session)
        else if (!practiceStore.createIfUnchanged(session, guard.expectedId)) return null
        return session
    }

    suspend fun loadState(sessionId: String): PracticeState? = readState(sessionId)

    internal suspend fun afterSubmission(previous: PracticeState, recorded: PracticeRecordedAnswer): PracticeState? =
        readState(previous.session.id, previous, recorded)

    private suspend fun readState(
        sessionId: String,
        previous: PracticeState? = null,
        recorded: PracticeRecordedAnswer? = null
    ): PracticeState? {
        return try {
            val session = practiceStore.session(sessionId) ?: return null
            // Submitted positions are immutable. Extend a contiguous prefix only after Room
            // confirms the transition. Recovery, re-entry and conflicting states take the full path.
            if (previous != null && previous.session.id == session.id &&
                previous.session.total == session.total && previous.summary.answered == previous.answers.size) {
                val index = session.currentIndex
                if (recorded != null && session.phase == PracticePhases.FEEDBACK &&
                    index == previous.session.currentIndex && previous.answers.size == index &&
                    recorded.sessionId == session.id && recorded.position == index &&
                    recorded.questionId == session.currentQuestion?.questionId) {
                    return PracticeState(session, session.currentQuestion, recorded,
                        previous.answers + recorded, previous.summary.plusAnswer(recorded))
                }
                if (recorded == null && session.phase != PracticePhases.FEEDBACK &&
                    index == previous.session.currentIndex + 1 && previous.answers.size == index &&
                    previous.feedback?.position == index - 1) {
                    return PracticeState(session, session.currentQuestion, null, previous.answers, previous.summary)
                }
            }
            val answers = practiceStore.answers(sessionId)
            val feedback = if (session.phase == PracticePhases.FEEDBACK) {
                practiceStore.answerAt(sessionId, session.currentIndex)
            } else {
                null
            }
            PracticeState(
                session = session,
                currentQuestion = session.currentQuestion,
                feedback = feedback,
                answers = answers,
                summary = PracticeResultSummary.fromAnswers(session.total, answers)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun submitAutomatic(
        sessionId: String,
        expectedPosition: Int,
        userAnswer: PracticeUserAnswer
    ): SubmitPracticeOutcome {
        val session = loadSession(sessionId) ?: return SubmitPracticeOutcome.Failed("练习会话不存在")
        existingFeedback(session, expectedPosition)?.let { return it }
        val question = validateAnsweringPosition(session, expectedPosition)
            ?: return SubmitPracticeOutcome.Failed("题目状态已变化，请重试")
        if (!PracticeJudge.isAutomaticType(question.type)) {
            return SubmitPracticeOutcome.Rejected("该题需要在展开参考答案后自评")
        }
        val draft = PracticeDraft(
            selectedKeys = userAnswer.selectedKeys,
            blankAnswers = userAnswer.blankAnswers,
            text = userAnswer.text
        )
        if (!PracticeJudge.hasAnswer(question, draft)) {
            return SubmitPracticeOutcome.Rejected("请先作答，或使用“跳过”")
        }
        val correct = PracticeJudge.judge(question, userAnswer)
            ?: return SubmitPracticeOutcome.Rejected("该题型不支持自动判题")
        return record(session, question, expectedPosition, PracticeAnswerKinds.AUTOMATIC,
            if (correct) PracticeResults.CORRECT else PracticeResults.INCORRECT, userAnswer)
    }

    suspend fun submitSelfAssessment(
        sessionId: String,
        expectedPosition: Int,
        userAnswer: PracticeUserAnswer,
        remembered: Boolean
    ): SubmitPracticeOutcome {
        val session = loadSession(sessionId) ?: return SubmitPracticeOutcome.Failed("练习会话不存在")
        existingFeedback(session, expectedPosition)?.let { return it }
        val question = validateAnsweringPosition(session, expectedPosition)
            ?: return SubmitPracticeOutcome.Failed("题目状态已变化，请重试")
        if (question.type != QuestionTypes.FILL_BLANK && question.type != QuestionTypes.SHORT_ANSWER) {
            return SubmitPracticeOutcome.Rejected("该题不支持心中作答自评")
        }
        return record(
            session,
            question,
            expectedPosition,
            PracticeAnswerKinds.SELF_ASSESSMENT,
            if (remembered) PracticeResults.REMEMBERED else PracticeResults.FORGOTTEN,
            userAnswer
        )
    }

    suspend fun peek(
        sessionId: String,
        expectedPosition: Int,
        userAnswer: PracticeUserAnswer
    ): SubmitPracticeOutcome {
        val session = loadSession(sessionId) ?: return SubmitPracticeOutcome.Failed("练习会话不存在")
        existingFeedback(session, expectedPosition)?.let { return it }
        val question = validateAnsweringPosition(session, expectedPosition)
            ?: return SubmitPracticeOutcome.Failed("题目状态已变化，请重试")
        return record(session, question, expectedPosition, PracticeAnswerKinds.PEEKED,
            PracticeResults.FORGOTTEN, userAnswer)
    }

    suspend fun skip(
        sessionId: String,
        expectedPosition: Int,
        userAnswer: PracticeUserAnswer
    ): SubmitPracticeOutcome {
        val session = loadSession(sessionId) ?: return SubmitPracticeOutcome.Failed("练习会话不存在")
        existingFeedback(session, expectedPosition)?.let { return it }
        val question = validateAnsweringPosition(session, expectedPosition)
            ?: return SubmitPracticeOutcome.Failed("题目状态已变化，请重试")
        return record(
            session,
            question,
            expectedPosition,
            PracticeAnswerKinds.SKIPPED,
            PracticeResults.SKIPPED,
            userAnswer
        )
    }

    suspend fun advance(sessionId: String, expectedPosition: Int, previous: PracticeState? = null): AdvancePracticeOutcome {
        return try {
            val session = practiceStore.session(sessionId)
                ?: return AdvancePracticeOutcome.Failed("练习会话不存在")
            if (session.phase != PracticePhases.FEEDBACK || session.currentIndex != expectedPosition) {
                return AdvancePracticeOutcome.Failed("当前不在可前进的反馈状态")
            }
            val completed = expectedPosition + 1 >= session.total
            val nextIndex = if (completed) session.total else expectedPosition + 1
            practiceStore.advanceSession(
                sessionId = sessionId,
                expectedPosition = expectedPosition,
                nextIndex = nextIndex,
                completed = completed,
                now = clock()
            ) ?: return AdvancePracticeOutcome.Failed("进度保存失败，请重试")
            val state = readState(sessionId, previous)
                ?: return AdvancePracticeOutcome.Failed("进度已保存，但读取失败，请重新打开练习")
            AdvancePracticeOutcome.Advanced(state)
        } catch (_: Exception) {
            AdvancePracticeOutcome.Failed("进度保存失败，请重试")
        }
    }

    suspend fun saveDraft(
        sessionId: String,
        position: Int,
        draft: PracticeDraft,
        revision: Long
    ): DraftSaveOutcome {
        return try {
            practiceStore.saveDraft(sessionId, position, draft, revision, clock())
        } catch (_: Exception) {
            DraftSaveOutcome.Failed("草稿保存失败，请重试")
        }
    }

    private suspend fun loadSession(sessionId: String): PracticeSessionRecord? {
        return try {
            practiceStore.session(sessionId)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * A retry after a committed submit (e.g. the UI missed the response) must return the stored
     * answer instead of recording the position a second time.
     */
    private suspend fun existingFeedback(
        session: PracticeSessionRecord,
        expectedPosition: Int
    ): SubmitPracticeOutcome? {
        if (session.phase != PracticePhases.FEEDBACK || session.currentIndex != expectedPosition) {
            return null
        }
        val existing = practiceStore.answerAt(session.id, expectedPosition) ?: return null
        return SubmitPracticeOutcome.Recorded(existing, alreadyRecorded = true)
    }

    private fun validateAnsweringPosition(
        session: PracticeSessionRecord,
        expectedPosition: Int
    ): PracticeQuestionSnapshot? {
        if (session.status != PracticeStatuses.ACTIVE) return null
        if (session.phase != PracticePhases.ANSWERING) return null
        if (session.currentIndex != expectedPosition) return null
        return session.questions.getOrNull(expectedPosition)
    }

    private suspend fun record(
        session: PracticeSessionRecord,
        question: PracticeQuestionSnapshot,
        position: Int,
        kind: String,
        result: String,
        userAnswer: PracticeUserAnswer
    ): SubmitPracticeOutcome {
        val now = clock()
        val answer = PracticeRecordedAnswer(
            id = idFactory(),
            sessionId = session.id,
            questionId = question.questionId,
            position = position,
            kind = kind,
            result = result,
            userAnswer = if (kind == PracticeAnswerKinds.AUTOMATIC) userAnswer else userAnswer.copy(uncertain = false),
            submittedAt = now
        )
        return try {
            val stored = practiceStore.submitAnswer(
                sessionId = session.id,
                expectedPosition = position,
                answer = answer,
                referenceSnapshotJson = PracticeJson.encodeQuestions(listOf(question))
            ) ?: return SubmitPracticeOutcome.Failed("提交失败，当前题目状态已变化")
            SubmitPracticeOutcome.Recorded(stored.answer, stored.alreadyRecorded)
        } catch (_: Exception) {
            SubmitPracticeOutcome.Failed("保存作答失败，输入已保留，请重试")
        }
    }
}

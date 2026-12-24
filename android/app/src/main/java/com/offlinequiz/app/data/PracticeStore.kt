package com.offlinequiz.app.data

import com.offlinequiz.app.model.PracticeDraft
import com.offlinequiz.app.model.PracticeHistoryEntry
import com.offlinequiz.app.model.PracticeRecordedAnswer
import com.offlinequiz.app.model.PracticeSessionRecord
import com.offlinequiz.app.model.PracticeSessionSummary
import com.offlinequiz.app.model.PracticeStatsSnapshot
import com.offlinequiz.app.model.PracticeStatsCalculator
import com.offlinequiz.app.model.PracticeContentVersion
import com.offlinequiz.app.model.PracticeLibraryReport
import com.offlinequiz.app.model.ReviewSchedule
import com.offlinequiz.app.model.StoredQuestion
import java.lang.ref.WeakReference
import java.time.ZoneId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

data class PracticeSubmitResult(
    val answer: PracticeRecordedAnswer,
    val alreadyRecorded: Boolean
)

sealed interface DraftSaveOutcome {
    data object Saved : DraftSaveOutcome
    data object Stale : DraftSaveOutcome
    data class Failed(val message: String) : DraftSaveOutcome
}

interface PracticeStore {
    /** Answers and completed-round counts read at one database boundary. */
    suspend fun libraryStatsSnapshot(libraryId: String): PracticeStatsSnapshot
    suspend fun report(
        libraryId: String, questions: List<StoredQuestion>,
        zone: ZoneId = ZoneId.systemDefault(), today: Long = ReviewSchedule.today(zone)
    ): PracticeLibraryReport {
        val snapshot = libraryStatsSnapshot(libraryId)
        return PracticeStatsCalculator.report(questions, snapshot.history, snapshot.rounds, zone, today)
            .copy(lastRoundId = snapshot.lastRoundId)
    }
    fun observeActiveSession(libraryId: String): Flow<PracticeSessionSummary?>
    suspend fun activeSession(libraryId: String): PracticeSessionSummary?
    fun observeOpenRounds(libraryId: String): Flow<List<PracticeSessionSummary>> =
        observeActiveSession(libraryId).map { listOfNotNull(it) }
    suspend fun activeForSource(libraryId: String, source: String): PracticeSessionSummary? =
        activeSession(libraryId)?.takeIf { it.source == source }
    suspend fun createSession(session: PracticeSessionRecord)
    suspend fun createIfUnchanged(session: PracticeSessionRecord, expectedId: String?): Boolean {
        if (activeForSource(session.libraryId, session.source)?.id != expectedId) return false
        createSession(session)
        return true
    }
    suspend fun session(id: String): PracticeSessionRecord?
    suspend fun answers(sessionId: String): List<PracticeRecordedAnswer>
    suspend fun answerAt(sessionId: String, position: Int): PracticeRecordedAnswer?
    suspend fun submitAnswer(
        sessionId: String,
        expectedPosition: Int,
        answer: PracticeRecordedAnswer,
        referenceSnapshotJson: String
    ): PracticeSubmitResult?

    suspend fun advanceSession(
        sessionId: String,
        expectedPosition: Int,
        nextIndex: Int,
        completed: Boolean,
        now: Long
    ): PracticeSessionRecord?

    suspend fun saveDraft(
        sessionId: String,
        position: Int,
        draft: PracticeDraft,
        revision: Long,
        now: Long
    ): DraftSaveOutcome

    /** Submitted answers of one library (all session states) for statistics and wrongbook. */
    suspend fun historyForLibrary(libraryId: String): List<PracticeHistoryEntry>

    /** Submitted answers of one question, used by the per-question history screen. */
    suspend fun historyForQuestion(libraryId: String, questionId: String): List<PracticeHistoryEntry>
}

class RoomPracticeStore(private val dao: PracticeDao) : PracticeStore {

    override suspend fun report(
        libraryId: String, questions: List<StoredQuestion>, zone: ZoneId, today: Long
    ): PracticeLibraryReport {
        val stats = PracticeStatsCalculator.Accumulator(questions, zone, today)
        val context = currentCoroutineContext()
        val (rounds, lastRoundId) = dao.readReport(libraryId) { rows ->
            val id = rows.getColumnIndexOrThrow("questionId")
            val kind = rows.getColumnIndexOrThrow("kind")
            val result = rows.getColumnIndexOrThrow("result")
            val time = rows.getColumnIndexOrThrow("submittedAt")
            val user = rows.getColumnIndexOrThrow("userAnswerJson")
            val snapshot = rows.getColumnIndexOrThrow("referenceSnapshotJson")
            // Most consecutive answers of one question share the exact same frozen reference.
            var previous: String? = null
            var version: String? = null
            while (rows.moveToNext()) {
                context.ensureActive()
                val questionId = rows.getString(id)
                val included = stats.includes(questionId)
                val raw = if (included) rows.getString(snapshot) else null
                if (raw != previous) {
                    previous = raw
                    version = raw?.let { PracticeJson.decodeQuestions(it).firstOrNull() }
                        ?.let(PracticeContentVersion::canonical)
                }
                val userJson = if (included) rows.getString(user) else ""
                val uncertain = "uncertain" in userJson && PracticeJson.decodeUserAnswer(userJson).uncertain
                stats.record(PracticeStatsCalculator.Signal(questionId, rows.getString(kind), rows.getString(result),
                    rows.getLong(time), uncertain, version))
            }
        }
        return stats.finish(rounds).copy(lastRoundId = lastRoundId)
    }

    override suspend fun libraryStatsSnapshot(libraryId: String): PracticeStatsSnapshot {
        val rows = dao.libraryStatsRows(libraryId)
        return PracticeStatsSnapshot(rows.history.map { it.toHistoryEntry() }, rows.rounds, rows.lastRoundId)
    }

    override fun observeActiveSession(libraryId: String): Flow<PracticeSessionSummary?> =
        observeOpenRounds(libraryId).map { it.firstOrNull() }

    override fun observeOpenRounds(libraryId: String): Flow<List<PracticeSessionSummary>> =
        dao.observeOpenRounds(libraryId).map { rows -> rows.map { it.toSummary() } }.flowOn(Dispatchers.Default)

    override suspend fun activeSession(libraryId: String): PracticeSessionSummary? =
        dao.activeSession(libraryId)?.toSummary()

    override suspend fun activeForSource(libraryId: String, source: String): PracticeSessionSummary? =
        dao.openRounds(libraryId).firstOrNull { it.source == source }?.toSummary()

    override suspend fun createIfUnchanged(session: PracticeSessionRecord, expectedId: String?): Boolean =
        dao.createIfUnchanged(session.checkedEntity(), expectedId)

    override suspend fun createSession(session: PracticeSessionRecord) {
        dao.createSessionWithSupersede(session.checkedEntity())
    }

    // Snapshots can be read in chunks, but list views still fetch the complete ID array.
    // Check before the transaction so an unreadable round never replaces existing work.
    private fun PracticeSessionRecord.checkedEntity(): PracticeSessionEntity = toEntity(checkSize = true).also {
        if (it.questionOrderJson.toByteArray().size > 1024 * 1024) throw RoundTooLarge()
    }

    // Snapshots and session identity never change. Reuse the list as long as the screen owns
    // it, but always read progress from Room. Reset/deletion must invalidate even a live copy.
    private class FrozenRound(session: PracticeSessionRecord) {
        val id = session.id
        val metadata = session.copy(questions = emptyList(), draft = PracticeDraft())
        val questions = WeakReference(session.questions)
    }
    @Volatile private var recent: FrozenRound? = null

    private fun cachedRound(id: String): PracticeSessionRecord? {
        val cache = recent?.takeIf { it.id == id } ?: return null
        return cache.metadata.copy(questions = cache.questions.get() ?: return null)
    }

    override suspend fun session(id: String): PracticeSessionRecord? {
        val cached = cachedRound(id)
        return if (cached == null) loadFull(id) else dao.progress(id)?.applyTo(cached)
    }

    private suspend fun loadFull(id: String): PracticeSessionRecord? {
        val row = dao.session(id) ?: return null
        return withContext(Dispatchers.Default) { row.toModel() }.also { recent = FrozenRound(it) }
    }

    private fun PracticeProgress.applyTo(cached: PracticeSessionRecord) = cached.copy(
        status = status, currentIndex = currentIndex, phase = phase, draft = PracticeJson.decodeDraft(draftJson),
        draftRevision = draftRevision, updatedAt = updatedAt, completedAt = completedAt
    )

    override suspend fun answers(sessionId: String): List<PracticeRecordedAnswer> =
        dao.answers(sessionId).map { it.toModel() }

    override suspend fun answerAt(sessionId: String, position: Int): PracticeRecordedAnswer? =
        dao.answerAt(sessionId, position)?.toModel()

    override suspend fun submitAnswer(
        sessionId: String,
        expectedPosition: Int,
        answer: PracticeRecordedAnswer,
        referenceSnapshotJson: String
    ): PracticeSubmitResult? {
        val entity = PracticeAnswerEntity(
            id = answer.id,
            sessionId = sessionId,
            questionId = answer.questionId,
            position = expectedPosition,
            kind = answer.kind,
            userAnswerJson = PracticeJson.encodeUserAnswer(answer.userAnswer),
            result = answer.result,
            referenceSnapshotJson = referenceSnapshotJson,
            idempotencyKey = "$sessionId:$expectedPosition",
            submittedAt = answer.submittedAt
        )
        val row = dao.submitAnswerAndSetFeedback(sessionId, expectedPosition, entity) ?: return null
        return PracticeSubmitResult(row.answer.toModel(), row.alreadyRecorded)
    }

    override suspend fun advanceSession(
        sessionId: String,
        expectedPosition: Int,
        nextIndex: Int,
        completed: Boolean,
        now: Long
    ): PracticeSessionRecord? {
        val cached = cachedRound(sessionId)
        val changed = dao.advanceSession(sessionId, expectedPosition, nextIndex, completed, now) ?: return null
        return if (cached == null) loadFull(sessionId) else changed.applyTo(cached)
    }

    override suspend fun saveDraft(
        sessionId: String,
        position: Int,
        draft: PracticeDraft,
        revision: Long,
        now: Long
    ): DraftSaveOutcome {
        return try {
            val updated = dao.updateDraft(
                sessionId = sessionId,
                position = position,
                draftJson = PracticeJson.encodeDraft(draft),
                revision = revision,
                now = now
            )
            if (updated == 1) DraftSaveOutcome.Saved else DraftSaveOutcome.Stale
        } catch (e: Exception) {
            DraftSaveOutcome.Failed("草稿保存失败，请重试")
        }
    }

    override suspend fun historyForLibrary(libraryId: String): List<PracticeHistoryEntry> =
        dao.historyForLibrary(libraryId).map { it.toHistoryEntry() }

    override suspend fun historyForQuestion(
        libraryId: String,
        questionId: String
    ): List<PracticeHistoryEntry> =
        dao.historyForQuestion(libraryId, questionId).map { it.toHistoryEntry() }
}

fun PracticeSessionEntity.toModel(): PracticeSessionRecord = PracticeSessionRecord(
    id = id,
    libraryId = libraryId,
    mode = mode,
    status = status,
    questions = PracticeJson.decodeQuestions(questionsJson),
    currentIndex = currentIndex,
    phase = phase,
    draft = PracticeJson.decodeDraft(draftJson),
    draftRevision = draftRevision,
    createdAt = createdAt,
    updatedAt = updatedAt,
    completedAt = completedAt,
    source = source
)

fun PracticeSessionRecord.toEntity(checkSize: Boolean = false): PracticeSessionEntity = PracticeSessionEntity(
    id = id,
    libraryId = libraryId,
    mode = mode,
    status = status,
    questionOrderJson = QuizJson.encodeStrings(questions.map { it.questionId }),
    questionsJson = PracticeJson.encodeQuestions(questions, checkSize),
    currentIndex = currentIndex,
    phase = phase,
    draftJson = PracticeJson.encodeDraft(draft),
    draftRevision = draftRevision,
    createdAt = createdAt,
    updatedAt = updatedAt,
    completedAt = completedAt,
    source = source
)

fun PracticeAnswerEntity.toModel(): PracticeRecordedAnswer = PracticeRecordedAnswer(
    id = id,
    sessionId = sessionId,
    questionId = questionId,
    position = position,
    kind = kind,
    result = result,
    userAnswer = PracticeJson.decodeUserAnswer(userAnswerJson),
    submittedAt = submittedAt
)

private fun PracticeHistoryRow.toHistoryEntry(): PracticeHistoryEntry = PracticeHistoryEntry(
    answer = answer.toModel(),
    referenceSnapshot = PracticeJson.decodeQuestions(answer.referenceSnapshotJson).firstOrNull(),
    sessionSource = sessionSource
)

private fun ActiveSessionRow.toSummary(): PracticeSessionSummary {
    val total = QuizJson.decodeStrings(questionOrderJson).size
    return PracticeSessionSummary(
        id = id,
        libraryId = libraryId,
        mode = mode,
        status = status,
        total = total,
        currentIndex = currentIndex,
        phase = phase,
        answeredCount = answeredCount,
        createdAt = createdAt,
        updatedAt = updatedAt,
        source = source
    )
}

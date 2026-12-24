package com.offlinequiz.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.offlinequiz.app.data.LibraryEntity
import com.offlinequiz.app.data.BackupRows
import com.offlinequiz.app.data.PracticeAnswerEntity
import com.offlinequiz.app.data.PracticeJson
import com.offlinequiz.app.data.PracticeSessionEntity
import com.offlinequiz.app.data.QuizDatabase
import com.offlinequiz.app.data.QuizJson
import com.offlinequiz.app.data.RoomPracticeStore
import com.offlinequiz.app.data.RoundTooLarge
import com.offlinequiz.app.data.toModel
import com.offlinequiz.app.data.PracticeRepository
import com.offlinequiz.app.data.RoomLibraryStore
import com.offlinequiz.app.data.AdvancePracticeOutcome
import com.offlinequiz.app.data.SubmitPracticeOutcome
import com.offlinequiz.app.model.QuizOption
import com.offlinequiz.app.model.PracticeResultSummary
import kotlinx.coroutines.flow.first
import com.offlinequiz.app.model.PracticeAnswerKinds
import com.offlinequiz.app.model.PracticeDraft
import com.offlinequiz.app.model.PracticePhases
import com.offlinequiz.app.model.PracticeQuestionSnapshot
import com.offlinequiz.app.model.PracticeResults
import com.offlinequiz.app.model.PracticeSources
import com.offlinequiz.app.model.PracticeStatuses
import com.offlinequiz.app.model.PracticeUserAnswer
import com.offlinequiz.app.model.QuestionTypes
import com.offlinequiz.app.model.PracticeStatsCalculator
import com.offlinequiz.app.model.StoredQuestion
import com.offlinequiz.app.model.toPracticeSnapshot
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-only SQL checks for 03B. The JVM tests use in-memory fakes and cannot prove the JOIN,
 * ORDER BY or the new `source` column; those are verified here on a real SQLite database.
 */
@RunWith(AndroidJUnit4::class)
class PracticeStatsDatabaseTest {

    private lateinit var database: QuizDatabase
    private lateinit var store: RoomPracticeStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, QuizDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = RoomPracticeStore(database.practiceDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun historyIncludesSupersededSessionsAndIsolatesLibraries() = runBlocking {
        insertLibrary("lib-a")
        insertLibrary("lib-b")
        database.practiceDao().insertSession(session("s-old", "lib-a", PracticeStatuses.SUPERSEDED))
        database.practiceDao().insertSession(session("s-active", "lib-a", PracticeStatuses.ACTIVE))
        database.practiceDao().insertSession(session("s-b", "lib-b", PracticeStatuses.ACTIVE))
        database.practiceDao().insertAnswer(answer("a-old", "s-old", 1, PracticeResults.INCORRECT))
        database.practiceDao().insertAnswer(answer("a-new", "s-active", 2, PracticeResults.CORRECT))
        database.practiceDao().insertAnswer(answer("a-b", "s-b", 3, PracticeResults.INCORRECT))

        val historyA = store.historyForLibrary("lib-a")
        assertEquals("superseded session answers stay in history", 2, historyA.size)
        assertEquals(listOf(PracticeResults.INCORRECT, PracticeResults.CORRECT), historyA.map { it.answer.result })
        assertNotNull("the reference snapshot must be decoded for history", historyA[0].referenceSnapshot)
        assertEquals(PracticeSources.NORMAL, historyA[0].sessionSource)

        val historyB = store.historyForLibrary("lib-b")
        assertEquals(1, historyB.size)
        assertEquals("a-b", historyB.single().answer.id)
    }

    @Test
    fun historyForQuestionFiltersAndOrdersBySubmissionTime() = runBlocking {
        insertLibrary("lib-a")
        database.practiceDao().insertSession(session("s1", "lib-a", PracticeStatuses.ACTIVE))
        database.practiceDao().insertSession(session("s2", "lib-a", PracticeStatuses.SUPERSEDED))
        database.practiceDao().insertAnswer(answer("first", "s1", 1, PracticeResults.INCORRECT, questionId = "q-1", position = 0))
        database.practiceDao().insertAnswer(answer("second", "s2", 2, PracticeResults.CORRECT, questionId = "q-1", position = 0))
        database.practiceDao().insertAnswer(answer("other", "s2", 3, PracticeResults.CORRECT, questionId = "q-2", position = 1))

        val history = store.historyForQuestion("lib-a", "q-1")
        assertEquals(listOf("first", "second"), history.map { it.answer.id })
        assertTrue(history.all { it.answer.questionId == "q-1" })
    }

    @Test
    fun sessionSourceIsPersistedAndExposedByTheSummary() = runBlocking {
        insertLibrary("lib-a")
        database.practiceDao().insertSession(
            session("s-wrongbook", "lib-a", PracticeStatuses.ACTIVE, source = PracticeSources.WRONGBOOK)
        )

        val restored = store.session("s-wrongbook")
        assertNotNull(restored)
        assertEquals(PracticeSources.WRONGBOOK, restored!!.source)

        val active = store.activeSession("lib-a")
        assertNotNull(active)
        assertEquals(PracticeSources.WRONGBOOK, active!!.source)
    }

    @Test
    fun defaultSourceForNewRowsIsNormal() = runBlocking {
        insertLibrary("lib-a")
        database.practiceDao().insertSession(session("s-default", "lib-a", PracticeStatuses.ACTIVE))
        val restored = store.session("s-default")
        assertNotNull(restored)
        assertEquals(PracticeSources.NORMAL, restored!!.source)
    }

    @Test
    fun statsSnapshotCountsCompletedRoundsSeparatelyAndKeepsSkippedHistory() = runBlocking {
        insertLibrary("lib-a")
        insertLibrary("lib-b")
        val normal = session("normal", "lib-a", PracticeStatuses.COMPLETED).copy(
            phase = PracticePhases.COMPLETED, currentIndex = 1, completedAt = 10L)
        database.practiceDao().insertSession(normal)
        database.practiceDao().insertSession(normal.copy(id = "wrong", source = PracticeSources.WRONGBOOK))
        database.practiceDao().insertSession(session("active", "lib-a", PracticeStatuses.ACTIVE))
        database.practiceDao().insertSession(normal.copy(id = "superseded", status = PracticeStatuses.SUPERSEDED))
        database.practiceDao().insertSession(normal.copy(id = "no-time", completedAt = null))
        database.practiceDao().insertSession(normal.copy(id = "other", libraryId = "lib-b"))
        database.practiceDao().insertAnswer(answer("skip", "normal", 2, PracticeResults.SKIPPED).copy(kind = PracticeAnswerKinds.SKIPPED))
        database.practiceDao().insertAnswer(answer("wrong-answer", "active", 3, PracticeResults.INCORRECT))
        val snapshot = store.libraryStatsSnapshot("lib-a")
        assertEquals(com.offlinequiz.app.model.PracticeRoundCounts(1, 1), snapshot.rounds)
        assertEquals(2, snapshot.history.size)
        assertEquals(PracticeResults.SKIPPED, snapshot.history.first().answer.result)
        assertEquals(1, store.libraryStatsSnapshot("lib-b").rounds.normalCompleted)
        assertTrue(store.libraryStatsSnapshot("lib-b").history.isEmpty())
    }

    @Test
    fun independentRoundsRejectStaleConfirmationsWithoutReplacingOtherDrafts() = runBlocking {
        insertLibrary("lib-a")
        val dao = database.practiceDao()
        val sources = listOf(PracticeSources.NORMAL, PracticeSources.WRONGBOOK, PracticeSources.CUSTOM, PracticeSources.RETRY)
        sources.forEachIndexed { i, source ->
            val row = session("slot-$i", "lib-a", PracticeStatuses.ACTIVE, source).copy(
                draftJson = PracticeJson.encodeDraft(PracticeDraft(listOf("B"), uncertain = true)),
                updatedAt = 100L + i
            )
            assertTrue(dao.createIfUnchanged(row, null))
            assertEquals(false, dao.createIfUnchanged(row.copy(id = "unexpected-$i"), null))
        }
        assertEquals(sources.reversed(), store.observeOpenRounds("lib-a").first().map { it.source })
        assertEquals("slot-3", store.activeSession("lib-a")!!.id)
        val newRound = session("new", "lib-a", PracticeStatuses.ACTIVE, PracticeSources.WRONGBOOK)
        assertEquals(false, dao.createIfUnchanged(newRound, "slot-0"))
        assertTrue(dao.createIfUnchanged(newRound, "slot-1"))
        assertEquals(false, dao.createIfUnchanged(newRound.copy(id = "late"), "slot-1"))
        assertEquals(PracticeStatuses.SUPERSEDED, dao.session("slot-1")!!.status)
        for (slot in listOf(0, 2, 3)) {
            val kept = store.session("slot-$slot")!!
            assertEquals(PracticeStatuses.ACTIVE, kept.status)
            assertTrue(kept.draft.uncertain)
            assertEquals(listOf("B"), kept.draft.selectedKeys)
        }
        assertEquals(4, dao.openRounds("lib-a").size)
    }

    @Test
    fun oversizedRoundIsRejectedBeforeItCanReplaceADraft() = runBlocking {
        insertLibrary("lib-a")
        val original = session("kept", "lib-a", PracticeStatuses.ACTIVE, PracticeSources.CUSTOM)
            .toModel().copy(draft = PracticeDraft(listOf("A"), uncertain = true))
        store.createSession(original)
        val large = original.copy(id = "oversized", questions = listOf(question().copy(stem = "题".repeat(650_000))))
        val failure = runCatching { store.createIfUnchanged(large, original.id) }.exceptionOrNull()
        assertTrue(failure is RoundTooLarge)
        assertEquals(original, RoomPracticeStore(database.practiceDao()).session(original.id))
        assertEquals(null, database.practiceDao().session(large.id))
    }

    @Test
    fun streamedReportAgreesWithFullHistoryAcrossWindowsVersionsAndFilters() = runBlocking {
        insertLibrary("lib-a")
        val options = listOf(QuizOption("A", "甲"), QuizOption("B", "乙"))
        val bank = List(6) { i ->
            val stem = "第$i 题 " + "测试内容".repeat(15)
            StoredQuestion(
                id = "q-$i", libraryId = "lib-a", position = i, type = QuestionTypes.SINGLE_CHOICE,
                originalNumber = "$i", numberValue = i, sectionTitle = null, stem = stem,
                stemWithAnswer = stem, originalSentence = null, referenceAnswer = null, optionRawText = null,
                options = options, answers = listOf("A"), acceptableAnswers = emptyList(), sourcePages = emptyList(),
                sourceLines = emptyList(), blanks = emptyList(), learningBlankCount = 0, originalReviewReasons = emptyList(),
                originalNeedsReview = false, originalStem = stem, originalOptions = options, originalAnswers = listOf("A"),
                originalBlanks = emptyList(), confirmed = true, confirmedAt = 1L, editedAt = null
            )
        }
        val questions = bank.map { it.toPracticeSnapshot() }
        val earlier = questions.mapIndexed { i, q -> if (i == 3) q.copy(answers = listOf("B")) else q }
        val original = session("base", "lib-a", PracticeStatuses.COMPLETED).copy(
            currentIndex = bank.size, phase = PracticePhases.COMPLETED, questionOrderJson = QuizJson.encodeStrings(bank.map { it.id }),
            questionsJson = PracticeJson.encodeQuestions(questions)
        )
        val revised = original.copy(questionsJson = PracticeJson.encodeQuestions(earlier))
        val snapshots = questions.map { PracticeJson.encodeQuestions(listOf(it)) }
        val old = PracticeJson.encodeQuestions(listOf(earlier[3]))
        val sessions = List(1000) { d ->
            val time = d * 86_400_000L + 1000
            (if (d < 500) revised else original).copy(id = "s-$d", completedAt = time, updatedAt = time)
        }
        val answers = sessions.flatMapIndexed { d, round ->
            questions.mapIndexed { i, q ->
                val (kind, result) = when {
                    i == 2 -> PracticeAnswerKinds.SKIPPED to PracticeResults.SKIPPED
                    i == 4 -> PracticeAnswerKinds.PEEKED to PracticeResults.FORGOTTEN
                    (i == 1 && d % 5 == 0) || (i == 3 && d < 500) -> PracticeAnswerKinds.AUTOMATIC to PracticeResults.INCORRECT
                    else -> PracticeAnswerKinds.AUTOMATIC to PracticeResults.CORRECT
                }
                val selected = when {
                    kind != PracticeAnswerKinds.AUTOMATIC -> emptyList()
                    i == 1 && result == PracticeResults.INCORRECT -> listOf("B")
                    else -> listOf("A")
                }
                val user = PracticeUserAnswer(selectedKeys = selected, uncertain = i == 0 && d == 999)
                answer("a-$d-$i", round.id, round.updatedAt, result, q.questionId, i).copy(
                    kind = kind, userAnswerJson = PracticeJson.encodeUserAnswer(user),
                    referenceSnapshotJson = if (d < 500 && i == 3) old else snapshots[i]
                )
            }
        }
        database.backupDao().insertAll(BackupRows(emptyList(), emptyList(), sessions.reversed(), answers.reversed()))
        val zone = ZoneId.of("UTC")
        val start = android.os.SystemClock.elapsedRealtime()
        val streamed = store.report("lib-a", bank, zone, 1000)
        val read = android.os.SystemClock.elapsedRealtime()
        val all = store.libraryStatsSnapshot("lib-a")
        val expected = PracticeStatsCalculator.report(bank, all.history, all.rounds, zone, 1000).copy(lastRoundId = all.lastRoundId)
        val end = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i("QuizPracticeTest", "6000 answers, cursor=${read-start}ms full=${end-read}ms")
        assertEquals(expected, streamed)
        assertEquals(5000, streamed.overview.practiceCount)
        assertEquals(1000, streamed.overview.skipped)
        assertEquals(1000, streamed.overview.rounds.normalCompleted)
        assertEquals("s-999", streamed.lastRoundId)
        assertTrue(streamed.questions[0].review!!.uncertain)
        assertTrue(streamed.questions[3].contentChanged)
        assertEquals(500, streamed.questions[3].currentAttempts)
        val subset = bank.filterIndexed { i, _ -> i % 2 == 0 }
        assertEquals(PracticeStatsCalculator.report(subset, all.history, all.rounds, zone, 1000)
            .copy(lastRoundId = all.lastRoundId), store.report("lib-a", subset, zone, 1000))
    }

    @Test
    fun multiMegabyteRoundSurvivesColdReadAnswerAndBackupWithoutSplittingUnicode() = runBlocking {
        insertLibrary("lib-a")
        val first = question().copy(type = QuestionTypes.SINGLE_CHOICE, answers = listOf("A"),
            options = listOf(QuizOption("A", "甲"), QuizOption("B", "乙")), optionOrder = listOf("B", "A"))
        val bank = List(4000) { i ->
            first.copy(position = i, questionId = "q-$i", stem = "第$i 题" + "汉字📝标点，𠮷".repeat(16))
        }
        val round = session("big", "lib-a", PracticeStatuses.ACTIVE).toModel().copy(questions = bank)
        assertTrue(store.createIfUnchanged(round, null))
        val dao = database.practiceDao()
        assertTrue(dao.sessionRow("big")!!.questionsJson.isEmpty())
        assertEquals(4000, store.activeSession("lib-a")!!.total)
        val repo = PracticeRepository(RoomLibraryStore(database.libraryDao()), store)
        val state = repo.loadState("big")!!
        assertEquals(bank, state.session.questions)
        val sent = repo.submitAutomatic("big", 0, PracticeUserAnswer(listOf("A"))) as SubmitPracticeOutcome.Recorded
        val marked = repo.afterSubmission(state, sent.answer)!!
        val next = (repo.advance("big", 0, marked) as AdvancePracticeOutcome.Advanced).state
        assertEquals(1, next.session.currentIndex)
        assertEquals(next.session, RoomPracticeStore(dao).session("big"))
        val saved = database.backupDao().readAll().sessions.single()
        assertTrue(saved.questionsJson.toByteArray().size > 2 * 1024 * 1024)
        assertEquals(next.session, saved.toModel())
    }

    @Test
    fun longRoundReusesSnapshotsAndAgreesWithFullReadAfterEveryTransition() = runBlocking {
        insertLibrary("lib-a")
        val dao = database.practiceDao()
        val first = question().copy(type = QuestionTypes.SINGLE_CHOICE, answers = listOf("A"),
            options = listOf(QuizOption("A", "甲"), QuizOption("B", "乙")), optionOrder = listOf("B", "A"))
        val bank = List(600) { first.copy(position = it, questionId = "q-$it", stem = "题$it") }
        val original = session("s", "lib-a", PracticeStatuses.ACTIVE, PracticeSources.CUSTOM).toModel().copy(questions = bank)
        store.createSession(original)
        val repo = PracticeRepository(RoomLibraryStore(database.libraryDao()), store)
        var state = repo.loadState("s")!!
        val initial = state.session.questions
        val encoded = dao.session("s")!!.questionsJson
        repeat(12) { i ->
            val submitted = when (i % 3) {
                0 -> repo.submitAutomatic("s", i, PracticeUserAnswer(listOf("A"), uncertain = true))
                1 -> repo.submitAutomatic("s", i, PracticeUserAnswer(listOf("B")))
                else -> repo.skip("s", i, PracticeUserAnswer())
            } as SubmitPracticeOutcome.Recorded
            val after = repo.afterSubmission(state, submitted.answer)!!
            assertTrue(after.session.questions === initial)
            assertEquals(PracticeResultSummary.fromAnswers(600, store.answers("s")), after.summary)
            state = (repo.advance("s", i, after) as AdvancePracticeOutcome.Advanced).state
            assertEquals(i + 1, state.session.currentIndex)
            assertEquals(after.answers, state.answers)
            assertTrue(state.session.questions === initial)
        }
        assertEquals(encoded, dao.session("s")!!.questionsJson)
        assertEquals(state.session, RoomPracticeStore(dao).session("s"))
        assertEquals(4, state.summary.skipped)
        assertEquals(4, state.summary.automaticIncorrect)
        assertEquals(4, state.answers.count { it.userAnswer.uncertain })
    }

    @Test
    fun latestReviewableResultDoesNotGetReplacedByItsOwnRetryOrSingleQuestion() = runBlocking {
        insertLibrary("lib-a")
        val dao = database.practiceDao()
        val sources = listOf(PracticeSources.NORMAL, PracticeSources.WRONGBOOK, PracticeSources.CUSTOM,
            PracticeSources.RETRY, PracticeSources.SINGLE_REVIEW)
        for ((index, source) in sources.withIndex()) {
            dao.insertSession(session("s$index", "lib-a", PracticeStatuses.COMPLETED, source)
                .copy(completedAt = index + 1L, currentIndex = 1, phase = PracticePhases.COMPLETED))
            assertEquals("s${index.coerceAtMost(2)}", store.libraryStatsSnapshot("lib-a").lastRoundId)
        }
        assertEquals(1, dao.completedRoundCounts("lib-a").normalCompleted)
        assertEquals(1, dao.completedRoundCounts("lib-a").wrongbookCompleted)
        assertEquals(null, dao.lastRoundId("other"))
    }

    private suspend fun insertLibrary(id: String) {
        database.libraryDao().insertLibrary(
            LibraryEntity(
                id = id,
                name = "题库 $id",
                createdAt = 1L,
                updatedAt = 1L,
                sourceFileName = "demo.pdf",
                sourcePageCount = 1,
                pdfRelativePath = "libraries/$id/source.pdf",
                schemaVersion = QuizDatabase.VERSION
            )
        )
    }

    private fun question(questionId: String = "q-1"): PracticeQuestionSnapshot = PracticeQuestionSnapshot(
        questionId = questionId,
        libraryId = "lib-a",
        position = 0,
        type = QuestionTypes.SINGLE_CHOICE,
        originalNumber = "1",
        stem = "题干",
        options = emptyList(),
        answers = listOf("A"),
        acceptableAnswers = emptyList(),
        referenceAnswer = null,
        editedAt = null
    )

    @Test
    fun isolatedSingleReviewKeepsRegularSessionAndStaysOutOfRoundCounts() = runBlocking {
        insertLibrary("lib-a")
        val regular = session("regular", "lib-a", PracticeStatuses.ACTIVE).copy(
            draftJson = PracticeJson.encodeDraft(PracticeDraft(selectedKeys = listOf("B"))))
        database.practiceDao().createSessionWithSupersede(regular)
        database.practiceDao().createSessionWithSupersede(
            session("single-1", "lib-a", PracticeStatuses.ACTIVE, PracticeSources.SINGLE_REVIEW).copy(updatedAt = 10))
        database.practiceDao().createSessionWithSupersede(
            session("single-2", "lib-a", PracticeStatuses.ACTIVE, PracticeSources.SINGLE_REVIEW).copy(updatedAt = 20))
        assertEquals(regular, database.practiceDao().session("regular"))
        assertEquals("regular", database.practiceDao().activeSession("lib-a")!!.id)
        assertEquals(PracticeStatuses.SUPERSEDED, database.practiceDao().session("single-1")!!.status)
        database.practiceDao().updateSession(database.practiceDao().session("single-2")!!.copy(
            status = PracticeStatuses.COMPLETED, phase = PracticePhases.COMPLETED, currentIndex = 1, completedAt = 30))
        assertEquals(0, database.practiceDao().completedRoundCounts("lib-a").normalCompleted)
        assertEquals(0, database.practiceDao().completedRoundCounts("lib-a").wrongbookCompleted)
    }

    private fun session(
        id: String,
        libraryId: String,
        status: String,
        source: String = PracticeSources.NORMAL
    ): PracticeSessionEntity = PracticeSessionEntity(
        id = id,
        libraryId = libraryId,
        mode = "sequential",
        status = status,
        questionOrderJson = QuizJson.encodeStrings(listOf("q-1")),
        questionsJson = PracticeJson.encodeQuestions(listOf(question())),
        currentIndex = 0,
        phase = PracticePhases.ANSWERING,
        draftJson = PracticeJson.encodeDraft(PracticeDraft()),
        draftRevision = 0L,
        createdAt = 1L,
        updatedAt = 1L,
        completedAt = null,
        source = source
    )

    private fun answer(
        id: String,
        sessionId: String,
        submittedAt: Long,
        result: String,
        questionId: String = "q-1",
        position: Int = 0
    ): PracticeAnswerEntity = PracticeAnswerEntity(
        id = id,
        sessionId = sessionId,
        questionId = questionId,
        position = position,
        kind = PracticeAnswerKinds.AUTOMATIC,
        userAnswerJson = PracticeJson.encodeUserAnswer(PracticeUserAnswer(selectedKeys = listOf("A"))),
        result = result,
        referenceSnapshotJson = PracticeJson.encodeQuestions(listOf(question(questionId))),
        idempotencyKey = "$sessionId:$position",
        submittedAt = submittedAt
    )
}

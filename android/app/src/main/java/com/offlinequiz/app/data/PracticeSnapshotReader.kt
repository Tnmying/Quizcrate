package com.offlinequiz.app.data

import androidx.room.Query

// Preserve the existing JSON column and schema. Returning a whole large TEXT value in one
// CursorWindow can fail before Room sees the first row, including during a backup.
internal const val SESSION_ROWS = """
    SELECT id, libraryId, mode, status, questionOrderJson,
        CASE WHEN length(CAST(questionsJson AS BLOB)) + length(CAST(questionOrderJson AS BLOB))
                  + length(CAST(draftJson AS BLOB)) <= 1048576
             THEN questionsJson ELSE '' END AS questionsJson,
        currentIndex, phase, draftJson, draftRevision, createdAt, updatedAt, completedAt, source
    FROM practice_sessions
"""

private const val CHUNK_CHARS = 196608

interface PracticeSnapshotReader {
    @Query("SELECT substr(questionsJson, :start, $CHUNK_CHARS) FROM practice_sessions WHERE id = :id")
    suspend fun questionChunk(id: String, start: Int): String?
}

/** Call inside the same transaction as SESSION_ROWS. SQL offsets count Unicode code points. */
internal suspend fun PracticeSnapshotReader.completeSession(row: PracticeSessionEntity): PracticeSessionEntity {
    if (row.questionsJson.isNotEmpty()) return row
    val json = buildString {
        var start = 1
        do {
            val part = checkNotNull(questionChunk(row.id, start))
            append(part)
            start += CHUNK_CHARS
            // UTF-16 length may overcount, in which case we read one harmless extra empty chunk.
        } while (part.length >= CHUNK_CHARS)
    }
    return row.copy(questionsJson = json)
}

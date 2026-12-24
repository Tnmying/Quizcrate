package com.offlinequiz.app.importing

import com.offlinequiz.app.ImportedPdf
import com.offlinequiz.app.backup.ANDROID_BACKUP_LIMITS
import com.offlinequiz.app.backup.BackupException
import com.offlinequiz.app.backup.BackupJson
import com.offlinequiz.app.data.QuestionMapper
import com.offlinequiz.app.model.BlankEditor
import com.offlinequiz.app.model.PracticeEligibility
import com.offlinequiz.app.model.QuestionEditor
import com.offlinequiz.app.model.QuestionTypes
import com.offlinequiz.app.model.QuestionValidator
import com.offlinequiz.app.model.StoredQuestion
import com.offlinequiz.app.model.withFillAnswerVariants

/** The parse result remains immutable evidence. Only the editable fields may cross the import boundary. */
internal object ImportCorrections {
    const val CHANGED_SOURCE = "answer_source_changed"

    fun original(imported: ImportedPdf, index: Int): StoredQuestion {
        val q = imported.result.questions[index]
        return QuestionMapper.fromParsed(q, index, "preview", q.id)
    }

    fun prepare(q: StoredQuestion): StoredQuestion {
        if (!q.isFillBlank) return q
        val missing = BlankEditor.placeholderCount(q.stem) - q.answers.size
        if (missing <= 0) return q
        return q.copy(answers = q.answers + List(missing) { "" },
            acceptableAnswers = q.normalizedAcceptableAnswers() + List(missing) { emptyList<String>() })
    }

    fun normalize(q: StoredQuestion): StoredQuestion {
        val normalized = if (q.isShortAnswer) q.copy(answers = listOfNotNull(q.referenceAnswer?.trim()))
            else q.withFillAnswerVariants()
        return normalized.copy(acceptableAnswers = normalized.normalizedAcceptableAnswers())
    }

    fun error(q: StoredQuestion): String? {
        QuestionValidator.validate(q).firstOrNull()?.let { return it }
        if (!PracticeEligibility.isStructurallyPracticable(q)) return "请先选择正确或错误"
        if (!fitsBackup(q)) return "本题内容过长，请精简后再确认"
        return null
    }

    /** Apply the same size limits to parsed content and text pasted into a correction. */
    fun fitsBackup(q: StoredQuestion): Boolean {
        val limits = ANDROID_BACKUP_LIMITS
        val threshold = limits.maxStringBytes / 8
        val large = listOf(q.originalSentence, q.sectionTitle, q.referenceAnswer, q.stemWithAnswer, q.stem)
            .any { (it?.length ?: 0) >= threshold } ||
            q.sourceLines.size >= 4096 || q.options.size > 256 || q.answers.size > 256 ||
            q.options.sumOf { it.text.length } >= threshold || q.answers.sumOf { it.length } >= threshold ||
            q.acceptableAnswers.sumOf { group -> group.sumOf { it.length + 3 } } >= threshold
        if (!large) return true
        return try {
            val encoded = BackupJson.encodeQuestion(q)
            if (encoded.toString().toByteArray().size >= limits.maxLineBytes) return false
            BackupJson.decodeQuestion(encoded, q.libraryId, limits)
            true
        } catch (_: BackupException) {
            false
        }
    }

    /** Offer a one-tap edit only when the entire OCR difference is inside a single unambiguous field. */
    fun alternative(q: StoredQuestion, row: ProofLine): ((QuestionEditor) -> Unit)? {
        val other = row.alternative ?: return null
        val changes = mutableListOf<(QuestionEditor) -> Unit>()
        fun match(value: String, apply: (QuestionEditor, String) -> Unit) {
            if (value.isBlank()) return
            val start = row.text.indexOf(value)
            if (start < 0 || row.text.lastIndexOf(value) != start) return
            fun token(c: Char?) = c != null && (c.isDigit() || c in 'a'..'z' || c in 'A'..'Z')
            val suffix = row.text.substring(start + value.length)
            if (token(value.first()) && token(row.text.getOrNull(start - 1)) ||
                token(value.last()) && token(suffix.firstOrNull())) return
            if (!other.startsWith(row.text.take(start)) || !other.endsWith(suffix) || other.length <= start + suffix.length) return
            val replacement = other.substring(start, other.length - suffix.length)
            if (replacement.isNotBlank() && replacement != value) changes += { apply(it, replacement) }
        }
        if (!row.supplement) {
            match(q.stem, QuestionEditor::updateStem)
            if (q.isChoice) q.options.forEachIndexed { i, option ->
                match(option.text) { editor, value -> editor.updateOptionText(i, value) }
            }
        }
        when {
            q.isFillBlank -> q.answers.forEachIndexed { i, answer ->
                match(answer) { editor, value -> editor.updateBlankAnswer(i, value) }
            }
            q.isShortAnswer -> match(q.referenceAnswer.orEmpty(), QuestionEditor::updateReferenceAnswer)
            q.type == QuestionTypes.SINGLE_CHOICE && q.answers.size == 1 -> {
                val answer = q.answers.single()
                val prefix = row.text.removeSuffix(answer)
                // A single labelled key is safe. Never replace a letter in a multi-question key.
                val label = prefix.trim().removeSuffix("：").removeSuffix(":").trim()
                val numbered = label.trimEnd('.', '．', '、', ')', '）')
                if (prefix != row.text && (label in setOf("", "答案", "正确答案", "参考答案") ||
                    row.supplement && numbered == q.originalNumber) && other.startsWith(prefix)) {
                    val key = other.removePrefix(prefix)
                    if (key != answer && q.options.count { it.key == key } == 1) changes += { it.toggleChoiceAnswer(key) }
                }
            }
        }
        return changes.singleOrNull()
    }

    private fun applyFields(base: StoredQuestion, edit: StoredQuestion, confirmed: Boolean): StoredQuestion {
        require(base.position == edit.position && base.originalNumber == edit.originalNumber &&
            base.sectionTitle == edit.sectionTitle && base.originalStem == edit.originalStem &&
            base.originalOptions == edit.originalOptions && base.sourceLines.firstOrNull() == edit.sourceLines.firstOrNull()) {
            "题目位置发生变化，已保留原来的校对结果，请核对答案文件"
        }
        return base.copy(
            type = edit.type, stem = edit.stem, options = edit.options, answers = edit.answers,
            acceptableAnswers = edit.acceptableAnswers, referenceAnswer = edit.referenceAnswer,
            learningBlankCount = if (edit.isFillBlank) edit.answers.size else 0,
            confirmed = confirmed,
            originalNeedsReview = !confirmed || base.originalNeedsReview,
            originalReviewReasons = if (confirmed) base.originalReviewReasons
                else (listOf(CHANGED_SOURCE) + base.originalReviewReasons).distinct()
        )
    }

    /** A replacement key may contradict a manual edit. Keep the edit visible, but ask again if affected. */
    fun rebase(edits: Map<Int, StoredQuestion>, old: ImportedPdf, next: ImportedPdf): Map<Int, StoredQuestion> =
        edits.mapValues { (index, edit) ->
            val fresh = original(next, index)
            val before = original(old, index)
            val affected = before.sourceLines.any(old.sources::isAnswer) || fresh.sourceLines.any(next.sources::isAnswer)
            val stillConfirmed = edit.confirmed && if (affected) {
                !fresh.originalNeedsReview && fresh.type == edit.type && fresh.answers == edit.answers &&
                    fresh.normalizedAcceptableAnswers() == edit.normalizedAcceptableAnswers() &&
                    (!edit.isShortAnswer || fresh.referenceAnswer == edit.referenceAnswer)
            } else {
                before.editableContent() == fresh.editableContent() &&
                    before.originalReviewReasons == fresh.originalReviewReasons
            }
            applyFields(fresh, edit, stillConfirmed)
        }

    fun commit(base: StoredQuestion, edit: StoredQuestion, now: Long): StoredQuestion {
        require(base.sourceLines == edit.sourceLines && base.originalAnswers == edit.originalAnswers) {
            "题目来源已变化，请重新校对"
        }
        val q = applyFields(base, normalize(edit), edit.confirmed)
        val error = error(q)
        require(error == null) { error.orEmpty() }
        return q.copy(confirmedAt = now.takeIf { q.confirmed },
            editedAt = now.takeIf { base.editableContent() != q.editableContent() })
    }
}

package com.offlinequiz.app.model

import kotlin.random.Random

// Stay conservative. An option that refers to a position, another letter or "the above" can
// change meaning after a permutation. Use original keys for input, grading and content identity.
private val orderReference = Regex(
    """以上|下列各项均|上述|上[述面方边一两二三四五六几]|所有选项|前[一二三四五六两几\d]|后[一二三四五六两几\d]|第[一二三四五六七八\d]+[项个种条]|""" +
        """(?<![a-z])[a-h]{1,8}(?![a-z])|\b(above|below|preceding|previous|former|latter|first|last|both|neither)\b""",
    RegexOption.IGNORE_CASE
)

fun PracticeQuestionSnapshot.canShuffle(): Boolean {
    if (type != QuestionTypes.SINGLE_CHOICE && type != QuestionTypes.MULTIPLE_CHOICE) return false
    if (options.size !in 2..8 || options.withIndex().any { (i, o) ->
            o.key != ('A' + i).toString() || o.duplicate || !o.supported
        }) return false
    val values = options.map { PracticeJudge.normalizeFillText(it.text).lowercase() }
    if (values.distinct().size != options.size) return false
    return (values + PracticeJudge.normalizeFillText(stem) + PracticeJudge.normalizeFillText(referenceAnswer.orEmpty()))
        .none { orderReference.containsMatchIn(it) }
}

fun PracticeQuestionSnapshot.shufflingOptions(random: Random): PracticeQuestionSnapshot {
    if (!canShuffle()) return this
    val keys = options.map { it.key }
    val order = keys.shuffled(random)
    return if (order == keys) this else copy(optionOrder = order)
}

fun PracticeQuestionSnapshot.validOrder(): Boolean = optionOrder.isEmpty() ||
    (optionOrder.size == options.size && optionOrder.toSet().size == options.size &&
        optionOrder.toSet() == options.map { it.key }.toSet() &&
        (type == QuestionTypes.SINGLE_CHOICE || type == QuestionTypes.MULTIPLE_CHOICE))

/** Ordered for display. The key on each option still identifies the original answer. */
fun PracticeQuestionSnapshot.displayOptions(): List<QuizOption> {
    if (optionOrder.isEmpty() || !validOrder()) return options
    val byKey = options.associateBy { it.key }
    return optionOrder.map { byKey.getValue(it) }
}

fun PracticeQuestionSnapshot.displayKey(key: String): String {
    if (optionOrder.isEmpty() || !validOrder()) return key
    val index = optionOrder.indexOfFirst { it.equals(key.trim(), ignoreCase = true) }
    return options.getOrNull(index)?.key ?: key
}

fun PracticeQuestionSnapshot.displayKeys(keys: Collection<String>): List<String> =
    if (optionOrder.isEmpty()) keys.toList() else keys.map { displayKey(it) }.sorted()

data class MarkingPart(val text: String, val correct: Boolean = false)

/** A diagnostic only. Never award partial credit or relax the judge's normalization rules. */
fun PracticeQuestionSnapshot.markingParts(record: PracticeRecordedAnswer): List<MarkingPart> {
    if (record.kind != PracticeAnswerKinds.AUTOMATIC || record.result != PracticeResults.INCORRECT) return emptyList()
    val answer = record.userAnswer
    return when (type) {
        QuestionTypes.MULTIPLE_CHOICE -> {
            val chosen = PracticeJudge.choiceKeys(answer.selectedKeys)
            val correct = PracticeJudge.choiceKeys(answers)
            buildList {
                val missing = displayKeys(correct - chosen)
                val extra = displayKeys(chosen - correct)
                if (missing.isNotEmpty()) add(MarkingPart("漏选 ${missing.joinToString("、")}"))
                if (extra.isNotEmpty()) add(MarkingPart("多选 ${extra.joinToString("、")}"))
            }
        }
        QuestionTypes.FILL_BLANK -> if (answers.size <= 1) emptyList() else answers.indices.map { i ->
            val ok = PracticeJudge.matchesBlank(this, i, answer.blankAnswers.getOrNull(i).orEmpty())
            MarkingPart("第 ${i + 1} 空 ${if (ok) "✓" else "✗"}", ok)
        }
        else -> emptyList()
    }
}

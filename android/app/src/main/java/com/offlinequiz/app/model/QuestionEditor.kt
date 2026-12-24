package com.offlinequiz.app.model

/** The same edits are available in the import draft and the saved question editor. */
internal class QuestionEditor(
    private val read: () -> StoredQuestion?,
    private val busy: () -> Boolean,
    private val notice: (String) -> Unit,
    private val mutate: ((StoredQuestion) -> StoredQuestion) -> Unit
) {
    val saving get() = busy()
    private val question get() = read()

    fun updateStem(value: String) {
        mutate { it.copy(stem = value) }
    }

    fun updateType(type: String) {
        if (type !in QuestionTypes.editable) return
        mutate { q -> q.copy(type = type,
            referenceAnswer = if (type == QuestionTypes.SHORT_ANSWER && q.referenceAnswer.isNullOrBlank()) q.answers.joinToString("；") else q.referenceAnswer)
        }
    }

    fun updateOptionKey(index: Int, value: String) {
        mutate { q ->
            if (index !in q.options.indices) return@mutate q
            val options = q.options.toMutableList()
            val oldKey = options[index].key.trim().uppercase()
            val newKey = value.trim().uppercase().take(1)
            options[index] = options[index].copy(key = newKey)
            val answers = if (oldKey.isEmpty()) {
                q.answers
            } else {
                q.answers.map { if (it.trim().uppercase() == oldKey) newKey else it }
            }
            q.copy(options = options, answers = answers)
        }
    }

    fun updateOptionText(index: Int, value: String) {
        mutate { q ->
            if (index !in q.options.indices) return@mutate q
            val options = q.options.toMutableList()
            options[index] = options[index].copy(text = value)
            q.copy(options = options)
        }
    }

    fun addOption() {
        if (saving) return
        val q = question ?: return
        if (q.options.size >= 26) {
            notice("最多支持 26 个选项")
            return
        }
        val used = q.options.map { it.key.trim().uppercase() }.toSet()
        val key = ('A'..'Z').firstOrNull { it.toString() !in used }?.toString()
        if (key == null) {
            notice("最多支持 26 个选项")
            return
        }
        mutate { current ->
            current.copy(options = current.options + QuizOption(key = key, text = "", markerIndex = current.options.size))
        }
    }

    fun removeOption(index: Int) {
        mutate { q ->
            if (index !in q.options.indices || q.options.size <= 2) return@mutate q
            val removedKey = q.options[index].key.trim().uppercase()
            val options = q.options.toMutableList().apply { removeAt(index) }
            val answers = q.answers.filterNot { it.trim().uppercase() == removedKey }
            q.copy(options = options, answers = answers)
        }
    }

    fun toggleChoiceAnswer(key: String) {
        mutate { q ->
            val normalized = key.trim().uppercase()
            if (q.type == QuestionTypes.SINGLE_CHOICE) {
                q.copy(answers = listOf(normalized))
            } else {
                val selected = q.answers.map { it.trim().uppercase() }.toMutableSet()
                if (!selected.add(normalized)) selected.remove(normalized)
                val ordered = q.options.map { it.key.trim().uppercase() }
                    .filter { it in selected }
                    .distinct()
                q.copy(answers = ordered)
            }
        }
    }

    fun setTrueFalse(answer: String) {
        mutate { it.copy(answers = listOf(answer)) }
    }

    fun updateReferenceAnswer(value: String) {
        mutate { it.copy(referenceAnswer = value) }
    }

    fun updateBlankAnswer(index: Int, value: String) {
        mutate { q ->
            if (index !in q.answers.indices) return@mutate q
            val answers = q.answers.toMutableList().apply { this[index] = value }
            q.copy(answers = answers, learningBlankCount = answers.size)
        }
    }

    fun updateAcceptableAnswer(blankIndex: Int, acceptedIndex: Int, value: String) {
        mutate { q ->
            val acceptable = q.acceptableAnswers.toMutableList()
            while (acceptable.size < q.answers.size) acceptable.add(emptyList())
            if (blankIndex !in acceptable.indices) return@mutate q
            val list = acceptable[blankIndex].toMutableList()
            if (acceptedIndex in list.indices) {
                list[acceptedIndex] = value
            } else if (acceptedIndex == list.size) {
                list.add(value)
            } else {
                return@mutate q
            }
            acceptable[blankIndex] = list
            q.copy(acceptableAnswers = acceptable)
        }
    }

    fun addAcceptableAnswer(blankIndex: Int) {
        mutate { q ->
            val acceptable = q.acceptableAnswers.toMutableList()
            while (acceptable.size < q.answers.size) acceptable.add(emptyList())
            if (blankIndex !in acceptable.indices) return@mutate q
            acceptable[blankIndex] = acceptable[blankIndex] + ""
            q.copy(acceptableAnswers = acceptable)
        }
    }

    fun removeAcceptableAnswer(blankIndex: Int, acceptedIndex: Int) {
        mutate { q ->
            val acceptable = q.acceptableAnswers.toMutableList()
            if (blankIndex !in acceptable.indices) return@mutate q
            val list = acceptable[blankIndex].toMutableList()
            if (acceptedIndex !in list.indices) return@mutate q
            list.removeAt(acceptedIndex)
            acceptable[blankIndex] = list
            q.copy(acceptableAnswers = acceptable)
        }
    }

    fun addBlank() {
        mutate { q ->
            val result = BlankEditor.addBlank(q.stem, q.answers, q.acceptableAnswers)
            q.copy(
                stem = result.stem,
                answers = result.answers,
                acceptableAnswers = result.acceptableAnswers,
                learningBlankCount = result.answers.size
            )
        }
    }

    fun removeBlank(index: Int) {
        mutate { q ->
            if (q.answers.size <= 1 || index !in q.answers.indices) return@mutate q
            if (index >= BlankEditor.placeholderCount(q.stem)) {
                // The placeholder may already have been deleted while editing the stem.
                return@mutate q.copy(
                    answers = q.answers.filterIndexed { i, _ -> i != index },
                    acceptableAnswers = q.normalizedAcceptableAnswers().filterIndexed { i, _ -> i != index },
                    learningBlankCount = q.answers.size - 1
                )
            }
            val result = BlankEditor.removeBlank(q.stem, q.answers, q.acceptableAnswers, index)
            q.copy(
                stem = result.stem,
                answers = result.answers,
                acceptableAnswers = result.acceptableAnswers,
                learningBlankCount = result.answers.size
            )
        }
    }

    fun mergeBlank(index: Int) {
        if (saving) return
        val q = question ?: return
        val result = BlankEditor.mergeBlank(q.stem, q.answers, q.acceptableAnswers, index)
        if (result.rejected) {
            notice(result.rejectedReason ?: "无法安全合并，请手动校对")
            return
        }
        mutate { current ->
            current.copy(
                stem = result.stem,
                answers = result.answers,
                acceptableAnswers = result.acceptableAnswers,
                learningBlankCount = result.answers.size
            )
        }
        if (!saving) {
            notice(result.notice ?: "已合并相邻两空。")
        }
    }
}

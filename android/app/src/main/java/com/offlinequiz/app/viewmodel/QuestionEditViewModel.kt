package com.offlinequiz.app.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offlinequiz.app.OfflineQuizApplication
import com.offlinequiz.app.model.QuestionEditor
import com.offlinequiz.app.model.LibraryRecord
import com.offlinequiz.app.model.QuestionEditSession
import com.offlinequiz.app.model.StoredQuestion
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class QuestionEditViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as OfflineQuizApplication
    private val repository = app.repository
    private val session = QuestionEditSession(
        saveQuestion = { question, confirm -> repository.saveQuestion(question, confirm) },
        reloadQuestion = { id -> repository.question(id) }
    )
    private var loadJob: Job? = null

    var library by mutableStateOf<LibraryRecord?>(null)
        private set

    var question by mutableStateOf<StoredQuestion?>(null)
        private set

    var loading by mutableStateOf(true)
        private set

    var saving by mutableStateOf(false)
        private set

    var errors by mutableStateOf<List<String>>(emptyList())
        private set

    var message by mutableStateOf<String?>(null)
        private set

    fun load(libraryId: String, questionId: String) {
        // A configuration change must not reset the question while the save/read-back is in flight.
        if (session.saving) return
        loadJob?.cancel()
        session.clear()
        syncFromSession()
        loading = true
        library = null
        loadJob = viewModelScope.launch {
            try {
                val lib = repository.library(libraryId)
                val loaded = repository.question(questionId)
                if (loaded == null || loaded.libraryId != libraryId) {
                    errors = listOf("题目不存在或已被移除")
                    loading = false
                    return@launch
                }
                library = lib
                session.load(loaded)
                syncFromSession()
                loading = false
            } catch (e: Exception) {
                session.clear()
                syncFromSession()
                errors = listOf("读取题目失败，请返回题库后重试")
                loading = false
            }
        }
    }

    fun hasUnsavedChanges(): Boolean = session.hasUnsavedChanges()

    fun pdfFile(): File? = app.pdfStore.resolve(library?.pdfRelativePath)

    internal val editor = QuestionEditor(
        read = { question },
        busy = { saving || session.saving },
        notice = { session.notify(it); syncFromSession() },
        mutate = ::mutate
    )
    fun save(confirm: Boolean) {
        if (saving || session.saving) return
        val snapshot = session.beginSave() ?: return
        syncFromSession()
        viewModelScope.launch {
            session.finishSave(snapshot, confirm)
            syncFromSession()
        }
    }

    fun consumeMessage() {
        session.consumeMessage()
        syncFromSession()
    }

    private fun mutate(block: (StoredQuestion) -> StoredQuestion) {
        if (saving || session.saving) return
        if (!session.update(block)) return
        syncFromSession()
    }

    private fun syncFromSession() {
        question = session.question
        saving = session.saving
        errors = session.errors
        message = session.message
    }
}

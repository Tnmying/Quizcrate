package com.offlinequiz.app

import android.app.Application
import android.net.Uri
import android.util.Log
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.offlinequiz.app.data.PdfCopyException
import com.offlinequiz.app.data.RepositoryException
import com.offlinequiz.app.data.UriPdfArchive
import com.offlinequiz.app.importing.ImportCorrections
import com.offlinequiz.app.importing.ImportFiles
import com.offlinequiz.app.importing.QuestionDocument
import com.offlinequiz.app.importing.ScanOptions
import com.offlinequiz.app.model.QuestionEditor
import com.offlinequiz.app.model.StoredQuestion
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ImportUiState {
    /** Saved is a brief handoff to the new library; don't race that navigation with a back event. */
    val blocksBack: Boolean get() = this is Saving || this is Saved

    fun requestBack(onBack: () -> Unit): Boolean {
        if (blocksBack) return false
        onBack()
        return true
    }

    data object Idle : ImportUiState
    data object Parsing : ImportUiState
    data class Preview(
        val imported: ImportedPdf,
        val suggestedName: String,
        val saveError: String? = null,
        val answerFile: String? = null,
        val corrections: Map<Int, StoredQuestion> = emptyMap()
    ) : ImportUiState {
        internal fun needsReview(index: Int) =
            corrections[index]?.let { !it.confirmed } ?: imported.result.questions[index].needsReview
    }
    data object Saving : ImportUiState
    data class Saved(val libraryId: String) : ImportUiState
    data class Error(val message: String) : ImportUiState
}

/** Keep the open form across configuration changes. Dismissing it never edits the parsed question. */
internal class ProofDraft(val index: Int, initial: StoredQuestion) {
    private val start = ImportCorrections.prepare(initial)
    var question by mutableStateOf(start)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    val dirty get() = question.editableContent() != start.editableContent()
    val editor = QuestionEditor(read = { question }, busy = { false }, notice = { message = it }) { update ->
        val next = update(question)
        question = if (next.type != question.type || next.stem != question.stem) ImportCorrections.prepare(next) else next
        message = null
    }

    fun confirmed(): StoredQuestion? {
        val normalized = ImportCorrections.normalize(question)
        message = ImportCorrections.error(normalized)
        return normalized.copy(confirmed = true).takeIf { message == null }
    }
}

class ImportViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as OfflineQuizApplication
    private var primary: QuestionDocument? = null
    private var parsing: Job? = null
    private var previous: ImportUiState.Preview? = null
    var scanProgress by mutableStateOf<String?>(null)
        private set
    var pdfFile: File? = null
        private set
    var answerPdfFile: File? = null
        private set
    internal var proof by mutableStateOf<ProofDraft?>(null)
        private set

    var state by mutableStateOf<ImportUiState>(ImportUiState.Idle)
        private set

    var libraryName by mutableStateOf("")
        private set

    var inputText by mutableStateOf("")
    var defaultType by mutableStateOf("unknown")
    var encoding by mutableStateOf("自动（UTF-8）")

    fun importText() = load(text = inputText)

    fun importFiles(uris: List<Uri>) = load(uris)

    fun addAnswers(uris: List<Uri>, text: String? = null) = load(uris, text, supplement = true)

    internal fun openProof(index: Int) {
        val preview = state as? ImportUiState.Preview ?: return
        if (index !in preview.imported.result.questions.indices) return
        proof = ProofDraft(index, preview.corrections[index] ?: ImportCorrections.original(preview.imported, index))
    }

    internal fun dismissProof() { proof = null }

    internal fun confirmProof(next: Int?) {
        val preview = state as? ImportUiState.Preview ?: return
        val draft = proof ?: return
        val edit = draft.confirmed() ?: return
        state = preview.copy(corrections = preview.corrections + (draft.index to edit), saveError = null)
        proof = null
        if (next != null) openProof(next)
    }

    internal fun undoProof() {
        val preview = state as? ImportUiState.Preview ?: return
        val index = proof?.index ?: return
        state = preview.copy(corrections = preview.corrections - index, saveError = null)
        proof = null
    }

    /** Preview and save share one private snapshot. A failed supplement leaves the previous preview intact. */
    private fun load(uris: List<Uri> = emptyList(), text: String? = null, supplement: Boolean = false) {
        val old = state as? ImportUiState.Preview
        if (proof != null || state is ImportUiState.Parsing || state.blocksBack || supplement && old == null) return
        val base = primary
        val selectedType = defaultType
        val selectedEncoding = encoding
        previous = old
        scanProgress = null
        state = ImportUiState.Parsing
        parsing = viewModelScope.launch {
            var temp: File? = null
            try {
                val (source, imported, corrections) = withContext(Dispatchers.IO) {
                    val uri = uris.firstOrNull()
                    val document = if (uri == null) {
                        text?.let { QuestionDocument.fromText(it, if (supplement) "粘贴答案" else "粘贴文本.txt", supplement) }
                    } else {
                        val resolver = app.contentResolver
                        val label = runCatching {
                            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                                if (it.moveToFirst()) it.getString(0) else null
                            }
                        }.getOrNull()
                        val name = ImportFiles.displayName(label.orEmpty())
                        val dir = File(app.cacheDir, "import").also { it.mkdirs() }
                        val file = File.createTempFile("draft-", ".tmp", dir)
                        temp = file
                        val task = coroutineContext
                        val scan = ScanOptions(app.assets, progress = { page, total ->
                            task.ensureActive()
                            viewModelScope.launch {
                                if (task.isActive) scanProgress = "离线识别 · 第 $page / $total 页"
                            }
                        }, checkCancelled = { task.ensureActive() })
                        ImportFiles.readDraft(file, name, selectedEncoding, supplement, uris.size, scan) { index ->
                            resolver.openInputStream(uris[index]) ?: throw IllegalArgumentException("无法读取所选文件")
                        }
                    }
                    ensureActive()
                    val main = if (supplement) checkNotNull(base) else checkNotNull(document)
                    if (supplement && old?.answerFile != null && document != null && !document.hasText) {
                        throw IllegalArgumentException("新文件没有可识别的答案，已保留原来的补充答案")
                    }
                    val parsed = main.parse(selectedType, if (supplement) document else null)
                    val edits = if (supplement && old != null)
                        ImportCorrections.rebase(old.corrections, old.imported, parsed) else emptyMap()
                    Triple(document, parsed, edits)
                }
                if (supplement) {
                    answerPdfFile?.delete()
                    answerPdfFile = if (imported.sources.answerPages > 0) temp.also { temp = null } else null
                    state = checkNotNull(old).copy(imported = imported, answerFile = source?.name,
                        saveError = null, corrections = corrections)
                } else {
                    pdfFile?.delete()
                    pdfFile = null
                    answerPdfFile?.delete()
                    answerPdfFile = null
                    primary = source
                    if (imported.pageCount > 0) { pdfFile = temp; temp = null }
                    inputText = if (uris.isEmpty() || imported.fileName.endsWith(".txt", true)) imported.sourceText.orEmpty() else ""
                    libraryName = if (uris.isEmpty()) "新文字题库" else suggestedName(imported.fileName)
                    state = ImportUiState.Preview(imported, libraryName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val message = when (e) {
                    is IllegalArgumentException, is PdfImportException -> e.message ?: "文件内容无法识别"
                    is java.util.zip.ZipException, is org.xml.sax.SAXException -> "文档结构异常，请重新另存为 DOCX 或 XLSX"
                    is SecurityException -> "读取授权已失效，请重新选择文件"
                    else -> "读取失败，请检查文件格式和本机空间"
                }
                state = old?.copy(saveError = message) ?: ImportUiState.Error(message)
            } finally {
                temp?.delete()
                if (isActive) previous = null
            }
        }
    }

    fun updateLibraryName(value: String) {
        libraryName = value.take(80)
    }

    fun cancelParsing() {
        if (state != ImportUiState.Parsing) return
        parsing?.cancel()
        state = previous ?: ImportUiState.Idle
        previous = null
        scanProgress = null
    }

    /** Read the latest state at event time, even before Compose has rendered a Saving frame. */
    fun requestBack(onBack: () -> Unit) {
        if (state == ImportUiState.Parsing && previous != null) {
            cancelParsing()
            return
        }
        state.requestBack {
            release()
            inputText = ""
            state = ImportUiState.Idle
            onBack()
        }
    }

    fun saveLibrary() {
        if (proof != null) return
        val preview = state as? ImportUiState.Preview ?: return
        val file = pdfFile
        if (preview.imported.pageCount > 0 && file?.isFile != true) {
            state = preview.copy(saveError = "临时副本已失效，请重新选择原文件")
            return
        }
        val name = libraryName.trim()
        if (name.isEmpty()) {
            state = preview.copy(saveError = "题库名称不能为空")
            return
        }
        state = ImportUiState.Saving
        viewModelScope.launch {
            try {
                val libraryId = withContext(Dispatchers.IO) {
                    app.repository.importLibrary(
                        name = name,
                        fileName = preview.imported.fileName,
                        pageCount = preview.imported.pageCount,
                        result = preview.imported.result,
                        archive = file?.let { UriPdfArchive(app.pdfStore, app.contentResolver, Uri.fromFile(it)) },
                        sourceText = preview.imported.sourceText,
                        corrections = preview.corrections,
                        sources = preview.imported.sources
                    )
                }
                release()
                inputText = ""
                state = ImportUiState.Saved(libraryId)
            } catch (e: RepositoryException) {
                state = preview.copy(saveError = e.message ?: "保存失败，题库未创建")
            } catch (e: PdfCopyException) {
                state = preview.copy(saveError = e.message ?: "保存 PDF 私有副本失败")
            } catch (e: Exception) {
                Log.e("OfflineQuiz", "library save failed", e)
                state = preview.copy(saveError = "保存失败，题库未创建")
            }
        }
    }

    fun reset() {
        if (state.blocksBack) return
        release()
        state = ImportUiState.Idle
        libraryName = ""
    }

    private fun release() {
        parsing?.cancel()
        parsing = null
        previous = null
        scanProgress = null
        primary = null
        proof = null
        answerPdfFile?.delete()
        answerPdfFile = null
        pdfFile?.delete()
        pdfFile = null
    }

    override fun onCleared() {
        release()
        super.onCleared()
    }

    private fun suggestedName(fileName: String): String {
        val base = fileName.substringBeforeLast('.', fileName).trim()
        return (base.ifEmpty { "新题库" }).take(80)
    }
}

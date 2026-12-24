package com.offlinequiz.app

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.offlinequiz.app.backup.BackupService
import com.offlinequiz.app.data.LibraryRepository
import com.offlinequiz.app.data.PdfPageRenderer
import com.offlinequiz.app.data.PrivatePdfStore
import com.offlinequiz.app.data.QuizDatabase
import com.offlinequiz.app.data.RoomBackupDataStore
import com.offlinequiz.app.data.RoomLibraryStore
import com.offlinequiz.app.data.UriPdfArchive
import com.offlinequiz.app.importing.ImportFiles
import com.offlinequiz.app.importing.ImportCorrections
import com.offlinequiz.app.importing.QuestionDocument
import com.offlinequiz.app.importing.ScanOptions
import com.offlinequiz.app.model.PageArea
import com.offlinequiz.app.model.SourceLineRef
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real on-device inference on synthetic, known-answer paper. No network, user library or gallery needed. */
@RunWith(AndroidJUnit4::class)
class ScanImportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = File(context.cacheDir, "scan-" + System.nanoTime()).apply { mkdirs() }
    private val draft = File(root, "snapshot.tmp")
    private val options = ScanOptions(context.assets)
    private val first = listOf("1. 我国的首都是哪座城市？", "A. 上海        B. 北京        C. 杭州        D. 南京", "正确答案：B")
    private val second = listOf("2、【多选题】下列哪些数是偶数？", "A. 2        B. 3        C. 4        D. 5", "答案：AC")

    @After fun clear() { root.deleteRecursively() }

    private fun page(lines: List<String>, angle: Float = 0f, columns: Boolean = false, dark: Boolean = false): Bitmap {
        val sideways = angle == 90f || angle == 270f
        val w = if (columns) 1800 else 1200
        val h = maxOf(680, 100 + 80 * lines.size)
        val image = Bitmap.createBitmap(if (sideways) h else w, if (sideways) w else h, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 42f
            color = if (dark) Color.WHITE else Color.BLACK
        }
        Canvas(image).apply {
            drawColor(if (dark) Color.DKGRAY else Color.WHITE)
            translate(image.width / 2f, image.height / 2f)
            rotate(angle)
            translate(-w / 2f, -h / 2f)
            lines.forEachIndexed { i, line -> drawText(line, 70f, 110f + i * 80f, paint) }
            if (columns) second.forEachIndexed { i, line -> drawText(line, 965f, 110f + i * 80f, paint) }
        }
        return image
    }

    private fun photo(bitmap: Bitmap, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray =
        try {
            ByteArrayOutputStream().apply { check(bitmap.compress(format, 89, this)) }.toByteArray()
        } finally { bitmap.recycle() }

    private fun images(vararg data: ByteArray, answers: Boolean = false, scan: ScanOptions = options): QuestionDocument =
        ImportFiles.readDraft(draft, "资料.bin", "", answers, data.size, scan) { data[it].inputStream() }

    private fun QuestionDocument.summary() = geometry.completeText(false)

    @Test fun printedPaperRecognizesChineseEnglishAndFiveTypesWithoutInternet() {
        assertEquals(PackageManager.PERMISSION_DENIED,
            context.packageManager.checkPermission(android.Manifest.permission.INTERNET, context.packageName))
        val document = images(photo(page(first + second + listOf(
            "3. [判断题] 一周有七天。", "答案：对",
            "4. [填空题] 一天有____小时。", "答案：24",
            "5. [简答题] 写出一种节约用水的方法。", "参考答案：刷牙时关闭水龙头。",
            "6. Which number is even?", "A. Three      B. Two", "ANSWER: B"
        ))))
        val paper = document.parse("unknown")
        val qs = paper.result.questions
        val detail = document.summary() + "\n" + qs.map { it.reviewReasons }
        assertEquals(detail, 1, paper.ocrPages)
        assertEquals(detail, listOf("single_choice", "multiple_choice", "true_false", "fill_blank",
            "short_answer", "single_choice"), qs.map { it.type })
        assertEquals(detail, listOf("B", "A", "C", "√", "24", "刷牙时关闭水龙头。", "B"), qs.flatMap { it.answers })
        assertEquals(detail, listOf("上海", "北京", "杭州", "南京"), qs[0].options.map { it.text })
        assertTrue(detail, qs[0].stem.contains("哪座城市"))
        assertFalse(detail, qs[0].needsReview)
        assertTrue(detail, qs[2].stem.contains("一周有七天"))
        assertTrue(detail, qs.all { it.sourcePages == listOf(1) })
    }

    @Test fun exactNumbersDecimalOptionsAndNegationSurviveLightAndDarkPhotos() {
        val rows = listOf(
            "1. [填空题]一米有____厘米。", "答案：", "100",
            "2. 一半写成小数是？", "A. 0.5     B. 0.05     C. 0.25", "答案：A",
            "3. 下列哪项不正确？", "A. 3>2     B. 9<7", "正确答案：B"
        )
        for (dark in listOf(false, true)) {
            val input = images(photo(page(rows, dark = dark), Bitmap.CompressFormat.JPEG))
            val questions = input.parse("unknown").result.questions
            val detail = input.summary()
            assertEquals(detail, 3, questions.size)
            assertEquals(detail, listOf("100", "A", "B"), questions.flatMap { it.answers })
            assertEquals(detail, listOf("0.5", "0.05", "0.25"), questions[1].options.map { it.text.trim() })
            assertTrue(detail, questions[2].stem.contains("不正确"))
            assertEquals(detail, listOf("3>2", "9<7"), questions[2].options.map { it.text.replace(" ", "") })
        }
    }

    @Test fun rotatedPicturesKeepOrderAndSourceAfterBackup() = runBlocking {
        val progress = mutableListOf<Int>()
        val a = photo(page(first, 90f), Bitmap.CompressFormat.JPEG)
        val b = photo(page(second, 180f))
        val document = images(a, b, scan = ScanOptions(context.assets, progress = { page, total ->
            assertEquals(2, total)
            progress += page
        }))
        val detail = document.summary()
        val paper = document.parse("unknown")
        assertEquals(listOf(1, 2), progress)
        assertEquals(detail, listOf("B", "A", "C"), paper.result.questions.flatMap { it.answers })
        assertEquals(detail, listOf(1, 2), paper.result.questions.flatMap { it.sourcePages })
        assertEquals(2, paper.ocrPages)
        assertEquals("%PDF-", draft.inputStream().use { String(it.readBytes().copyOf(5)) })
        val db = Room.inMemoryDatabaseBuilder(context, QuizDatabase::class.java).build()
        try {
            val privatePdf = PrivatePdfStore(root)
            val store = RoomLibraryStore(db.libraryDao())
            val firstQuestion = ImportCorrections.original(paper, 0)
            val correction = firstQuestion.copy(stem = "中国的首都是哪座城市？", confirmed = true)
            LibraryRepository(store).importLibrary("自制照片", paper.fileName, paper.pageCount, paper.result,
                UriPdfArchive(privatePdf, context.contentResolver, Uri.fromFile(draft)),
                corrections = mapOf(0 to correction), sources = paper.sources)
            val service = BackupService(RoomBackupDataStore(db, privatePdf), File(root, "tmp"), root, QuizDatabase.VERSION)
            val out = ByteArrayOutputStream()
            service.export(out)
            val id = service.commit(service.prepare(out.toByteArray().inputStream())).libraryIds.single()
            val copy = checkNotNull(store.library(id))
            val pdf = checkNotNull(privatePdf.resolve(copy.pdfRelativePath))
            assertArrayEquals(draft.readBytes(), pdf.readBytes())
            assertEquals(listOf("B", "A", "C"), store.questions(id).flatMap { it.answers })
            val edited = store.questions(id).first()
            assertEquals(correction.stem, edited.stem)
            assertEquals(firstQuestion.stem, edited.originalStem)
            assertTrue(edited.confirmed)
            assertNotNull(edited.editedAt)
            for (i in 1..2) {
                val area = store.questions(id)[i - 1].sourceLines.firstNotNullOf { it.area }
                assertEquals(0, area.turn)
                assertVisibleInk(pdf, i, area)
                val image = PdfPageRenderer.render(pdf, i)
                assertTrue(image.width > image.height)
                image.recycle()
            }
        } finally { db.close() }
    }

    private fun assertVisibleInk(file: File, page: Int, area: PageArea) {
        val preview = PdfPageRenderer.renderMarked(file, page, area, detail = true)
        try {
            val pixels = IntArray(preview.width * preview.height)
            preview.getPixels(pixels, 0, preview.width, 0, 0, preview.width, preview.height)
            assertTrue("empty crop $area", pixels.count { Color.red(it) < 128 } > 400)
            assertTrue("missing mark $area", pixels.count { Color.red(it) > 200 && Color.blue(it) < 110 } > 120)
        } finally { preview.recycle() }
    }

    @Test fun markedRegionsInRotatedScanPdfsAreUprightAndDoNotAlterTheOriginal() {
        for (angle in listOf(90f, 180f, 270f)) {
            val bitmap = page(first, angle)
            val pdf = PdfDocument()
            try {
                val p = pdf.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, 1).create())
                p.canvas.drawBitmap(bitmap, 0f, 0f, null)
                pdf.finishPage(p)
                draft.outputStream().use(pdf::writeTo)
            } finally {
                pdf.close()
                bitmap.recycle()
            }
            val before = draft.readBytes()
            val doc = ImportFiles.read(draft, "turned.pdf", "", false, options)
            val parsed = doc.parse("unknown")
            val area = parsed.sources.lookup(SourceLineRef(1, 1))!!.area!!
            assertEquals(doc.summary(), 360 - angle.toInt(), area.turn)
            assertVisibleInk(draft, 1, area)
            assertArrayEquals(before, draft.readBytes())
        }
    }

    @Test fun failedCancelledAndReplacedKeysNeverOrphanAnImageOrDiscardAnEdit() = runBlocking {
        val app = context.applicationContext as OfflineQuizApplication
        val viewModel = withContext(Dispatchers.Main) { ImportViewModel(app) }
        suspend fun preview(): ImportUiState.Preview = withContext(Dispatchers.Main) {
            withTimeout(30000) {
                while (viewModel.state is ImportUiState.Parsing) delay(15)
                checkNotNull(viewModel.state as? ImportUiState.Preview) { viewModel.state.toString() }
            }
        }
        val primary = File(root, "main.png").apply { writeBytes(photo(page(first.dropLast(1)))) }
        val keys = File(root, "keys.png").apply { writeBytes(photo(page(listOf("参考答案", "1.A")))) }
        val empty = File(root, "empty.png").apply { writeBytes(byteArrayOf()) }
        try {
            withContext(Dispatchers.Main) { viewModel.importFiles(listOf(Uri.fromFile(primary))) }
            assertTrue(preview().needsReview(0))
            val paper = checkNotNull(viewModel.pdfFile)
            withContext(Dispatchers.Main) {
                viewModel.openProof(0)
                viewModel.proof!!.editor.toggleChoiceAnswer("B")
                viewModel.confirmProof(null)
            }
            assertFalse(preview().needsReview(0))
            withContext(Dispatchers.Main) { viewModel.addAnswers(listOf(Uri.fromFile(keys))) }
            val conflict = preview()
            assertTrue(conflict.needsReview(0))
            val keyPdf = checkNotNull(viewModel.answerPdfFile)
            assertNotEquals(keyPdf, paper)
            assertTrue(keyPdf.isFile && paper.isFile)
            withContext(Dispatchers.Main) { viewModel.addAnswers(listOf(Uri.fromFile(empty))) }
            val failed = preview()
            assertNotNull(failed.saveError)
            assertEquals(conflict.corrections, failed.corrections)
            assertTrue(keyPdf.isFile)
            withContext(Dispatchers.Main) {
                viewModel.addAnswers(listOf(Uri.fromFile(keys)))
                viewModel.cancelParsing()
            }
            assertEquals(failed, preview())
            assertEquals(keyPdf, viewModel.answerPdfFile)
            withContext(Dispatchers.Main) { viewModel.addAnswers(emptyList()) }
            val removed = preview()
            assertNull(removed.answerFile)
            assertNull(viewModel.answerPdfFile)
            assertFalse(keyPdf.exists())
            assertTrue(paper.isFile)
            assertEquals(listOf("B"), removed.corrections[0]!!.answers)
            withContext(Dispatchers.Main) { viewModel.reset() }
            assertFalse(paper.exists())
        } finally {
            withContext(Dispatchers.Main) { viewModel.reset() }
        }
    }

    @Test fun supplementalPhotoDraftIncludesTheBlankPageAndTheRightKeyAfterIt() {
        val base = QuestionDocument.fromText("1. 甲？\nA. 红 B. 蓝\n2. 乙？\nA. 一 B. 二", "题目.txt")
        val keys = images(photo(page(listOf("参考答案", "1.B"))), photo(page(emptyList())),
            photo(page(listOf("2.A", "3.B"))), answers = true)
        val parsed = base.parse("unknown", keys)
        assertEquals(3, parsed.sources.answerPages)
        val warning = parsed.result.anomalies.single { it.type == "document" && it.page == 2 }
        assertTrue(warning.supplement)
        assertTrue(parsed.sources.issue(warning).label.contains("第 2 页"))
        val second = ImportCorrections.original(parsed, 1)
        val target = parsed.sources.parts(second.sourceLines).single { it.first.supplement }
        assertEquals(3, target.first.page)
        assertVisibleInk(draft, 3, target.area!!)
        val empty = PdfPageRenderer.render(draft, 2)
        assertEquals(Color.WHITE, empty.getPixel(empty.width / 2, empty.height / 2))
        empty.recycle()
    }

    @Suppress("DEPRECATION")
    @Test fun exifDirectionAndWebpAreReadWithoutCopyingCameraMetadata() {
        val original = File(root, "photo.jpg").apply { writeBytes(photo(page(first, 90f), Bitmap.CompressFormat.JPEG)) }
        val marker = "QuizCrate-test-camera-location"
        ExifInterface(original.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_270.toString())
            setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, marker)
            saveAttributes()
        }
        val input = original.readBytes()
        assertTrue(marker in input.toString(Charsets.ISO_8859_1))
        val webp = photo(page(second), Bitmap.CompressFormat.WEBP)
        val opened = mutableListOf<Int>()
        val document = ImportFiles.readDraft(draft, "photo.jpg", "", false, 2, options) { i ->
            opened += i
            if (i == 0) original.inputStream() else webp.inputStream()
        }
        assertEquals(listOf(0, 1), opened)
        assertArrayEquals(input, original.readBytes())
        assertFalse(marker in draft.readBytes().toString(Charsets.ISO_8859_1))
        assertEquals(document.summary(), listOf("B", "A", "C"), document.parse("unknown").result.questions.flatMap { it.answers })
        val image = PdfPageRenderer.render(draft, 1)
        try { assertTrue(image.width > image.height) } finally { image.recycle() }
    }

    @Test fun screenshotTilesDoNotLoseOrDuplicateQuestions() {
        val lines = (1..18).flatMap { listOf("$it. 下面哪个数是奇数？", "A. 3    B. 6    C. 8    D. 4", "答案：A") }
        val doc = images(photo(page(lines), Bitmap.CompressFormat.JPEG))
        val parsed = doc.parse("unknown")
        val qs = parsed.result.questions
        val last = parsed.sources.parts(ImportCorrections.original(parsed, 17).sourceLines).first()
        assertTrue(last.area!!.top > .85f)
        assertVisibleInk(draft, 1, last.area!!)
        assertEquals(doc.summary(), (1..18).map { it.toString() }, qs.map { it.originalNumber })
        assertTrue(doc.summary(), qs.all { it.sourcePages == listOf(1) && it.answers == listOf("A") })
    }

    @Test fun nativeRasterWatermarkAndBlankKeepRealPagesWithoutDuplicating() {
        val bitmap = page(second)
        val pdf = PdfDocument()
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 17f }
            for (i in 1..4) {
                val p = pdf.startPage(PdfDocument.PageInfo.Builder(600, 800, i).create())
                if (i == 1 || i == 4) {
                    if (i == 4) {
                        val background = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                        background.eraseColor(Color.LTGRAY)
                        p.canvas.drawBitmap(background, null, RectF(0f, 0f, 600f, 800f), paint)
                        background.recycle()
                    }
                    p.canvas.drawText("$i. Test?", 40f, 100f, paint)
                    p.canvas.drawText("A. Left B. Right", 40f, 130f, paint)
                    p.canvas.drawText("ANSWER: B", 40f, 165f, paint)
                } else if (i == 2) {
                    p.canvas.drawBitmap(bitmap, null, RectF(0f, 0f, 600f, 340f), paint)
                    p.canvas.drawText("2 / 4", 280f, 780f, paint)
                }
                pdf.finishPage(p)
            }
            draft.outputStream().use { pdf.writeTo(it) }
        } finally {
            bitmap.recycle()
            pdf.close()
        }
        val before = draft.readBytes()
        val pages = mutableListOf<Int>()
        val document = ImportFiles.read(draft, "exam.pdf", "", false,
            ScanOptions(context.assets, progress = { page, _ -> pages.add(page) }))
        val paper = document.parse("unknown")
        assertEquals(document.summary(), listOf(1, 2, 4), paper.result.questions.flatMap { it.sourcePages })
        assertEquals(document.summary(), listOf("B", "A", "C", "B"), paper.result.questions.flatMap { it.answers })
        assertTrue(2 in pages && 1 !in pages && 4 !in pages)
        assertTrue(paper.result.anomalies.any { it.page == 3 })
        assertArrayEquals(before, draft.readBytes())
    }

    @Test fun croppedAnswerPhotoPairsByNumber() {
        val base = QuestionDocument.fromText("1. 甲？\nA. 红 B. 蓝\n2. 乙？\nA. 一 B. 二", "题目.txt")
        val key = images(photo(page(listOf("参考答案", "1.B    2.A"))), answers = true)
        val paper = base.parse("unknown", key)
        assertEquals(key.summary(), listOf("B", "A"), paper.result.questions.flatMap { it.answers })
        assertTrue(paper.sourceText!!.contains("补充答案"))
        assertEquals(1, paper.ocrPages)
        val conflict = QuestionDocument.fromText("1. 甲？\nA. 红 B. 蓝\n答案：A\n2. 乙？\nA. 一 B. 二", "题目.txt")
            .parse("unknown", key).result.questions.first()
        assertTrue(conflict.needsReview && "conflicting_answers" in conflict.reviewReasons)
        assertEquals(listOf("A"), conflict.answers)
    }

    @Test fun nativeAndScannedQuestionsOnTheSamePageAreReadOnceAndDiagramsStayInTheSource() {
        fun mixed(raster: Bitmap, keyBelow: Boolean = false): QuestionDocument {
            val pdf = PdfDocument()
            try {
                val p = pdf.startPage(PdfDocument.PageInfo.Builder(600, 780, 1).create())
                val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f }
                p.canvas.drawText("1. Test?", 35f, 70f, pen)
                p.canvas.drawText("A. Green B. Blue", 35f, 110f, pen)
                if (keyBelow) {
                    p.canvas.drawText("2. Native?", 35f, 150f, pen)
                    p.canvas.drawText("A. Yes B. No", 35f, 190f, pen)
                } else {
                    p.canvas.drawText("ANSWER: B", 35f, 150f, pen)
                    p.canvas.drawText("3. Native?", 35f, 610f, pen)
                    p.canvas.drawText("A. Yes B. No", 35f, 650f, pen)
                    p.canvas.drawText("ANSWER: A", 35f, 690f, pen)
                }
                p.canvas.drawBitmap(raster, null, RectF(0f, 225f, 600f, 565f), pen)
                pdf.finishPage(p)
                draft.outputStream().use { pdf.writeTo(it) }
            } finally {
                raster.recycle()
                pdf.close()
            }
            return ImportFiles.read(draft, "mixed.pdf", "", false, options)
        }
        val paper = mixed(page(second))
        val result = paper.parse("unknown")
        val qs = result.result.questions
        assertEquals(paper.summary(), listOf("1", "2", "3"), qs.map { it.originalNumber })
        assertEquals(paper.summary(), listOf("B", "A", "C", "A"), qs.flatMap { it.answers })
        assertEquals(paper.summary(), listOf("Green", "Blue"), qs.first().options.map { it.text })
        assertTrue(paper.summary(), qs.all { it.sourcePages == listOf(1) && "missing_media" !in it.reviewReasons })
        assertEquals(1, result.ocrPages)
        val chart = mixed(page(listOf("图 1", "2019   2020   2021", "20%    30%    50%")))
        val retained = chart.parse("unknown").result.questions
        assertEquals(chart.summary(), listOf("1", "3"), retained.map { it.originalNumber })
        assertTrue(retained.any { it.needsReview && "missing_media" in it.reviewReasons })
        val keys = mixed(page(listOf("参考答案", "1.B    2.A")), keyBelow = true)
        val linked = keys.parse("unknown").result.questions
        assertEquals(keys.summary(), listOf("B", "A"), linked.flatMap { it.answers })
        assertEquals(keys.summary(), listOf("1", "2"), linked.map { it.originalNumber })
    }

    @Test fun aSelectableHeadingDoesNotHideTheScannedAnswerKey() {
        val bitmap = page(listOf("1.B      2.A"))
        val pdf = PdfDocument()
        try {
            val p = pdf.startPage(PdfDocument.PageInfo.Builder(600, 480, 1).create())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 23f }
            p.canvas.drawText("参考答案", 35f, 50f, paint)
            p.canvas.drawBitmap(bitmap, null, RectF(0f, 68f, 600f, 408f), paint)
            pdf.finishPage(p)
            draft.outputStream().use { pdf.writeTo(it) }
        } finally {
            bitmap.recycle()
            pdf.close()
        }
        val keys = ImportFiles.read(draft, "keys.pdf", "", true, options)
        val base = QuestionDocument.fromText("1. 甲？\nA. 红 B. 蓝\n2. 乙？\nA. 一 B. 二", "题目.txt")
        val paper = base.parse("unknown", keys)
        assertEquals(keys.summary(), 1, paper.ocrPages)
        assertEquals(keys.summary(), listOf("B", "A"), paper.result.questions.flatMap { it.answers })
    }

    @Test fun blankPhotosDoNotCreateAnEmptyBankOrRenumberLaterPages() {
        val blank = photo(page(emptyList()))
        assertThrows(IllegalArgumentException::class.java) { images(blank) }
        val text = QuestionDocument.fromText("1. 水果？\nA. 苹果 B. 土豆", "题目.txt")
        val emptyKey = text.parse("unknown", images(blank, answers = true))
        assertTrue(emptyKey.result.questions.single().needsReview)
        assertEquals(0, emptyKey.matchedAnswers)
        assertTrue(emptyKey.result.anomalies.any { it.supplement && it.page == 1 })
        assertEquals(1, emptyKey.sources.answerPages)
        val paper = images(blank, photo(page(first))).parse("unknown")
        assertTrue(paper.result.anomalies.any { it.page == 1 })
        assertEquals(listOf(2), paper.result.questions.single().sourcePages)
    }

    @Test fun twoColumnsStaySeparate() {
        val page = page(listOf(first[0], "A. 上海    B. 北京", first[2]), columns = true)
        val document = images(photo(page))
        val paper = document.parse("unknown")
        assertEquals(document.summary(), listOf("1", "2"), paper.result.questions.map { it.originalNumber })
        assertEquals(document.summary(), listOf("B", "A", "C"), paper.result.questions.flatMap { it.answers })
    }

    @Test fun rejectNonImagesAndStopWhenCancelled() {
        val text = "1. A".toByteArray()
        for (n in listOf(0, 51)) assertThrows(IllegalArgumentException::class.java) {
            ImportFiles.readDraft(draft, "x.jpg", "", false, n, options) { error("Should not open any URI") }
        }
        assertThrows(IllegalArgumentException::class.java) { images(text, text) }
        assertThrows(IllegalArgumentException::class.java) { images(byteArrayOf(-1,-40,-1,0)) }
        var checks = 0
        val cancel = ScanOptions(context.assets, checkCancelled = { if (++checks == 5) throw CancellationException() })
        assertThrows(CancellationException::class.java) { images(photo(page(first)), scan = cancel) }
        assertEquals(5, checks)
        assertEquals(listOf("B"), images(photo(page(first))).parse("unknown").result.questions.single().answers)
    }
}

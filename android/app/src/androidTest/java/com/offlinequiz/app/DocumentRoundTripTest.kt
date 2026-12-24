package com.offlinequiz.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.offlinequiz.app.backup.BackupService
import com.offlinequiz.app.data.LibraryRepository
import com.offlinequiz.app.data.PrivatePdfStore
import com.offlinequiz.app.data.QuizDatabase
import com.offlinequiz.app.data.RoomBackupDataStore
import com.offlinequiz.app.data.RoomLibraryStore
import com.offlinequiz.app.data.UriPdfArchive
import com.offlinequiz.app.importing.ImportFiles
import com.offlinequiz.app.importing.ScanOptions
import com.offlinequiz.app.importing.QuestionDocument
import com.offlinequiz.app.model.PracticeEligibility
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocumentRoundTripTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun mixedPdfKeepsRealPagesAndFlagsEmbeddedImages() {
        val file = File.createTempFile("images", ".pdf", context.cacheDir)
        val bitmap = Bitmap.createBitmap(60, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
        val pdf = PdfDocument()
        try {
            val paint = Paint().apply { textSize = 14f }
            for (n in 1..3) {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(600, 800, n).create())
                if (n != 2) {
                    page.canvas.drawText("$n. Example?", 30f, 105f, paint)
                    page.canvas.drawText("A. Left B. Right", 30f, 180f, paint)
                    page.canvas.drawText("ANSWER: B", 30f, 202f, paint)
                }
                if (n != 1) page.canvas.drawBitmap(bitmap, 38f, 112f, paint)
                pdf.finishPage(page)
            }
            file.outputStream().use { pdf.writeTo(it) }
            val source = ImportFiles.read(file, "paper.bin", "", false, ScanOptions(context.assets))
            val doc = source.parse("unknown")
            assertEquals(3, doc.pageCount)
            assertEquals(source.geometry.completeText(false), listOf(1, 3), doc.result.questions.flatMap { it.sourcePages })
            assertFalse(doc.result.questions.first().needsReview)
            assertTrue("missing_media" in doc.result.questions.last().reviewReasons)
            assertTrue(doc.result.anomalies.any { it.page == 2 && it.type == "document" })
        } finally {
            pdf.close()
            bitmap.recycle()
            file.delete()
        }
    }

    @Test fun structuredJsonAndChineseCsvWorkOnThePlatform() {
        val json = """{"questions":[{"number":"001","stem":"题一","options":["甲","乙"],"answer":"B"},
            {"number":2,"stem":"题二","type":"true_false","answer":false}]}"""
        val data = TextImportParser.parse(json, "quiz.json")
        assertEquals(listOf("B", "×"), data.result.questions.flatMap { it.answers })
        assertTrue(data.result.questions.none { it.needsReview })
        val csv = "题干,A,B,答案\n第一题,甲,乙,A"
        assertEquals(csv, TextImportParser.decode(csv.byteInputStream(charset("GB18030"))))
    }

    @Test fun twoColumnsAndSeparateAnswersRoundTripWithLargeTextLibrary() = runBlocking {
        val root = File(context.cacheDir, "document-test-" + System.nanoTime()).apply { mkdirs() }
        val db = Room.inMemoryDatabaseBuilder(context, QuizDatabase::class.java).build()
        try {
            val file = File(root, "questions.pdf")
            val doc = PdfDocument()
            try {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(600, 800, 1).create())
                val paint = Paint().apply { textSize = 14f }
                for (i in 1..4) {
                    val x = if (i <= 2) 30f else 325f
                    val y = if (i % 2 == 1) 100f else 240f
                    page.canvas.drawText("$i. Number $i?", x, y, paint)
                    page.canvas.drawText("A. First", x, y + 25, paint)
                    page.canvas.drawText("B. Second", x, y + 50, paint)
                }
                doc.finishPage(page)
                file.outputStream().use { doc.writeTo(it) }
            } finally {
                doc.close()
            }
            val src = ImportFiles.read(file, "questions.pdf", "", false, ScanOptions(context.assets))
            assertTrue(src.parse("unknown").result.questions.all { it.needsReview })
            val key = QuestionDocument.fromText("题号,答案\n1,B\n3,B\n2,A\n4,B", "keys.csv", true)
            val merged = src.parse("unknown", key)
            val pdf = PrivatePdfStore(root)
            val store = RoomLibraryStore(db.libraryDao())
            val repo = LibraryRepository(store)
            val uuid = repo.importLibrary("自制双栏", merged.fileName, merged.pageCount, merged.result,
                UriPdfArchive(pdf, context.contentResolver, Uri.fromFile(file)), merged.sourceText)
            val questions = store.questions(uuid)
            assertEquals(listOf("1", "2", "3", "4"), questions.map { it.originalNumber })
            assertEquals(listOf("B", "A", "B", "B"), questions.flatMap { it.answers })
            assertEquals(4, PracticeEligibility.evaluate(questions).eligible.size)
            assertTrue(questions.all { q -> q.sourcePages == listOf(1) && q.sourceLines.any { it.page == 0 } })
            val content = "1. Test\nA. Red B. Blue\nANSWER: A".padEnd(512 * 1024, ' ')
            val large = TextImportParser.parse(content)
            repo.importLibrary("大文本", "large.txt", 0, large.result, sourceText = content)
            val service = BackupService(RoomBackupDataStore(db, pdf), File(root, "tmp"), root, QuizDatabase.VERSION)
            val out = ByteArrayOutputStream()
            service.export(out)
            val restored = service.commit(service.prepare(out.toByteArray().inputStream()))
            val copies = restored.libraryIds.map { requireNotNull(store.library(it)) }
            assertEquals(content, copies.single { it.sourcePageCount == 0 }.sourceText)
            val copy = copies.single { it.sourcePageCount > 0 }
            assertEquals(merged.sourceText, copy.sourceText)
            assertArrayEquals(file.readBytes(), requireNotNull(pdf.resolve(copy.pdfRelativePath)).readBytes())
            assertEquals(questions.map { it.sourceLines }, store.questions(copy.id).map { it.sourceLines })
            assertEquals(questions.map { it.answers }, store.questions(copy.id).map { it.answers })
            assertEquals(4, store.libraryIds().size)
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }
}

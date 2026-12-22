package sgline.app

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import sgline.app.export.Export
import sgline.app.library.Library
import sgline.scene.*
import sgline.store.PageLog

class DocumentTest {
    private fun runWithBook(test: suspend (Library,Document) -> Unit) {
        val root = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(), "paper-test").toFile()
        try {
            val library = Library(root)
            val d = Document.open(library,null,1)
            runBlocking { withTimeout(15000) { test(library,d) } }
        } finally { root.deleteRecursively() }
    }

    @Test fun importedPagesCannotChangeSidesOrBooks() = runWithBook { library,d ->
        val back = ImportTarget(d,Side.BACK,"image")
        assertSame(d,back.checkCurrent(d,Side.BACK))
        assertThrows(IllegalStateException::class.java) { back.checkCurrent(d,Side.FRONT) }
        assertThrows(IllegalStateException::class.java) { back.checkCurrent(Document.open(library,null,1),Side.BACK) }
        assertThrows(IllegalStateException::class.java) { ImportTarget(d,Side.BACK,"pinImage").checkCurrent(d,Side.BACK) }
    }
    @Test fun repeatedPdfAppendsKeepEachTailAndExcludeBackFromExports() = runWithBook { library,d ->
        val bytes = ByteArrayOutputStream()
        val file = PdfDocument()
        try {
            for (i in 1..3) {
                val page = file.startPage(PdfDocument.PageInfo.Builder(120,160,i).create())
                page.canvas.drawColor(if (i == 2) Color.BLACK else Color.WHITE)
                file.finishPage(page)
            }
            file.writeTo(bytes)
        } finally { file.close() }
        val images = Export.importBytes(bytes.toByteArray(), File(d.dir,"assets"))
        assertEquals(3,images.size)
        d.appendImages(library,images.drop(1),Side.FRONT)
        d.appendImages(library,images.drop(1),Side.BACK)
        assertEquals(5,d.book.pages)
        assertEquals(5,library.open(d.book.id).pages)
        val pages = (2..5).map { PageLog(library.page(d.book.id,it)).readPage() }
        assertEquals(listOf(1,1,0,0),pages.map { it.exportable().size })
        assertEquals(4,pages.map { it.items.single().id }.distinct().size)
    }
    @Test fun pageSwitchWaitsForPenUpAndIncludesTheLastStroke() = runWithBook { library,d ->
        val reopened = Document.open(library,d.book.id,1,d)
        withContext(Dispatchers.Main) {
            d.contact.value = true
            val job = async(start = CoroutineStart.UNDISPATCHED) { d.awaitSaved() }
            assertFalse(job.isCompleted)
            d.append(Edit(listOf(Stroke("S1",listOf(Pt(5f,5f),Pt(10f,12f)))),action="ink")) { assertFalse(it) }
            d.contact.value = false
            job.await()
            assertEquals("S1",reopened.history.page.items.single().id)
        }
        assertEquals("S1", d.log.readPage().items.single().id)
    }
}

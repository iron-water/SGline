package sgline.app

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import sgline.ai.replay.Replay
import sgline.ai.session.Session
import sgline.app.export.Export
import sgline.app.operations.Operations
import sgline.app.snapshot.Sheets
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

    @Test fun scaledFormulaDenominatorSurvivesSnapshotAndOfflineCircle() = runWithBook { _, d ->
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = Objects(ctx, d.dir)
        val source = """\frac{x}{\sqrt{n+1}}"""
        val formula = cache.formula(source)
        val scale = .75f
        val obj = Obj("F4", "formula", Box(100f, 160f, 100f + formula.width * scale, 160f + formula.height * scale), source)
        cache.prepare(obj)
        assertSame(formula, cache.formula(source))
        val items = listOf(obj)
        val index = Targets.index(items) + cache.parts(items)
        val key = "F4.den"
        val den = index.getValue(key)
        val local = formula.parts.getValue("den")
        assertEquals(100f + local.cx * scale, den.cx, .01f)
        assertEquals(160f + local.cy * scale, den.cy, .01f)
        assertEquals(local.width * scale, den.width, .01f)
        val range = formula.sourceRanges.getValue("den")
        assertEquals("""{\sqrt{n+1}}""", source.substring(range.start, range.endExclusive))
        val capture = Sheets.capture(items, index, "", 1, den, Paper.PLAIN) { c, o -> cache.draw(c, o, false) }
        val snapshot = capture.getJSONObject("snapshot")
        val entry = snapshot.getJSONArray("objects").getJSONObject(0)
        assertEquals(source, entry.getString("tex"))
        val parts = entry.getJSONArray("parts")
        val part = (0 until parts.length()).map { parts.getJSONObject(it) }.single { it.getString("id") == key }
        assertEquals(den.left.toDouble(), part.getJSONObject("box").getDouble("left"), .01)
        val session = Session(ctx, d.dir)
        val request = session.event("ask", JSONObject().put("target", key).put("verb", "ask").put("context", snapshot)).single()
        val call = Replay(ctx).calls("ask", key).first().put("req", request.getLong("id")).put("id", "c0")
        val apply = session.event("call", call).single()
        val stroke = Operations.plan(listOf(apply), items, index, d::fresh).put.single() as Stroke
        assertEquals(Author.AI, stroke.author)
        assertFalse(stroke.kept)
        assertEquals(den.cx, stroke.box.cx, .01f)
        assertEquals(den.cy, stroke.box.cy, .01f)
        assertTrue(stroke.box.width > den.width && stroke.box.height > den.height)
        assertEquals(stroke.points.first().x, stroke.points.last().x, .01f)
        assertEquals(stroke.points.first().y, stroke.points.last().y, .01f)
        val bitmap = Sheets.render(items + stroke, Paper.PLAIN) { c, o -> cache.draw(c, o, false) }
        try {
            fun hasPixel(box: Box, test: (Int) -> Boolean) = (box.top.toInt()..box.bottom.toInt()).any { y ->
                (box.left.toInt()..box.right.toInt()).any { x -> test(bitmap.getPixel(x, y)) }
            }
            assertTrue(hasPixel(den) { Color.red(it) < 100 && Color.green(it) < 100 })
            // Validate the rendered contour on all sides. A smoothed, displaced oval can still
            // intersect some pixels inside the expected box while excluding the radical.
            for (point in listOf(0, 8, 16, 24).map(stroke.points::get)) {
                val edge = Box(point.x, point.y, point.x, point.y).pad(1.5f)
                assertTrue("Missing circle edge at $point", hasPixel(edge) { Color.green(it) > Color.red(it) + 25 })
            }
            File(ctx.cacheDir, "formula-circle.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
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

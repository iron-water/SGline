package sgline.app.snapshot

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.PAGE_W
import sgline.scene.Page
import sgline.scene.Paper
import sgline.scene.Side
import sgline.scene.Targets

class SheetsTest {
    @Test fun previewAndExportShareDrawingAndExcludePrivateContent() {
        val front = Obj("C1", "text", Box(20f, 20f, 80f, 80f), "front")
        val temp = Obj("C2", "text", Box(120f, 20f, 180f, 80f), "temp", author = Author.AI, kept = false)
        val back = Obj("C3", "text", Box(220f, 20f, 280f, 80f), "back", side = Side.BACK)
        val keptStrip = Obj("C4", "text", Box(24f, 212f, 184f, 262f), "keep", seam = 200f, folded = true)
        val page = Page(listOf(front, temp, back, keptStrip))
        val preview = Sheets.render(page.items, Paper.PLAIN, ::rectangle)
        val output = Sheets.export(page, Paper.PLAIN) { canvas, obj ->
            if (obj.id == keptStrip.id) assertSame(keptStrip, obj)
            rectangle(canvas, obj)
        }
        try {
            assertEquals(Color.RED, preview.getPixel(140, 40))
            assertFalse(preview.getPixel(240, 40) == Color.BLUE)
            assertEquals(2, output.size)
            assertEquals(Color.BLACK, output[0].getPixel(40, 40))
            assertFalse(output[0].getPixel(140, 40) == Color.RED)
            assertFalse(output[0].getPixel(240, 40) == Color.BLUE)
            assertFalse(output[0].getPixel(44, 240) == Color.GREEN)
            assertEquals(Color.GREEN, output[1].getPixel(44, 35))
        } finally {
            preview.recycle()
            output.forEach(Bitmap::recycle)
        }
    }

    @Test fun modelCaptureIncludesTemporaryStripAndCropsKeptStrip() {
        val temp = Obj("C2", "text", Box(120f, 212f, 180f, 252f), "temp", author = Author.AI,
            kept = false, seam = 200f, folded = true)
        val kept = Obj("C4", "text", Box(120f, 412f, 180f, 452f), "kept", seam = 400f)
        val back = Obj("C3", "text", Box(120f, 412f, 180f, 452f), "back", side = Side.BACK)
        val items = listOf(temp, kept, back)
        val result = Sheets.capture(items, Targets.index(items), "题目", 2, kept.box, Paper.PLAIN, ::rectangle)
        val snapshot = result.getJSONObject("snapshot")
        assertEquals(2, snapshot.getJSONArray("objects").length())
        assertEquals("题目", snapshot.getString("pinned"))
        val whole = decoded(snapshot.getString("image"))
        val crop = decoded(result.getString("crop"))
        try {
            val scale = whole.width / PAGE_W
            val tempPixel = whole.getPixel((150 * scale).toInt(), (230 * scale).toInt())
            assertTrue(Color.red(tempPixel) > 200 && Color.green(tempPixel) < 40 && Color.blue(tempPixel) < 40)
            val cropCenter = crop.getPixel(crop.width / 2, crop.height / 2)
            assertTrue(Color.green(cropCenter) > 200 && Color.red(cropCenter) < 40 && Color.blue(cropCenter) < 40)
            assertTrue(whole.height <= 1300 && whole.width <= 1300)
            assertTrue(crop.height < whole.height && crop.width < whole.width)
        } finally {
            whole.recycle()
            crop.recycle()
        }
    }

    private fun rectangle(canvas: Canvas, obj: Obj) {
        val color = when (obj.id) {
            "C2" -> Color.RED
            "C3" -> Color.BLUE
            "C4" -> Color.GREEN
            else -> Color.BLACK
        }
        val box = obj.box
        canvas.drawRect(box.left, box.top, box.right, box.bottom, Paint().apply { this.color = color })
    }

    private fun decoded(uri: String): Bitmap {
        assertTrue(uri.startsWith("data:image/jpeg;base64,"))
        val bytes = Base64.decode(uri.substringAfter(','), Base64.NO_WRAP)
        assertTrue(bytes.size <= 384 * 1024)
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }
}

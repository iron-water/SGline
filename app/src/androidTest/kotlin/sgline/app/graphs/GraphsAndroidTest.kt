package sgline.app.graphs

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.canvas.PaperView
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Paper
import sgline.scene.Pt

class GraphsAndroidTest {
    @Test fun drawsTheReplayExponentWithNativeQuickJs() {
        val o = obj("""{"near":"L17","expr":"x^20","x":[0,1]}""")
        Graphs.prepare(o)
        val parts = Graphs.parts(o)
        assertTrue(parts.getValue("P1.curve1").width > 390f)
        val xAxis = parts.getValue("P1.xAxis")
        withBitmap(o) { bitmap ->
            assertTrue(bitmap.greenNear(244, (xAxis.cy - o.box.top).toInt()))
            assertTrue(bitmap.greenNear(404, 152))
        }
    }

    @Test fun fingerDragInThePaperSeamChangesTheQuickJsCurve() {
        val o = obj(Graphs.sample("plot"))
        Graphs.prepare(o)
        val handle = Graphs.parts(o).getValue("P1.slider.n")
        var after: Obj? = null
        val instrument = InstrumentationRegistry.getInstrumentation()
        instrument.runOnMainSync {
            val page = PaperView(instrument.targetContext)
            page.layout(0, 0, PAGE_W.toInt(), PAGE_H.toInt())
            page.show(listOf(o), Brush(), Paper.PLAIN, false, o.seam, 225f, null)
            page.onStroke = { _, _, _ -> error("slider movement was dispatched as ink") }
            page.onControlDrag = { start, end ->
                after = Graphs.drag(o, start, end)
                after != null
            }
            val down = SystemClock.uptimeMillis()
            page.touch(down, 0, MotionEvent.ACTION_DOWN, Pt(handle.cx, handle.cy))
            page.touch(down, 15, MotionEvent.ACTION_MOVE, Pt(handle.cx - 120f, handle.cy))
            page.touch(down, 30, MotionEvent.ACTION_UP, Pt(o.box.left + 20f, handle.cy))
        }
        val changed = requireNotNull(after)
        assertEquals(1.0, JSONObject(changed.body).getJSONObject("values").getDouble("n"), 0.0)
        Graphs.prepare(changed)
        withBitmap(o) { before ->
            withBitmap(changed) { updated ->
                assertTrue(before.greenNear(244, 144))
                assertTrue(updated.greenNear(244, 90))
            }
        }
    }

    private fun obj(data: String) = Obj("P1", "plot", Box(24f, 92f, 484f, 290f), data, author = Author.AI, seam = 80f)

    private fun withBitmap(obj: Obj, test: (Bitmap) -> Unit) {
        val bitmap = Bitmap.createBitmap(obj.box.width.toInt(), obj.box.height.toInt(), Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            Graphs.draw(Canvas(bitmap), obj, dark = false)
            test(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun Bitmap.greenNear(x: Int, y: Int): Boolean = (x - 2..x + 2).any { col ->
        (y - 2..y + 2).any { row ->
            val pixel = getPixel(col, row)
            Color.green(pixel) - Color.red(pixel) > 30
        }
    }

    private fun PaperView.touch(down: Long, elapsed: Long, action: Int, p: Pt) {
        val event = MotionEvent.obtain(down, down + elapsed, action, p.x, p.y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try {
            onTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}

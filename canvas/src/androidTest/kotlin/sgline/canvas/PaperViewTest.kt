package sgline.canvas

import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Paper
import sgline.scene.Pt
import sgline.scene.Stroke
import sgline.scene.Tool

@RunWith(AndroidJUnit4::class)
class PaperViewTest {
    @Test fun deliversMouseAndTouchTrailsOnUpInCanonicalCoordinates() = onMain { view ->
        val trails = mutableListOf<List<Pt>>()
        view.onStroke = { points, brush, started ->
            assertEquals(Tool.PEN, brush.tool)
            assertTrue(started > 0)
            trails += points
        }
        view.show(emptyList(), Brush(), Paper.DOTS, false, 100f, 60f, null)
        for ((pointer, source) in listOf(MotionEvent.TOOL_TYPE_MOUSE to InputDevice.SOURCE_MOUSE,
            MotionEvent.TOOL_TYPE_FINGER to InputDevice.SOURCE_TOUCHSCREEN)) {
            val start = SystemClock.uptimeMillis()
            view.send(start, MotionEvent.ACTION_DOWN, 20f, 200f, pointer, source)
            view.send(start, MotionEvent.ACTION_MOVE, 44f, 215f, pointer, source, delay = 8)
            view.send(start, MotionEvent.ACTION_UP, 60f, 220f, pointer, source, delay = 16)
        }
        assertEquals(2, trails.size)
        for (points in trails) {
            assertEquals(Pt(20f, 140f), points.first())
            assertEquals(Pt(60f, 160f, ms = 16), points.last())
        }
    }

    @Test fun shortTapIsOfferedBeforeWritingAndDeclineKeepsTheStroke() = onMain { view ->
        val taps = mutableListOf<Pt>()
        val strokes = mutableListOf<Pt>()
        view.onTap = { point ->
            taps += point
            point.x == 20f
        }
        view.onStroke = { points, _, _ -> strokes += points.first() }
        val start = SystemClock.uptimeMillis()
        view.send(start, MotionEvent.ACTION_DOWN, 20f, 80f)
        view.send(start, MotionEvent.ACTION_UP, 20f, 80f, delay = 10)
        view.send(start, MotionEvent.ACTION_DOWN, 35f, 80f, MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE)
        view.send(start, MotionEvent.ACTION_UP, 35f, 80f, MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE, 10)
        assertEquals(listOf(Pt(20f, 80f), Pt(35f, 80f)), taps)
        assertEquals(listOf(Pt(35f, 80f)), strokes)
    }

    @Test fun holdAndConsumedDragLeaveNoStrokeButDeclinedDragStillWrites() = onMain { view ->
        val holds = mutableListOf<Pt>()
        val drags = mutableListOf<Pair<Pt, Pt>>()
        val paths = mutableListOf<List<Pt>>()
        view.onTap = { error("hold and drag should not tap") }
        view.onHold = { holds += it }
        view.onControlDrag = { start, end ->
            drags += start to end
            start.x < 40f
        }
        view.onStroke = { points, _, _ -> paths += points }
        val down = SystemClock.uptimeMillis()
        val holdTime = ViewConfiguration.getLongPressTimeout().toLong()
        view.send(down, MotionEvent.ACTION_DOWN, 80f, 30f, MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE)
        view.send(down, MotionEvent.ACTION_UP, 80f, 30f, MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE, holdTime + 1)
        view.send(down, MotionEvent.ACTION_DOWN, 100f, 30f)
        view.send(down, MotionEvent.ACTION_UP, 100f, 30f, delay = holdTime + 1)
        view.send(down, MotionEvent.ACTION_DOWN, 20f, 50f)
        view.send(down, MotionEvent.ACTION_MOVE, 100f, 55f, delay = 15)
        view.send(down, MotionEvent.ACTION_UP, 130f, 60f, delay = 20)
        view.send(down, MotionEvent.ACTION_DOWN, 120f, 70f)
        view.send(down, MotionEvent.ACTION_MOVE, 200f, 75f, delay = 15)
        view.send(down, MotionEvent.ACTION_UP, 230f, 80f, delay = 20)
        assertEquals(listOf(Pt(80f, 30f), Pt(100f, 30f)), holds)
        assertEquals(listOf(Pt(20f, 50f) to Pt(130f, 60f), Pt(120f, 70f) to Pt(230f, 80f)), drags)
        assertEquals(listOf(listOf(Pt(120f, 70f), Pt(200f, 75f, ms = 15), Pt(230f, 80f, ms = 20))), paths)
    }

    @Test fun consumedFingerTapAndCancellationDoNotSuppressStylusInkInSeam() = onMain { view ->
        val taps = mutableListOf<Pt>()
        val saved = mutableListOf<Stroke>()
        view.onInk = { points, style, started, seam ->
            Stroke("ink", points, style, started, seam = seam).also { saved += it }
        }
        view.onTap = {
            taps += it
            true
        }
        view.show(emptyList(), Brush(), Paper.DOTS, false, 100f, 60f, null)
        val start = SystemClock.uptimeMillis()
        view.send(start, MotionEvent.ACTION_DOWN, 20f, 130f)
        view.send(start, MotionEvent.ACTION_UP, 20f, 130f, delay = 12)
        view.send(start, MotionEvent.ACTION_DOWN, 20f, 210f)
        view.send(start, MotionEvent.ACTION_CANCEL, 40f, 210f, delay = 16)
        val stylusStart = SystemClock.uptimeMillis()
        view.send(stylusStart, MotionEvent.ACTION_DOWN, 30f, 130f, MotionEvent.TOOL_TYPE_STYLUS, InputDevice.SOURCE_STYLUS)
        view.send(stylusStart, MotionEvent.ACTION_UP, 30f, 130f, MotionEvent.TOOL_TYPE_STYLUS, InputDevice.SOURCE_STYLUS, 12)
        assertEquals(listOf(Pt(20f, 130f)), taps)
        assertEquals(100f, saved.single().seam)
        assertEquals(130f, saved.single().points.first().y)
    }

    @Test fun resizeAndRejectedHoldKeepSlowDotsAndChangedLayoutKeepsStrokeCoordinates() = onMain { view ->
        val saved = mutableListOf<Stroke>()
        var tries = 0
        view.onTryHold = { tries++; false }
        view.onInk = { points, style, started, seam ->
            Stroke("ink", points, style, started, seam = seam).also { saved += it }
        }
        val down = SystemClock.uptimeMillis()
        view.send(down, MotionEvent.ACTION_DOWN, 110f, 190f)
        view.layout(0, 0, 430, 600)
        view.show(emptyList(), Brush(), Paper.PLAIN, true, 50f, 100f, null)
        view.send(down, MotionEvent.ACTION_UP, 110f, 190f, delay = ViewConfiguration.getLongPressTimeout() + 10L)
        assertEquals(1, tries)
        assertEquals(Pt(110f, 190f), saved.single().points.first())
        assertEquals(190f, saved.single().points.last().y)
        assertEquals(null, saved.single().seam)
    }

    @Test fun seamButtonReservesPageTurnCornerWhenPannedToTheTop() = onMain { _ ->
        val controls = SeamControls(1f)
        val anchors = mapOf(100f to PaperWindow(120f, false, 0f))
        val layout = PaperLayout.expanded(anchors)
        val viewport = PaperViewport()
        viewport.fit(595, 700, PAGE_H)
        viewport.move(0f, 100f, 0f, 5f, 1f, PAGE_H)
        controls.position(layout, anchors, viewport, 595, 700)
        assertEquals(null, controls.hit(571f, 24f, stylus = false))
        assertEquals(100f, controls.hit(523f, 24f, stylus = true))
    }

    @Test fun controlsToggleExactlyOneWindowWithoutLeavingInk() = onMain { view ->
        val first = Obj("first", "text", Box(10f, 110f, 200f, 150f), "a", seam = 100f, folded = true)
        val second = first.copy(id = "other", box = first.box.translate(0f, 180f), seam = 280f, folded = false)
        val toggled = mutableListOf<Float>()
        view.onToggleSeam = { toggled.add(it) }
        view.onInk = { _, _, _, _ -> error("button left ink") }
        view.seamDurationMillis = 0
        view.show(listOf(first, second), Brush(), Paper.PLAIN, false, null)
        val start = SystemClock.uptimeMillis()
        val density = view.resources.displayMetrics.density
        val y = maxOf(100f, 24f * density)
        val x = PAGE_W - (if (y < 72f * density) 72f else 24f) * density
        view.send(start, MotionEvent.ACTION_DOWN, x, y)
        view.send(start, MotionEvent.ACTION_UP, x, y, delay = 8)
        assertEquals(listOf(100f), toggled)
        view.show(listOf(first.copy(folded = false), second), Brush(), Paper.PLAIN, false, null)
        assertEquals(listOf(100f, 280f), view.paperLayout.openings.map { it.seam })
    }

    @Test fun scrollSecondStripThenEraseAtItsOwnCanonicalLocation() = onMain { view ->
        val first = Obj("first", "text", Box(10f, 110f, 200f, 150f), "a", seam = 100f)
        val second = first.copy(id = "other", box = Box(10f, 310f, 300f, 1200f), seam = 300f)
        view.show(listOf(first, second), Brush(), Paper.PLAIN, false, null)
        val start = SystemClock.uptimeMillis()
        view.send(start, MotionEvent.ACTION_DOWN, 100f, 580f)
        view.send(start, MotionEvent.ACTION_MOVE, 100f, 480f, delay = 8)
        view.send(start, MotionEvent.ACTION_UP, 100f, 480f, delay = 16)
        assertEquals(0f, view.paperLayout.openingAt(100f)?.scroll)
        assertEquals(100f, view.paperLayout.openingAt(300f)?.scroll)
        val erased = mutableListOf<Pt>()
        view.onTap = { error("eraser must not activate a control") }
        view.onInk = { points, brush, _, seam ->
            assertEquals(Tool.ERASER, brush.tool)
            assertEquals(300f, seam)
            erased += points.first()
            null
        }
        view.show(listOf(first, second), Brush(Tool.ERASER), Paper.PLAIN, false, null)
        view.send(start, MotionEvent.ACTION_DOWN, 100f, 480f)
        view.send(start, MotionEvent.ACTION_UP, 100f, 480f, delay = 10)
        assertEquals(listOf(Pt(100f, 472f)), erased)
    }

    @Test fun composesHighlighterObjectsAndPenWithAnExpandedSeam() = onMain { view ->
        val marker = Stroke("marker", listOf(Pt(30f, 220f), Pt(180f, 220f, ms = 100)),
            Brush(Tool.HIGHLIGHTER, Color.YELLOW, 30f))
        val objectOnPage = Obj("object", "formula", Box(60f, 207f, 140f, 232f), "x")
        val objectInSeam = Obj("folded", "text", Box(60f, 155f, 140f, 172f), "y", seam = 140f)
        val pen = Stroke("pen", listOf(Pt(80f, 220f), Pt(120f, 220f, ms = 100)), Brush(color = Color.RED, width = 10f))
        val paint = Paint()
        view.drawObject = { canvas, obj ->
            paint.color = if (obj.seam == null) Color.BLUE else Color.MAGENTA
            val box = obj.box
            canvas.drawRect(box.left, box.top, box.right, box.bottom, paint)
        }
        view.show(listOf(pen, objectOnPage, objectInSeam, marker), Brush(), Paper.PLAIN, false, 140f, 65f, null)
        val bitmap = view.snapshot()
        try {
            assertEquals(PAGE_W.toInt(), bitmap.width)
            assertEquals(PAGE_H.toInt() + 65, bitmap.height)
            assertEquals(Color.MAGENTA, bitmap.getPixel(100, 160))
            assertEquals(Color.BLUE, bitmap.getPixel(70, 285))
            val red = bitmap.getPixel(100, 285)
            assertTrue(Color.red(red) > Color.blue(red))
            val yellow = bitmap.getPixel(155, 285)
            assertTrue(Color.blue(yellow) < Color.red(yellow))
        } finally {
            bitmap.recycle()
        }
    }

    private fun onMain(test: (PaperView) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = PaperView(instrumentation.targetContext)
            val width = PAGE_W.toInt()
            val height = PAGE_H.toInt()
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            test(view)
        }
    }

    private fun PaperView.send(start: Long, action: Int, x: Float, y: Float,
        tool: Int = MotionEvent.TOOL_TYPE_FINGER, source: Int = InputDevice.SOURCE_TOUCHSCREEN, delay: Long = 0) {
        val pointer = MotionEvent.PointerProperties().apply {
            id = 1
            toolType = tool
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = .1f
        }
        val button = if (source == InputDevice.SOURCE_MOUSE && action != MotionEvent.ACTION_UP) MotionEvent.BUTTON_PRIMARY else 0
        val event = MotionEvent.obtain(start, start + delay, action, 1, arrayOf(pointer), arrayOf(coords),
            0, button, 1f, 1f, 0, 0, source, 0)
        try {
            onTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}

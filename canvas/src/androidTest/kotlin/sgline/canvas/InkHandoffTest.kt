package sgline.canvas

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke as InkStroke
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import sgline.scene.Brush
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Paper
import sgline.scene.Pt
import sgline.scene.Stroke

private const val COORDINATE_TOLERANCE_PT = 0.001f

class InkHandoffActivity : Activity()

@RunWith(AndroidJUnit4::class)
class InkHandoffTest {
    @Test fun wetInkHandoffPreservesBothEndpointsAndLeavesTheOriginClear() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InkHandoffActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val width = PAGE_W.toInt()
        val height = PAGE_H.toInt()
        val brush = Brush(width = 3.5f)
        val traces = listOf(
            listOf(Pt(71.4f, 142.8f), Pt(87.6f, 149.6f, ms = 47), Pt(100.1f, 154.7f, ms = 83),
                Pt(113.9f, 160.5f, ms = 123), Pt(123.9f, 164.7f, ms = 152), Pt(124.9f, 165.1f, ms = 156)),
            listOf(Pt(154.7f, 142.8f), Pt(208.2f, 165.1f, ms = 309)),
        )
        val laidOut = CountDownLatch(1)
        val handedOff = CountDownLatch(traces.size)
        val saved = mutableListOf<Stroke>()
        val native = mutableListOf<InkStroke>()
        lateinit var paper: PaperView
        try {
            instrumentation.runOnMainSync {
                val root = FrameLayout(activity)
                paper = PaperView(activity)
                paper.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> laidOut.countDown() }
                paper.show(emptyList(), brush, Paper.PLAIN, false, null, 0f, null)
                paper.onStroke = { points, style, started ->
                    saved += Stroke("stroke-${saved.size}", points, style, started)
                    paper.show(saved.toList(), brush, Paper.PLAIN, false, null, 0f, null)
                }
                root.addView(paper, FrameLayout.LayoutParams(width, height))
                activity.setContentView(root)
            }
            assertTrue("PaperView was laid out", laidOut.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                val wet = (0 until paper.childCount).map(paper::getChildAt).filterIsInstance<InProgressStrokesView>().single()
                wet.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
                    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) {
                        native.addAll(strokes.values)
                        repeat(strokes.size) { handedOff.countDown() }
                    }
                })
            }
            for (trace in traces) paper.send(instrumentation, trace)
            assertTrue("Ink handed both strokes to the dry layer", handedOff.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                assertEquals(traces.size, saved.size)
                // Android quantizes MotionEvent coordinates to 1/1024 px. This view uses 1 px per
                // page point, so only x and y may differ from the fixture by up to 0.001 pt.
                for ((strokeIndex, trace) in traces.withIndex()) {
                    val recorded = saved[strokeIndex].points
                    assertEquals("Stroke $strokeIndex point count", trace.size, recorded.size)
                    for ((pointIndex, expected) in trace.withIndex()) {
                        val actual = recorded[pointIndex]
                        val label = "Stroke $strokeIndex point $pointIndex"
                        assertEquals("$label x", expected.x, actual.x, COORDINATE_TOLERANCE_PT)
                        assertEquals("$label y", expected.y, actual.y, COORDINATE_TOLERANCE_PT)
                        assertEquals("$label pressure", expected.pressure, actual.pressure, 0f)
                        assertEquals("$label tilt", expected.tilt, actual.tilt, 0f)
                        assertEquals("$label time", expected.ms, actual.ms)
                    }
                }
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    // Draw the actual dry child after the listener has transferred the native strokes.
                    paper.getChildAt(0).draw(Canvas(bitmap))
                    assertFalse("Dry tiles contain stray ink above the recorded strokes", bitmap.hasInk(0, 0, 215, 125))
                    assertTrue("First stroke is visible near its start", bitmap.hasInk(69, 140, 79, 148))
                    assertTrue("First stroke is visible near its end", bitmap.hasInk(119, 161, 128, 168))
                    assertTrue("Two-sample stroke begins at the recorded start", bitmap.hasInk(152, 140, 163, 148))
                    assertTrue("Two-sample stroke ends at the recorded end", bitmap.hasInk(202, 161, 211, 168))
                } finally {
                    bitmap.recycle()
                }
                assertEquals(traces.size, native.size)
                for ((trace, stroke) in traces.zip(native)) {
                    val inputs = stroke.inputs
                    for ((expected, index) in listOf(trace.first() to 0, trace.last() to inputs.size - 1)) {
                        val input = inputs[index]
                        assertEquals(expected.x, input.x, COORDINATE_TOLERANCE_PT)
                        assertEquals(expected.y, input.y, COORDINATE_TOLERANCE_PT)
                        assertEquals(expected.pressure, input.pressure, 0f)
                        assertEquals(expected.ms.toLong(), input.elapsedTimeMillis)
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun acceptedInkOutlivesDelayedPublicationAndIsRemovedByAuthoritativeUndo() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InkHandoffActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val laidOut = CountDownLatch(1)
        val handedOff = CountDownLatch(1)
        val brush = Brush(width = 5f)
        lateinit var paper: PaperView
        lateinit var saved: Stroke
        try {
            instrumentation.runOnMainSync {
                paper = PaperView(activity)
                paper.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> laidOut.countDown() }
                paper.show(emptyList(), brush, Paper.PLAIN, false, null)
                paper.onInk = { points, style, started, seam ->
                    Stroke("saved", points, style, started, seam = seam).also { saved = it }
                }
                val root = FrameLayout(activity)
                root.addView(paper, FrameLayout.LayoutParams(PAGE_W.toInt(), PAGE_H.toInt()))
                activity.setContentView(root)
            }
            assertTrue(laidOut.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                val wet = (0 until paper.childCount).map(paper::getChildAt).filterIsInstance<InProgressStrokesView>().single()
                wet.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
                    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) = handedOff.countDown()
                })
            }
            paper.send(instrumentation, listOf(Pt(30f, 80f), Pt(150f, 80f, ms = 55)))
            assertTrue(handedOff.await(5, TimeUnit.SECONDS))
            SystemClock.sleep(650L) // Beyond the former preview timeout. The UI thread remains free to draw.
            instrumentation.runOnMainSync {
                val bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
                try {
                    fun hasDryInk(): Boolean {
                        paper.getChildAt(0).draw(Canvas(bitmap))
                        return bitmap.hasInk(55, 74, 125, 86)
                    }
                    assertTrue(hasDryInk())
                    paper.show(listOf(saved), brush, Paper.PLAIN, false, null)
                    assertTrue(hasDryInk())
                    paper.show(emptyList(), brush, Paper.PLAIN, false, null)
                    assertFalse(hasDryInk())
                } finally { bitmap.recycle() }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun PaperView.send(instrumentation: Instrumentation, trace: List<Pt>) {
        val down = SystemClock.uptimeMillis()
        for ((index, point) in trace.withIndex()) {
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                trace.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val due = down + point.ms
            SystemClock.sleep((due - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            instrumentation.runOnMainSync {
                val event = MotionEvent.obtain(down, due, action, point.x, point.y, 0)
                try {
                    dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }
        }
    }

    private fun Bitmap.hasInk(left: Int, top: Int, right: Int, bottom: Int): Boolean =
        (top until bottom).any { y -> (left until right).any { x -> Color.red(getPixel(x, y)) < 128 } }
}

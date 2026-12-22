package sgline.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormulaEngineTest {
    private val engine = FormulaEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test
    fun drawUsesCallerInkAndPartsScaleWithTheFormula() {
        val source = """\frac{\htmlId{top}{x}}{\sqrt{n+1}}"""
        val large = engine.layout(source, 32f)
        val small = engine.layout(source, 16f)
        val denominator = large.parts.getValue("den")
        assertEquals(small.width * 2, large.width, 0.001f)
        assertEquals(small.parts.getValue("den").bottom * 2, denominator.bottom, 0.001f)
        assertTrue(large.parts.getValue("top").bottom < denominator.top)
        val denRange = large.sourceRanges.getValue("den")
        assertEquals("""{\sqrt{n+1}}""", source.substring(denRange.start, denRange.endExclusive))

        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        large.draw(canvas, 5f, 7f, Color.RED)
        assertTrue(hasRedInk(bitmap, 5, 7, 150, 110))
        val radicand = large.parts.getValue("radicand")
        assertTrue(hasRedInk(
            bitmap, 5 + radicand.left.toInt(), 7 + radicand.top.toInt(),
            6 + radicand.right.toInt(), 8 + radicand.bottom.toInt(),
        ))
    }

    @Test
    fun invalidLayoutDoesNotPreventTheNextFormula() {
        assertThrows(IllegalArgumentException::class.java) { engine.layout("""\frac{x}{""", 20f) }
        assertTrue(engine.layout("x", 20f).width > 0f)
    }

    @Test
    fun streamStacksLinesAndOffsetsSourceRangesIntoTheJoinedInput() {
        val size = 24f
        val first = """\text{𠮷}+\frac{a}{b}"""
        val second = """\frac{c}{d}"""
        val lines = listOf(first, second)
        val stream = engine.stream(size, lineGapEm = 0.25f)
        val frame = stream.update(lines)
        val firstLayout = engine.layout(first, size)
        val secondLayout = engine.layout(second, size)
        val secondTop = firstLayout.height + size * 0.25f
        val denominator = frame.formula.parts.getValue("line2.den")
        assertFalse(frame.pendingTail)
        assertEquals(firstLayout.parts.getValue("den"), frame.formula.parts.getValue("line1.den"))
        assertEquals(secondLayout.parts.getValue("den").top + secondTop, denominator.top, 0.001f)
        assertEquals(secondTop + secondLayout.height, frame.formula.height, 0.001f)
        assertEquals(maxOf(firstLayout.width, secondLayout.width), frame.formula.width, 0.001f)
        val range = frame.formula.sourceRanges.getValue("line2.den")
        assertEquals("{d}", lines.joinToString("\n").substring(range.start, range.endExclusive))

        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
        frame.formula.draw(Canvas(bitmap), 6f, 8f, Color.RED)
        assertTrue(hasRedInk(bitmap, 6, 8 + secondTop.toInt(), 155, 110))
    }

    @Test
    fun streamCanPreviewAnIncompleteTailAndFinishItLater() {
        val stream = engine.stream(24f)
        val first = """\frac{a}{b}"""
        val partial = """\sqrt{"""
        val preview = stream.update(listOf(first, partial), allowIncompleteLastLine = true)
        assertTrue(preview.pendingTail)
        assertFalse("line2.radicand" in preview.formula.parts)
        assertThrows(IllegalArgumentException::class.java) { stream.update(listOf(first, partial)) }
        val completed = stream.update(listOf(first, partial + "x}"))
        assertFalse(completed.pendingTail)
        assertTrue("line2.radicand" in completed.formula.parts)
        assertEquals(preview.formula.parts.getValue("line1.den"), completed.formula.parts.getValue("line1.den"))
    }

    private fun hasRedInk(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        for (y in top until bottom) {
            for (x in left until right) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) > 128 && Color.red(pixel) > 220 && Color.green(pixel) < 40) return true
            }
        }
        return false
    }
}

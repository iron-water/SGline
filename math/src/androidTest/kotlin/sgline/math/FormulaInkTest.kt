package sgline.math

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import sgline.scene.Box

private const val ORIGIN = 24f
private const val EPSILON = 0.001f
private const val SLACK = 0.01f

/**
 * Pixel checks that the ink a formula paints agrees with the boxes and colours
 * the engine reports. Screenshots and timings live outside this class.
 */
@RunWith(AndroidJUnit4::class)
class FormulaInkTest {
    private val engine = FormulaEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test
    fun callerInkAndExplicitTexColorAreBothHonoured() {
        val formula = engine.layout("""\htmlId{plain}{x}+\textcolor{#0000ff}{\htmlId{tint}{y}}""", 40f)
        val plain = formula.parts.getValue("plain")
        val tint = formula.parts.getValue("tint")
        val bitmap = inkBitmap(formula)
        formula.draw(Canvas(bitmap), ORIGIN, ORIGIN, Color.RED)

        assertTrue("caller ink must colour uncoloured glyphs", anyInk(bitmap, plain, ORIGIN, ORIGIN, ::isRedInk))
        assertTrue("an explicit TeX colour must survive the caller colour", anyInk(bitmap, tint, ORIGIN, ORIGIN, ::isBlueInk))
        assertFalse("caller ink must not repaint a TeX coloured part", anyInk(bitmap, tint, ORIGIN, ORIGIN, ::isRedInk))
        assertFalse("a TeX colour must stay inside its own part", anyInk(bitmap, plain, ORIGIN, ORIGIN, ::isBlueInk))
    }

    @Test
    fun chineseTextFallsBackToSystemGlyphs() {
        val size = 36f
        val formula = engine.layout("""\text{中文}""", size)
        assertTrue("two CJK glyphs must keep their advance", formula.width > size * 1.2f)
        assertTrue("CJK glyphs must keep a real line height", formula.height > size * 0.5f)

        val bitmap = inkBitmap(formula)
        formula.draw(Canvas(bitmap), ORIGIN, ORIGIN, Color.BLACK)
        val left = ORIGIN.toInt()
        val top = ORIGIN.toInt()
        val right = (ORIGIN + formula.width).toInt()
        val bottom = (ORIGIN + formula.height).toInt()
        assertTrue("Chinese text must paint ink", anyPixel(bitmap, left, top, right, bottom, ::isInk))
        val middle = (ORIGIN + formula.width / 2f).toInt()
        assertTrue("the second Chinese glyph must paint its own ink", anyPixel(bitmap, middle, top, right, bottom, ::isInk))
    }

    @Test
    fun limitsRadicalsAndMatrixInkSitInsideTheirBoxes() {
        val formula = engine.layout(
            """\sum_{i=1}^{n}\sqrt[3]{\frac{a}{b}}+\begin{pmatrix}x&y\\z&w\end{pmatrix}""",
            36f,
        )
        val parts = formula.parts
        val names = listOf(
            "num", "den", "radicand", "index", "upper", "lower", "sup", "sub",
            "r1c1", "r1c2", "r2c1", "r2c2",
        )
        for (name in names) assertTrue("missing part $name", name in parts)

        val bitmap = inkBitmap(formula)
        formula.draw(Canvas(bitmap), ORIGIN, ORIGIN, Color.BLACK)
        for (name in names) {
            val box = parts.getValue(name)
            assertTrue("no ink inside part $name", anyInk(bitmap, box, ORIGIN, ORIGIN, ::isInk))
            assertTrue(
                "part $name escapes the formula box",
                box.left >= -SLACK && box.top >= -SLACK &&
                    box.right <= formula.width + SLACK && box.bottom <= formula.height + SLACK,
            )
        }

        assertEquals("limits must also answer to sup", parts.getValue("upper"), parts.getValue("sup"))
        assertEquals("limits must also answer to sub", parts.getValue("lower"), parts.getValue("sub"))
        assertTrue("numerator must sit above the denominator", parts.getValue("num").bottom < parts.getValue("den").top)
        assertTrue("upper limit must sit above the lower limit", parts.getValue("upper").cy < parts.getValue("lower").cy)
        assertTrue("matrix columns must run left to right", parts.getValue("r1c1").cx < parts.getValue("r1c2").cx)
        assertTrue("matrix rows must run top to bottom", parts.getValue("r1c1").cy < parts.getValue("r2c1").cy)
    }

    @Test
    fun drawingHonoursTheCanvasTranslationAndScale() {
        val formula = engine.layout("""\frac{a}{b}""", 20f)
        val denominator = formula.parts.getValue("den")
        val shiftX = 120f
        val shiftY = 90f
        val zoom = 2f
        val drawX = 10f
        val drawY = 12f
        val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.translate(shiftX, shiftY)
        canvas.scale(zoom, zoom)
        formula.draw(canvas, drawX, drawY, Color.BLACK)

        assertTrue(
            "scaled ink is missing from the transformed box",
            anyInk(bitmap, denominator, shiftX + zoom * drawX, shiftY + zoom * drawY, ::isInk, scale = zoom),
        )
        assertFalse(
            "the formula ignored the canvas transform",
            anyInk(bitmap, denominator, drawX, drawY, ::isInk, pad = 0),
        )
    }

    @Test
    fun repairingTheIncompleteLastLineMovesItsInkIntoTheSecondRow() {
        val size = 24f
        val gap = 0.25f
        val stream = engine.stream(size, lineGapEm = gap)
        val first = """\frac{a}{b}"""
        val partial = """\sqrt{"""
        val firstLayout = engine.layout(first, size)

        val preview = stream.update(listOf(first, partial), allowIncompleteLastLine = true)
        assertTrue(preview.pendingTail)
        assertFalse("line2.radicand" in preview.formula.parts)
        assertEquals(firstLayout.height, preview.formula.height, EPSILON)
        assertEquals(firstLayout.parts.getValue("den"), preview.formula.parts.getValue("line1.den"))

        val previewBitmap = inkBitmap(preview.formula)
        preview.formula.draw(Canvas(previewBitmap), ORIGIN, ORIGIN, Color.BLACK)
        assertTrue(anyInk(previewBitmap, preview.formula.parts.getValue("line1.den"), ORIGIN, ORIGIN, ::isInk))
        val firstRowBottom = (ORIGIN + preview.formula.height + 3f).toInt()
        assertFalse(
            "an unfinished tail must not paint below the finished rows",
            anyPixel(previewBitmap, 0, firstRowBottom, previewBitmap.width, previewBitmap.height, ::isInk),
        )

        assertThrows(IllegalArgumentException::class.java) { stream.update(listOf(first, partial)) }

        val repairedSource = partial + "x}"
        val repaired = stream.update(listOf(first, repairedSource))
        assertFalse(repaired.pendingTail)
        val secondRowTop = firstLayout.height + size * gap
        val radicand = repaired.formula.parts.getValue("line2.radicand")
        assertTrue("the repaired tail must start below the first row", radicand.top >= secondRowTop - EPSILON)
        assertEquals(firstLayout.parts.getValue("den"), repaired.formula.parts.getValue("line1.den"))

        val repairedBitmap = inkBitmap(repaired.formula)
        repaired.formula.draw(Canvas(repairedBitmap), ORIGIN, ORIGIN, Color.BLACK)
        assertTrue("the repaired tail must paint inside its box", anyInk(repairedBitmap, radicand, ORIGIN, ORIGIN, ::isInk))
        assertTrue(
            "the repaired tail must paint below the first row",
            anyPixel(repairedBitmap, 0, firstRowBottom, repairedBitmap.width, repairedBitmap.height, ::isInk),
        )

        val range = repaired.formula.sourceRanges.getValue("line2.radicand")
        val joined = first + "\n" + repairedSource
        assertEquals("{x}", joined.substring(range.start, range.endExclusive))
    }
}

private fun inkBitmap(formula: Formula): Bitmap = Bitmap.createBitmap(
    ceil(formula.width).toInt() + 2 * ORIGIN.toInt(),
    ceil(formula.height).toInt() + 2 * ORIGIN.toInt(),
    Bitmap.Config.ARGB_8888,
)

private fun isInk(pixel: Int): Boolean = Color.alpha(pixel) > 32

private fun isRedInk(pixel: Int): Boolean =
    Color.alpha(pixel) > 128 && Color.red(pixel) > 200 && Color.green(pixel) < 60 && Color.blue(pixel) < 60

private fun isBlueInk(pixel: Int): Boolean =
    Color.alpha(pixel) > 128 && Color.blue(pixel) > 200 && Color.red(pixel) < 60 && Color.green(pixel) < 60

private fun anyPixel(
    bitmap: Bitmap,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    predicate: (Int) -> Boolean,
): Boolean {
    val l = left.coerceIn(0, bitmap.width - 1)
    val t = top.coerceIn(0, bitmap.height - 1)
    val r = right.coerceIn(l, bitmap.width - 1)
    val b = bottom.coerceIn(t, bitmap.height - 1)
    val row = IntArray(r - l + 1)
    for (y in t..b) {
        bitmap.getPixels(row, 0, row.size, l, y, row.size, 1)
        for (pixel in row) if (predicate(pixel)) return true
    }
    return false
}

private fun anyInk(
    bitmap: Bitmap,
    box: Box,
    originX: Float,
    originY: Float,
    predicate: (Int) -> Boolean,
    scale: Float = 1f,
    pad: Int = 1,
): Boolean = anyPixel(
    bitmap,
    (originX + scale * box.left).toInt() - pad,
    (originY + scale * box.top).toInt() - pad,
    (originX + scale * box.right).toInt() + pad,
    (originY + scale * box.bottom).toInt() + pad,
    predicate,
)

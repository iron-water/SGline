package sgline.app.chrome

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Brush
import sgline.scene.Tool

class ChromeLogicTest {
    @Test
    fun inkColorsAreOpaqueAndDistinct() {
        val colors = listOf(InkColors.BLACK, InkColors.BLUE, InkColors.RED, InkColors.HIGHLIGHT)
        for (color in colors) assertEquals(0xFF, (color ushr 24) and 0xFF)
        assertEquals(colors.size, colors.toSet().size)
        assertEquals(InkColors.BLACK, Brush().color)
    }

    @Test
    fun penSlotMapsPenBrushes() {
        assertEquals(PenSlot.BLACK, penSlot(Brush()))
        assertEquals(PenSlot.BLACK, penSlot(Brush(Tool.PEN, InkColors.BLACK, 1.6f)))
        assertEquals(PenSlot.BLUE, penSlot(Brush(Tool.PEN, InkColors.BLUE, 0.5f)))
        assertEquals(PenSlot.BLUE, penSlot(Brush(Tool.PEN, InkColors.BLUE_DARK, 0.5f)))
        assertEquals(PenSlot.RED, penSlot(Brush(Tool.PEN, InkColors.RED, 0.7f)))
        assertEquals(PenSlot.RED, penSlot(Brush(Tool.PEN, InkColors.RED_DARK, 0.7f)))
        assertEquals(PenSlot.HIGHLIGHT, penSlot(Brush(Tool.PEN, InkColors.HIGHLIGHT, 4f)))
        assertEquals(PenSlot.HIGHLIGHT, penSlot(Brush(Tool.HIGHLIGHTER, InkColors.HIGHLIGHT_DARK, 3f)))
    }

    @Test
    fun penSlotIsNullForNonPenTools() {
        assertNull(penSlot(Brush(Tool.ERASER, InkColors.BLACK, 0.5f)))
        assertNull(penSlot(Brush(Tool.PARTIAL, InkColors.BLACK, 0.5f)))
        assertNull(penSlot(Brush(Tool.LASSO, InkColors.BLACK, 0.5f)))
        assertNull(penSlot(Brush(Tool.PAN, InkColors.BLACK, 0.5f)))
    }

    @Test
    fun rewindStepsFollowTheToolbarAxis() {
        // Horizontal toolbar: left (negative dx) goes back.
        assertEquals(-3, rewindSteps(-72f, 500f, vertical = false, stepPx = 24f))
        assertEquals(2, rewindSteps(48f, -500f, vertical = false, stepPx = 24f))
        assertEquals(0, rewindSteps(11f, 0f, vertical = false, stepPx = 24f))
        // Vertical rail: up (negative dy) goes back, dx is ignored.
        assertEquals(-2, rewindSteps(900f, -50f, vertical = true, stepPx = 24f))
        assertEquals(1, rewindSteps(0f, 30f, vertical = true, stepPx = 24f))
        // Degenerate input never produces a step.
        assertEquals(0, rewindSteps(100f, 0f, vertical = false, stepPx = 0f))
        assertEquals(0, rewindSteps(Float.NaN, 0f, vertical = false, stepPx = 24f))
    }

    @Test
    fun rewindLabelDescribesDirection() {
        assertEquals("倒回 3 步", rewindLabel(-3))
        assertEquals("重做 2 步", rewindLabel(2))
        assertEquals("拖動倒帶", rewindLabel(0))
    }

    @Test
    fun buttonSizesShrinkWithAvailableSpace() {
        assertEquals(52.dp, horizontalButtonSize(900.dp))
        assertEquals(52.dp, horizontalButtonSize(760.dp))
        assertEquals(48.dp, horizontalButtonSize(600.dp))
        assertEquals(44.dp, horizontalButtonSize(420.dp))
        assertEquals(40.dp, horizontalButtonSize(320.dp))
        assertEquals(52.dp, verticalButtonSize(900.dp))
        assertEquals(48.dp, verticalButtonSize(600.dp))
        assertEquals(44.dp, verticalButtonSize(450.dp))
        assertEquals(40.dp, verticalButtonSize(300.dp))
    }

    @Test
    fun fixedLanesKeepAskAndArrowSeparateAcrossBreakpoints() {
        for (extent in listOf(300, 399, 400, 439, 440, 559, 560, 719, 720, 759, 760, 920)) {
            val h = toolMetrics(horizontalButtonSize(extent.dp), vertical = false)
            val v = toolMetrics(verticalButtonSize(extent.dp), vertical = true)
            assertEquals(112.dp, headerHeight + h.barThickness)
            assertEquals(68.dp, v.railWidth)
            assertTrue(h.askArrowWidth >= 48.dp && h.askWidth >= 48.dp)
            assertTrue(v.askArrowHeight >= 48.dp)
            assertTrue(h.button >= 48.dp && v.button >= 48.dp)
            assertTrue(v.button + v.padH * 2 <= v.railWidth)
            assertTrue(h.button <= h.barThickness)
        }
    }

    @Test
    fun metricsKeepReference02AtFiftyTwo() {
        val h = toolMetrics(52.dp, vertical = false)
        assertEquals(84.dp, h.askWidth)
        assertEquals(48.dp, h.askArrowWidth)
        assertEquals(21.sp, h.askFont)
        assertEquals(12.dp, h.padH)
        assertEquals(32.dp, h.divider)
        assertEquals(60.dp, h.barThickness)
        val v = toolMetrics(52.dp, vertical = true)
        assertEquals(68.dp, v.railWidth)
        assertEquals(8.dp, v.padH)
        assertNotEquals(h.askWidth, v.askArrowHeight)
    }
}

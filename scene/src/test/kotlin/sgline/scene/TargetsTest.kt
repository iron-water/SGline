package sgline.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetsTest {

    // ---------------------------------------------------------------- fixtures

    private fun hstroke(
        id: String,
        x0: Float,
        x1: Float,
        y: Float,
        line: String = "",
        started: Long = 0L,
        side: Side = Side.FRONT
    ): Stroke = Stroke(
        id = id,
        points = listOf(Pt(x0, y), Pt(x1, y)),
        brush = Brush(tool = Tool.PEN, width = 1f),
        started = started,
        side = side,
        line = line
    )

    private fun vstroke(
        id: String,
        x: Float,
        y0: Float,
        y1: Float,
        started: Long = 0L,
        side: Side = Side.FRONT
    ): Stroke = Stroke(
        id = id,
        points = listOf(Pt(x, y0), Pt(x, y1)),
        brush = Brush(tool = Tool.PEN, width = 1f),
        started = started,
        side = side
    )

    private fun loop(id: String, l: Float, t: Float, r: Float, b: Float, started: Long = 10_000L): Stroke =
        Stroke(
            id = id,
            points = listOf(Pt(l, t), Pt(r, t), Pt(r, b), Pt(l, b), Pt(l, t)),
            brush = Brush(tool = Tool.PEN, width = 1f),
            started = started
        )

    /** L17：y=100 的两组符号，s1 在 50..80，s2 在 110..140（外框各加 0.5 笔宽）。 */
    private fun l17(): List<Item> = listOf(
        hstroke("s1", 50f, 80f, 100f, "L17", 1_000L),
        hstroke("s2", 110f, 140f, 100f, "L17", 1_500L)
    )

    private fun f4(): Obj = Obj("F4", "formula", Box(200f, 300f, 280f, 340f), "x^2")

    private fun strictOverlap(a: Box, b: Box): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

    // ------------------------------------------------------------------- index

    @Test
    fun indexSplitsLineIntoGroupsByHorizontalGap() {
        val idx = Targets.index(l17())
        assertEquals(setOf("L17", "L17.1", "L17.2"), idx.keys)
        assertEquals(Box(49.5f, 99.5f, 140.5f, 100.5f), idx["L17"])
        assertEquals(Box(49.5f, 99.5f, 80.5f, 100.5f), idx["L17.1"])
        assertEquals(Box(109.5f, 99.5f, 140.5f, 100.5f), idx["L17.2"])
    }

    @Test
    fun indexKeepsCloseStrokesInOneGroup() {
        val items = listOf(
            hstroke("a", 10f, 30f, 100f, "L1"),   // 9.5..30.5
            hstroke("b", 34f, 50f, 100f, "L1")    // 33.5..50.5，间隙 3 小于阈值
        )
        val idx = Targets.index(items)
        assertEquals(setOf("L1", "L1.1"), idx.keys)
        assertEquals(Box(9.5f, 99.5f, 50.5f, 100.5f), idx["L1.1"])
    }

    @Test
    fun indexIncludesFormulaObjects() {
        val idx = Targets.index(l17() + f4())
        assertEquals(Box(200f, 300f, 280f, 340f), idx["F4"])
    }

    @Test
    fun indexOrdersLinesNaturallyThenObjects() {
        val items = listOf(
            hstroke("a", 10f, 30f, 100f, "L10"),
            hstroke("b", 10f, 30f, 200f, "L2"),
            Obj("F4", "formula", Box(1f, 1f, 2f, 2f), "")
        )
        assertEquals(listOf("L2", "L2.1", "L10", "L10.1", "F4"), Targets.index(items).keys.toList())
    }

    @Test
    fun indexSkipsBackAiAndHighlighter() {
        val items = listOf(
            hstroke("a", 50f, 80f, 100f, "L17"),
            hstroke("back", 50f, 80f, 300f, "L18", side = Side.BACK),
            Stroke("ai", listOf(Pt(50f, 400f), Pt(80f, 400f)), Brush(width = 1f), author = Author.AI, line = "L19"),
            Stroke(
                "hl", listOf(Pt(50f, 500f), Pt(80f, 500f)),
                Brush(tool = Tool.HIGHLIGHTER, width = 4f), line = "L20"
            ),
            Obj("F5", "formula", Box(1f, 1f, 2f, 2f), "", side = Side.BACK)
        )
        val idx = Targets.index(items)
        assertEquals(setOf("L17", "L17.1"), idx.keys)
    }

    // -------------------------------------------------------------------- line

    @Test
    fun lineJoinsSameRowWithinWindow() {
        val next = hstroke("s3", 150f, 180f, 100f, started = 2_500L)
        assertEquals("L17", Targets.line(l17(), next, "L18"))
    }

    @Test
    fun lineFreshWhenBelow() {
        val next = hstroke("s3", 50f, 80f, 140f, started = 2_500L)
        assertEquals("L18", Targets.line(l17(), next, "L18"))
    }

    @Test
    fun lineFreshAfterWindow() {
        val next = hstroke("s3", 150f, 180f, 100f, started = 1_500L + Targets.LINE_WINDOW_MS + 1L)
        assertEquals("L18", Targets.line(l17(), next, "L18"))
    }

    @Test
    fun lineJoinsAtWindowBoundary() {
        val next = hstroke("s3", 150f, 180f, 100f, started = 1_500L + Targets.LINE_WINDOW_MS)
        assertEquals("L17", Targets.line(l17(), next, "L18"))
    }

    @Test
    fun lineKeepsExistingLine() {
        val s = hstroke("s3", 150f, 180f, 500f, "L9", started = 9_999L)
        assertEquals("L9", Targets.line(l17(), s, "L18"))
    }

    @Test
    fun lineIgnoresNonHandwriting() {
        val ai = Stroke("ai", listOf(Pt(150f, 100f), Pt(180f, 100f)), Brush(width = 1f), started = 2_000L, author = Author.AI)
        assertEquals("", Targets.line(l17(), ai, "L18"))
        val hl = Stroke(
            "hl", listOf(Pt(150f, 100f), Pt(180f, 100f)),
            Brush(tool = Tool.HIGHLIGHTER, width = 4f), started = 2_000L
        )
        assertEquals("", Targets.line(l17(), hl, "L18"))
        val back = hstroke("bk", 150f, 180f, 100f, started = 2_000L, side = Side.BACK)
        assertEquals("", Targets.line(l17(), back, "L18"))
    }

    @Test
    fun lineWithoutTimesJoinsByOverlap() {
        val items = listOf(hstroke("a", 50f, 80f, 100f, "L17"))
        val next = hstroke("b", 90f, 120f, 100f)
        assertEquals("L17", Targets.line(items, next, "L18"))
    }

    @Test
    fun linePicksClosestInTime() {
        val items = listOf(
            hstroke("a", 50f, 80f, 100f, "L17", started = 1_000L),
            hstroke("b", 50f, 80f, 100f, "L18", started = 100_000L)
        )
        val next = hstroke("c", 90f, 120f, 100f, started = 102_000L)
        assertEquals("L18", Targets.line(items, next, "L19"))
    }

    @Test
    fun lineSkipsClosedLoopAroundExistingInk() {
        val circle = loop("c", 105f, 90f, 145f, 110f, started = 2_000L)
        assertEquals("", Targets.line(l17(), circle, "L18"))
    }

    @Test
    fun lineKeepsSmallClosedLetterInLine() {
        val items = listOf(hstroke("a", 50f, 80f, 100f, "L17", started = 1_000L))
        val zero = Stroke(
            "z",
            listOf(Pt(90f, 100f), Pt(96f, 100f), Pt(96f, 110f), Pt(90f, 110f), Pt(90f, 100f)),
            Brush(width = 1f),
            started = 1_500L
        )
        assertEquals("L17", Targets.line(items, zero, "L18"))
    }

    // -------------------------------------------------------------------- seam

    @Test
    fun stripInkNeverJoinsUnderneathHandwritingOrMovesPageSeams() {
        val page = Stroke("p", listOf(Pt(10f, 310f), Pt(15f, 325f)), started = 100L, line = "L1")
        val strip = page.copy(id = "s", line = "", seam = 200f)
        assertEquals("L2", Targets.line(listOf(page), strip, "L2"))
        assertEquals("L1", Targets.line(listOf(page.copy(seam = 200f)), strip, "L2"))
        assertEquals(320f, Targets.seam(listOf(strip.copy(line = "L2")), 320f), .001f)
        val question = strip.copy(id = "q", points = listOf(Pt(35f, 312f), Pt(40f, 323f)))
        assertNull(Targets.pick(listOf(page), listOf(question)))
        assertEquals("L2", Targets.pick(listOf(page, strip.copy(line = "L2")), listOf(question)))
    }

    @Test
    fun seamKeepsFreePosition() {
        assertEquals(300f, Targets.seam(l17(), 300f), 0.001f)
    }

    @Test
    fun seamMovesBelowCrossingStroke() {
        val items = listOf(vstroke("a", 50f, 100f, 120f)) // 外框 99.5..120.5
        assertEquals(122.5f, Targets.seam(items, 110f), 0.001f)
    }

    @Test
    fun seamSkipsChainOfItems() {
        val items = listOf(
            vstroke("a", 50f, 100f, 120f), // 99.5..120.5
            vstroke("b", 80f, 118f, 140f)  // 117.5..140.5
        )
        assertEquals(142.5f, Targets.seam(items, 110f), 0.001f)
    }

    @Test
    fun seamIgnoresBackSide() {
        val items = listOf(vstroke("a", 50f, 100f, 120f, side = Side.BACK))
        assertEquals(110f, Targets.seam(items, 110f), 0.001f)
    }

    @Test
    fun seamSkipsWholeLineBand() {
        val items = listOf(
            hstroke("a", 50f, 80f, 105f, "L1"), // 104.5..105.5
            hstroke("b", 50f, 80f, 125f, "L1")  // 124.5..125.5
        )
        // 115 不在任何笔画里，但落在整行合并外框 104.5..125.5 内。
        assertEquals(127.5f, Targets.seam(items, 115f), 0.001f)
    }

    @Test
    fun seamMovesBelowObjectBox() {
        val items = listOf(Obj("F4", "formula", Box(100f, 100f, 200f, 140f), "x"))
        assertEquals(142f, Targets.seam(items, 120f), 0.001f)
    }

    @Test
    fun seamClampsToPage() {
        assertEquals(PAGE_H, Targets.seam(emptyList(), 900f), 0.001f)
        assertEquals(0f, Targets.seam(emptyList(), -5f), 0.001f)
    }

    // ------------------------------------------------------------------- blank

    @Test
    fun blankPrefersRightOfTarget() {
        val near = Box(100f, 100f, 150f, 130f)
        assertEquals(Box(156f, 100f, 236f, 120f), Targets.blank(emptyList(), near, 80f, 20f))
    }

    @Test
    fun blankSkipsBlockedSide() {
        val near = Box(100f, 100f, 150f, 130f)
        val blocker = Obj("F4", "formula", Box(160f, 90f, 300f, 120f), "x")
        assertEquals(Box(100f, 136f, 180f, 156f), Targets.blank(listOf(blocker), near, 80f, 20f))
    }

    @Test
    fun blankIgnoresBackSideObstacles() {
        val near = Box(100f, 100f, 150f, 130f)
        val blocker = Obj("F4", "formula", Box(160f, 90f, 300f, 140f), "x", side = Side.BACK)
        assertEquals(Box(156f, 100f, 236f, 120f), Targets.blank(listOf(blocker), near, 80f, 20f))
    }

    @Test
    fun blankReturnsNullWhenTooBig() {
        assertNull(Targets.blank(emptyList(), Box(0f, 0f, 10f, 10f), 600f, 20f))
        assertNull(Targets.blank(emptyList(), Box(0f, 0f, 10f, 10f), 80f, 0f))
    }

    @Test
    fun blankNeverOverlapsExistingContent() {
        val near = Box(100f, 100f, 150f, 130f)
        val items = listOf(
            Obj("A", "image", Box(0f, 140f, 595f, 260f), ""),
            Obj("B", "image", Box(60f, 60f, 200f, 95f), ""),
            vstroke("s", 158f, 96f, 138f)
        )
        val spot = Targets.blank(items, near, 80f, 20f)
        assertNotNull(spot)
        spot!!
        assertTrue(spot.left >= 0f && spot.top >= 0f && spot.right <= PAGE_W && spot.bottom <= PAGE_H)
        assertEquals(80f, spot.width, 0.001f)
        assertEquals(20f, spot.height, 0.001f)
        assertFalse(strictOverlap(spot, near))
        for (it in items) assertFalse(strictOverlap(spot, it.box))
    }

    @Test
    fun blankFallsBackToFreeSpace() {
        val near = Box(10f, 10f, 60f, 30f)
        val items = listOf(
            Obj("A", "image", Box(66f, 0f, 595f, 100f), ""),
            Obj("B", "image", Box(0f, 36f, 595f, 60f), "")
        )
        val spot = Targets.blank(items, near, 80f, 20f)
        assertNotNull(spot)
        spot!!
        assertTrue(spot.left >= 0f && spot.top >= 0f && spot.right <= PAGE_W && spot.bottom <= PAGE_H)
        assertEquals(80f, spot.width, 0.001f)
        assertEquals(20f, spot.height, 0.001f)
        assertTrue(spot.top > 60f)
        assertFalse(strictOverlap(spot, near))
        for (it in items) assertFalse(strictOverlap(spot, it.box))
    }

    // -------------------------------------------------------------------- pick

    @Test
    fun pickCircleAroundGroupTargetsGroup() {
        val circle = loop("c", 105f, 90f, 145f, 110f)
        assertEquals("L17.2", Targets.pick(l17(), listOf(circle)))
    }

    @Test
    fun pickCircleAroundWholeLineTargetsLine() {
        val circle = loop("c", 45f, 90f, 145f, 110f)
        assertEquals("L17", Targets.pick(l17(), listOf(circle)))
    }

    @Test
    fun pickCircleAroundFormulaTargetsFormula() {
        val circle = loop("c", 195f, 295f, 285f, 345f)
        assertEquals("F4", Targets.pick(l17() + f4(), listOf(circle)))
    }

    @Test
    fun pickOpenShapeIsNotACircle() {
        val open = Stroke(
            "o",
            listOf(Pt(105f, 85f), Pt(145f, 85f), Pt(145f, 115f), Pt(105f, 115f)),
            Brush(width = 1f),
            started = 20_000L
        )
        assertNull(Targets.pick(l17(), listOf(open)))
    }

    @Test
    fun pickArrowPointsAtNearestTarget() {
        val shaft = Stroke("sh", listOf(Pt(90f, 200f), Pt(90f, 108f)), Brush(width = 1f), started = 20_000L)
        val b1 = Stroke("b1", listOf(Pt(90f, 108f), Pt(80f, 122f)), Brush(width = 1f), started = 20_500L)
        val b2 = Stroke("b2", listOf(Pt(90f, 108f), Pt(100f, 122f)), Brush(width = 1f), started = 21_000L)
        assertEquals("L17", Targets.pick(l17(), listOf(shaft, b1, b2)))
    }

    @Test
    fun pickArrowReachesExactlyTwelvePoints() {
        val target = Obj("F4", "formula", Box(280f, 290f, 330f, 310f), "x^2")
        val shaft = Stroke("sh", listOf(Pt(100f, 300f), Pt(268f, 300f)), Brush(width = 1f), started = 20_000L)
        val b1 = Stroke("b1", listOf(Pt(268f, 300f), Pt(256f, 294f)), Brush(width = 1f), started = 20_500L)
        val b2 = Stroke("b2", listOf(Pt(268f, 300f), Pt(256f, 306f)), Brush(width = 1f), started = 21_000L)
        assertEquals("F4", Targets.pick(listOf(target), listOf(shaft, b1, b2)))
    }

    @Test
    fun pickArrowBeyondTwelvePointsFindsNothing() {
        val target = Obj("F4", "formula", Box(280f, 290f, 330f, 310f), "x^2")
        val shaft = Stroke("sh", listOf(Pt(100f, 300f), Pt(250f, 300f)), Brush(width = 1f), started = 20_000L)
        val b1 = Stroke("b1", listOf(Pt(250f, 300f), Pt(238f, 294f)), Brush(width = 1f), started = 20_500L)
        val b2 = Stroke("b2", listOf(Pt(250f, 300f), Pt(238f, 306f)), Brush(width = 1f), started = 21_000L)
        assertNull(Targets.pick(listOf(target), listOf(shaft, b1, b2)))
    }

    @Test
    fun pickUnderlineTargetsLineAbove() {
        val underline = hstroke("u", 50f, 140f, 112f, started = 20_000L)
        assertEquals("L17", Targets.pick(l17(), listOf(underline)))
    }

    @Test
    fun pickUnderlineTargetsSingleGroup() {
        val underline = hstroke("u", 108f, 142f, 112f, started = 20_000L)
        assertEquals("L17.2", Targets.pick(l17(), listOf(underline)))
    }

    @Test
    fun pickStrikeThroughTargetsCrossedLine() {
        val strike = hstroke("k", 50f, 140f, 100f, started = 20_000L)
        assertEquals("L17", Targets.pick(l17(), listOf(strike)))
    }

    @Test
    fun pickBesideSameLineTargetsLineLeft() {
        val q1 = vstroke("q1", 160f, 92f, 108f, started = 20_000L)
        val q2 = vstroke("q2", 180f, 92f, 108f, started = 20_500L)
        assertEquals("L17", Targets.pick(l17(), listOf(q1, q2)))
    }

    @Test
    fun pickBelowTargetsLineAbove() {
        val q = vstroke("q", 60f, 130f, 146f, started = 20_000L)
        assertEquals("L17", Targets.pick(l17(), listOf(q)))
    }

    @Test
    fun pickReturnsNullWhenNothingNear() {
        val q = vstroke("q", 60f, 600f, 616f, started = 20_000L)
        assertNull(Targets.pick(l17(), listOf(q)))
    }

    @Test
    fun pickPrefersCircleOverUnderline() {
        val items = l17() + f4()
        val circle = loop("c", 195f, 295f, 285f, 345f)
        val underline = hstroke("u", 50f, 140f, 112f, started = 20_100L)
        assertEquals("F4", Targets.pick(items, listOf(underline, circle)))
    }

    @Test
    fun pickPrefersArrowOverUnderline() {
        val target = Obj("F4", "formula", Box(280f, 290f, 330f, 310f), "x^2")
        val items = l17() + target
        val underline = hstroke("u", 50f, 140f, 112f, started = 20_000L)
        val shaft = Stroke("sh", listOf(Pt(100f, 300f), Pt(268f, 300f)), Brush(width = 1f), started = 20_100L)
        val b1 = Stroke("b1", listOf(Pt(268f, 300f), Pt(256f, 294f)), Brush(width = 1f), started = 20_200L)
        val b2 = Stroke("b2", listOf(Pt(268f, 300f), Pt(256f, 306f)), Brush(width = 1f), started = 20_300L)
        assertEquals("F4", Targets.pick(items, listOf(underline, shaft, b1, b2)))
    }

    @Test
    fun pickSameLineLeftBeatsLineAbove() {
        val items = listOf(
            hstroke("top", 50f, 140f, 60f, "L16", 1_000L),
            hstroke("s1", 50f, 80f, 100f, "L17", 5_000L),
            hstroke("s2", 110f, 140f, 100f, "L17", 5_500L)
        )
        val q1 = vstroke("q1", 160f, 92f, 108f, started = 20_000L)
        val q2 = vstroke("q2", 180f, 92f, 108f, started = 20_500L)
        assertEquals("L17", Targets.pick(items, listOf(q1, q2)))
    }

    @Test
    fun pickIgnoresRecentOwnLine() {
        val q = Stroke("q1", listOf(Pt(60f, 600f), Pt(60f, 616f)), Brush(width = 1f), started = 20_000L, line = "L18")
        assertNull(Targets.pick(l17() + q, listOf(q)))
    }

    @Test
    fun pickCircleAlreadyStoredStillTargets() {
        val circle = loop("c", 105f, 90f, 145f, 110f)
        assertEquals("L17.2", Targets.pick(l17() + circle, listOf(circle)))
    }

    @Test
    fun cursorPicksLineUnderPen() {
        assertEquals("L17", Targets.pick(l17(), emptyList(), Pt(70f, 100f)))
        assertEquals("L17", Targets.pick(l17(), emptyList(), Pt(120f, 100f)))
    }

    @Test
    fun cursorPicksObjectUnderPen() {
        val items = l17() + f4()
        assertEquals("F4", Targets.pick(items, emptyList(), Pt(240f, 320f)))
    }

    @Test
    fun cursorFallsBackToNearestLine() {
        assertEquals("L17", Targets.pick(l17(), emptyList(), Pt(70f, 300f)))
    }

    @Test
    fun cursorOverridesRules() {
        val items = l17() + f4()
        val circle = loop("c", 195f, 295f, 285f, 345f)
        assertEquals("L17", Targets.pick(items, listOf(circle), Pt(70f, 100f)))
    }
}

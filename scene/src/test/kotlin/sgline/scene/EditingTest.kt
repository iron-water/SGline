package sgline.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A-edit（Editing.kt）的確定性離線單測；座標皆為頁面 pt。 */
class EditingTest {

    private fun pt(x: Float, y: Float) = Pt(x, y)

    private fun s(id: String, vararg pts: Pt, brush: Brush = Brush(width = 1.6f), started: Long = 0L,
                  author: Author = Author.USER, side: Side = Side.FRONT, qa: String = "", kept: Boolean = true,
                  line: String = "") = Stroke(id, pts.toList(), brush, started, author, side, qa, kept, line)

    private fun counter(prefix: String): () -> String {
        var i = 0
        return { "$prefix${++i}" }
    }

    private fun assertNear(expected: Float, actual: Float, delta: Float = 0.01f) {
        assertEquals(expected.toDouble(), actual.toDouble(), delta.toDouble())
    }

    private fun square(x0: Float, y0: Float, x1: Float, y1: Float) =
        listOf(pt(x0, y0), pt(x1, y0), pt(x1, y1), pt(x0, y1))

    /** 橡皮：水平短劃 y=150、x∈[90,110]，預設筆寬 1.6 → 觸及半徑 8 + 0.8 = 8.8。 */
    private val horizontalRub = listOf(pt(90f, 150f), pt(110f, 150f))

    // ---------------------------------------------------------------- erase

    @Test
    fun eraseWholeRemovesOnlyTouchedStroke() {
        val a = s("a", pt(100f, 100f), pt(100f, 200f))
        val b = s("b", pt(400f, 100f), pt(400f, 200f))
        val edit = Editing.erase(listOf(a, b), horizontalRub, partial = false) { error("整筆擦不該產生新編號") }
        assertEquals("erase", edit.action)
        assertEquals(listOf("a"), edit.remove)
        assertTrue(edit.put.isEmpty())
        val page = Page(listOf(a, b)).apply(edit)
        assertEquals(listOf("b"), page.items.map { it.id })
    }

    @Test
    fun eraseWholeReachIsRadiusPlusBrushHalfWidth() {
        val thick = Brush(width = 4f) // 半寬 2 → 觸及半徑 10
        val near = s("near", pt(100f, 159.5f), pt100(), brush = thick)
        val far = s("far", pt(100f, 161f), pt100(), brush = thick)
        val edit = Editing.erase(listOf(near, far), horizontalRub, partial = false) { "x" }
        assertEquals(listOf("near"), edit.remove)
    }

    private fun pt100() = pt(100f, 220f)

    @Test
    fun eraseWholeRemovesTouchedObjectAndLeavesDistantOne() {
        val o = Obj("o", "formula", Box(300f, 300f, 360f, 330f), "x^2")
        val shy = Obj("shy", "image", Box(500f, 600f, 560f, 660f), "a.png")
        val edit = Editing.erase(listOf(o, shy), listOf(pt(310f, 310f), pt(320f, 312f)), partial = false) { "x" }
        assertEquals(listOf("o"), edit.remove)
        assertTrue(edit.put.isEmpty())
    }

    @Test
    fun eraseWholeObjectUsesEraserRadiusAroundBox() {
        val o = Obj("o", "figure", Box(300f, 300f, 360f, 330f), "fig")
        val miss = Editing.erase(listOf(o), listOf(pt(291f, 300f), pt(291f, 320f)), partial = false) { "x" }
        assertTrue(miss.remove.isEmpty())
        val hit = Editing.erase(listOf(o), listOf(pt(294f, 315f), pt(294f, 325f)), partial = false) { "x" }
        assertEquals(listOf("o"), hit.remove)
    }

    @Test
    fun eraseWithoutPathOrItemsIsEmpty() {
        val a = s("a", pt(100f, 100f), pt(100f, 200f))
        val noPath = Editing.erase(listOf(a), emptyList(), partial = false) { "x" }
        assertTrue(noPath.put.isEmpty())
        assertTrue(noPath.remove.isEmpty())
        val noItems = Editing.erase(emptyList(), horizontalRub, partial = true) { "x" }
        assertTrue(noItems.put.isEmpty())
        assertTrue(noItems.remove.isEmpty())
    }

    @Test
    fun erasePartialSplitsStrokeAtCapsuleBoundary() {
        // 水平筆畫 y=150、x∈[100,200]；垂直橡皮 x=150 擦掉 x∈[141.2,158.8]
        val stroke = s("s", Pt(100f, 150f, 0.2f, 0.1f, 0), Pt(200f, 150f, 0.6f, 0.5f, 100))
        val rub = listOf(pt(150f, 100f), pt(150f, 200f))
        val edit = Editing.erase(listOf(stroke), rub, partial = true, fresh = counter("p"))
        assertEquals("erase", edit.action)
        assertEquals(listOf("s"), edit.remove)
        assertEquals(listOf("p1", "p2"), edit.put.map { it.id })

        val left = edit.put[0] as Stroke
        val right = edit.put[1] as Stroke
        assertEquals(2, left.points.size)
        assertNear(100f, left.points[0].x, 0.001f)
        assertNear(150f, left.points[0].y, 0.001f)
        assertNear(141.2f, left.points[1].x)
        assertNear(150f, left.points[1].y, 0.001f)
        assertEquals(2, right.points.size)
        assertNear(158.8f, right.points[0].x)
        assertNear(150f, right.points[0].y, 0.001f)
        assertNear(200f, right.points[1].x, 0.001f)

        // 邊界點內插壓力、傾斜與毫秒
        val t = 0.412f
        assertNear(0.2f + 0.4f * t, left.points[1].pressure, 0.01f)
        assertNear(0.1f + 0.4f * t, left.points[1].tilt, 0.01f)
        assertNear(100f * t, left.points[1].ms.toFloat(), 1.5f)

        // 筆刷與出處原樣沿用
        assertEquals(stroke.brush, left.brush)
        assertEquals(stroke.brush, right.brush)
        assertEquals(stroke.author, left.author)
        assertEquals(stroke.side, left.side)
        assertEquals(stroke.kept, left.kept)
        assertEquals(stroke.line, left.line)
        assertEquals(stroke.qa, left.qa)
        assertEquals(stroke.started, left.started)

        // 套用到頁面：原筆畫被兩段取代
        val page = Page(listOf(stroke)).apply(edit)
        assertEquals(listOf("p1", "p2"), page.items.map { it.id })
    }

    @Test
    fun erasePartialSplitsAlongDiagonalPath() {
        // 筆畫 y=150、x∈[100,300]；橡皮斜線 (150,0)→(250,300) 穿過 (200,150)，
        // 半寬 8.8 的斜帶在筆畫上切出 x = 200 ± 8.8·√10/3 ≈ [190.72, 209.28]
        val stroke = s("s", pt(100f, 150f), pt(300f, 150f))
        val rub = listOf(pt(150f, 0f), pt(250f, 300f))
        val edit = Editing.erase(listOf(stroke), rub, partial = true, fresh = counter("p"))
        assertEquals(listOf("p1", "p2"), edit.put.map { it.id })
        val left = edit.put[0] as Stroke
        val right = edit.put[1] as Stroke
        assertNear(190.72f, left.points.last().x, 0.05f)
        assertNear(150f, left.points.last().y, 0.05f)
        assertNear(209.28f, right.points.first().x, 0.05f)
        assertNear(150f, right.points.first().y, 0.05f)
    }

    @Test
    fun erasePartialWithSinglePointPathCutsACircle() {
        val stroke = s("s", pt(100f, 150f), pt(300f, 150f))
        val edit = Editing.erase(listOf(stroke), listOf(pt(200f, 150f)), partial = true, fresh = counter("p"))
        assertEquals(listOf("p1", "p2"), edit.put.map { it.id })
        val left = edit.put[0] as Stroke
        val right = edit.put[1] as Stroke
        assertNear(191.2f, left.points.last().x)
        assertNear(208.8f, right.points.first().x)
    }

    @Test
    fun erasePartialRemovesFullyCoveredStrokeWithoutNewIds() {
        val stroke = s("s", pt(100f, 150f), pt(110f, 150f))
        val rub = listOf(pt(90f, 150f), pt(120f, 150f))
        val edit = Editing.erase(listOf(stroke), rub, partial = true) { error("沒有可留下的段落，不該要新編號") }
        assertEquals(listOf("s"), edit.remove)
        assertTrue(edit.put.isEmpty())
    }

    @Test
    fun erasePartialLeavesObjectsAndDistantStrokesAlone() {
        val o = Obj("o", "formula", Box(300f, 300f, 360f, 330f), "x^2")
        val far = s("far", pt(500f, 700f), pt(520f, 720f))
        val edit = Editing.erase(listOf(o, far), listOf(pt(320f, 315f), pt(340f, 315f)), partial = true) {
            error("局部擦不該產生片段")
        }
        assertTrue(edit.put.isEmpty())
        assertTrue(edit.remove.isEmpty())
    }

    @Test
    fun eraseRemovesSinglePointDotInsideEraser() {
        val dot = s("dot", pt(150f, 150f))
        val rub = listOf(pt(150f, 150f), pt(151f, 150f))
        val whole = Editing.erase(listOf(dot), rub, partial = false) { "x" }
        assertEquals(listOf("dot"), whole.remove)
        val partial = Editing.erase(listOf(dot), rub, partial = true) { error("點被擦掉就沒了") }
        assertEquals(listOf("dot"), partial.remove)
        assertTrue(partial.put.isEmpty())
    }

    // ---------------------------------------------------------------- lasso

    @Test
    fun lassoSelectsStrokeByPointMajority() {
        val inside = s("in", pt(60f, 60f), pt(100f, 60f), pt(120f, 100f), pt(80f, 120f))
        val mostly = s("mostly", pt(100f, 60f), pt(100f, 70f), pt(100f, 80f), pt(100f, 90f), pt(200f, 90f))
        val half = s("half", pt(100f, 60f), pt(100f, 80f), pt(300f, 60f), pt(300f, 80f))
        val selected = Editing.lasso(listOf(inside, mostly, half), square(50f, 50f, 150f, 150f))
        assertEquals(listOf("in", "mostly"), selected.map { it.id })
    }

    @Test
    fun lassoSelectsShortStrokeWithAnyPointInside() {
        val tick = s("tick", pt(100f, 100f), pt(300f, 300f))
        val dot = s("dot", pt(120f, 120f))
        val out = s("out", pt(400f, 400f), pt(500f, 500f))
        val ids = Editing.lasso(listOf(tick, dot, out), square(50f, 50f, 150f, 150f)).map { it.id }
        assertEquals(listOf("tick", "dot"), ids)
    }

    @Test
    fun lassoSelectsObjectByCenterAndNotByEnclosure() {
        val centered = Obj("c", "formula", Box(70f, 70f, 130f, 130f), "x")
        val outside = Obj("o", "image", Box(200f, 200f, 260f, 260f), "a.png")
        val huge = Obj("h", "image", Box(0f, 0f, PAGE_W, PAGE_H), "bg")
        val ids = Editing.lasso(listOf(centered, outside, huge), square(50f, 50f, 150f, 150f)).map { it.id }
        assertEquals(listOf("c"), ids)
    }

    @Test
    fun lassoSelectsObjectByCornersWhenCenterIsOutside() {
        // C 形套索：上臂、下臂與左側柱包住框的四角，中央凹口把框中心 (100,100) 排除在外
        val cShape = listOf(
            pt(50f, 30f), pt(150f, 30f), pt(150f, 70f), pt(90f, 70f),
            pt(90f, 130f), pt(150f, 130f), pt(150f, 170f), pt(50f, 170f)
        )
        val box = Obj("box", "image", Box(60f, 40f, 140f, 160f), "a.png")
        assertEquals(listOf("box"), Editing.lasso(listOf(box), cShape).map { it.id })
    }

    @Test
    fun lassoNeedsAtLeastThreePoints() {
        val a = s("a", pt(100f, 100f))
        assertTrue(Editing.lasso(listOf(a), listOf(pt(0f, 0f), pt(200f, 200f))).isEmpty())
        assertTrue(Editing.lasso(listOf(a), emptyList()).isEmpty())
    }

    // ----------------------------------------------------------- move / copy

    @Test
    fun moveTranslatesStrokeKeepingIdAndAttributes() {
        val brush = Brush(Tool.PEN, 0xff232323.toInt(), 2.4f)
        val stroke = s("s", Pt(100f, 100f, 0.3f, 0.2f, 10), Pt(200f, 150f, 0.7f, 0.4f, 90),
            brush = brush, started = 1234L, author = Author.AI, qa = "q1", kept = true, line = "L3")
        val edit = Editing.move(listOf(stroke), 12.5f, -20f)
        assertEquals("move", edit.action)
        assertEquals(listOf("s"), edit.remove)
        val moved = edit.put.single() as Stroke
        assertEquals("s", moved.id)
        assertNear(112.5f, moved.points[0].x, 0.001f)
        assertNear(80f, moved.points[0].y, 0.001f)
        assertNear(212.5f, moved.points[1].x, 0.001f)
        assertNear(130f, moved.points[1].y, 0.001f)
        assertNear(0.3f, moved.points[0].pressure, 0.0001f)
        assertNear(0.2f, moved.points[0].tilt, 0.0001f)
        assertEquals(10, moved.points[0].ms)
        assertEquals(brush, moved.brush)
        assertEquals(1234L, moved.started)
        assertEquals(Author.AI, moved.author)
        assertEquals("q1", moved.qa)
        assertEquals("L3", moved.line)

        val page = Page(listOf(stroke)).apply(edit)
        assertEquals(1, page.items.size)
        assertEquals(moved, page.items.single())
    }

    @Test
    fun stripInkSurvivesPartialEraseFoldUndoAndMoveBeyondTheBaseSheet() {
        val points = listOf(Pt(30f, 900f), Pt(180f, 900f))
        val ink = Stroke("s", points, seam = 710f, line = "L7")
        val owner = Obj("ai", "text", Box(15f, 720f, 500f, 820f), "", seam = 710f)
        val other = ink.copy(id = "else", seam = 330f)
        val page = Page(listOf(owner, ink, other))
        val fold = Editing.toggleSeam(page.items, 710f)
        assertEquals(listOf("ai", "s"), fold.put.map { it.id })
        assertTrue(fold.put.all { it.folded })
        val folded = page.apply(fold)
        assertEquals(other, folded.items.first())
        assertEquals(listOf(owner, ink), Editing.toggleSeam(folded.items, 710f).put)
        val erased = Editing.erase(listOf(ink), listOf(Pt(100f, 900f)), true, counter("part"))
        assertEquals(2, erased.put.size)
        assertTrue(erased.put.all { it.seam == 710f && it is Stroke && it.line == "L7" })
        assertEquals(page.items.toSet(), page.apply(erased).apply(Editing.inverse(page, erased)).items.toSet())
        assertEquals(710f, Editing.move(listOf(ink), 2f, 3f).put.single().seam)
        assertTrue(Editing.move(listOf(ink), 0f, -220f).put.isEmpty())
    }

    @Test
    fun movingOrCopyingASelectionKeepsObjectsAndInkInTheSameStrip() {
        val owner = Obj("note", "text", Box(40f, 720f, 200f, 820f), "", seam = 710f)
        val ink = Stroke("s", listOf(Pt(45f, 730f)), seam = 710f)
        val selected = listOf(owner, ink)
        val moved = Editing.moveInLayer(selected, 0f, 200f)
        assertEquals(listOf(710f, 710f), moved.put.map { it.seam })
        assertEquals(920f, moved.put.first().box.top)
        val copied = Editing.moveInLayer(selected, 0f, 200f, counter("copy"))
        assertEquals(moved.put.map { it.box }, copied.put.map { it.box })
        assertEquals(listOf(710f, 710f), copied.put.map { it.seam })
        assertTrue(copied.remove.isEmpty())
        assertTrue(Editing.moveInLayer(selected, 0f, -11f).put.isEmpty())
        assertTrue(Editing.moveInLayer(listOf(owner.copy(seam = null)), 0f, 200f).put.isEmpty())
    }

    @Test
    fun moveTranslatesObjectBoxAndSeam() {
        val o = Obj("o", "formula", Box(300f, 300f, 360f, 330f), "x^2", seam = 400f, folded = true, source = "s1")
        val edit = Editing.move(listOf(o), 10f, 5f)
        val moved = edit.put.single() as Obj
        assertEquals(Box(310f, 305f, 370f, 335f), moved.box)
        assertNotNull(moved.seam)
        assertNear(405f, moved.seam!!, 0.001f)
        assertTrue(moved.folded)
        assertEquals("s1", moved.source)
        assertEquals("x^2", moved.body)
        assertEquals(listOf("o"), edit.remove)
    }

    @Test
    fun moveWithFreshCopiesInPlaceAndKeepsOriginal() {
        val stroke = s("s", pt(100f, 100f), pt(200f, 100f))
        val page = Page(listOf(stroke))
        val edit = Editing.move(page.items, 0f, 0f, fresh = counter("copy"))
        assertEquals("copy", edit.action)
        assertTrue(edit.remove.isEmpty())
        val copy = edit.put.single() as Stroke
        assertEquals("copy1", copy.id)
        assertEquals(stroke.points, copy.points)
        val after = page.apply(edit)
        assertEquals(listOf("s", "copy1"), after.items.map { it.id })
        assertEquals(stroke, after.items[0])
    }

    @Test
    fun copyTranslatesOnlyTheClone() {
        val stroke = s("s", pt(100f, 100f), pt(200f, 100f))
        val edit = Editing.move(listOf(stroke), 5f, 7f, fresh = counter("c"))
        val copy = edit.put.single() as Stroke
        assertEquals("c1", copy.id)
        assertNear(105f, copy.points[0].x, 0.001f)
        assertNear(107f, copy.points[0].y, 0.001f)
        assertTrue(edit.remove.isEmpty())
    }

    @Test
    fun moveRejectsWholeEditWhenAnythingLeavesThePage() {
        val edge = s("edge", pt(500f, 100f), pt(580f, 100f))
        val blocked = Editing.move(listOf(edge), 20f, 0f)
        assertEquals("move", blocked.action)
        assertTrue(blocked.put.isEmpty())
        assertTrue(blocked.remove.isEmpty())

        val allowed = Editing.move(listOf(edge), 15f, 0f)
        val moved = allowed.put.single() as Stroke
        assertNear(PAGE_W, moved.points[1].x, 0.001f)
        assertEquals(listOf("edge"), allowed.remove)
    }

    @Test
    fun moveChecksStrokePointsNotBrushPadding() {
        // 本來就壓在左邊界的筆（box.left < 0）往下移不該被拒
        val edge = s("edge", pt(0f, 100f), pt(20f, 200f), brush = Brush(width = 4f))
        assertTrue(edge.box.left < 0f)
        val edit = Editing.move(listOf(edge), 0f, 10f)
        assertEquals(listOf("edge"), edit.remove)
        val moved = edit.put.single() as Stroke
        assertNear(110f, moved.points[0].y, 0.001f)
    }

    @Test
    fun moveRejectsObjectLeavingPageEitherWay() {
        val right = Obj("r", "formula", Box(500f, 100f, 590f, 130f), "x")
        assertTrue(Editing.move(listOf(right), 10f, 0f).put.isEmpty())
        val ok = Editing.move(listOf(right), 5f, 0f)
        assertEquals(Box(505f, 100f, 595f, 130f), (ok.put.single() as Obj).box)
        val left = Obj("l", "formula", Box(5f, 100f, 50f, 130f), "y")
        assertTrue(Editing.move(listOf(left), -6f, 0f).put.isEmpty())
        assertTrue(Editing.move(listOf(left), 0f, 800f).put.isEmpty())
    }

    @Test
    fun copyRejectsOutOfBoundsWithoutMintingIds() {
        val edge = s("edge", pt(500f, 100f), pt(590f, 100f))
        val edit = Editing.move(listOf(edge), 10f, 0f, fresh = { error("被拒的複製不該要新編號") })
        assertEquals("copy", edit.action)
        assertTrue(edit.put.isEmpty())
        assertTrue(edit.remove.isEmpty())
    }

    @Test
    fun moveZeroDeltaAndEmptyAreNoOps() {
        val stroke = s("s", pt(100f, 100f))
        val zero = Editing.move(listOf(stroke), 0f, 0f)
        assertTrue(zero.put.isEmpty())
        assertTrue(zero.remove.isEmpty())
        val none = Editing.move(emptyList(), 5f, 5f)
        assertTrue(none.put.isEmpty())
        assertTrue(none.remove.isEmpty())
    }

    // -------------------------------------------------------------- inverse

    @Test
    fun inverseOfWholeEraseRestoresRemovedItems() {
        val a = s("a", pt(100f, 100f), pt(100f, 200f))
        val b = s("b", pt(400f, 100f), pt(400f, 200f))
        val page = Page(listOf(a, b))
        val erase = Editing.erase(listOf(a, b), horizontalRub, partial = false) { "x" }
        val after = page.apply(erase)
        assertEquals(listOf("b"), after.items.map { it.id })

        val undo = Editing.inverse(page, erase)
        assertEquals("undo", undo.action)
        assertEquals(listOf(a), undo.put)
        assertTrue(undo.remove.isEmpty())
        val restored = after.apply(undo)
        assertEquals(page.items.associateBy { it.id }, restored.items.associateBy { it.id })
    }

    @Test
    fun inverseOfMoveRestoresOriginalVersion() {
        val stroke = s("s", pt(100f, 100f), pt(200f, 100f))
        val page = Page(listOf(stroke))
        val move = Editing.move(listOf(stroke), 10f, 10f)
        val after = page.apply(move)
        assertNear(110f, (after.items.single() as Stroke).points[0].x, 0.001f)

        val undo = Editing.inverse(page, move)
        assertEquals(listOf("s"), undo.remove)
        assertEquals(listOf(stroke), undo.put)
        val restored = after.apply(undo)
        assertEquals(stroke, restored.items.single())
    }

    @Test
    fun inverseOfPartialEraseDropsPiecesAndRestoresStroke() {
        val stroke = s("s", pt(100f, 150f), pt(200f, 150f))
        val page = Page(listOf(stroke))
        val rub = listOf(pt(150f, 100f), pt(150f, 200f))
        val cut = Editing.erase(listOf(stroke), rub, partial = true, fresh = counter("p"))
        val after = page.apply(cut)
        assertEquals(listOf("p1", "p2"), after.items.map { it.id })

        val undo = Editing.inverse(page, cut)
        assertEquals(listOf(stroke), undo.put)
        assertEquals(listOf("p1", "p2"), undo.remove)
        val restored = after.apply(undo)
        assertEquals(stroke, restored.items.single())
    }

    @Test
    fun inverseOfCopyRemovesOnlyTheCopies() {
        val stroke = s("s", pt(100f, 100f), pt(200f, 100f))
        val page = Page(listOf(stroke))
        val copy = Editing.move(page.items, 5f, 0f, fresh = counter("c"))
        val after = page.apply(copy)
        assertEquals(listOf("s", "c1"), after.items.map { it.id })

        val undo = Editing.inverse(page, copy)
        assertTrue(undo.put.isEmpty())
        assertEquals(listOf("c1"), undo.remove)
        val restored = after.apply(undo)
        assertEquals(listOf("s"), restored.items.map { it.id })
        assertEquals(stroke, restored.items.single())
    }

    @Test
    fun inverseLeavesAnswersAlone() {
        val stroke = s("s", pt(100f, 100f), pt(200f, 100f))
        val qa = QA("q1", "s", "calls")
        val page = Page(listOf(stroke))
        val edit = Edit(remove = listOf("s"), answer = qa)
        val after = page.apply(edit)
        assertEquals(listOf(qa), after.answers)

        val undo = Editing.inverse(page, edit)
        assertNull(undo.answer)
        val restored = after.apply(undo)
        assertEquals(listOf(qa), restored.answers)
        assertEquals(listOf(stroke), restored.items)
    }

    @Test
    fun undoThenRedoRoundTrip() {
        val a = s("a", pt(100f, 100f), pt(100f, 200f))
        val b = s("b", pt(400f, 100f), pt(400f, 200f))
        val page = Page(listOf(a, b))
        val edit = Editing.erase(listOf(a, b), horizontalRub, partial = false) { "x" }
        val p1 = page.apply(edit)
        val undo = Editing.inverse(page, edit)
        val p2 = p1.apply(undo)
        val redo = Editing.inverse(p1, undo)
        val p3 = p2.apply(redo)
        assertEquals(p1, p3)
    }

    @Test
    fun inverseOfEmptyEditIsEmpty() {
        val page = Page(listOf(s("a", pt(100f, 100f))))
        val undo = Editing.inverse(page, Edit())
        assertTrue(undo.put.isEmpty())
        assertTrue(undo.remove.isEmpty())
        assertEquals("undo", undo.action)
    }
}

package sgline.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Stroke
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Pt

class PaperGeometryTest {
    @Test fun insertsTheSeamWithoutMovingTheUpperPage() {
        val layout = PaperLayout.of(120f, 75f)
        assertEquals(PAGE_H + 75f, layout.height)
        assertEquals(119f, layout.lift(119f))
        assertEquals(195f, layout.lift(120f))
        val lower = Pt(30f, 180f)
        assertEquals(lower, layout.pagePoint(lower.x, layout.lift(lower.y)))
        assertEquals(Pt(30f, 120f), layout.pagePoint(30f, 120f))
        assertEquals(120f, layout.inputSection(30f, 194f)?.seam)
        assertNull(layout.inputSection(30f, 195f)?.seam)
    }

    @Test fun keepsAnOngoingStrokeOnItsOwnSheet() {
        val layout = PaperLayout.of(120f, 75f)
        val above = layout.sectionAt(100f)
        val below = layout.sectionAt(121f)
        assertTrue(above.pageY(300f) < 120f)
        assertEquals(120f, below.pageY(100f))
        assertEquals(PAGE_H, below.pageY(1500f))
    }

    @Test fun ordersMultipleOpeningsAndOffsetsTheirObjectsExactlyOnce() {
        val layout = PaperLayout.of(linkedMapOf(300f to 40f, 100f to 60f))
        assertEquals(PAGE_H + 100f, layout.height)
        assertEquals(180f, layout.lift(120f))
        assertEquals(420f, layout.lift(320f))
        assertEquals(0f, layout.objectOffset(110f, 100f))
        assertEquals(60f, layout.objectOffset(310f, 300f))
        assertEquals(100f, layout.objectOffset(320f, null))
        assertEquals(300f, layout.inputSection(30f, 370f)?.seam)
        assertEquals(Pt(30f, 310f), layout.pagePoint(30f, 370f))
        assertEquals(Pt(30f, 300f), layout.pagePoint(30f, 400f))
        assertNull(layout.pagePoint(-1f, 370f))
    }

    @Test fun scrollingOneWindowKeepsOtherInkAndPageCoordinatesFixed() {
        val first = Obj("a", "text", Box(20f, 110f, 500f, 600f), "", seam = 100f)
        val second = Stroke("b", listOf(Pt(100f, 1120f)), seam = 300f)
        val items = listOf(first, second)
        val layout = PaperLayout.expanded(PaperLayout.windows(items, emptyMap()))
        val scrolled = layout.scroll(300f, 610f)
        assertEquals(PAGE_H + 2 * PaperLayout.MAX_GAP, scrolled.height)
        assertEquals(0f, scrolled.openingAt(100f)?.scroll)
        assertEquals(610f, scrolled.openingAt(300f)?.scroll)
        assertEquals(layout.lift(750f), scrolled.lift(750f))
        val y = 1120f + scrolled.objectOffset(1120f, 300f)
        assertEquals(300f, scrolled.inputSection(100f, y)?.seam)
        assertEquals(Pt(100f, 1120f), scrolled.pagePoint(100f, y))
        val bottom = scrolled.scroll(300f, 10000f).openingAt(300f)!!
        assertEquals(bottom.maxScroll, bottom.scroll)
        assertEquals(layout, scrolled.scroll(300f, -10000f))
        val closed = PaperLayout.expanded(PaperLayout.windows(listOf(first, second.copy(folded = true)), emptyMap()))
        assertEquals(1, closed.openings.size)
        val midway = scrolled.transition(closed, .5f)
        assertEquals(PaperLayout.MAX_GAP / 2, midway.openingAt(300f)?.gap)
        assertEquals(610f, midway.openingAt(300f)?.scroll)
        assertEquals(closed, scrolled.transition(closed, 1f))
        assertEquals(scrolled, PaperLayout.expanded(PaperLayout.windows(items, mapOf(300f to 610f))))
    }

    @Test fun foldingNeverTranslatesTheBaseSceneOrAnotherAnchor() {
        val a = Obj("a", "text", Box(10f, 110f, 520f, 155f), "", seam = 100f)
        val b = a.copy(id = "b", box = a.box.translate(0f, 200f), seam = 300f)
        val open = PaperLayout.expanded(PaperLayout.windows(listOf(b, a), emptyMap()))
        val closed = PaperLayout.expanded(PaperLayout.windows(listOf(a.copy(folded = true), b.copy(folded = true)), emptyMap()))
        assertEquals(PAGE_H, closed.height)
        assertEquals(340f, closed.lift(340f))
        for (step in 0..10) {
            val layout = closed.transition(open, step / 10f)
            for (y in listOf(0f, 99f, 100f, 101f, 250f, 300f, 301f, PAGE_H)) {
                val point = layout.pagePoint(20f, layout.lift(y))!!
                assertEquals(y, point.y, .001f)
            }
        }
    }

    @Test fun heightChangesPreserveZoomAndPanAndWidthChangesKeepTheReadingAnchor() {
        val viewport = PaperViewport()
        viewport.resize(595, 800, PAGE_H)
        viewport.move(200f, 250f, 260f, 290f, 2f, PAGE_H)
        val x = viewport.x
        val y = viewport.y
        viewport.resize(595, 600, PAGE_H)
        assertEquals(2f, viewport.scale)
        assertEquals(x, viewport.x)
        assertEquals(y, viewport.y)
        val center = viewport.paperX(595f / 2)
        val top = viewport.paperY(0f)
        viewport.resize(480, 600, PAGE_H)
        assertEquals(center, viewport.paperX(240f), .001f)
        assertEquals(top, viewport.paperY(0f), .001f)
    }

    @Test fun fingerAndPenLeaveEveryPageTurnPixelFreeAfterPanZoomAndDensityRounding() {
        val anchors = listOf(100f, 101f, 102f).associateWith { PaperWindow(120f, false, 0f) }
        val layout = PaperLayout.expanded(anchors)
        for (density in listOf(1f, 1.18f, 1.333f, 1.5f, 2.625f, 3f)) {
            val targets = SeamTargets(density)
            val viewport = PaperViewport()
            val width = 595
            viewport.fit(width, 700, PAGE_H)
            viewport.move(300f, 100f, 300f, 5f, 1.5f, PAGE_H)
            targets.position(layout, anchors, viewport, width, 700)
            val corner = kotlin.math.ceil(48f * density).toInt()
            assertEquals(anchors.size, targets.buttons.size)
            for (stylus in listOf(false, true)) {
                for (y in 0 until corner) for (x in width - corner until width) {
                    assertNull(targets.hit(x.toFloat(), y.toFloat(), stylus))
                }
                for (button in targets.buttons) {
                    assertEquals(button.seam, targets.hit(button.x, button.y, stylus))
                }
            }
        }
    }

    @Test fun rejectsMarginalAndNonFiniteSeams() {
        assertEquals(PaperLayout.of(null, 0f), PaperLayout.of(PAGE_H, 100f))
        assertEquals(PaperLayout.of(null, 0f), PaperLayout.of(0f, 100f))
        assertEquals(PaperLayout.of(null, 0f), PaperLayout.of(Float.NaN, 100f))
        assertEquals(PaperLayout.of(null, 0f), PaperLayout.of(100f, Float.POSITIVE_INFINITY))
    }

    @Test fun zoomsAroundTheGestureCentroid() {
        val viewport = PaperViewport()
        viewport.fit(595, 700, PAGE_H)
        viewport.move(200f, 250f, 260f, 290f, 2f, PAGE_H)
        assertEquals(2f, viewport.scale)
        assertEquals(200f, viewport.paperX(260f))
        assertEquals(250f, viewport.paperY(290f))
    }

    @Test fun fitsLandscapeAndKeepsPanWithinThePaper() {
        val viewport = PaperViewport()
        viewport.fit(1200, 842, PAGE_H)
        assertEquals((1200 - PAGE_W) / 2, viewport.x)
        assertEquals(1f, viewport.scale)
        viewport.move(600f, 410f, -10_000f, -10_000f, 3f, PAGE_H)
        assertEquals(1200 - PAGE_W * 3, viewport.x)
        assertEquals(842 - PAGE_H * 3, viewport.y)
        viewport.move(0f, 0f, 0f, 0f, .001f, PAGE_H)
        assertEquals(.5f, viewport.scale)
        assertEquals(0f, viewport.y)
    }
}

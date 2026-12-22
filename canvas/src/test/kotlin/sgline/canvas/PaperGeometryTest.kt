package sgline.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
        assertNull(layout.pagePoint(30f, 120f))
        assertNull(layout.pagePoint(30f, 194f))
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
        assertNull(layout.pagePoint(30f, 370f))
        assertEquals(Pt(30f, 370f), layout.hitPoint(30f, 370f))
        assertEquals(Pt(30f, 300f), layout.hitPoint(30f, 400f))
        assertNull(layout.hitPoint(-1f, 370f))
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

package sgline.app.snapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page
import sgline.scene.Pt
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Targets

class SnapshotGeometryTest {
    @Test fun metadataUsesOnlyFrontTargetsAndKeepsTemporaryAnswers() {
        val back = Obj("F9", "formula", Box(20f, 10f, 100f, 40f), "secret", side = Side.BACK)
        val formula = Obj("F1", "formula", Box(30f, 100f, 130f, 140f), "x^2")
        val temp = Obj("T1", "text", Box(24f, 212f, 571f, 230f), "hint", author = Author.AI,
            kept = false, seam = 200f)
        val frontLine = Stroke("S1", listOf(Pt(20f, 20f), Pt(40f, 22f)), line = "L1")
        val backLine = Stroke("S2", listOf(Pt(20f, 20f), Pt(40f, 22f)), side = Side.BACK, line = "L9")
        val items = listOf(back, formula, temp, frontLine, backLine)
        val part = Box(60f, 112f, 80f, 130f)
        val index = Targets.index(items) + mapOf("L9" to backLine.box, "F9" to back.box, "F9.den" to part,
            "F1.den" to part, "F1.outside" to back.box)
        val data = SnapshotTargets(items, index).metadata("复习题", 6)

        assertEquals(6, data.getInt("page"))
        assertEquals("复习题", data.getString("pinned"))
        val lines = data.getJSONArray("lines")
        assertEquals(1, lines.length())
        assertEquals("L1", lines.getJSONObject(0).getString("id"))
        assertEquals("L1.1", lines.getJSONObject(0).getJSONArray("groups").getJSONObject(0).getString("id"))
        val objects = data.getJSONArray("objects")
        assertEquals(2, objects.length())
        assertEquals("T1", objects.getJSONObject(1).getString("id"))
        val entry = objects.getJSONObject(0)
        assertEquals("x^2", entry.getString("tex"))
        assertEquals(1, entry.getJSONArray("parts").length())
        assertEquals("F1.den", entry.getJSONArray("parts").getJSONObject(0).getString("id"))
        assertFalse(data.toString().contains("secret"))
    }

    @Test fun openedStripsProjectTheirOwnContentsAndTheFollowingPaper() {
        val first = strip("T1", 200f, 212f, 242f)
        val second = strip("T2", 300f, 312f, 342f)
        val layout = OpenStrips(paperStrips(listOf(second, first)))
        assertEquals(PAGE_H + 108f, layout.height)
        assertEquals(first.box, layout.projectObject(first.box, first))
        assertEquals(second.box.translate(0f, 54f), layout.projectObject(second.box, second))
        val handwriting = Box(20f, 350f, 80f, 370f)
        assertEquals(handwriting.translate(0f, 108f), layout.projectPage(handwriting))
        val aboveSeam = Box(20f, 100f, 80f, 200f)
        assertEquals(aboveSeam, layout.projectPage(aboveSeam))
    }

    @Test fun keptStripsSpillOntoA4WithoutClippingTallObjects() {
        val a = strip("first", 120f, 132f, 650f)
        val b = strip("second", 120f, 662f, 1112f).copy(folded = true)
        val tall = strip("tall", 600f, 612f, 1812f)
        val temp = strip("temp", 100f, 112f, 155f).copy(kept = false)
        val back = strip("back", 80f, 92f, 125f).copy(side = Side.BACK)
        val appendices = paperStrips(Page(listOf(tall, back, temp, b, a)).exportable()).flatMap { it.appendices() }
        assertEquals(listOf("first", "second", "tall"), appendices.map { it.single().source.id })
        val fit = appendices.last().single()
        assertTrue(fit.scale < 1f)
        assertTrue(fit.position.bottom <= PAGE_H - 12f)
        assertEquals(b, appendices[1].single().source)
    }

    @Test fun stripInkKeepsItsLayerAcrossFoldExportAndMagnification() {
        val first = strip("T1", 100f, 112f, 140f)
        val ink = Stroke("S1", listOf(Pt(35f, 222f), Pt(50f, 230f)), line = "L2", seam = 200f, folded = true)
        val items = listOf(first, ink)
        val strips = paperStrips(items)
        assertEquals(2, strips.size)
        assertEquals(ink, strips.last().appendices().single().single().source)
        val targets = SnapshotTargets(items, Targets.index(items))
        val index = targets.metadata("", 1)
        assertEquals(200.0, index.getJSONArray("lines").getJSONObject(0).getDouble("seam"), .01)
        assertEquals(ink.box.translate(0f, 52f), targets.focus(ink.box, OpenStrips(strips), "L2"))
    }

    @Test fun cropPadsPointAndClipsToPaperEdges() {
        val page = Box(0f, 0f, PAGE_W, PAGE_H)
        assertEquals(Box(0f, PAGE_H - 19f, 19f, PAGE_H), cropArea(Box(1f, PAGE_H - 1f, 1f, PAGE_H - 1f), page))
        assertNull(cropArea(Box(0f, 0f, Float.NaN, 30f), page))
        assertNull(cropArea(Box(30f, 40f, 20f, 50f), page))
        assertNull(cropArea(Box(PAGE_W + 50f, 10f, PAGE_W + 80f, 20f), page))
    }

    private fun strip(id: String, seam: Float, top: Float, bottom: Float) =
        Obj(id, "text", Box(24f, top, 571f, bottom), id, author = Author.AI, seam = seam)
}

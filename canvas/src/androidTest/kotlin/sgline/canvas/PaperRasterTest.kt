package sgline.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Pt
import sgline.scene.Stroke
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Paper

@RunWith(AndroidJUnit4::class)
class PaperRasterTest {
    @Test fun drawsTheWholeExpandedSheetWithoutAView() {
        val first = Obj("first", "formula", Box(30f, 110f, 50f, 130f), "x", seam = 100f)
        val second = Obj("second", "choice", Box(30f, 310f, 50f, 330f), "y", seam = 300f)
        val body = Obj("body", "formula", Box(30f, 350f, 50f, 370f), "z")
        val bitmap = PaperRaster.render(listOf(first, second, body), Paper.PLAIN, ::draw,
            seams = mapOf(300f to 40f, 100f to 60f))
        try {
            assertEquals(PAGE_W.toInt(), bitmap.width)
            assertEquals(PAGE_H.toInt() + 100, bitmap.height)
            assertEquals(Color.MAGENTA, bitmap.getPixel(40, 120))
            assertEquals(Color.MAGENTA, bitmap.getPixel(40, 380))
            assertEquals(Color.BLUE, bitmap.getPixel(40, 460))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun cropsInExpandedCoordinatesAtTheRequestedResolution() {
        val tile = Obj("tile", "formula", Box(30f, 350f, 50f, 370f), "x")
        val hidden = tile.copy(id = "outside", box = Box(50f, 40f, 60f, 70f))
        val drawn = mutableListOf<String>()
        val bitmap = PaperRaster.render(listOf(tile, hidden), Paper.DOTS, { canvas, obj ->
            drawn += obj.id
            draw(canvas, obj)
        }, region = Box(20f, 440f, 80f, 480f), scale = 3f, maxEdge = 120,
            seams = mapOf(100f to 60f, 300f to 40f))
        try {
            assertEquals(120, bitmap.width)
            assertEquals(80, bitmap.height)
            assertEquals(Color.BLUE, bitmap.getPixel(40, 40))
            assertEquals(listOf("tile"), drawn)
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun generatedCircleKeepsItsFourExtremaAcrossTilesAndSnapshots() {
        val points = List(33) { i ->
            val a = Math.PI * 2 * i / 32
            Pt(192f + 27f * kotlin.math.cos(a).toFloat(), 112f + 11f * kotlin.math.sin(a).toFloat(), ms = i)
        }
        val stroke = Stroke("A1", points, Brush(width = 1.8f), author = Author.AI, kept = false)
        val layout = PaperLayout.of(emptyMap())
        val drawing = PaperDrawing(InkStyle())
        val live = Bitmap.createBitmap(300, 180, Bitmap.Config.ARGB_8888)
        try {
            for (kept in listOf(false, true)) {
                val items = listOf(stroke.copy(kept = kept))
                drawing.update(items, items, false, emptyMap())
                drawing.draw(Canvas(live), layout, Paper.PLAIN, false, null, 1f)
                val snapshot = drawing.snapshot(items, layout, Paper.PLAIN, false)
                try {
                    for (image in listOf(live, snapshot)) for (i in listOf(0, 8, 16, 24)) {
                        val p = points[i]
                        val pixel = image.getPixel(p.x.toInt(), p.y.toInt())
                        assertTrue("Missing contour at $p", Color.green(pixel) > Color.red(pixel) + 25)
                    }
                } finally { snapshot.recycle() }
            }
        } finally { live.recycle() }
    }

    private fun draw(canvas: Canvas, obj: Obj) {
        val paint = Paint().apply { color = if (obj.seam == null) Color.BLUE else Color.MAGENTA }
        val box = obj.box
        canvas.drawRect(box.left, box.top, box.right, box.bottom, paint)
    }
}

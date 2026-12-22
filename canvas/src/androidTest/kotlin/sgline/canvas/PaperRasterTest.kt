package sgline.canvas

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import sgline.scene.Box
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

    private fun draw(canvas: Canvas, obj: Obj) {
        val paint = Paint().apply { color = if (obj.seam == null) Color.BLUE else Color.MAGENTA }
        val box = obj.box
        canvas.drawRect(box.left, box.top, box.right, box.bottom, paint)
    }
}

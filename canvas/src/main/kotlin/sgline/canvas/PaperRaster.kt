package sgline.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import sgline.scene.Box
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Paper

/** Renders caller-selected items on light or dark paper, using the same layers as [PaperView]. */
object PaperRaster {
    private val entireSheet = Box(0f, 0f, PAGE_W, PAGE_H)

    /**
     * [region] uses expanded sheet coordinates and defaults to the full sheet including [seams].
     * Each seam maps its original page Y to its added height in points. A seam object's box already
     * contains its placement in its own opening; only the height of earlier openings is added.
     * [scale] is pixels per point, limited by [maxEdge]. The caller supplies visibility filtering
     * and owns the bitmap. [draw] runs synchronously on the calling thread.
     */
    fun render(
        items: List<Item>,
        paper: Paper,
        draw: (Canvas, Obj) -> Unit,
        region: Box = entireSheet,
        maxEdge: Int = 1300,
        scale: Float = 1f,
        seams: Map<Float, Float> = emptyMap(),
        dark: Boolean = false,
    ): Bitmap {
        val layout = PaperLayout.of(seams)
        // An explicit A4-sized region still selects only that area of an expanded sheet.
        val area = if (region === entireSheet) entireSheet.copy(bottom = layout.height) else region
        return PaperDrawing(InkStyle()).apply { drawObject = draw }
            .snapshot(items, layout, paper, dark = dark, region = area, maxEdge = maxEdge, scale = scale)
    }
}

package sgline.app.snapshot

import android.graphics.Bitmap
import android.graphics.Canvas
import org.json.JSONObject
import sgline.canvas.PaperRaster
import sgline.scene.Box
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page
import sgline.scene.Paper
import sgline.scene.Side

/** Synchronous offscreen work. Call with prepared objects on a worker and recycle returned bitmaps. */
object Sheets {
    /** Static front-page preview, with the first open strip as in the editor. */
    fun render(items: List<Item>, paper: Paper, draw: (Canvas, Obj) -> Unit): Bitmap {
        val visible = items.filter { it.side == Side.FRONT && (it !is Obj || !it.folded) }
        val open = visible.filterIsInstance<Obj>().firstNotNullOfOrNull { it.seam }
        val strip = paperStrips(visible).firstOrNull { it.seam == open }
        val body = visible.filter { it !is Obj || it.seam == null || it.seam == strip?.seam }
        val gaps = strip?.let { mapOf(it.seam to it.height) }.orEmpty()
        return PaperRaster.render(body, paper, draw, seams = gaps)
    }

    fun export(page: Page, paper: Paper, draw: (Canvas, Obj) -> Unit): List<Bitmap> {
        val kept = page.exportable()
        val body = kept.filter { it !is Obj || it.seam == null }
        val pages = mutableListOf<Bitmap>()
        try {
            pages.add(PaperRaster.render(body, paper, draw))
            for (strip in paperStrips(kept)) {
                for (appendix in strip.appendices()) pages.add(renderAppendix(appendix, paper, draw))
            }
            return pages
        } catch (error: Throwable) {
            pages.forEach(Bitmap::recycle)
            throw error
        }
    }

    /** The tables use page coordinates and identify each strip by its seam. Images show all front strips. */
    fun capture(
        items: List<Item>,
        index: Map<String, Box>,
        pinned: String,
        number: Int,
        recent: Box?,
        paper: Paper,
        draw: (Canvas, Obj) -> Unit,
    ): JSONObject {
        val front = items.filter { it.side == Side.FRONT }
        val layout = OpenStrips(paperStrips(front))
        val drawable = front.filter { it !is Obj || it.seam == null || it.seam in layout.gaps }
        val targets = SnapshotTargets(drawable, index)
        val labels = targets.labels(layout)
        val bounds = Box(0f, 0f, PAGE_W, layout.height)

        fun image(area: Box, scale: Float): String {
            val bitmap = PaperRaster.render(drawable, paper, draw, region = area, maxEdge = MODEL_EDGE,
                scale = scale, seams = layout.gaps)
            try {
                bitmap.addNumbers(area, labels)
                return bitmap.asModelImage()
            } finally {
                bitmap.recycle()
            }
        }

        val snapshot = targets.metadata(pinned, number).put("image", image(bounds, 2f))
        val focus = recent?.let { targets.focus(it, layout) }
        val crop = focus?.let { cropArea(it, bounds) }?.let { image(it, 3f) }
        return JSONObject().put("snapshot", snapshot).put("crop", crop ?: JSONObject.NULL)
    }

    private fun renderAppendix(placement: List<ObjectPlacement>, paper: Paper, draw: (Canvas, Obj) -> Unit): Bitmap {
        val byId = placement.associateBy { it.source.id }
        val items = placement.map { it.source.copy(box = it.position, seam = null) }
        return PaperRaster.render(items, paper, { canvas, obj ->
            val original = byId.getValue(obj.id)
            val saved = canvas.save()
            try {
                canvas.translate(obj.box.left, obj.box.top)
                canvas.scale(original.scale, original.scale)
                canvas.translate(-original.source.box.left, -original.source.box.top)
                draw(canvas, original.source)
            } finally {
                canvas.restoreToCount(saved)
            }
        })
    }
}

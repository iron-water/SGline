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
import sgline.scene.Stroke

/** Synchronous offscreen work. Call with prepared objects on a worker and recycle returned bitmaps. */
object Sheets {
    /** Static front-page preview with every unfolded strip. */
    fun render(items: List<Item>, paper: Paper, draw: (Canvas, Obj) -> Unit): Bitmap {
        val visible = items.filter { it.side == Side.FRONT && !it.folded }
        val gaps = OpenStrips(paperStrips(visible)).gaps
        return PaperRaster.render(visible.filter { it.seam == null || it.seam in gaps }, paper, draw, seams = gaps)
    }

    fun export(page: Page, paper: Paper, draw: (Canvas, Obj) -> Unit): List<Bitmap> {
        val pages = mutableListOf<Bitmap>()
        try {
            forEachSheet(page, paper, draw) { pages.add(it) }
            return pages
        } catch (error: Throwable) {
            pages.forEach(Bitmap::recycle)
            throw error
        }
    }

    /** Ownership of one rendered page at a time passes to the consumer. */
    fun forEachSheet(page: Page, paper: Paper, draw: (Canvas, Obj) -> Unit, consume: (Bitmap) -> Unit) {
        val kept = page.exportable()
        consume(PaperRaster.render(kept.filter { it.seam == null }, paper, draw))
        for (strip in paperStrips(kept)) {
            for (appendix in strip.appendices()) consume(renderAppendix(appendix, paper, draw))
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
    ): JSONObject = captureTarget(items, index, pinned, number, recent, null, paper, draw)

    fun captureTarget(
        items: List<Item>, index: Map<String, Box>, pinned: String, number: Int, recent: Box?,
        target: String?, paper: Paper, draw: (Canvas, Obj) -> Unit, cropOnly: Boolean = false,
    ): JSONObject {
        val front = items.filter { it.side == Side.FRONT }
        val layout = OpenStrips(paperStrips(front))
        val drawable = front.filter { it.seam == null || it.seam in layout.gaps }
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

        val snapshot = targets.metadata(pinned, number)
        if (!cropOnly) snapshot.put("image", image(bounds, 2f))
        val focus = recent?.let { targets.focus(it, layout, target) }
        val crop = focus?.let { cropArea(it, bounds) }?.let { image(it, 3f) }
        return JSONObject().put("snapshot", snapshot).put("crop", crop ?: JSONObject.NULL)
    }

    private fun renderAppendix(placement: List<ObjectPlacement>, paper: Paper, draw: (Canvas, Obj) -> Unit): Bitmap {
        val byId = placement.associateBy { it.source.id }
        val items = placement.map { placed ->
            val b = placed.position
            val scale = placed.scale
            when (val source = placed.source) {
                is Obj -> source.copy(box = b, seam = null, folded = false)
                is Stroke -> source.copy(seam = null, folded = false,
                    brush = source.brush.copy(width = source.brush.width * scale),
                    points = source.points.map { point -> point.copy(
                        x = b.left + (point.x - source.box.left) * scale,
                        y = b.top + (point.y - source.box.top) * scale,
                    ) })
            }
        }
        return PaperRaster.render(items, paper, { canvas, obj ->
            val original = byId.getValue(obj.id)
            val saved = canvas.save()
            try {
                canvas.translate(obj.box.left, obj.box.top)
                canvas.scale(original.scale, original.scale)
                canvas.translate(-original.source.box.left, -original.source.box.top)
                draw(canvas, original.source as Obj)
            } finally {
                canvas.restoreToCount(saved)
            }
        })
    }
}

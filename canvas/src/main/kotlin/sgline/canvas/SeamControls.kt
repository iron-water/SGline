package sgline.canvas

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import sgline.scene.PAGE_W

/** Buttons live in view pixels so their targets do not shrink when zooming out. Never part of exports. */
internal class SeamControls(private val density: Float) {
    private val targets = SeamTargets(density)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val chevron = Path()
    var pressed: Float? = null

    fun position(layout: PaperLayout, anchors: Map<Float, PaperWindow>, viewport: PaperViewport, width: Int, height: Int) =
        targets.position(layout, anchors, viewport, width, height)

    fun hit(x: Float, y: Float, stylus: Boolean): Float? = targets.hit(x, y, stylus)

    fun draw(canvas: Canvas, layout: PaperLayout, viewport: PaperViewport, dark: Boolean) {
        val accent = if (dark) 0xff9cd6cb.toInt() else 0xff206957.toInt()
        val fill = if (dark) 0xff233d38.toInt() else 0xffe0f3eb.toInt()
        val lineX = minOf(viewport.viewX(PAGE_W), canvas.width.toFloat()) - 3f * density
        for (opening in layout.openings) {
            if (opening.maxScroll <= 0f) continue
            val track = opening.gap * viewport.scale
            val thumb = (track * opening.gap / opening.extent).coerceIn(minOf(14f * density, track), track)
            val start = viewport.viewY(opening.top) + (track - thumb) * opening.scroll / opening.maxScroll
            paint.strokeWidth = 2f * density
            paint.color = accent
            paint.alpha = 134
            canvas.drawLine(lineX, start, lineX, start + thumb, paint)
        }
        for (button in targets.buttons) {
            val down = button.seam == pressed
            paint.style = Paint.Style.FILL
            paint.color = if (down) accent else fill
            canvas.drawCircle(button.x, button.y, (if (down) 13f else 15f) * density, paint)
            paint.style = Paint.Style.STROKE
            paint.color = if (down) fill else accent
            paint.strokeWidth = 2f * density
            val dy = if (button.open) 2.5f * density else -2.5f * density
            chevron.rewind()
            chevron.moveTo(button.x - 5f * density, button.y + dy)
            chevron.lineTo(button.x, button.y - dy)
            chevron.lineTo(button.x + 5f * density, button.y + dy)
            canvas.drawPath(chevron, paint)
        }
    }
}

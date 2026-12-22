package sgline.app.custom

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import sgline.math.Formula
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt
import kotlin.math.hypot

internal data class ComponentArt(
    val formulas: Map<String, Formula> = emptyMap(),
    val images: Map<String, Bitmap> = emptyMap(),
)

internal fun formulaScale(f: Formula, box: Box): Float = minOf(
    1f, box.width / f.width.coerceAtLeast(1f), box.height / f.height.coerceAtLeast(1f),
)

internal fun drawComponent(c: Canvas, o: Obj, dark: Boolean, blocks: List<Block>?, art: ComponentArt) {
    val foreground = if (dark) 0xffefefef.toInt() else 0xff252525.toInt()
    val surface = if (dark) 0xff2e2e2e.toInt() else 0xffeeeeee.toInt()
    val border = if (dark) 0xffaaaaaa.toInt() else 0xff686868.toInt()
    val ink = when {
        o.author != Author.AI -> foreground
        dark -> 0xff80d7af.toInt()
        else -> 0xff00725a.toInt()
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        strokeWidth = 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    if (blocks == null) {
        paint.color = foreground
        drawLabel(c, paint, "元件無法顯示", 12f, 6f, 14f)
        return
    }
    for (block in blocks) {
        val box = block.box
        val saved = c.save()
        try {
            if (!c.clipRect(box.left, box.top, box.right, box.bottom)) continue
            paint.color = ink
            paint.style = Paint.Style.STROKE
            when (block) {
                is Block.Ink -> drawPath(c, paint, block.points)
                is Block.Text -> {
                    val formula = art.formulas[block.id]
                    if (formula == null) {
                        drawLabel(c, paint, block.text.ifEmpty { block.latex.orEmpty() }, box.left, box.top, 15f)
                    } else {
                        c.translate(box.left, box.top)
                        val scale = formulaScale(formula, box)
                        c.scale(scale, scale)
                        formula.draw(c, 0f, 0f, ink)
                    }
                }
                is Block.Shape -> drawShape(c, paint, block)
                is Block.Link -> {
                    drawPath(c, paint, block.points)
                    if (block.arrow) drawArrow(c, paint, block.points)
                }
                is Block.Image -> {
                    val image = art.images[block.id]
                    if (image == null || image.isRecycled) {
                        drawLabel(c, paint, block.label.ifEmpty { "圖片不可用" }, box.left, box.top, 14f)
                    } else {
                        val scale = minOf(box.width / image.width, box.height / image.height)
                        val width = image.width * scale
                        val height = image.height * scale
                        c.drawBitmap(image, null, RectF(box.cx - width / 2f, box.cy - height / 2f,
                            box.cx + width / 2f, box.cy + height / 2f), paint)
                    }
                }
                is Block.Control -> drawControl(c, paint, block, foreground, surface, border)
            }
        } finally {
            c.restoreToCount(saved)
        }
    }
}

private fun drawPath(c: Canvas, paint: Paint, points: List<Pt>) {
    val first = points.first()
    if (points.size == 1) {
        c.drawPoint(first.x, first.y, paint)
        return
    }
    val path = Path()
    path.moveTo(first.x, first.y)
    for (index in 1 until points.size) path.lineTo(points[index].x, points[index].y)
    c.drawPath(path, paint)
}

private fun drawArrow(c: Canvas, paint: Paint, points: List<Pt>) {
    val end = points.last()
    val start = points.asReversed().firstOrNull { it.x != end.x || it.y != end.y } ?: return
    val distance = hypot(end.x - start.x, end.y - start.y)
    val dx = (end.x - start.x) / distance
    val dy = (end.y - start.y) / distance
    val length = minOf(8f, distance)
    val x = end.x - dx * length
    val y = end.y - dy * length
    val wing = length * .5f
    c.drawLine(end.x, end.y, x - dy * wing, y + dx * wing, paint)
    c.drawLine(end.x, end.y, x + dy * wing, y - dx * wing, paint)
}

private fun drawShape(c: Canvas, paint: Paint, shape: Block.Shape) {
    val box = shape.box
    val inset = minOf(paint.strokeWidth, box.width / 2f, box.height / 2f)
    val inner = RectF(box.left + inset, box.top + inset, box.right - inset, box.bottom - inset)
    when (shape.kind) {
        "line", "polyline" -> drawPath(c, paint, shape.points)
        "ellipse" -> c.drawOval(inner, paint)
        "point" -> {
            paint.style = Paint.Style.FILL
            c.drawCircle(box.cx, box.cy, minOf(box.width, box.height) / 2f, paint)
        }
        "axes" -> {
            c.drawLine(box.left, box.cy, box.right, box.cy, paint)
            c.drawLine(box.cx, box.top, box.cx, box.bottom, paint)
        }
        else -> c.drawRoundRect(inner, 3f, 3f, paint)
    }
    if (shape.label.isNotEmpty()) drawLabel(c, paint, shape.label, box.left + 5f, box.top + 3f, 13f)
}

private fun drawControl(c: Canvas, p: Paint, block: Block.Control, foreground: Int, surface: Int, border: Int) {
    val box = block.box
    val slider = block.slider
    if (slider != null) {
        p.color = foreground
        val value = slider.value.toString().removeSuffix(".0")
        drawLabel(c, p, "${block.label} $value".trim(), box.left + 6f, box.top, 12f)
        val y = box.bottom - 6f
        p.color = border
        c.drawLine(box.left, y, box.right, y, p)
        p.color = foreground
        c.drawCircle(box.left + box.width * slider.fraction, y, 4f, p)
        return
    }
    val bounds = RectF(box.left + .5f, box.top + .5f, box.right - .5f, box.bottom - .5f)
    p.color = surface
    p.style = Paint.Style.FILL
    c.drawRoundRect(bounds, 4f, 4f, p)
    p.color = border
    p.style = Paint.Style.STROKE
    c.drawRoundRect(bounds, 4f, 4f, p)
    p.color = foreground
    val label = when (block.kind) {
        "choice" -> (if (block.value == true) "● " else "○ ") + block.label
        "fold" -> (if (block.value == true) "▾ " else "▸ ") + block.label
        "fill" -> (block.value as String).ifEmpty { block.label.ifEmpty { "填空" } }
        else -> block.label
    }
    val height = minOf(box.height, 24f)
    drawLabel(c, p, label, box.left + 6f, box.cy - height / 2f, minOf(14f, height * .75f))
}

private fun drawLabel(c: Canvas, p: Paint, text: String, x: Float, y: Float, size: Float) {
    p.style = Paint.Style.FILL
    p.textSize = size
    var baseline = y - p.ascent()
    for (line in text.lineSequence()) {
        if (baseline > y + size * 5f) break
        c.drawText(line, x, baseline, p)
        baseline += p.descent() - p.ascent()
    }
}

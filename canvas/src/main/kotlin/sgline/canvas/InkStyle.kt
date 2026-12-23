package sgline.canvas

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.LruCache
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.SelfOverlap
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke as InkStroke
import androidx.ink.strokes.StrokeInput
import sgline.scene.Author
import sgline.scene.Brush
import sgline.scene.Pt
import sgline.scene.Stroke
import sgline.scene.Tool

internal class InkStyle {
    private val pen by lazy(LazyThreadSafetyMode.NONE) { StockBrushes.pressurePen() }
    private val marker by lazy(LazyThreadSafetyMode.NONE) { StockBrushes.highlighter(SelfOverlap.DISCARD) }
    private val brushes = LruCache<Brush, InkBrush>(32)

    fun brush(style: Brush, dark: Boolean, author: Author = Author.USER, kept: Boolean = true): InkBrush {
        val color = strokeColor(style, dark, author, kept)
        val width = safeWidth(style)
        val key = style.copy(color = color, width = width)
        return brushes.get(key) ?: InkBrush.createWithColorIntArgb(
            if (style.tool == Tool.HIGHLIGHTER) marker else pen,
            color,
            width,
            minOf(.1f, width / 4f),
        ).also { brushes.put(key, it) }
    }

    fun replay(stroke: Stroke, dark: Boolean, handedOff: InkStroke? = null): PreparedInk? {
        // Generated marks are geometric paths. Their point indices carry ordering only.
        // Treating them as stylus samples makes Ink smooth away the far end of small ellipses.
        if (stroke.author == Author.AI && stroke.brush.tool == Tool.PEN) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                strokeWidth = safeWidth(stroke.brush)
                color = strokeColor(stroke.brush, dark, stroke.author, stroke.kept)
            }
            val path = Path()
            var first: Pt? = null
            for (p in stroke.points) {
                if (!p.x.isFinite() || !p.y.isFinite()) continue
                if (first == null) {
                    first = p
                    path.moveTo(p.x, p.y)
                } else path.lineTo(p.x, p.y)
            }
            val start = first ?: return null
            return PreparedInk { canvas, _, _ ->
                if (path.isEmpty) canvas.drawPoint(start.x, start.y, paint) else canvas.drawPath(path, paint)
            }
        }
        val brush = brush(stroke.brush, dark, stroke.author, stroke.kept)
        val ink = when {
            handedOff == null -> fromPoints(stroke, brush) ?: return null
            handedOff.brush == brush -> handedOff
            else -> handedOff.copy(brush)
        }
        return PreparedInk { canvas, renderer, transform -> renderer.draw(canvas, ink, transform) }
    }

    private fun fromPoints(stroke: Stroke, brush: InkBrush): InkStroke? {
        val inputs = MutableStrokeInputBatch()
        var previous: Pt? = null
        for (raw in stroke.points) {
            if (!raw.x.isFinite() || !raw.y.isFinite()) continue
            // Imported paths and old files can have zero or equal sample times. Ink's
            // smoothing needs elapsed time between positions. Keep the stored points intact.
            val last = previous
            if (last != null && raw.x == last.x && raw.y == last.y && raw.ms <= last.ms) continue
            val minimum = if (last == null) 0 else last.ms.coerceAtMost(Int.MAX_VALUE - 1) + 1
            val point = if (raw.ms < minimum) raw.copy(ms = minimum) else raw
            inputs.append(point)
            previous = point
        }
        if (inputs.isEmpty()) return null
        return InkStroke(brush, inputs)
    }

    companion object {
        private val defaultBrush = Brush()
        private fun safeWidth(brush: Brush) =
            brush.width.takeIf { it.isFinite() && it > 0f }?.coerceIn(.1f, 128f) ?: defaultBrush.width

        private fun strokeColor(style: Brush, dark: Boolean, author: Author, kept: Boolean): Int {
            val rgb = style.color and 0x00ffffff
            val defaultRgb = defaultBrush.color and 0x00ffffff
            val alpha = style.color ushr 24
            val color = when {
                author == Author.AI && dark -> if (kept) 0x0076d8ae else 0x004aa68a
                author == Author.AI -> if (kept) 0x0000735c else 0x00479e86
                style.tool == Tool.HIGHLIGHTER && rgb == defaultRgb -> 0x00ffcf32
                dark && rgb == defaultRgb -> 0x00edf0f2
                else -> rgb
            }
            val opacity = if (style.tool == Tool.HIGHLIGHTER) minOf(alpha, 108) else alpha
            return (opacity shl 24) or color
        }
    }
}

internal fun interface PreparedInk {
    fun draw(canvas: Canvas, renderer: CanvasStrokeRenderer, transform: Matrix)
}

// The stored format carries pressure and tilt for every point. Replay uses the same Ink tool
// type as live strokes so mouse, touch and stylus strokes retain their shape after reopening.
internal fun MutableStrokeInputBatch.append(point: Pt) {
    add(
        InputToolType.STYLUS,
        point.x,
        point.y,
        point.ms.toLong(),
        pressure = normalizedPressure(point.pressure),
        tiltRadians = normalizedTilt(point.tilt),
    )
}

internal fun Pt.inkInput(): StrokeInput = StrokeInput().also { input ->
    input.update(x, y, ms.toLong(), InputToolType.STYLUS,
        pressure = normalizedPressure(pressure), tiltRadians = normalizedTilt(tilt))
}

internal fun normalizedPressure(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else .5f

internal fun normalizedTilt(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, (Math.PI / 2).toFloat()) else 0f

internal fun paperMatrix(scale: Float, x: Float, y: Float): Matrix = Matrix().apply {
    setScale(scale, scale)
    postTranslate(x, y)
}

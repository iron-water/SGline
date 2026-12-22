package sgline.canvas

import android.graphics.Matrix
import android.util.LruCache
import androidx.ink.brush.Brush as InkBrush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.SelfOverlap
import androidx.ink.brush.StockBrushes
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
        val width = style.width.takeIf { it.isFinite() && it > 0f }?.coerceIn(.1f, 128f) ?: defaultBrush.width
        val key = style.copy(color = color, width = width)
        return brushes.get(key) ?: InkBrush.createWithColorIntArgb(
            if (style.tool == Tool.HIGHLIGHTER) marker else pen,
            color,
            width,
            minOf(.1f, width / 4f),
        ).also { brushes.put(key, it) }
    }

    fun replay(stroke: Stroke, dark: Boolean): InkStroke? {
        val inputs = MutableStrokeInputBatch()
        var previous: Pt? = null
        for (raw in stroke.points) {
            if (!raw.x.isFinite() || !raw.y.isFinite()) continue
            val point = raw.copy(ms = raw.ms.coerceAtLeast(previous?.ms ?: 0))
            if (previous?.let { it.x == point.x && it.y == point.y && it.ms == point.ms } == true) continue
            inputs.append(point)
            previous = point
        }
        if (inputs.isEmpty()) return null
        return InkStroke(brush(stroke.brush, dark, stroke.author, stroke.kept), inputs)
    }

    companion object {
        private val defaultBrush = Brush()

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

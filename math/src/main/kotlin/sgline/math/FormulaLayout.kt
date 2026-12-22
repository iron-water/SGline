package sgline.math

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import com.hrm.latex.renderer.layout.Ink

/** Resolve font assets and paths on the layout worker. A draw never measures text. */
internal class FormulaLayout(line: TypesetLine, fonts: FormulaFonts?) {
    val width = line.width
    val height = line.height
    val parts = line.parts
    val sourceRanges = line.sourceRanges
    val estimatedBytes = line.estimatedBytes
    private val commands = fonts?.let { prepare(line.ink, it) }

    fun draw(canvas: Canvas, color: Int) {
        val paint = paints.get()!!
        for (command in checkNotNull(commands)) command.draw(canvas, paint, color)
    }

    private fun prepare(items: List<PlacedInk>, fonts: FormulaFonts): List<Command> {
        val commands = ArrayList<Command>()
        val transform = Matrix()
        for (item in items) {
            val x = item.x
            val y = item.y
            when (val mark = item.mark) {
                is Ink.Glyph -> {
                    val glyph = fonts.glyph(mark.font, mark.codePoint)
                    val scaleX = mark.em * mark.scaleX / GLYPH_SAMPLE_SIZE
                    val scaleY = mark.em * mark.scaleY / GLYPH_SAMPLE_SIZE
                    if (glyph.outline == null) {
                        commands.add(Text(glyph, x + mark.x, y + mark.baseline, scaleX, scaleY, mark.color))
                    } else {
                        val batch = (commands.lastOrNull() as? Outlines)?.takeIf { it.ink == mark.color }
                            ?: Outlines(mark.color).also { commands.add(it) }
                        transform.setScale(scaleX, scaleY)
                        transform.postTranslate(x + mark.x, y + mark.baseline)
                        batch.path.addPath(glyph.outline, transform)
                    }
                }
                is Ink.Line -> commands.add(Line(x + mark.x1, y + mark.y1, x + mark.x2, y + mark.y2, mark.thickness, mark.color))
                is Ink.Rect -> commands.add(Fill(x + mark.x, y + mark.y, mark.width, mark.height, mark.color))
            }
        }
        return commands
    }

    private sealed interface Command {
        fun draw(canvas: Canvas, paint: Paint, color: Int)
    }

    private class Outlines(val ink: Int?) : Command {
        val path = Path()
        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            paint.color = ink ?: color
            paint.style = Paint.Style.FILL
            canvas.drawPath(path, paint)
        }
    }

    private class Line(private val x: Float, private val y: Float, private val x2: Float, private val y2: Float,
                       private val thickness: Float, private val ink: Int?) : Command {
        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            if (thickness <= 0f) return
            paint.color = ink ?: color
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = thickness
            canvas.drawLine(x, y, x2, y2, paint)
        }
    }

    private class Fill(private val x: Float, private val y: Float, private val w: Float, private val h: Float,
                       private val ink: Int?) : Command {
        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            paint.color = ink ?: color
            paint.style = Paint.Style.FILL
            canvas.drawRect(x, y, x + w, y + h, paint)
        }
    }

    private class Text(private val glyph: FormulaFonts.Glyph, private val x: Float, private val y: Float,
                       private val sx: Float, private val sy: Float, private val ink: Int?) : Command {
        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            paint.color = ink ?: color
            paint.style = Paint.Style.FILL
            paint.typeface = glyph.face
            val checkpoint = canvas.save()
            try {
                canvas.translate(x, y)
                canvas.scale(sx, sy)
                canvas.drawText(glyph.text, 0f, 0f, paint)
            } finally {
                canvas.restoreToCount(checkpoint)
            }
        }
    }

    private companion object {
        val paints = ThreadLocal.withInitial {
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = GLYPH_SAMPLE_SIZE }
        }
    }
}

package sgline.math

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import java.nio.ByteBuffer
import java.nio.ByteOrder
import sgline.scene.Box

internal const val MAX_FORMULA_PACKET_BYTES = 16 * 1024 * 1024

internal class FormulaLayout private constructor(
    val width: Float,
    val height: Float,
    val parts: Map<String, Box>,
    val sourceRanges: Map<String, SourceRange>,
    val packetSize: Int,
    private val commands: List<Command>,
) {
    fun draw(canvas: Canvas, color: Int) {
        val paint = paints.get()!!
        for (command in commands) command.draw(canvas, paint, color)
    }

    companion object {
        private const val MAGIC = 0x314d4753 // SGM1
        private const val MAX_DRAW_ITEMS = 65_536
        private const val MAX_PARTS = 131_072
        private const val PATH_STROKE = .04f
        private val paints = ThreadLocal.withInitial {
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = GLYPH_SAMPLE_SIZE }
        }

        fun decode(buffer: ByteBuffer, fonts: FormulaFonts, sourceLength: Int): FormulaLayout {
            val data = buffer.order(ByteOrder.LITTLE_ENDIAN)
            val packetSize = data.remaining()
            require(packetSize in 20..MAX_FORMULA_PACKET_BYTES && data.int == MAGIC) { "Invalid RaTeX layout header" }
            val width = data.coordinate()
            val height = data.coordinate()
            val itemCount = data.count(MAX_DRAW_ITEMS)
            val partCount = data.count(MAX_PARTS)
            require(width >= 0f && height >= 0f) { "Invalid RaTeX dimensions" }
            val commands = readCommands(data, itemCount, fonts)
            val boxes = LinkedHashMap<String, Box>(partCount)
            val ranges = LinkedHashMap<String, SourceRange>(partCount)
            repeat(partCount) {
                val length = data.u8()
                require(length > 0 && length + 24 <= data.remaining()) { "Invalid RaTeX source key" }
                val bytes = ByteArray(length)
                data.get(bytes)
                val name = String(bytes, Charsets.US_ASCII)
                val start = data.int
                val end = data.int
                require(start in 0..end && end <= sourceLength && name !in boxes) { "Invalid RaTeX source range" }
                ranges[name] = SourceRange(start, end)
                boxes[name] = Box(data.coordinate(), data.coordinate(), data.coordinate(), data.coordinate())
            }
            require(!data.hasRemaining()) { "Unexpected data after RaTeX layout" }
            return FormulaLayout(width, height, boxes, ranges, packetSize, commands)
        }

        private fun readCommands(data: ByteBuffer, count: Int, fonts: FormulaFonts): List<Command> {
            val commands = ArrayList<Command>()
            val transform = Matrix()
            var glyphBatch: PathInk? = null
            repeat(count) {
                val kind = data.u8()
                val flags = data.u8()
                val argb = data.int
                val ink = if (flags and 1 == 0) argb else null
                val special = flags and 2 != 0
                if (kind == 1) {
                    val glyph = fonts.glyph(data.u8(), data.int)
                    val x = data.coordinate()
                    val y = data.coordinate()
                    val scale = data.coordinate() / GLYPH_SAMPLE_SIZE
                    if (glyph.outline != null) {
                        val batch = glyphBatch?.takeIf { it.ink == ink } ?: PathInk(Path(), true, ink).also {
                            commands.add(it)
                            glyphBatch = it
                        }
                        transform.setScale(scale, scale)
                        transform.postTranslate(x, y)
                        batch.path.addPath(glyph.outline, transform)
                    } else {
                        glyphBatch = null
                        commands.add(TextInk(glyph, x, y, scale, ink))
                    }
                } else {
                    glyphBatch = null
                    commands.add(when (kind) {
                        2 -> LineInk(data.coordinate(), data.coordinate(), data.coordinate(), data.coordinate(), special, ink)
                        3 -> RectInk(data.coordinate(), data.coordinate(), data.coordinate(), data.coordinate(), ink)
                        4 -> PathInk(readPath(data), special, ink)
                        else -> error("Unknown RaTeX display command $kind")
                    })
                }
            }
            return commands
        }

        private fun readPath(data: ByteBuffer): Path {
            val path = Path()
            val x = data.coordinate()
            val y = data.coordinate()
            repeat(data.count(data.remaining())) {
                when (val verb = data.u8()) {
                    1 -> path.moveTo(x + data.coordinate(), y + data.coordinate())
                    2 -> path.lineTo(x + data.coordinate(), y + data.coordinate())
                    3 -> path.quadTo(x + data.coordinate(), y + data.coordinate(), x + data.coordinate(), y + data.coordinate())
                    4 -> path.cubicTo(
                        x + data.coordinate(), y + data.coordinate(), x + data.coordinate(),
                        y + data.coordinate(), x + data.coordinate(), y + data.coordinate(),
                    )
                    5 -> path.close()
                    else -> error("Unknown RaTeX path verb $verb")
                }
            }
            return path
        }

        private fun ByteBuffer.u8(): Int = get().toInt() and 0xff
        private fun ByteBuffer.coordinate(): Float = float.also { require(it.isFinite()) { "Invalid RaTeX coordinate" } }
        private fun ByteBuffer.count(max: Int): Int = int.also { require(it in 0..max) { "Invalid RaTeX item count" } }
    }

    private sealed interface Command {
        fun draw(canvas: Canvas, paint: Paint, color: Int)
    }

    private class PathInk(val path: Path, private val fill: Boolean, val ink: Int?) : Command {
        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            paint.color = ink ?: color
            paint.style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
            paint.pathEffect = null
            paint.strokeWidth = PATH_STROKE
            canvas.drawPath(path, paint)
        }
    }

    private class LineInk(
        private val x: Float,
        private val y: Float,
        private val width: Float,
        private val thickness: Float,
        dashed: Boolean,
        private val ink: Int?,
    ) : Command {
        private val effect = if (dashed && thickness > 0f) {
            DashPathEffect(floatArrayOf(thickness * 4, thickness * 4), 0f)
        } else null

        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            if (thickness <= 0f) return
            paint.color = ink ?: color
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = thickness
            paint.pathEffect = effect
            canvas.drawLine(x, y, x + width, y, paint)
        }
    }

    private class RectInk(
        private val x: Float,
        private val y: Float,
        private val width: Float,
        private val height: Float,
        private val ink: Int?,
    ) : Command {
        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            paint.color = ink ?: color
            paint.style = Paint.Style.FILL
            paint.pathEffect = null
            canvas.drawRect(x, y, x + width, y + height, paint)
        }
    }

    private class TextInk(
        private val glyph: FormulaFonts.Glyph,
        private val x: Float,
        private val y: Float,
        private val scale: Float,
        private val ink: Int?,
    ) : Command {
        override fun draw(canvas: Canvas, paint: Paint, color: Int) {
            paint.color = ink ?: color
            paint.style = Paint.Style.FILL
            paint.pathEffect = null
            paint.typeface = glyph.face
            val checkpoint = canvas.save()
            try {
                canvas.translate(x, y)
                canvas.scale(scale, scale)
                canvas.drawText(glyph.text, 0f, 0f, paint)
            } finally {
                canvas.restoreToCount(checkpoint)
            }
        }
    }
}

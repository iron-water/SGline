package sgline.math

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.util.LruCache
import java.nio.ByteBuffer
import sgline.scene.Box

internal const val MAX_FORMULA_SOURCE_LENGTH = 65_536

/** A half-open range of UTF-16 offsets in the original LaTeX String. */
data class SourceRange(val start: Int, val endExclusive: Int)

class FormulaEngine(context: Context) {
    private val fonts = FormulaFonts(context.assets)
    private val layouts = object : LruCache<String, FormulaLayout>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: FormulaLayout): Int = value.packetSize + key.length * 2
    }
    private val metricPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.DEFAULT
        textSize = GLYPH_SAMPLE_SIZE
    }
    private val metricBounds = Rect()

    init {
        System.loadLibrary("sg_math")
    }

    fun layout(latex: String, size: Float): Formula {
        checkSize(size)
        return Formula(listOf(prepare(latex)), size)
    }

    fun stream(size: Float, lineGapEm: Float = 0.2f): FormulaStream {
        checkSize(size)
        require(lineGapEm.isFinite() && lineGapEm >= 0f) { "Formula line gap must be finite and nonnegative" }
        return FormulaStream(size, lineGapEm, ::prepare)
    }

    private fun checkSize(size: Float) {
        require(size.isFinite() && size > 0f) { "Formula size must be finite and positive" }
    }

    @Synchronized
    private fun prepare(latex: String): FormulaLayout {
        require(latex.length <= MAX_FORMULA_SOURCE_LENGTH) { "Formula exceeds the input size limit" }
        return layouts[latex] ?: decode(latex).also { layouts.put(latex, it) }
    }

    private fun decode(latex: String): FormulaLayout {
        val buffer = layoutNative(latex)
        try {
            return FormulaLayout.decode(buffer, fonts, latex.length)
        } finally {
            releaseNative(buffer)
        }
    }

    // RaTeX calls this when its bundled metrics lack a character. The fallback
    // Paint has the same typeface and reference size as the fallback draw pass.
    @Suppress("unused")
    private fun fallbackMetrics(codePoint: Int): FloatArray {
        val text = String(Character.toChars(codePoint))
        metricPaint.getTextBounds(text, 0, text.length, metricBounds)
        return floatArrayOf(
            metricPaint.measureText(text) / GLYPH_SAMPLE_SIZE,
            -metricBounds.top / GLYPH_SAMPLE_SIZE,
            metricBounds.bottom / GLYPH_SAMPLE_SIZE,
        )
    }

    private external fun layoutNative(latex: String): ByteBuffer
    private external fun releaseNative(buffer: ByteBuffer)
}

class Formula internal constructor(
    private val layouts: List<FormulaLayout>,
    private val size: Float,
    private val lineStarts: IntArray? = null,
    lineGapEm: Float = 0f,
) {
    private val lineTops = FloatArray(layouts.size)
    val width = (layouts.maxOfOrNull { it.width } ?: 0f) * size
    val height: Float

    init {
        var bottom = 0f
        for ((index, layout) in layouts.withIndex()) {
            val top = if (index == 0) 0f else bottom + lineGapEm
            lineTops[index] = top
            val rowHeight = if (lineStarts != null && layout.height == 0f) 1f else layout.height
            bottom = top + rowHeight
        }
        height = bottom * size
        require(width.isFinite() && height.isFinite()) { "Formula dimensions overflow" }
    }

    val parts: Map<String, Box> by lazy {
        buildMap {
            for ((index, layout) in layouts.withIndex()) {
                val top = lineTops[index]
                for ((name, box) in layout.parts) {
                    put(partName(index, name), Box(
                        box.left * this@Formula.size, (top + box.top) * this@Formula.size,
                        box.right * this@Formula.size, (top + box.bottom) * this@Formula.size,
                    ))
                }
            }
        }
    }

    val sourceRanges: Map<String, SourceRange> by lazy {
        if (lineStarts == null) {
            layouts.single().sourceRanges
        } else {
            buildMap {
                for ((index, layout) in layouts.withIndex()) {
                    val start = lineStarts[index]
                    for ((name, range) in layout.sourceRanges) {
                        put(partName(index, name), SourceRange(start + range.start, start + range.endExclusive))
                    }
                }
            }
        }
    }

    private fun partName(index: Int, name: String): String =
        if (lineStarts == null) name else "line${index + 1}.$name"

    fun draw(canvas: Canvas, x: Float, y: Float, color: Int) {
        val checkpoint = canvas.save()
        try {
            canvas.translate(x, y)
            canvas.scale(size, size)
            var drawnTop = 0f
            for ((index, layout) in layouts.withIndex()) {
                val top = lineTops[index]
                canvas.translate(0f, top - drawnTop)
                layout.draw(canvas, color)
                drawnTop = top
            }
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }
}

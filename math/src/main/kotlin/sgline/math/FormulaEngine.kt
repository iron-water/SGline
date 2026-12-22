package sgline.math

import android.content.Context
import android.graphics.Canvas
import com.hrm.latex.renderer.font.GlyphMetrics
import sgline.scene.Box

internal const val MAX_FORMULA_SOURCE_LENGTH = 65_536

/** A half-open range of UTF-16 offsets in the original LaTeX String. */
data class SourceRange(val start: Int, val endExclusive: Int)

class FormulaEngine private constructor(private val fonts: FormulaFonts?) {
    constructor(context: Context) : this(FormulaFonts(context.assets))

    /** Unit tests use the real typesetter without loading Android's graphics runtime. */
    internal constructor() : this(null as FormulaFonts?)

    private val typesetter = Typesetter { cp -> fonts?.fallback(cp) ?: GlyphMetrics(1f, .8f, .2f) }
    // The engine has one style (display). Geometry, paths and text metrics are normalized to em.
    // Zoom and page size therefore never require another parse or measurement.
    private class Cached(val line: FormulaLayout) {
        var size = Float.NaN
        var scaled: Formula? = null
    }
    private val layouts = LinkedHashMap<String, Cached>(32, .75f, true)
    private var weight = 0

    @Synchronized
    fun layout(latex: String, size: Float): Formula {
        checkSize(size)
        val entry = prepare(latex)
        if (entry.size == size) return checkNotNull(entry.scaled)
        return Formula(listOf(entry.line), size).also {
            entry.size = size
            entry.scaled = it
        }
    }

    fun stream(size: Float, lineGapEm: Float = 0.2f): FormulaStream {
        checkSize(size)
        require(lineGapEm.isFinite() && lineGapEm >= 0f) { "Formula line gap must be finite and nonnegative" }
        return FormulaStream(size, lineGapEm) { prepare(it).line }
    }

    private fun checkSize(size: Float) {
        require(size.isFinite() && size > 0f) { "Formula size must be finite and positive" }
    }

    @Synchronized
    private fun prepare(latex: String): Cached {
        require(latex.length <= MAX_FORMULA_SOURCE_LENGTH) { "Formula exceeds the input size limit" }
        layouts[latex]?.let { return it }
        val entry = Cached(FormulaLayout(typesetter.layout(latex), fonts))
        val bytes = entry.line.estimatedBytes + latex.length * 2
        if (bytes <= CACHE_BYTES) {
            layouts[latex] = entry
            weight += bytes
            if (weight > CACHE_BYTES) {
                val oldest = layouts.entries.iterator()
                while (weight > CACHE_BYTES) {
                    val removed = oldest.next()
                    weight -= removed.value.line.estimatedBytes + removed.key.length * 2
                    oldest.remove()
                }
            }
        }
        return entry
    }

    private companion object { const val CACHE_BYTES = 4 * 1024 * 1024 }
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

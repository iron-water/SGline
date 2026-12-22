package com.hrm.latex.renderer.font

/**
 * Advance, height above the baseline, depth below it, and italic correction, in em.
 * The vertical distances are signed. The advance excludes the italic correction.
 */
internal data class GlyphMetrics(
    val width: Float,
    val height: Float,
    val depth: Float,
    val italic: Float = 0f,
)

internal object MathFonts {
    /** Exact KaTeX face and Unicode code point. The caller chooses any fallback face. */
    fun metrics(font: String, codePoint: Int): GlyphMetrics? = fontTable(font)?.get(codePoint)
}

private const val RECORD_SIZE = 5
private const val UNITS_PER_EM = 100_000f

/** Decode each face once on first use. Only the sorted keys and immutable values survive. */
internal class FontTable(rows: IntArray) {
    private val codes = IntArray(rows.size / RECORD_SIZE) { rows[it * RECORD_SIZE] }
    private val glyphs = Array(codes.size) { i ->
        val offset = i * RECORD_SIZE
        GlyphMetrics(
            width = rows[offset + 1] / UNITS_PER_EM,
            height = rows[offset + 2] / UNITS_PER_EM,
            depth = rows[offset + 3] / UNITS_PER_EM,
            italic = rows[offset + 4] / UNITS_PER_EM,
        )
    }

    operator fun get(codePoint: Int): GlyphMetrics? = glyphs.getOrNull(codes.binarySearch(codePoint))
}

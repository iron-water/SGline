// Adapted from huarangmeng/latex, Copyright (c) 2026 huarangmeng. See math/LICENSE-latex.txt.
package com.hrm.latex.renderer.layout

import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.renderer.utils.MathConstants

internal enum class MathStyle { DISPLAY, TEXT, SCRIPT, SCRIPT_SCRIPT }

/** All offsets and sizes use the outer formula's em. */
internal data class RenderContext(
    val em: Float = 1f,
    val style: MathStyle = MathStyle.DISPLAY,
    val cramped: Boolean = false,
    val font: String? = null,
    val color: Int? = null,
) {
    val display get() = style == MathStyle.DISPLAY
    val script get() = style >= MathStyle.SCRIPT
    fun asStyle(next: MathStyle, cramped: Boolean = this.cramped) =
        copy(em = em * scale(next) / scale(style), style = next, cramped = cramped)
    fun scriptStyle(cramped: Boolean = this.cramped) =
        asStyle(if (script) MathStyle.SCRIPT_SCRIPT else MathStyle.SCRIPT, cramped)
    fun fractionStyle(denominator: Boolean) = if (display) asStyle(MathStyle.TEXT, cramped || denominator)
        else scriptStyle(cramped || denominator)
    private fun scale(s: MathStyle) = when (s) {
        MathStyle.SCRIPT -> MathConstants.SCRIPT_SCALE
        MathStyle.SCRIPT_SCRIPT -> MathConstants.SCRIPT_SCRIPT_SCALE
        else -> 1f
    }
}

/** A node is measured once. Drawing and source selection traverse the same placements. */
internal class NodeLayout(
    val width: Float,
    val height: Float,
    val baseline: Float,
    val italicCorrection: Float = 0f,
    val childPlacements: List<PositionedNodeLayout> = emptyList(),
    val ink: List<Ink> = emptyList(),
) {
    val depth get() = height - baseline
    companion object { val EMPTY = NodeLayout(0f, 0f, 0f) }
}

/** A null node is a purely visual wrapper such as a delimiter. */
internal class PositionedNodeLayout(
    val node: LatexNode?, val layout: NodeLayout, val x: Float, val y: Float,
    val role: String? = null,
)

internal sealed interface Ink {
    val color: Int?
    class Glyph(val font: String, val codePoint: Int, val x: Float, val baseline: Float,
                val em: Float, override val color: Int?, val scaleY: Float = 1f, val scaleX: Float = 1f) : Ink
    class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float,
               val thickness: Float, override val color: Int?) : Ink
    class Rect(val x: Float, val y: Float, val width: Float, val height: Float, override val color: Int?) : Ink
}

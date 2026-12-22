/*
 * Copyright (c) 2026 huarangmeng
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package com.hrm.latex.renderer.layout

import com.hrm.latex.parser.MathAtomSymbols
import com.hrm.latex.parser.SymbolMap
import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.parser.model.LatexNode.Accent.AccentType
import com.hrm.latex.parser.model.LatexNode.BigOperator.LimitsMode
import com.hrm.latex.parser.model.LatexNode.MathLap.LapType
import com.hrm.latex.renderer.utils.MathConstants

/** Adapted from huarangmeng/latex's ScriptMeasurer and BigOperatorMeasurer. */
internal fun LatexMeasurer.scripts(node: LatexNode, ctx: RenderContext): NodeLayout {
    // Only fold opposite scripts directly on the same base. A braced base keeps its own layout.
    val base: ScriptPart
    val sup: LatexNode?
    val sub: LatexNode?
    when (node) {
        is LatexNode.Superscript -> {
            val inner = node.base as? LatexNode.Subscript
            val nucleus = inner?.base ?: node.base
            base = ScriptPart(nucleus, measure(nucleus, ctx))
            sup = node.exponent
            sub = inner?.index
        }
        is LatexNode.Subscript -> {
            val inner = node.base as? LatexNode.Superscript
            val nucleus = inner?.base ?: node.base
            base = ScriptPart(nucleus, measure(nucleus, ctx))
            sup = inner?.exponent
            sub = node.index
        }
        is LatexNode.BigOperator -> {
            // The parent already owns the operator's source range. Only its limits are AST children.
            base = ScriptPart(null, operatorBody(node.operator, ctx))
            sup = node.superscript
            sub = node.subscript
            if (sup == null && sub == null) return base.box
        }
        else -> throw IllegalArgumentException("Expected a script or large operator")
    }

    val stacked = when (node) {
        is LatexNode.BigOperator -> when (node.limitsMode) {
            LimitsMode.LIMITS -> true
            LimitsMode.NOLIMITS -> false
            LimitsMode.AUTO -> node.limitsInDisplay && ctx.display
        }
        else -> when ((base.node as? LatexNode.Accent)?.accentType) {
            AccentType.OVERBRACE, AccentType.OVERBRACKET -> sub == null
            AccentType.UNDERBRACE, AccentType.UNDERBRACKET -> sup == null
            else -> false
        }
    }
    val operator = node is LatexNode.BigOperator
    val upper = sup?.let { scriptPart(it, ctx.scriptStyle(), if (operator) "upper" else "sup", stacked) }
    val lower = sub?.let { scriptPart(it, ctx.scriptStyle(cramped = true), if (operator) "lower" else "sub", stacked) }
    return if (stacked) centeredScripts(base, upper, lower, ctx) else sideScripts(base, upper, lower, ctx)
}

private class ScriptPart(
    val node: LatexNode?,
    val box: NodeLayout,
    val role: String? = null,
    val lap: LapType? = null,
) {
    val advance get() = if (lap == null) box.width else 0f
    fun at(x: Float, y: Float) = PositionedNodeLayout(node, box, x, y, role)
    fun leftAt(center: Float) = center - when (lap) {
        LapType.LLAP -> box.width
        LapType.RLAP -> 0f
        LapType.CLAP, null -> box.width / 2f
    }
}

private fun LatexMeasurer.scriptPart(node: LatexNode, ctx: RenderContext, role: String, stacked: Boolean): ScriptPart {
    // A zero-advance limit still needs a selectable ink box. Measure its contents only once.
    if (stacked) {
        val content = (node as? LatexNode.Group)?.children?.singleOrNull() ?: node
        if (content is LatexNode.MathLap) return ScriptPart(node, group(content.content, ctx), role, content.lapType)
    }
    return ScriptPart(node, measure(node, ctx), role)
}

private fun LatexMeasurer.operatorBody(name: String, ctx: RenderContext): NodeLayout {
    val symbol = when (name) {
        "smallint", "intop" -> "∫"
        "ointop" -> "∮"
        else -> SymbolMap.getSymbol(name) ?: name
    }
    if (MathAtomSymbols.classify(name, symbol) != LatexNode.MathClass.AtomClass.OP) {
        val label = when (name) {
            "limsup" -> "lim\u2009sup"
            "liminf" -> "lim\u2009inf"
            else -> name
        }
        if ('\u2009' !in label) return text(label, ctx, "Main-Regular")
        // KaTeX Main has no thin-space glyph. Keep compound names independent of system fonts.
        val words = label.split('\u2009').map { text(it, ctx, "Main-Regular") }
        val baseline = words.maxOf { it.baseline }
        val depth = words.maxOf { it.depth }
        var x = 0f
        val placements = words.mapIndexed { i, word ->
            if (i > 0) x += MathConstants.THIN_SPACE * ctx.em
            val part = PositionedNodeLayout(null, word, x, baseline - word.baseline)
            x += word.width
            part
        }
        return NodeLayout(x, baseline + depth, baseline, childPlacements = placements)
    }

    // Rule 13. Center the symbol on the math axis, keeping the ink's own font baseline.
    val font = if (ctx.display && name != "smallint") "Size2-Regular" else "Size1-Regular"
    val glyph = text(symbol, ctx, font)
    return NodeLayout(
        glyph.width, glyph.height, glyph.height / 2f + MathConstants.MATH_AXIS_HEIGHT_RATIO * ctx.em,
        italicCorrection = glyph.italicCorrection, childPlacements = glyph.childPlacements, ink = glyph.ink,
    )
}

private fun LatexNode?.isCharacterBox(): Boolean = when (this) {
    // The tokenizer coalesces consecutive math letters. A script on dx still belongs to x.
    is LatexNode.Text -> content.isNotEmpty()
    is LatexNode.Symbol -> true
    is LatexNode.Group -> children.singleOrNull().isCharacterBox()
    is LatexNode.Style -> content.singleOrNull().isCharacterBox()
    is LatexNode.Color -> content.singleOrNull().isCharacterBox()
    is LatexNode.Html -> content.singleOrNull().isCharacterBox()
    else -> false
}

/** TeXbook Appendix G, rule 18. Shifts use the parent's metrics, drops use the child's. */
private fun sideScripts(base: ScriptPart, upper: ScriptPart?, lower: ScriptPart?, ctx: RenderContext): NodeLayout {
    val body = base.box
    val sup = upper?.box
    val sub = lower?.box
    val xHeight = 0.431f * ctx.em
    val scriptEm = ctx.scriptStyle().em
    val character = base.node.isCharacterBox()
    var up = if (character) 0f else body.baseline - scriptEm * (if (ctx.script) 0.494f else 0.353f)
    var down = if (character) 0f else body.depth + scriptEm * (if (ctx.script) 0.100f else 0.071f)
    if (sup != null) {
        val minimum = when (ctx.style) {
            MathStyle.SCRIPT_SCRIPT -> if (ctx.cramped) 0.294f else 0.404f
            MathStyle.SCRIPT -> if (ctx.cramped) 0.286f else 0.431f
            else -> when {
                ctx.cramped -> MathConstants.CRAMPED_SUPERSCRIPT_SHIFT
                ctx.display -> 0.413f
                else -> MathConstants.SUPERSCRIPT_SHIFT
            }
        }
        up = maxOf(up, minimum * ctx.em, sup.depth + 0.25f * xHeight)
    }
    if (sub != null) {
        val minimum = when (ctx.style) {
            MathStyle.SCRIPT_SCRIPT -> if (sup == null) 0.200f else 0.400f
            MathStyle.SCRIPT -> if (sup == null) 0.143f else 0.286f
            else -> if (sup == null) MathConstants.SUBSCRIPT_SHIFT else 0.247f
        }
        down = maxOf(down, minimum * ctx.em)
        if (sup == null) {
            down = maxOf(down, sub.baseline - 0.8f * xHeight)
        } else {
            // Rule 18e. Preserve four rule widths of clearance, then raise the pair together.
            val minGap = 4f * (if (ctx.script) 0.049f else MathConstants.FRACTION_RULE_THICKNESS) * ctx.em
            val gap = (up - sup.depth) - (sub.baseline - down)
            if (gap < minGap) {
                val raise = maxOf(0f, 0.8f * xHeight - (up - sup.depth))
                up += raise
                down += minGap - gap - raise
            }
        }
    }

    val supX = body.width
    val subX = (body.width - body.italicCorrection).coerceAtLeast(0f)
    val supTop = sup?.let { -up - it.baseline } ?: -body.baseline
    val subTop = sub?.let { down - it.baseline } ?: -body.baseline
    val baseline = -minOf(-body.baseline, supTop, subTop)
    val depth = maxOf(body.depth, sup?.let { it.depth - up } ?: body.depth, sub?.let { it.depth + down } ?: body.depth)
    // KaTeX scriptspace is 0.5 pt at 10 pt per outer em, independent of the script level.
    val width = maxOf(body.width, supX + (sup?.width ?: 0f), subX + (sub?.width ?: 0f)) + 0.05f
    return NodeLayout(width, baseline + depth, baseline, childPlacements = buildList {
        add(base.at(0f, baseline - body.baseline))
        if (upper != null) add(upper.at(supX, baseline + supTop))
        if (lower != null) add(lower.at(subX, baseline + subTop))
    })
}

/** Rule 13. Limits follow the operator's slant by half the italic correction in each direction. */
private fun centeredScripts(base: ScriptPart, upper: ScriptPart?, lower: ScriptPart?, ctx: RenderContext): NodeLayout {
    val body = base.box
    val sup = upper?.box
    val sub = lower?.box
    val brace = base.node is LatexNode.Accent
    val pad = if (brace) 0f else (if (ctx.script) 0.143f else 0.1f) * ctx.em
    val upperGap = when {
        sup == null -> 0f
        brace -> 0.2f * ctx.em
        else -> maxOf(0.111f * ctx.em, 0.2f * ctx.em - sup.depth)
    }
    val lowerGap = when {
        sub == null -> 0f
        brace -> 0.2f * ctx.em
        else -> maxOf(0.166f * ctx.em, (if (ctx.script) 0.611f else 0.6f) * ctx.em - sub.baseline)
    }
    val bodyY = if (sup == null) 0f else pad + sup.height + upperGap
    val subY = bodyY + body.height + lowerGap
    val height = if (sub == null) subY else subY + sub.height + pad
    val width = maxOf(body.width, upper?.advance ?: 0f, lower?.advance ?: 0f)
    val slant = if (brace) 0f else body.italicCorrection / 2f
    val supX = upper?.leftAt(width / 2f + slant) ?: 0f
    val subX = lower?.leftAt(width / 2f - slant) ?: 0f
    val left = minOf(0f, supX, subX)
    val right = maxOf(width, supX + (sup?.width ?: 0f), subX + (sub?.width ?: 0f))
    return NodeLayout(right - left, height, bodyY + body.baseline, childPlacements = buildList {
        add(base.at((width - body.width) / 2f - left, bodyY))
        if (upper != null) add(upper.at(supX - left, pad))
        if (lower != null) add(lower.at(subX - left, subY))
    })
}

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

// Adapted from huarangmeng/latex's Fraction, Binomial, Root and Delimiter measurers.
package com.hrm.latex.renderer.layout

import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.parser.model.LatexNode.Binomial.BinomialStyle
import com.hrm.latex.parser.model.LatexNode.Fraction.FractionStyle
import com.hrm.latex.renderer.font.MathFonts
import com.hrm.latex.renderer.utils.MathConstants

internal fun LatexMeasurer.fraction(node: LatexNode.Fraction, ctx: RenderContext): NodeLayout {
    val style = when (node.style) {
        FractionStyle.DISPLAY, FractionStyle.CONTINUED -> ctx.asStyle(MathStyle.DISPLAY)
        FractionStyle.TEXT -> ctx.asStyle(MathStyle.TEXT)
        FractionStyle.NORMAL, FractionStyle.RULELESS -> ctx
    }
    return fractionStack(node.numerator, node.denominator, style,
        ruled = node.style != FractionStyle.RULELESS, inset = 0.12f)
}

internal fun LatexMeasurer.binomial(node: LatexNode.Binomial, ctx: RenderContext): NodeLayout {
    val style = when (node.style) {
        BinomialStyle.DISPLAY -> ctx.asStyle(MathStyle.DISPLAY)
        BinomialStyle.TEXT -> ctx.asStyle(MathStyle.TEXT)
        BinomialStyle.NORMAL -> ctx
    }
    val body = fractionStack(node.top, node.bottom, style, ruled = false, inset = 0f)
    val target = style.em * if (style.display) 2.39f else 1.01f
    return enclose(body, delimiter("(", target, style), delimiter(")", target, style))
}

/** TeX rule 15. Compute shifts relative to the baseline, then move the stack into its box. */
private fun LatexMeasurer.fractionStack(
    numerator: LatexNode, denominator: LatexNode, ctx: RenderContext, ruled: Boolean, inset: Float,
): NodeLayout {
    val num = measure(numerator, ctx.fractionStyle(denominator = false))
    val den = measure(denominator, ctx.fractionStyle(denominator = true))
    val axis = ctx.em * MathConstants.MATH_AXIS_HEIGHT_RATIO
    val rule = ctx.em * MathConstants.FRACTION_RULE_THICKNESS
    var up = ctx.em * when {
        ctx.display -> 0.677f
        ruled -> 0.394f
        else -> 0.444f
    }
    var down = ctx.em * if (ctx.display) 0.686f else 0.345f
    if (ruled) {
        val gap = rule * if (ctx.display) 3f else 1f
        up = maxOf(up, num.depth + axis + rule / 2f + gap)
        down = maxOf(down, den.baseline - axis + rule / 2f + gap)
    } else {
        val gap = rule * if (ctx.display) 7f else 3f
        val available = up - num.depth - (den.baseline - down)
        val adjustment = maxOf(0f, gap - available) / 2f
        up += adjustment
        down += adjustment
    }

    val width = maxOf(num.width, den.width) + 2f * inset
    val baseline = maxOf(up + num.baseline, den.baseline - down, if (ruled) axis + rule / 2f else 0f)
    val depth = maxOf(num.depth - up, down + den.depth, if (ruled) rule / 2f - axis else 0f)
    val lineY = baseline - axis
    return NodeLayout(width, baseline + depth, baseline,
        childPlacements = listOf(
            PositionedNodeLayout(numerator, num, (width - num.width) / 2f, baseline - (up + num.baseline), "num"),
            PositionedNodeLayout(denominator, den, (width - den.width) / 2f, baseline + down - den.baseline, "den"),
        ),
        ink = if (ruled) listOf(Ink.Line(inset, lineY, width - inset, lineY, rule, ctx.color)) else emptyList(),
    )
}

internal fun LatexMeasurer.root(node: LatexNode.Root, ctx: RenderContext): NodeLayout {
    val content = measure(node.content, ctx.copy(cramped = true))
    val index = node.index?.let { measure(it, ctx.asStyle(MathStyle.SCRIPT_SCRIPT)) }
    val rule = ctx.em * MathConstants.FRACTION_RULE_THICKNESS
    val gap = rule + (if (ctx.display) 0.431f * ctx.em else rule) / 4f
    val target = content.height + gap + rule
    val surd = delimiter("√", target, ctx)
    val bodyHeight = maxOf(target, surd.height)
    // TeX rule 11 splits excess height from a larger glyph above and below the radicand.
    val contentY = rule + gap + (bodyHeight - target) / 2f
    val indexWidth = index?.width ?: 0f
    // TeX's root index has 5mu of leading glue and -10mu before the radical sign.
    val indexX = 5f / 18f * ctx.em
    val surdX = if (index == null) 0f else indexWidth - indexX
    val baseline = contentY + content.baseline
    val indexY = baseline - .6f * (2f * baseline - bodyHeight + rule) - (index?.baseline ?: 0f)
    // The radical advance already includes its shoulder. Leave one rule above the vinculum.
    val top = maxOf(rule, -indexY)
    val join = surdX + surd.width
    val contentX = join
    val width = contentX + content.width
    val lineY = top + rule / 2f
    return NodeLayout(width, top + bodyHeight, top + contentY + content.baseline,
        childPlacements = buildList {
            if (index != null) add(PositionedNodeLayout(node.index, index, indexX, top + indexY, "index"))
            add(PositionedNodeLayout(null, surd, surdX, top))
            add(PositionedNodeLayout(node.content, content, contentX, top + contentY, "radicand"))
        },
        ink = listOf(Ink.Line(join - ctx.em * 0.02f, lineY, width, lineY, rule, ctx.color)),
    )
}

internal fun LatexMeasurer.delimited(body: NodeLayout, left: String, right: String, ctx: RenderContext): NodeLayout {
    val axis = ctx.em * MathConstants.MATH_AXIS_HEIGHT_RATIO
    val extent = 2f * maxOf(body.baseline - axis, body.depth + axis)
    // TeX delimiter factor 901 and shortfall 5pt at 10pt per em.
    val target = maxOf(extent * 0.901f, extent - ctx.em * 0.5f)
    return enclose(body, delimiter(left, target, ctx), delimiter(right, target, ctx))
}

private fun enclose(body: NodeLayout, left: NodeLayout, right: NodeLayout): NodeLayout {
    if (left === NodeLayout.EMPTY && right === NodeLayout.EMPTY) return body
    val baseline = maxOf(body.baseline, left.baseline, right.baseline)
    val depth = maxOf(body.depth, left.depth, right.depth)
    return NodeLayout(left.width + body.width + right.width, baseline + depth, baseline,
        childPlacements = buildList {
            if (left !== NodeLayout.EMPTY) add(PositionedNodeLayout(null, left, 0f, baseline - left.baseline))
            add(PositionedNodeLayout(null, body, left.width, baseline - body.baseline))
            if (right !== NodeLayout.EMPTY) {
                add(PositionedNodeLayout(null, right, left.width + body.width, baseline - right.baseline))
            }
        },
    )
}

private val delimiterFonts = arrayOf("Main-Regular", "Size1-Regular", "Size2-Regular", "Size3-Regular", "Size4-Regular")

/** [target] is a height in outer em, including the current style's scale. */
internal fun LatexMeasurer.delimiter(value: String, target: Float, ctx: RenderContext): NodeLayout {
    val symbol = when (value) {
        "", "." -> return NodeLayout(.12f * ctx.em, 0f, 0f)
        "|", "∣", "‖", "∥", "⟦", "⟧" -> return verticalDelimiter(value, target, ctx)
        "<" -> "⟨"
        ">" -> "⟩"
        "⌜" -> "┌"
        "⌝" -> "┐"
        "⌞" -> "└"
        "⌟" -> "┘"
        "lbrack" -> "["
        "rbrack" -> "]"
        "backslash", "∖" -> "\\"
        "uparrow" -> "↑"
        "downarrow" -> "↓"
        "updownarrow" -> "↕"
        "Uparrow" -> "⇑"
        "Downarrow" -> "⇓"
        "Updownarrow" -> "⇕"
        else -> value
    }
    val axis = ctx.em * MathConstants.MATH_AXIS_HEIGHT_RATIO
    val char = symbol.singleOrNull()
    if (char != null) {
        // Size1 also contains partial arrows used for assembly. Only try complete variants.
        val last = if (char in "()[]{}⌈⌉⌊⌋⟨⟩/\\√") delimiterFonts.lastIndex else 0
        for (i in 0..last) {
            val font = if (char in "┌┐└┘") "AMS-Regular" else delimiterFonts[i]
            val metrics = MathFonts.metrics(font, char.code) ?: continue
            val natural = (metrics.height + metrics.depth) * ctx.em
            if (natural <= 0f || (natural < target && i < last)) continue
            if (target > natural && i == last && char in "()[]") {
                return assembledFence(char, target, ctx)
            }
            val height = maxOf(target, natural)
            val stretch = height / natural
            val glyph = Ink.Glyph(font, char.code, 0f, metrics.height * ctx.em * stretch, ctx.em, ctx.color, scaleY = stretch)
            return NodeLayout(metrics.width * ctx.em, height, height / 2f + axis, ink = listOf(glyph))
        }
    }
    val fallback = text(symbol, ctx, "Main-Regular")
    return NodeLayout(fallback.width, fallback.height, fallback.height / 2f + axis,
        childPlacements = listOf(PositionedNodeLayout(null, fallback, 0f, 0f)))
}

/** Top, extender and bottom use the wider Size4 slots once the complete glyph is too short. */
private fun assembledFence(char: Char, target: Float, ctx: RenderContext): NodeLayout {
    val pieces = when (char) {
        '(' -> "⎛⎜⎝"
        ')' -> "⎞⎟⎠"
        '[' -> "⎡⎢⎣"
        else -> "⎤⎥⎦"
    }
    val font = "Size4-Regular"
    val cap = requireNotNull(MathFonts.metrics(font, pieces[0].code))
    val shaft = requireNotNull(MathFonts.metrics(font, pieces[1].code))
    val capHeight = (cap.height + cap.depth) * ctx.em
    val height = maxOf(target, 2f * capHeight)
    val overlap = .008f * ctx.em
    val scale = (height - 2f * capHeight + 2f * overlap) / ((shaft.height + shaft.depth) * ctx.em)
    val ink = listOf(
        Ink.Glyph(font, pieces[0].code, 0f, cap.height * ctx.em, ctx.em, ctx.color),
        Ink.Glyph(font, pieces[1].code, 0f, capHeight - overlap + shaft.height * ctx.em * scale, ctx.em, ctx.color, scaleY = scale),
        Ink.Glyph(font, pieces[2].code, 0f, height - cap.depth * ctx.em, ctx.em, ctx.color),
    )
    return NodeLayout(cap.width * ctx.em, height, height / 2f + ctx.em * .25f, ink = ink)
}

/** Extensible bars keep a constant stroke weight, even next to very tall matrices. */
private fun verticalDelimiter(value: String, target: Float, ctx: RenderContext): NodeLayout {
    val bracket = value == "⟦" || value == "⟧"
    val single = value == "|" || value == "∣"
    val rule = ctx.em * MathConstants.FRACTION_RULE_THICKNESS
    val height = maxOf(target, ctx.em)
    val advance = when {
        bracket -> .38f
        target > ctx.em -> if (single) .33333f else .55556f
        single -> .27778f
        else -> .5f
    }
    val separation = if (single) 0f else rule + ctx.em * 0.155f
    val width = maxOf(ctx.em * advance, separation + rule)
    val x1 = (width - separation) / 2f
    val x2 = (width + separation) / 2f
    val axis = ctx.em * MathConstants.MATH_AXIS_HEIGHT_RATIO
    return NodeLayout(width, height, height / 2f + axis, ink = buildList {
        add(Ink.Line(x1, 0f, x1, height, rule, ctx.color))
        if (!single) add(Ink.Line(x2, 0f, x2, height, rule, ctx.color))
        if (bracket) {
            val start = if (value == "⟦") x1 - rule / 2f else 0f
            val end = if (value == "⟦") width else x2 + rule / 2f
            add(Ink.Line(start, rule / 2f, end, rule / 2f, rule, ctx.color))
            add(Ink.Line(start, height - rule / 2f, end, height - rule / 2f, rule, ctx.color))
        }
    })
}

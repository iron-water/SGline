/*
 * MIT License
 *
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

import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.parser.model.LatexNode.Accent.AccentType
import com.hrm.latex.parser.model.LatexNode.ExtensibleArrow.Direction
import com.hrm.latex.parser.model.LatexNode.TextAccent.Kind
import com.hrm.latex.renderer.font.MathFonts
import com.hrm.latex.renderer.utils.MathConstants

// Adapted from huarangmeng/latex's Accent, TextAccent, Stack, ExtensibleArrow and Negation measurers.
internal fun LatexMeasurer.decorate(node: LatexNode, ctx: RenderContext): NodeLayout = when (node) {
    is LatexNode.Accent -> mathAccent(node, ctx)
    is LatexNode.TextAccent -> textAccent(node, ctx)
    is LatexNode.Stack -> labeled(node.base, node.above, node.below, ctx)
    is LatexNode.ExtensibleArrow -> labeled(null, node.content, node.below, ctx, node.direction)
    is LatexNode.Negation -> {
        val body = measure(node.content, ctx)
        val slash = Ink.Line(body.width * .1f, body.height * .85f, body.width * .9f, body.height * .15f,
            ctx.em * MathConstants.FRACTION_RULE_THICKNESS, ctx.color)
        attach(node.content, body, NodeLayout(body.width, body.height, body.baseline, ink = listOf(slash)), 0f)
    }
    else -> throw IllegalArgumentException("Expected a decoration")
}

/** Keep the original argument (including group ranges) and place the visual mark last for overlays. */
private fun attach(content: LatexNode, body: NodeLayout, mark: NodeLayout, top: Float, shift: Float = 0f): NodeLayout {
    val left = (body.width - mark.width) / 2f + shift
    val bodyX = maxOf(0f, -left)
    val bodyY = maxOf(0f, -top)
    val markX = maxOf(0f, left)
    val markY = maxOf(0f, top)
    return NodeLayout(maxOf(bodyX + body.width, markX + mark.width),
        maxOf(bodyY + body.height, markY + mark.height), bodyY + body.baseline,
        childPlacements = listOf(
            PositionedNodeLayout(content, body, bodyX, bodyY),
            PositionedNodeLayout(null, mark, markX, markY),
        ))
}

private const val ACCENT_FONT = "Main-Regular"
private const val X_HEIGHT = .431f

private fun LatexMeasurer.textAccent(node: LatexNode.TextAccent, ctx: RenderContext): NodeLayout {
    val body = measure(node.content, ctx.copy(font = ctx.font ?: ACCENT_FONT))
    val kind = node.accent
    // A lowercase small cap can be smaller than its surrounding text run.
    val em = (body.ink.singleOrNull() as? Ink.Glyph)?.em ?: ctx.em
    val style = if (em == ctx.em) ctx else ctx.copy(em = em)
    fun spacing(glyph: String) = text(glyph, style, ACCENT_FONT)
    val mark = when (kind) {
        Kind.ACUTE -> spacing("ˊ")
        Kind.GRAVE -> spacing("ˋ")
        Kind.CIRCUMFLEX -> spacing("ˆ")
        Kind.TILDE -> spacing("˜")
        Kind.MACRON -> spacing("ˉ")
        Kind.BREVE -> spacing("˘")
        Kind.DOT -> spacing("˙")
        Kind.DIAERESIS -> spacing("¨")
        Kind.RING -> spacing("˚")
        Kind.DOUBLE_ACUTE -> spacing("˝")
        Kind.CARON -> spacing("ˇ")
        Kind.CEDILLA -> spacing("¸")
        Kind.DOT_BELOW -> spacing(".")
        Kind.BAR_BELOW -> rule(.4f * em, style)
        Kind.TIE -> spanningGlyph('⌢', body.width, style)
    }
    val top = when (kind) {
        Kind.CEDILLA -> body.height
        Kind.DOT_BELOW, Kind.BAR_BELOW -> body.height + em * X_HEIGHT / 4f
        Kind.TIE -> -mark.height - em * MathConstants.FRACTION_RULE_THICKNESS
        else -> minOf(body.baseline, X_HEIGHT * em) - mark.baseline
    }
    return attach(node.content, body, mark, top)
}

private fun LatexMeasurer.mathAccent(node: LatexNode.Accent, ctx: RenderContext): NodeLayout {
    val type = node.accentType
    val overlay = type == AccentType.CENTER_NOT || type == AccentType.SLASHED
    val body = measure(node.content, if (overlay) ctx else ctx.copy(cramped = true))
    val em = ctx.em
    val skew = node.skewMu / 18f * em
    val width = maxOf(body.width, .5f * em)
    val stroke = em * MathConstants.FRACTION_RULE_THICKNESS
    val gap = MathConstants.WIDE_ACCENT_DEFAULT_GAP * em
    val under = when (type) {
        AccentType.UNDERLINE, AccentType.UNDERBRACE, AccentType.UNDERBRACKET, AccentType.UNDERPAREN,
        AccentType.UNDERLEFTARROW, AccentType.UNDERRIGHTARROW, AccentType.UNDER_BOTH_ARROWS,
        AccentType.UNDER_GROUP, AccentType.UNDER_SEGMENT, AccentType.UNDER_TILDE -> true
        else -> false
    }
    fun outside(mark: NodeLayout, space: Float = gap, shift: Float = skew): NodeLayout {
        val top = if (under) body.height + space else -mark.height - space
        return attach(node.content, body, mark, top, shift)
    }
    fun arrow(direction: Direction) = outside(
        arrowMark(direction, width, MathConstants.WIDE_ACCENT_ARROW_HEIGHT * em, ctx),
        MathConstants.WIDE_ACCENT_ARROW_GAP * em,
    )
    // TeX rule 12. The spacing glyph already carries the clearance below its ink.
    fun spacing(glyph: String): NodeLayout {
        val mark = text(glyph, ctx, ACCENT_FONT)
        val top = minOf(body.baseline, X_HEIGHT * em) - mark.baseline
        return attach(node.content, body, mark, top, skew - body.italicCorrection / 2f)
    }
    return when (type) {
        AccentType.HAT -> spacing("ˆ")
        AccentType.TILDE -> spacing("˜")
        AccentType.BAR -> spacing("ˉ")
        AccentType.DOT -> spacing("˙")
        AccentType.DDOT -> spacing("¨")
        AccentType.DDDOT -> spacing("˙˙˙")
        AccentType.DDDDOT -> spacing("˙˙˙˙")
        AccentType.GRAVE -> spacing("ˋ")
        AccentType.ACUTE -> spacing("ˊ")
        AccentType.CHECK -> spacing("ˇ")
        AccentType.BREVE -> spacing("˘")
        AccentType.RING -> spacing("˚")
        AccentType.OVERLINE, AccentType.UNDERLINE -> {
            // Three rule widths of clearance and one rule of additional height/depth.
            val width = body.width.coerceAtLeast(0f)
            val y = if (under) body.height + 3f * stroke else stroke
            NodeLayout(width, body.height + 5f * stroke, body.baseline + if (under) 0f else 5f * stroke,
                childPlacements = listOf(PositionedNodeLayout(node.content, body, 0f, if (under) 0f else 5f * stroke)),
                ink = listOf(Ink.Rect(0f, y, width, stroke, ctx.color)))
        }
        AccentType.VEC -> outside(arrowMark(Direction.RIGHT, .471f * em, .16f * em, ctx, .12f * em),
            stroke, skew - body.italicCorrection / 2f)
        AccentType.OVERRIGHTARROW, AccentType.UNDERRIGHTARROW -> arrow(Direction.RIGHT)
        AccentType.OVERLEFTARROW, AccentType.UNDERLEFTARROW -> arrow(Direction.LEFT)
        AccentType.OVERLEFTRIGHTARROW, AccentType.UNDER_BOTH_ARROWS -> arrow(Direction.BOTH)
        AccentType.OVER_RIGHT_DOUBLE -> arrow(Direction.RIGHT_DOUBLE)
        AccentType.OVER_LEFT_HARPOON -> arrow(Direction.LEFT_HARPOON_UP)
        AccentType.OVER_RIGHT_HARPOON -> arrow(Direction.RIGHT_HARPOON_UP)
        AccentType.OVERBRACE, AccentType.UNDERBRACE -> outside(braceMark(width, under, ctx))
        AccentType.OVERPAREN, AccentType.UNDERPAREN -> outside(spanningGlyph(if (under) '⌣' else '⌢', width, ctx))
        AccentType.WIDEHAT -> outside(spanningGlyph('ˆ', width, ctx))
        AccentType.WIDETILDE, AccentType.UNDER_TILDE -> outside(spanningGlyph('˜', width, ctx), .07f * em)
        AccentType.OVERBRACKET, AccentType.UNDERBRACKET, AccentType.OVER_SEGMENT, AccentType.UNDER_SEGMENT,
        AccentType.OVER_GROUP, AccentType.UNDER_GROUP, AccentType.WIDECHECK ->
            outside(bracketMark(type, width, under, ctx))
        AccentType.SLASHED -> {
            val slash = text("/", ctx, ACCENT_FONT)
            attach(node.content, body, slash, (body.height - slash.height) / 2f)
        }
        AccentType.CENTER_NOT -> {
            val axis = body.baseline - MathConstants.MATH_AXIS_HEIGHT_RATIO * em
            val line = Ink.Line(stroke / 2f, .64f * em + stroke / 2f, .28f * em + stroke / 2f,
                stroke / 2f, stroke, ctx.color)
            val mark = NodeLayout(.28f * em + stroke, .64f * em + stroke, 0f, ink = listOf(line))
            attach(node.content, body, mark, axis - mark.height / 2f)
        }
        AccentType.CANCEL, AccentType.BCANCEL, AccentType.XCANCEL -> {
            val x = minOf(stroke, body.width) / 2f
            val y = minOf(stroke, body.height) / 2f
            val lines = buildList {
                if (type != AccentType.BCANCEL) add(Ink.Line(x, body.height - y, body.width - x, y, stroke, ctx.color))
                if (type != AccentType.CANCEL) add(Ink.Line(x, y, body.width - x, body.height - y, stroke, ctx.color))
            }
            attach(node.content, body, NodeLayout(body.width, body.height, body.baseline, ink = lines), 0f)
        }
    }
}

private fun rule(width: Float, ctx: RenderContext): NodeLayout {
    val stroke = MathConstants.FRACTION_RULE_THICKNESS * ctx.em
    return NodeLayout(width, stroke, 0f, ink = listOf(Ink.Rect(0f, 0f, width, stroke, ctx.color)))
}

/** Signed ink bounds of the bundled KaTeX faces. The TeX advance includes empty space below accents. */
private fun spanningGlyph(glyph: Char, width: Float, ctx: RenderContext): NodeLayout {
    if (width <= 0f) return NodeLayout.EMPTY
    val font = if (glyph == 'ˆ' || glyph == '˜') "Size4-Regular" else ACCENT_FONT
    val (ascent, bottom) = when (glyph) {
        'ˆ' -> .847f to .577f
        '˜' -> .825f to .612f
        '⌢' -> .388f to .121f
        '⌣' -> .379f to .134f
        else -> error("Expected a spanning accent")
    }
    val advance = checkNotNull(MathFonts.metrics(font, glyph.code)).width * ctx.em
    val baseline = ascent * ctx.em
    val mark = Ink.Glyph(font, glyph.code, 0f, baseline, ctx.em, ctx.color, scaleX = width / advance)
    return NodeLayout(width, (ascent - bottom) * ctx.em, baseline, ink = listOf(mark))
}

/** Four Size4 brace ends share a horizontal band. Only the connecting rules grow on long bases. */
private fun braceMark(width: Float, under: Boolean, ctx: RenderContext): NodeLayout {
    val em = MathConstants.WIDE_ACCENT_DEFAULT_HEIGHT * ctx.em / .546f
    val scale = minOf(1f, width / (1.848f * em))
    val edge = .024f * em * scale
    val part = .45f * em * scale
    val mid = width / 2f
    val baseline = .333f * em
    val band = .12f * em
    val ink = buildList<Ink> {
        fun piece(code: Int, x: Float) = add(Ink.Glyph("Size4-Regular", code, x, baseline, em, ctx.color, scaleX = scale))
        piece(if (under) 0xe152 else 0xe150, edge)
        piece(if (under) 0xe151 else 0xe153, mid - part)
        piece(if (under) 0xe150 else 0xe152, mid)
        piece(if (under) 0xe153 else 0xe151, width - edge - part)
        val run = mid - edge - 2f * part
        if (run > 0f) {
            add(Ink.Rect(edge + part, baseline - band, run, band, ctx.color))
            add(Ink.Rect(mid + part, baseline - band, run, band, ctx.color))
        }
    }
    return NodeLayout(width, .546f * em, baseline, ink = ink)
}

private fun bracketMark(type: AccentType, width: Float, under: Boolean, ctx: RenderContext): NodeLayout {
    val stroke = ctx.em * MathConstants.FRACTION_RULE_THICKNESS
    val half = stroke / 2f
    val height = ctx.em * when (type) {
        AccentType.OVERBRACKET, AccentType.UNDERBRACKET, AccentType.WIDECHECK -> MathConstants.WIDE_ACCENT_DEFAULT_HEIGHT
        else -> .21f
    }
    val edge = if (under) height + half else half
    val tip = if (under) half else height + half
    val left = half
    val right = width - half
    val ink = buildList<Ink> {
        fun line(x: Float, y: Float, u: Float, v: Float) = add(Ink.Line(x, y, u, v, stroke, ctx.color))
        if (type == AccentType.WIDECHECK) {
            line(left, edge, width / 2f, tip)
            line(width / 2f, tip, right, edge)
        } else {
            val round = type == AccentType.OVER_GROUP || type == AccentType.UNDER_GROUP
            val radius = if (round) minOf(.19f * ctx.em, width / 3f) else 0f
            fun end(x: Float, dx: Float) {
                if (!round) line(x, tip, x, edge) else {
                    val dy = tip - edge
                    line(x, tip, x + dx * .12f, edge + dy * .38f)
                    line(x + dx * .12f, edge + dy * .38f, x + dx * .38f, edge + dy * .12f)
                    line(x + dx * .38f, edge + dy * .12f, x + dx, edge)
                }
            }
            end(left, radius)
            line(left + radius, edge, right - radius, edge)
            end(right, -radius)
        }
    }
    return NodeLayout(width, height + stroke, 0f, ink = ink)
}

/** Nested stacks remain nested so that each group keeps its own source range and role. */
private fun LatexMeasurer.labeled(
    base: LatexNode?, above: LatexNode?, below: LatexNode?, ctx: RenderContext, arrow: Direction? = null,
): NodeLayout {
    val upper = above?.let { measure(it, ctx.scriptStyle()) }
    val lower = below?.let { measure(it, ctx.scriptStyle(cramped = true)) }
    val labelWidth = maxOf(upper?.width ?: 0f, lower?.width ?: 0f)
    val middle = if (arrow == null) measure(requireNotNull(base), ctx) else {
        // Normalize the upstream 30dp minimum, 4dp side bearings and 5dp head at 20dp/em.
        val unit = ctx.em / 20f
        val span = maxOf(labelWidth, MathConstants.EXTENSIBLE_ARROW_MIN_LENGTH_DP * unit)
        arrowMark(arrow, span, MathConstants.EXTENSIBLE_ARROW_HEAD_SIZE_DP * unit, ctx,
            padding = MathConstants.EXTENSIBLE_ARROW_PADDING_DP * unit)
    }
    val width = maxOf(middle.width, labelWidth)
    val gap = ctx.em * if (arrow == null) MathConstants.STACK_VERTICAL_GAP else MathConstants.EXTENSIBLE_ARROW_TEXT_GAP
    val middleY = if (upper == null) 0f else upper.height + gap
    val lowerY = middleY + middle.height + gap
    val height = if (lower == null) middleY + middle.height else lowerY + lower.height
    return NodeLayout(width, height, middleY + middle.baseline, childPlacements = buildList {
        add(PositionedNodeLayout(base, middle, (width - middle.width) / 2f, middleY))
        if (upper != null) add(PositionedNodeLayout(above, upper, (width - upper.width) / 2f, 0f, "sup"))
        if (lower != null) add(PositionedNodeLayout(below, lower, (width - lower.width) / 2f, lowerY, "sub"))
    })
}

/** The shaft center is on the math axis. Both label gaps use the full extent of the arrowheads. */
private fun arrowMark(
    dir: Direction, span: Float, headHeight: Float, ctx: RenderContext,
    head: Float = headHeight, padding: Float = 0f,
): NodeLayout {
    val stroke = ctx.em * MathConstants.FRACTION_RULE_THICKNESS
    val left = padding + stroke / 2f
    val right = padding + span - stroke / 2f
    val offset = when (dir) {
        Direction.RIGHT_LEFT_ARROWS -> .17f * ctx.em
        Direction.TO_FROM, Direction.LEFT_RIGHT_HARPOONS, Direction.RIGHT_LEFT_HARPOONS -> .097f * ctx.em
        else -> 0f
    }
    val half = if (offset > 0f) headHeight / 3f else headHeight / 2f
    val center = stroke / 2f + offset + half
    val hook = dir == Direction.HOOK_LEFT || dir == Direction.HOOK_RIGHT
    val height = if (hook) center + .6f * head + stroke / 2f else center * 2f
    val ink = buildList<Ink> {
        fun line(x: Float, y: Float, u: Float, v: Float) = add(Ink.Line(x, y, u, v, stroke, ctx.color))
        fun shaft(y: Float) = line(left, y, right, y)
        fun tip(toRight: Boolean, y: Float, up: Boolean? = null, inset: Float = 0f) {
            val x = if (toRight) right - inset else left + inset
            val back = if (toRight) x - head else x + head
            if (up != false) line(back, y - half, x, y)
            if (up != true) line(back, y + half, x, y)
        }
        when (dir) {
            Direction.EQUAL, Direction.RIGHT_DOUBLE, Direction.LEFT_DOUBLE, Direction.BOTH_DOUBLE -> {
                val hasLeft = dir == Direction.LEFT_DOUBLE || dir == Direction.BOTH_DOUBLE
                val hasRight = dir == Direction.RIGHT_DOUBLE || dir == Direction.BOTH_DOUBLE
                val start = if (hasLeft) left + head / 2f else left
                val end = if (hasRight) right - head / 2f else right
                line(start, center - half / 2f, end, center - half / 2f)
                line(start, center + half / 2f, end, center + half / 2f)
                if (hasLeft) tip(false, center)
                if (hasRight) tip(true, center)
            }
            Direction.RIGHT_LEFT_ARROWS, Direction.TO_FROM, Direction.RIGHT_LEFT_HARPOONS, Direction.LEFT_RIGHT_HARPOONS -> {
                val upperRight = dir != Direction.LEFT_RIGHT_HARPOONS
                val harpoons = dir == Direction.RIGHT_LEFT_HARPOONS || dir == Direction.LEFT_RIGHT_HARPOONS
                shaft(center - offset)
                shaft(center + offset)
                tip(upperRight, center - offset, if (harpoons) true else null)
                tip(!upperRight, center + offset, if (harpoons) false else null)
            }
            Direction.LEFT_HARPOON_UP, Direction.LEFT_HARPOON_DOWN, Direction.RIGHT_HARPOON_UP, Direction.RIGHT_HARPOON_DOWN -> {
                shaft(center)
                tip(dir == Direction.RIGHT_HARPOON_UP || dir == Direction.RIGHT_HARPOON_DOWN, center,
                    dir == Direction.RIGHT_HARPOON_UP || dir == Direction.LEFT_HARPOON_UP)
            }
            Direction.RIGHT, Direction.LEFT, Direction.BOTH, Direction.HOOK_RIGHT, Direction.HOOK_LEFT,
            Direction.TWO_HEAD_RIGHT, Direction.TWO_HEAD_LEFT, Direction.MAPSTO -> {
                val toRight = dir != Direction.LEFT && dir != Direction.HOOK_LEFT && dir != Direction.TWO_HEAD_LEFT
                shaft(center)
                tip(toRight, center)
                if (dir == Direction.BOTH) tip(false, center)
                if (dir == Direction.TWO_HEAD_LEFT || dir == Direction.TWO_HEAD_RIGHT) tip(toRight, center, inset = head / 2f)
                if (dir == Direction.MAPSTO) line(left, center - half, left, center + half)
                if (hook) {
                    val x = if (toRight) left else right
                    val dx = if (toRight) head * .6f else -head * .6f
                    val y = center + head * .45f
                    line(x, center, x + dx * .15f, y)
                    line(x + dx * .15f, y, x + dx * .65f, y)
                    line(x + dx * .65f, y, x + dx, center)
                }
            }
        }
    }
    return NodeLayout(span + padding * 2f, height, center + ctx.em * MathConstants.MATH_AXIS_HEIGHT_RATIO, ink = ink)
}

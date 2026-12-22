// Adapted from huarangmeng/latex, Copyright (c) 2026 huarangmeng. See math/LICENSE-latex.txt.
package com.hrm.latex.renderer.layout

import com.hrm.latex.parser.component.handler.mixColors
import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.parser.model.LatexNode.Space.SpaceType
import com.hrm.latex.renderer.font.GlyphMetrics
import com.hrm.latex.renderer.utils.AtomType
import com.hrm.latex.renderer.utils.MathAtomSequence
import com.hrm.latex.renderer.utils.MathSpacing

/** A display list in em, independent of screen density and of the destination canvas. */
internal class LatexMeasurer(val fallback: (Int) -> GlyphMetrics) {
    fun measure(node: LatexNode, ctx: RenderContext): NodeLayout = when (node) {
        is LatexNode.Text -> text(if (node.content == "|") "∣" else node.content, ctx)
        is LatexNode.Symbol -> symbol(node, ctx)
        is LatexNode.Operator -> text(node.op, ctx, "Main-Regular")
        is LatexNode.OperatorName -> text(node.name, ctx, "Main-Regular")
        is LatexNode.Fraction -> fraction(node, ctx)
        is LatexNode.Binomial -> binomial(node, ctx)
        is LatexNode.Root -> root(node, ctx)
        is LatexNode.Subscript, is LatexNode.Superscript, is LatexNode.BigOperator -> scripts(node, ctx)
        is LatexNode.Delimited -> delimited(group(node.content, ctx), node.left, node.right, ctx)
        is LatexNode.ManualSizedDelimiter -> delimiter(node.delimiter, node.size * ctx.em, ctx)
        is LatexNode.Matrix, is LatexNode.Array, is LatexNode.Aligned, is LatexNode.Cases,
        is LatexNode.Split, is LatexNode.Eqnarray, is LatexNode.Substack, is LatexNode.Tabular,
        is LatexNode.Multline, is LatexNode.CommutativeDiagram, is LatexNode.DiagramConnector -> matrix(node, ctx)
        is LatexNode.Accent, is LatexNode.TextAccent, is LatexNode.Stack,
        is LatexNode.ExtensibleArrow, is LatexNode.Negation -> decorate(node, ctx)
        is LatexNode.Html -> group(node.content, node.color?.let { ctx.copy(color = texColor(it)) } ?: ctx)
        is LatexNode.Color -> group(node.content, ctx.copy(color = texColor(node.color)))
        is LatexNode.ColorBox -> framed(group(node.content, ctx), ctx, texColor(node.backgroundColor), node.borderColor?.let(::texColor))
        is LatexNode.Boxed -> framed(group(node.content, ctx), ctx, null, ctx.color)
        is LatexNode.Style -> group(node.content, ctx.copy(font = styleFont(node.styleType)), node.styleType.isTextStyle)
        is LatexNode.TextMode -> if (node.content.isEmpty()) text(node.text, ctx, ctx.font ?: "Main-Regular")
            else group(node.content, ctx.copy(font = ctx.font ?: "Main-Regular"), true)
        is LatexNode.InlineMath -> group(node.children, ctx.asStyle(MathStyle.TEXT).copy(font = null))
        is LatexNode.DisplayMath -> group(node.children, ctx.asStyle(MathStyle.DISPLAY).copy(font = null))
        is LatexNode.MathChoice -> measure(node.branch(ctx.style.ordinal), ctx)
        is LatexNode.MathStyle -> {
            val type = node.mathStyleType
            val style = if (type == LatexNode.MathStyle.MathStyleType.CRAMPED) ctx.style
                else MathStyle.valueOf(type.name.removePrefix("CRAMPED_"))
            group(node.content, ctx.asStyle(style, type.name.startsWith("CRAMPED")))
        }
        is LatexNode.FontSize -> group(node.content, ctx.copy(em = ctx.em * sizes[node.sizeType.ordinal]))
        is LatexNode.Space -> NodeLayout(ctx.em * when (node.type) {
            SpaceType.SOURCE -> 0f
            SpaceType.NORMAL, SpaceType.NON_BREAKING -> 1f / 3
            SpaceType.NEGATIVE_THIN -> -1f / 6
            SpaceType.THIN -> 1f / 6
            SpaceType.MEDIUM -> 4f / 18
            SpaceType.THICK -> 5f / 18
            SpaceType.QUAD -> 1f
            SpaceType.QQUAD -> 2f
        }, 0f, 0f)
        is LatexNode.HSpace -> NodeLayout(ctx.dimension(node.dimension), 0f, 0f)
        is LatexNode.Phantom, is LatexNode.VPhantom, is LatexNode.HPhantom -> {
            val body = group(node.children(), ctx)
            if (node is LatexNode.HPhantom) NodeLayout(body.width, 0f, 0f)
            else NodeLayout(if (node is LatexNode.Phantom) body.width else 0f, body.height, body.baseline)
        }
        is LatexNode.Layout -> layoutPrimitive(node, ctx)
        is LatexNode.ModOperator -> {
            val arguments = buildList {
                if (node.modStyle != LatexNode.ModOperator.ModStyle.POD) add(LatexNode.Operator("mod"))
                node.content?.let { add(it) }
            }
            val body = group(arguments, ctx)
            when (node.modStyle) {
                LatexNode.ModOperator.ModStyle.PMOD, LatexNode.ModOperator.ModStyle.POD -> delimited(body, "(", ")", ctx)
                else -> body
            }
        }
        is LatexNode.Hyperlink -> if (node.content.isEmpty()) text(node.url, ctx, "Main-Regular") else group(node.content, ctx)
        is LatexNode.NewCommand, is LatexNode.NewEnvironment, is LatexNode.Label -> NodeLayout.EMPTY
        is LatexNode.Error -> throw IllegalArgumentException(node.message)
        is LatexNode.Document, is LatexNode.Group, is LatexNode.MathClass, is LatexNode.Environment,
        is LatexNode.Subequations, is LatexNode.Multicolumn, is LatexNode.Tag -> group(node.children(), ctx)
        else -> throw IllegalArgumentException("Unsupported formula node ${node.javaClass.simpleName}")
    }

    fun group(nodes: List<LatexNode>, ctx: RenderContext): NodeLayout = group(nodes, ctx, false)

    private fun group(nodes: List<LatexNode>, ctx: RenderContext, textMode: Boolean): NodeLayout {
        if (nodes.isEmpty()) return NodeLayout.EMPTY
        val only = nodes.singleOrNull()
        if (only != null && only !is LatexNode.NewLine && only !is LatexNode.ManualSizedDelimiter) {
            val child = measure(only, ctx)
            val ascent = maxOf(child.baseline, 0f)
            return NodeLayout(child.width.coerceAtLeast(0f), ascent + maxOf(0f, child.depth), ascent,
                child.italicCorrection, listOf(PositionedNodeLayout(only, child, 0f, ascent - child.baseline)))
        }
        if (nodes.any { it is LatexNode.NewLine }) {
            val rows = mutableListOf<List<LatexNode>>()
            var start = 0
            for (i in nodes.indices) if (nodes[i] is LatexNode.NewLine) {
                rows.add(listOf(LatexNode.Group(nodes.subList(start, i))))
                start = i + 1
            }
            rows.add(listOf(LatexNode.Group(nodes.subList(start, nodes.size))))
            return matrix(LatexNode.Aligned(rows), ctx)
        }
        // A marker spanning several atoms must not turn a binary operator into a unary one.
        val markers = if (nodes.any { it is LatexNode.Html && it.attributes.containsKey("id") }) ArrayList<Marker>() else null
        val atoms = if (markers != null) {
            val flat = ArrayList<LatexNode>(nodes.size)
            flattenMarkers(nodes, flat, markers)
            flat
        } else nodes
        val sequence = if (textMode || atoms.size < 2) null else MathAtomSequence(atoms)
        val layouts = ArrayList<NodeLayout>(atoms.size)
        val offsets = FloatArray(atoms.size)
        var previous: AtomType? = null
        var width = 0f
        var ascent = 0f
        var descent = 0f
        var hasMiddle = false
        for (i in atoms.indices) {
            val atom = atoms[i]
            val type = sequence?.get(i)
            if (type != null) {
                if (previous != null) width += MathSpacing.spaceBetween(previous, type, ctx.script) * ctx.em
                previous = type
            }
            val child = if (atom is LatexNode.ManualSizedDelimiter && atom.isMiddle) {
                hasMiddle = true
                NodeLayout.EMPTY
            } else measure(atom, ctx)
            layouts.add(child)
            offsets[i] = width
            width += child.width
            ascent = maxOf(ascent, child.baseline)
            descent = maxOf(descent, child.depth)
        }
        if (hasMiddle) {
            val axis = .25f * ctx.em
            val extent = 2f * maxOf(ascent - axis, descent + axis)
            val target = maxOf(extent * .901f, extent - .5f * ctx.em)
            var extra = 0f
            for (i in atoms.indices) {
                offsets[i] += extra
                val atom = atoms[i]
                if (atom is LatexNode.ManualSizedDelimiter && atom.isMiddle) {
                    val middle = delimiter(atom.delimiter, target, ctx)
                    layouts[i] = middle
                    extra += middle.width
                    ascent = maxOf(ascent, middle.baseline)
                    descent = maxOf(descent, middle.depth)
                }
            }
            width += extra
        }
        val children = ArrayList<PositionedNodeLayout>(atoms.size + (markers?.size ?: 0))
        for (i in atoms.indices) {
            val child = layouts[i]
            children.add(PositionedNodeLayout(atoms[i], child, offsets[i], ascent - child.baseline))
        }
        if (markers != null) for (marker in markers) marker.place(children, ascent)
        return NodeLayout(width.coerceAtLeast(0f), ascent + descent, ascent,
            layouts.lastOrNull()?.italicCorrection ?: 0f, children)
    }

    private fun flattenMarkers(nodes: List<LatexNode>, atoms: MutableList<LatexNode>, markers: MutableList<Marker>) {
        for (node in nodes) {
            if (node is LatexNode.Html && node.attributes.containsKey("id")) {
                val start = atoms.size
                flattenMarkers(node.content, atoms, markers)
                markers.add(Marker(node, start, atoms.size))
            } else atoms.add(node)
        }
    }

    private class Marker(val node: LatexNode.Html, val start: Int, val end: Int) {
        fun place(children: MutableList<PositionedNodeLayout>, ascent: Float) {
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            var top = Float.POSITIVE_INFINITY
            var bottom = Float.NEGATIVE_INFINITY
            for (i in start until end) {
                val p = children[i]
                if (p.layout.height <= 0 || p.layout.width <= 0) continue
                left = minOf(left, p.x)
                right = maxOf(right, p.x + p.layout.width)
                top = minOf(top, p.y)
                bottom = maxOf(bottom, p.y + p.layout.height)
            }
            if (right > left) children.add(PositionedNodeLayout(node,
                NodeLayout(right - left, bottom - top, ascent - top), left, top))
        }
    }

    private fun layoutPrimitive(node: LatexNode.Layout, ctx: RenderContext): NodeLayout {
        val shift = node.shift?.let(ctx::dimension) ?: 0f
        if (node.layoutType == LatexNode.Layout.LayoutType.RULE) {
            val w = ctx.dimension(requireNotNull(node.width))
            val h = ctx.dimension(requireNotNull(node.height))
            require(w >= 0 && h >= 0)
            return NodeLayout(w, h, h + shift, ink = listOf(Ink.Rect(0f, 0f, w, h, ctx.color)))
        }
        val body = group(node.content, ctx)
        val baseline = if (node.layoutType == LatexNode.Layout.LayoutType.V_CENTER) body.height / 2 + ctx.em * .25f
            else body.baseline + shift
        return NodeLayout(body.width, body.height, baseline, childPlacements = listOf(PositionedNodeLayout(null, body, 0f, 0f)))
    }

    private fun framed(body: NodeLayout, ctx: RenderContext, background: Int?, border: Int?): NodeLayout {
        val pad = .34f * ctx.em
        val w = body.width + 2 * pad
        val h = body.height + 2 * pad
        val thickness = .04f * ctx.em
        val ink = buildList {
            if (background != null) add(Ink.Rect(0f, 0f, w, h, background))
            if (background == null || border != null) {
                add(Ink.Rect(0f, 0f, w, thickness, border))
                add(Ink.Rect(0f, h - thickness, w, thickness, border))
                add(Ink.Rect(0f, 0f, thickness, h, border))
                add(Ink.Rect(w - thickness, 0f, thickness, h, border))
            }
        }
        return NodeLayout(w, h, body.baseline + pad, childPlacements = listOf(PositionedNodeLayout(null, body, pad, pad)), ink = ink)
    }

    private companion object {
        val sizes = floatArrayOf(.5f, .7f, .8f, .9f, 1f, 1.2f, 1.44f, 1.728f, 2.074f, 2.488f, .6f)
    }
}

private fun texColor(name: String): Int {
    val hex = name.removePrefix("#")
    val rgb = mixColors[name.lowercase()] ?: when (hex.length) {
        3 -> hex.map { "$it$it" }.joinToString("").toIntOrNull(16)
        6 -> hex.toIntOrNull(16)
        else -> null
    }
    return requireNotNull(rgb) { "Invalid formula color" } or 0xff000000.toInt()
}

internal fun RenderContext.dimension(value: String): Float {
    val s = value.trim()
    if (s == "0") return 0f
    val multiplier = when (s.takeLast(2)) {
        "mu" -> em / 18
        "em" -> em
        "ex" -> em * .43056f
        "pt" -> .1f
        "pc" -> 1.2f
        "in" -> 7.227f
        "cm" -> 7.227f / 2.54f
        "mm" -> 7.227f / 25.4f
        "bp" -> 7.227f / 72
        "px" -> 7.227f / 96
        "sp" -> .1f / 65536
        "dd" -> .1f * 1238 / 1157
        "cc" -> 1.2f * 1238 / 1157
        else -> throw IllegalArgumentException("Invalid formula unit")
    }
    val length = s.dropLast(2).trim().toFloat() * multiplier
    require(length.isFinite()) { "Invalid formula dimension" }
    return length
}

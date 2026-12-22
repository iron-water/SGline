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

import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.parser.model.LatexNode.DiagramConnector
import com.hrm.latex.parser.model.LatexNode.DiagramConnector.Kind
import com.hrm.latex.parser.model.LatexNode.Matrix.MatrixType
import com.hrm.latex.parser.model.SourceRange
import com.hrm.latex.renderer.utils.MathConstants

// Adapted from MatrixMeasurer and CommutativeDiagramMeasurer in huarangmeng/latex.
internal fun LatexMeasurer.matrix(node: LatexNode, ctx: RenderContext): NodeLayout = when (node) {
    is LatexNode.Matrix -> {
        val style = if (node.isSmall) MathStyle.SCRIPT else MathStyle.TEXT
        val body = Grid(this, ctx, style, node.rowGaps, columns = node.alignment.orEmpty(),
            stretch = node.rowStretch * if (node.isSmall) 0.5f else 1f,
            columnSep = node.columnSep).layout(node.rows)
        when (node.type) {
            MatrixType.PLAIN -> body
            MatrixType.PAREN -> delimited(body, "(", ")", ctx)
            MatrixType.BRACKET -> delimited(body, "[", "]", ctx)
            MatrixType.BRACE -> delimited(body, "{", "}", ctx)
            MatrixType.VBAR -> delimited(body, "|", "|", ctx)
            MatrixType.DOUBLE_VBAR -> delimited(body, "‖", "‖", ctx)
        }
    }
    is LatexNode.Array -> Grid(this, ctx, MathStyle.TEXT, node.rowGaps, GridMode.TABLE,
        node.alignment, node.rowStretch, node.columnSep, node.tightColumnBoundaries).layout(node.rows)
    is LatexNode.Tabular -> Grid(this, ctx, MathStyle.TEXT, node.rowGaps, GridMode.TABLE,
        node.alignment, node.rowStretch, node.columnSep, node.tightColumnBoundaries).layout(node.rows)
    is LatexNode.Cases -> {
        val style = if (node.style == LatexNode.Cases.CasesStyle.DISPLAY) MathStyle.DISPLAY else MathStyle.TEXT
        val body = Grid(this, ctx, style, node.rowGaps, columns = "ll", stretch = 1.2f)
            .layout(node.cases.map { (expression, condition) -> listOf(expression, condition) })
        if (node.style == LatexNode.Cases.CasesStyle.RIGHT) delimited(body, ".", "}", ctx)
        else delimited(body, "{", ".", ctx)
    }
    is LatexNode.Aligned -> {
        val mode = when (node.envName?.removeSuffix("*")) {
            "gather", "gathered" -> GridMode.LINES
            "alignedat", "alignat" -> GridMode.ALIGN_AT
            null -> if (node.rows.all { it.size <= 1 }) GridMode.LINES else GridMode.ALIGN
            else -> GridMode.ALIGN
        }
        val column = when (node.alignType) {
            LatexNode.Aligned.AlignType.LEFT -> "l"
            LatexNode.Aligned.AlignType.RIGHT -> "r"
            LatexNode.Aligned.AlignType.CENTER -> "c"
        }
        Grid(this, ctx, MathStyle.DISPLAY, node.rowGaps, mode, column).layout(node.rows)
    }
    is LatexNode.Split -> Grid(this, ctx, MathStyle.DISPLAY, node.rowGaps, GridMode.ALIGN).layout(node.rows)
    is LatexNode.Eqnarray -> Grid(this, ctx, MathStyle.DISPLAY, node.rowGaps, GridMode.LINES, "rcl")
        .layout(node.rows)
    is LatexNode.Multline -> Grid(this, ctx, MathStyle.DISPLAY, node.rowGaps, GridMode.LINES,
        multline = node).layout(node.lines.map { listOf(it) })
    // The parser stores a sequence of atoms per substack line, with no column breaks.
    is LatexNode.Substack -> Grid(this, ctx, MathStyle.SCRIPT, emptyList(), stretch = 0.5f)
        .layout(node.rows.map { listOf(LatexNode.Group(it)) })
    is LatexNode.CommutativeDiagram -> Grid(this, ctx.asStyle(MathStyle.DISPLAY, false),
        MathStyle.DISPLAY, node.rowGaps, GridMode.DIAGRAM).layout(node.rows)
    is DiagramConnector -> connector(node, ctx).layout
    else -> throw IllegalArgumentException("Unsupported grid node ${node.javaClass.simpleName}")
}

private enum class GridMode { MATRIX, TABLE, ALIGN, ALIGN_AT, LINES, DIAGRAM }

private class GridCell(
    val node: LatexNode, val layout: NodeLayout, val column: Int,
    val span: Int = 1, val align: Char = 'c', val anchor: Float = layout.width / 2f,
)

private class Grid(
    private val measurer: LatexMeasurer,
    private val ctx: RenderContext,
    style: MathStyle,
    private val rowGaps: List<LatexNode.RowGap?>,
    private val mode: GridMode = GridMode.MATRIX,
    columns: String = "",
    stretch: Float = 1f,
    columnSep: String? = null,
    private val tight: Set<Int> = emptySet(),
    private val multline: LatexNode.Multline? = null,
) {
    private val cellCtx = ctx.asStyle(style, false)
    private val paired = mode == GridMode.ALIGN || mode == GridMode.ALIGN_AT
    private val diagram = mode == GridMode.DIAGRAM
    private val alignments = columns.filter { it in "lcr" }
    private val rules = if (mode == GridMode.TABLE) TableRules(ctx, columns) else null
    private val halfGap = when {
        columnSep != null -> ctx.dimension(columnSep)
        diagram -> 0.25f * ctx.em
        style == MathStyle.SCRIPT -> MathConstants.THICK_SPACE * cellCtx.em
        else -> MathConstants.MATRIX_COLUMN_SPACING * ctx.em
    }
    // TeX's 12pt baseline skip and 70:30 array strut, or 3ex for an AMS diagram.
    private val strut = (if (diagram) ctx.dimension("3ex") else 1.2f * ctx.em) * stretch
    private val jot = if (paired || diagram || mode == GridMode.LINES) MathConstants.MULTLINE_ROW_SPACING * ctx.em else 0f

    private fun gap(boundary: Int, count: Int): Float = when {
        boundary in tight -> 0f
        boundary == 0 || boundary == count -> if (rules != null) halfGap else 0f
        paired -> if (mode == GridMode.ALIGN && boundary % 2 == 0) ctx.em else 0f
        else -> 2f * halfGap
    }

    private fun alignment(r: Int, c: Int): Char = when {
        multline != null -> when (r) {
            0 -> 'l'
            multline.lines.lastIndex -> 'r'
            else -> 'c'
        }
        paired -> if (c % 2 == 0) 'r' else 'l'
        mode == GridMode.MATRIX && alignments.length == 1 -> alignments[0]
        else -> alignments.getOrNull(c) ?: 'c'
    }

    private fun measureCell(input: LatexNode, r: Int, c: Int): GridCell {
        val node = input.withCellRange()
        if (diagram) {
            val cell = measurer.diagramCell(node, cellCtx)
            return GridCell(node, cell.layout, c, anchor = cell.anchor)
        }
        if (rules != null) {
            // EnvironmentParser wraps even a single multicolumn command in a Group.
            val single = (node as? LatexNode.Group)?.children?.filterNot { it.sourceSpace() }?.singleOrNull() ?: node
            if (single is LatexNode.Multicolumn) {
                val span = single.columnCount
                require(span in 1..(alignments.length - c)) { "Invalid multicolumn span" }
                rules.span(r, c, c + span, single.alignment)
                return GridCell(node, measurer.group(single.content, cellCtx), c, span,
                    single.alignment.firstOrNull { it in "lcr" } ?: 'c')
            }
        }
        // The empty ordinary atom supplies the leading relation/binary glue after '&'.
        val layout = if (paired && c % 2 == 1 && node is LatexNode.Group) {
            measurer.group(listOf(LatexNode.Group(emptyList())) + node.children, cellCtx)
        } else measurer.measure(node, cellCtx)
        return GridCell(node, layout, c, align = alignment(r, c))
    }

    fun layout(rows: List<List<LatexNode>>): NodeLayout {
        val measured = mutableListOf<List<GridCell>>()
        var count = if (rules != null) alignments.length else 0
        for (row in rows) {
            val r = measured.size
            if (rules?.consumeRow(r, row.singleOrNull()) == true) continue
            var c = 0
            measured.add(row.map { child -> measureCell(child, r, c).also { c += it.span } })
            count = maxOf(count, c)
        }
        if (measured.isEmpty() || count == 0) return NodeLayout.EMPTY

        val widths = FloatArray(count)
        val anchors = FloatArray(count)
        val baselines = FloatArray(measured.size)
        val boundaries = FloatArray(measured.size + 1)
        var height = 0f
        var y = 0f
        for ((r, row) in measured.withIndex()) {
            y += rules?.rowSpace(r) ?: 0f
            var ascent = 0.7f * strut
            var depth = 0.3f * strut
            for (cell in row) {
                val c = cell.column
                val layout = cell.layout
                if (diagram) {
                    // Reserve both sides of a shaft independently for asymmetric labels.
                    anchors[c] = maxOf(anchors[c], cell.anchor)
                    widths[c] = maxOf(widths[c], layout.width - cell.anchor)
                } else if (cell.span == 1) widths[c] = maxOf(widths[c], layout.width)
                ascent = maxOf(ascent, layout.baseline)
                depth = maxOf(depth, layout.depth)
            }
            baselines[r] = y + ascent
            val gap = rowGaps.getOrNull(r)?.let { ctx.dimension("${it.number}${it.unit}") } ?: 0f
            // Positive optional row space extends the strut. A deep fraction can already fill it.
            depth = maxOf(depth, 0.3f * strut + gap)
            y = baselines[r] + depth
            height = maxOf(height, y)
            if (r < measured.lastIndex) y = (y + jot + minOf(gap, 0f)).coerceAtLeast(0f)
            boundaries[r + 1] = y
        }
        boundaries[measured.size] = height
        height += rules?.rowSpace(measured.size) ?: 0f
        if (diagram) for (c in widths.indices) widths[c] += anchors[c]
        if (multline != null) widths[0] = maxOf(widths[0], multline.width?.let { ctx.dimension(it) } ?: 0f)

        val spaces = FloatArray(count + 1) { c ->
            // Signed column separation may overlap neighbours while keeping both inside the grid.
            val overlap = if (c == 0 || c == count) 0f else minOf(widths[c - 1], widths[c])
            gap(c, count).coerceAtLeast(-overlap) + (rules?.columnSpace(c) ?: 0f)
        }
        if (rules != null) for (row in measured) for (cell in row) {
            if (cell.span == 1) continue
            val range = cell.column until cell.column + cell.span
            var remaining = cell.layout.width
            for (c in range) remaining -= widths[c] + if (c == cell.column) 0f else spaces[c]
            if (remaining > 0f) for (c in range) widths[c] += remaining / cell.span
        }
        var width = 0f
        val left = FloatArray(count) { c ->
            width += spaces[c]
            val x = width
            width += widths[c]
            x
        }
        width += spaces.last()
        require(width.isFinite() && height.isFinite()) { "Non-finite grid size" }
        val placements = buildList {
            for ((r, row) in measured.withIndex()) for (cell in row) {
                val c = cell.column
                val last = c + cell.span - 1
                val surplus = left[last] + widths[last] - left[c] - cell.layout.width
                val offset = when {
                    diagram -> anchors[c] - cell.anchor
                    cell.align == 'l' -> 0f
                    cell.align == 'r' -> surplus
                    else -> surplus / 2f
                }
                add(PositionedNodeLayout(cell.node, cell.layout, left[c] + offset,
                    baselines[r] - cell.layout.baseline, "r${r + 1}c${c + 1}"))
            }
        }
        val baseline = when {
            multline == null || multline.position == LatexNode.Multline.Position.CENTER ->
                (height / 2f + MathConstants.MATH_AXIS_HEIGHT_RATIO * ctx.em).coerceAtMost(height)
            multline.position == LatexNode.Multline.Position.BOTTOM -> baselines.last()
            else -> baselines.first()
        }
        return NodeLayout(width, height, baseline, childPlacements = placements,
            ink = rules?.ink(left, widths, boundaries, width, height).orEmpty())
    }
}

private fun LatexNode.sourceSpace() = this is LatexNode.Space && type == LatexNode.Space.SpaceType.SOURCE

// A parser-created cell Group has no braces and may lack its own source range.
private fun LatexNode.withCellRange(): LatexNode {
    if (this !is LatexNode.Group || sourceRange != null) return this
    var range: SourceRange? = null
    for (atom in children) {
        if (atom.sourceSpace()) continue
        val next = atom.sourceRange ?: continue
        range = range?.merge(next) ?: next
    }
    return range?.let { copy(sourceRange = it) } ?: this
}

/** Rule coordinates are indexed by data boundaries. Lines never consume a cell role. */
private class TableRules(private val ctx: RenderContext, spec: String) {
    private val stroke = MathConstants.FRACTION_RULE_THICKNESS * ctx.em
    private val horizontal = mutableMapOf<Int, MutableList<LatexNode>>()
    private val vertical = mutableMapOf<Int, String>()
    private val overrides = mutableMapOf<Int, MutableMap<Int, String>>()
    private val counts = mutableMapOf<Int, Int>()

    init {
        var c = 0
        for (ch in spec) when (ch) {
            'l', 'c', 'r' -> c++
            '|', ':' -> {
                val bars = vertical[c].orEmpty() + ch
                vertical[c] = bars
                counts[c] = bars.length
            }
        }
    }

    fun consumeRow(r: Int, marker: LatexNode?): Boolean {
        if (marker == null || (marker !is LatexNode.HLine && marker !is LatexNode.CLine)) return false
        horizontal.getOrPut(r) { mutableListOf() }.add(marker)
        return true
    }

    fun span(r: Int, start: Int, end: Int, spec: String) {
        // A multicolumn replaces the preamble over this row, including its internal bars.
        val format = spec.filter { it in "lcr|:" }
        for (c in start..end) {
            val bars = when (c) {
                start -> format.takeWhile { it in "|:" }
                end -> format.takeLastWhile { it in "|:" }
                else -> ""
            }
            if (bars.isEmpty() && c !in vertical) continue
            val rows = overrides.getOrPut(c) { mutableMapOf() }
            if (bars.isNotEmpty() || r !in rows) rows[r] = bars
            counts[c] = maxOf(counts[c] ?: 0, bars.length)
        }
    }

    fun columnSpace(c: Int): Float = counts[c]?.let { stroke + (it - 1) * 0.2f * ctx.em } ?: 0f
    fun rowSpace(r: Int): Float = horizontal[r]?.let { stroke + (it.size - 1) * 0.25f * ctx.em } ?: 0f

    fun ink(left: FloatArray, widths: FloatArray, y: FloatArray, width: Float, height: Float): List<Ink> {
        if (counts.isEmpty() && horizontal.isEmpty()) return emptyList()
        val ink = mutableListOf<Ink>()
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, dashed: Boolean) {
            val dx = x2 - x1
            val dy = y2 - y1
            val length = maxOf(dx, dy)
            if (length <= 0f || stroke <= 0f) return
            if (!dashed) {
                ink.add(Ink.Line(x1, y1, x2, y2, stroke, ctx.color))
                return
            }
            // Bound the segment count even for a large explicit row or column length.
            val steps = (length / (stroke * 6.4f)).toInt().coerceIn(1, 512)
            for (i in 0 until steps) {
                val start = i.toFloat() / steps
                val end = (i + 0.625f) / steps
                ink.add(Ink.Line(x1 + start * dx, y1 + start * dy, x1 + end * dx, y1 + end * dy, stroke, ctx.color))
            }
        }
        fun boundary(c: Int): Float = when (c) {
            0 -> columnSpace(c) / 2f
            left.size -> width - columnSpace(c) / 2f
            else -> (left[c - 1] + widths[c - 1] + left[c]) / 2f
        }
        for (c in counts.keys) {
            val center = boundary(c)
            fun bars(spec: String, start: Float, end: Float) {
                for ((i, ch) in spec.withIndex()) {
                    val x = center + (i - spec.lastIndex / 2f) * 0.2f * ctx.em
                    line(x, start, x, end, ch == ':')
                }
            }
            // A plain column uses one continuous stroke. Only merge overrides split it.
            val normal = vertical[c].orEmpty()
            var top = 0f
            for ((r, replacement) in overrides[c].orEmpty()) {
                if (replacement == normal) continue
                bars(normal, top, y[r])
                top = if (r + 1 == y.lastIndex) height else y[r + 1]
                bars(replacement, y[r], top)
            }
            bars(normal, top, height)
        }
        for ((r, markers) in horizontal) for ((i, marker) in markers.withIndex()) {
            val at = y[r] + stroke / 2f + i * 0.25f * ctx.em
            when (marker) {
                is LatexNode.HLine -> line(0f, at, width, at, marker.dashed)
                is LatexNode.CLine -> {
                    val start = marker.startCol.coerceAtLeast(1) - 1
                    val end = marker.endCol.coerceAtMost(left.size)
                    if (start < end) line(boundary(start), at, boundary(end), at, false)
                }
                else -> Unit
            }
        }
        return ink
    }
}

private class DiagramCell(val layout: NodeLayout, val anchor: Float = layout.width / 2f)

private fun LatexMeasurer.diagramCell(node: LatexNode, ctx: RenderContext): DiagramCell {
    if (node is DiagramConnector) return connector(node, ctx)
    val edge = (node as? LatexNode.Group)?.children?.lastOrNull() as? DiagramConnector
    if (node !is LatexNode.Group || edge == null || !edge.vertical()) return DiagramCell(measure(node, ctx))

    // An object before a vertical connector shares its cell. Keep the shaft on the column axis.
    val content = group(node.children.dropLast(1), ctx)
    val arrow = connector(edge, ctx)
    val baseline = maxOf(content.baseline, arrow.layout.baseline)
    val height = baseline + maxOf(content.depth, arrow.layout.depth)
    val layout = NodeLayout(content.width + arrow.layout.width, height, baseline, childPlacements = listOf(
        PositionedNodeLayout(null, content, 0f, baseline - content.baseline),
        PositionedNodeLayout(edge, arrow.layout, content.width, baseline - arrow.layout.baseline),
    ))
    return DiagramCell(layout, content.width + arrow.anchor)
}

private fun DiagramConnector.vertical() = kind == Kind.UP || kind == Kind.DOWN || kind == Kind.VERTICAL_EQUAL

private fun LatexMeasurer.connector(edge: DiagramConnector, ctx: RenderContext): DiagramCell {
    if (edge.kind == Kind.NONE) return DiagramCell(NodeLayout.EMPTY)
    val gap = MathConstants.EXTENSIBLE_ARROW_TEXT_GAP * ctx.em
    val vertical = edge.vertical()
    val first = edge.firstLabel?.let { measure(it, ctx.scriptStyle()) }
    val second = edge.secondLabel?.let { measure(it, ctx.scriptStyle(cramped = !vertical || ctx.cramped)) }
    if (vertical) {
        val symbol = when (edge.kind) {
            Kind.UP -> "↑"
            Kind.DOWN -> "↓"
            else -> "‖"
        }
        // AMS uses a fixed Big delimiter even when one label contains a tall fraction.
        val shaft = delimiter(symbol, 1.8f * ctx.em, ctx)
        val shaftX = first?.let { it.width + gap } ?: 0f
        val rightX = shaftX + shaft.width + gap
        val width = second?.let { rightX + it.width } ?: (shaftX + shaft.width)
        val height = maxOf(shaft.height, first?.height ?: 0f, second?.height ?: 0f)
        val shaftY = (height - shaft.height) / 2f
        val children = buildList {
            if (first != null) add(PositionedNodeLayout(edge.firstLabel, first, 0f, (height - first.height) / 2f))
            if (second != null) add(PositionedNodeLayout(edge.secondLabel, second, rightX, (height - second.height) / 2f))
            add(PositionedNodeLayout(null, shaft, shaftX, shaftY))
        }
        return DiagramCell(NodeLayout(width, height, shaftY + shaft.baseline, childPlacements = children),
            shaftX + shaft.width / 2f)
    }

    val equal = edge.kind == Kind.HORIZONTAL_EQUAL
    val labelWidth = maxOf(first?.width ?: 0f, second?.width ?: 0f)
    val required = if (labelWidth > 0f) labelWidth + 3f * MathConstants.THICK_SPACE * ctx.em else 0f
    val width = maxOf(ctx.dimension(edge.minWidth), required, 0.5f * ctx.em)
    val shaftHeight = (if (equal) 0.334f else 0.522f) * ctx.em
    val top = first?.let { it.height + gap } ?: 0f
    val axis = top + shaftHeight / 2f
    val baseline = axis + MathConstants.MATH_AXIS_HEIGHT_RATIO * ctx.em
    val belowY = top + shaftHeight + gap
    val height = maxOf(baseline, second?.let { belowY + it.height } ?: (top + shaftHeight))
    val children = buildList {
        if (first != null) add(PositionedNodeLayout(edge.firstLabel, first, (width - first.width) / 2f, 0f))
        if (second != null) add(PositionedNodeLayout(edge.secondLabel, second, (width - second.width) / 2f, belowY))
    }
    val rule = MathConstants.FRACTION_RULE_THICKNESS * ctx.em
    val ink = buildList {
        if (equal) {
            val dy = 0.1f * ctx.em
            add(Ink.Line(0f, axis - dy, width, axis - dy, rule, ctx.color))
            add(Ink.Line(0f, axis + dy, width, axis + dy, rule, ctx.color))
        } else {
            val right = edge.kind == Kind.RIGHT
            val tip = if (right) width - rule else rule
            val tail = tip + (if (right) -0.35f else 0.35f) * ctx.em
            add(Ink.Line(rule, axis, width - rule, axis, rule, ctx.color))
            add(Ink.Line(tail, top + rule, tip, axis, rule, ctx.color))
            add(Ink.Line(tail, top + shaftHeight - rule, tip, axis, rule, ctx.color))
        }
    }
    return DiagramCell(NodeLayout(width, height, baseline, childPlacements = children, ink = ink))
}

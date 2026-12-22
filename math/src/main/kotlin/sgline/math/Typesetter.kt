package sgline.math

import com.hrm.latex.parser.LatexParser
import com.hrm.latex.parser.ParseDiagnostic
import com.hrm.latex.parser.model.LatexNode
import com.hrm.latex.renderer.font.GlyphMetrics
import com.hrm.latex.renderer.layout.Ink
import com.hrm.latex.renderer.layout.LatexMeasurer
import com.hrm.latex.renderer.layout.NodeLayout
import com.hrm.latex.renderer.layout.RenderContext
import java.util.Collections
import sgline.scene.Box

internal const val MAX_LAYOUT_BYTES = 16 * 1024 * 1024
internal class PlacedInk(val x: Float, val y: Float, val mark: Ink)

/** Frozen in outer em. The temporary AST and measurement tree can be released together. */
internal class TypesetLine(
    val width: Float,
    val height: Float,
    val parts: Map<String, Box>,
    val sourceRanges: Map<String, SourceRange>,
    val ink: List<PlacedInk>,
) {
    // Account for both indices and the prepared glyph paths when bounding retained work.
    val estimatedBytes = 128 + parts.size * 224 + ink.size * 512
}

internal class Typesetter(fallback: (Int) -> GlyphMetrics) {
    private val parser = LatexParser()
    private val measurer = LatexMeasurer(fallback)
    private val display = RenderContext()

    fun layout(source: String): TypesetLine {
        require(source.length <= MAX_FORMULA_SOURCE_LENGTH) { "Formula exceeds the input size limit" }
        val result = parser.parseWithDiagnostics(source)
        val problem = result.diagnostics.firstOrNull {
            it.severity == ParseDiagnostic.Severity.ERROR || it.category == ParseDiagnostic.Category.UNKNOWN_COMMAND
        }
        if (problem != null) throw IllegalArgumentException("Invalid formula at ${problem.range.start}: ${problem.message}")
        val root = measurer.group(result.document.children, display)
        require(root.width.isFinite() && root.height.isFinite()) { "Invalid formula dimensions" }
        return Placements(source.length).collect(root)
    }
}

/** Flatten only the final placements. Each glyph and named region receives the same parent offsets. */
private class Placements(private val sourceLength: Int) {
    private class Region(val role: String?, val box: Box, val range: SourceRange)
    private val regions = ArrayList<Region>()
    private val repeatedIds = ArrayList<Region>()
    private val ink = ArrayList<PlacedInk>()
    private val parts = LinkedHashMap<String, Box>()
    private val spans = LinkedHashMap<String, SourceRange>()
    private val suffixes = HashMap<String, Int>()

    fun collect(root: NodeLayout): TypesetLine {
        visit(root, 0f, 0f)
        // Reserve explicit names before assigning generated keys, including n1, n2, ...
        for (region in repeatedIds) add(requireNotNull(region.role), region)
        // Semantic names must win ties with the exact same box in the app's hit test.
        for (region in regions) {
            val role = region.role ?: continue
            add(role, region)
            when (role) {
                "upper" -> add("sup", region)
                "lower" -> add("sub", region)
            }
        }
        regions.forEachIndexed { index, region -> add("n${index + 1}", region) }
        val line = TypesetLine(root.width, root.height, Collections.unmodifiableMap(parts),
            Collections.unmodifiableMap(spans), ink)
        require(line.estimatedBytes <= MAX_LAYOUT_BYTES) { "Formula exceeds the drawing size limit" }
        return line
    }

    private fun visit(layout: NodeLayout, x: Float, y: Float) {
        require(ink.size + layout.ink.size <= 65_536) { "Too many formula drawing items" }
        for (mark in layout.ink) ink.add(PlacedInk(x, y, mark))
        for (child in layout.childPlacements) {
            val left = x + child.x
            val top = y + child.y
            val node = child.node
            val body = child.layout
            val span = node?.sourceRange
            if (span != null && !span.isEmpty && body.width > 0f && body.height > 0f) {
                require(regions.size < 131_072 && span.start >= 0 && span.end <= sourceLength) { "Invalid formula source region" }
                val box = Box(left, top, left + body.width, top + body.height)
                require(box.left.isFinite() && box.top.isFinite() && box.right.isFinite() && box.bottom.isFinite())
                if (node is LatexNode.Html) {
                    val name = node.attributes["id"]
                    val content = node.contentRange ?: span
                    if (name != null) {
                        require(content.start in 0..content.end && content.end <= sourceLength)
                        val range = SourceRange(content.start, content.end)
                        if (name in parts) repeatedIds.add(Region(name, box, range)) else {
                            parts[name] = box
                            spans[name] = range
                        }
                    }
                }
                regions.add(Region(child.role, box, SourceRange(span.start, span.end)))
            }
            visit(body, left, top)
        }
    }

    private fun add(base: String, region: Region) {
        var name = base
        if (name in parts) {
            var count = suffixes[base] ?: 1
            val prefix = if (base.last().isDigit()) "${base}_" else base
            do { name = prefix + (++count) } while (name in parts)
            suffixes[base] = count
        }
        parts[name] = region.box
        spans[name] = region.range
    }
}

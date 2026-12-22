package sgline.app.graphs

import org.json.JSONArray
import org.json.JSONObject
import sgline.scene.Box
import sgline.scene.Pt

private const val MAX_NODES = 24
private const val MAX_EDGES = 64

internal data class DiagramEdge(val number: Int, val from: String, val to: String)
private data class MindNode(val id: String, val label: String, val index: Int, val parent: Any?)

internal fun mindmap(data: JSONObject, width: Float, height: Float): GraphLayout {
    val nodes = requireNotNull(data.optJSONArray("nodes")).entries(MAX_NODES).mapIndexedNotNull { index, item ->
        val entry = item as? JSONObject
        val label = (item as? String)?.trim()?.takeIf(String::isNotEmpty) ?: entry?.word("label", "text", "title", "name", "id")
            ?: return@mapIndexedNotNull null
        val id = entry?.word("id").graphId() ?: "node${index + 1}"
        MindNode(id, label, index, entry?.opt("parent"))
    }.distinctBy { it.id }
    require(nodes.isNotEmpty())
    val ids = nodes.associate { it.index to it.id }
    val explicit = diagramEdges(data, ids)
    val edgeCount = data.optJSONArray("edges")?.length() ?: 0
    val parentEdges = nodes.mapNotNull { node ->
        val from = diagramRef(node.parent, ids) ?: return@mapNotNull null
        if (from == node.id) null else DiagramEdge(edgeCount + node.index + 1, from, node.id)
    }
    val declared = (explicit + parentEdges).distinctBy { it.from to it.to }
    val edges = declared.ifEmpty {
        nodes.drop(1).map { DiagramEdge(it.index + 1, nodes.first().id, it.id) }
    }
    val boxes = layoutNodes(nodes, edges, Box(14f, 12f, width - 14f, height - 12f))
    val whole = Box(0f, 0f, width, height)
    return GraphLayout().apply {
        for (link in edges) {
            val a = boxes.getValue(link.from)
            val b = boxes.getValue(link.to)
            val (start, end) = connection(a, b)
            line(start.x, start.y, end.x, end.y, Tone.MID, 1.1f)
            start.bounds(end, 3f).clippedTo(whole)?.let { parts["edge.${link.number}"] = it }
        }
        for (node in nodes) {
            val box = boxes.getValue(node.id)
            val size = (box.height * .57f).coerceIn(6f, 12f)
            outline(box, 5f, Tone.INK)
            label(node.label, box.cx, box.cy + size * .35f, size, box.width - 9f, Align.CENTER)
            parts[node.id] = box
        }
    }
}

private fun layoutNodes(nodes: List<MindNode>, edges: List<DiagramEdge>, area: Box): Map<String, Box> {
    val children = edges.groupBy { it.from }
    val incoming = edges.mapTo(hashSetOf()) { it.to }
    val depths = mutableMapOf<String, Int>()
    val queue = ArrayDeque<String>()
    fun visit(id: String, depth: Int) {
        if (depths.putIfAbsent(id, depth) == null) queue.addLast(id)
    }
    fun walk() {
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            for (link in children[id].orEmpty()) visit(link.to, depths.getValue(id) + 1)
        }
    }
    nodes.filterNot { it.id in incoming }.forEach { visit(it.id, 0) }
    walk()
    for (node in nodes) {
        visit(node.id, 0)
        walk()
    }
    val layers = depths.entries.groupBy({ it.value }, { it.key }).toSortedMap().values.toList()
    val maxCols = (area.width / 69f).toInt().coerceAtLeast(1)
    val maxRows = (area.height / 19f).toInt().coerceAtLeast(1)
    if (layers.size <= maxCols && layers.all { it.size <= maxRows }) {
        return placeColumns(layers, area)
    }

    // Dense or cyclic graphs still get readable nodes in a deterministic grid.
    val ordered = layers.flatten()
    val columns = minOf(maxCols, ordered.size)
    val rows = ordered.chunked(columns)
    val columnWidth = area.width / columns
    val rowHeight = area.height / rows.size
    return buildMap {
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, id ->
                put(id, nodeBox(area.left + (x + .5f) * columnWidth, area.top + (y + .5f) * rowHeight,
                    columnWidth, rowHeight))
            }
        }
    }
}

private fun placeColumns(layers: List<List<String>>, area: Box): Map<String, Box> = buildMap {
    val columnWidth = area.width / layers.size
    layers.forEachIndexed { x, layer ->
        val rowHeight = minOf(44f, area.height / layer.size)
        val top = area.cy - layer.size * rowHeight / 2f
        layer.forEachIndexed { y, id ->
            put(id, nodeBox(area.left + (x + .5f) * columnWidth, top + (y + .5f) * rowHeight,
                columnWidth, rowHeight))
        }
    }
}

private fun nodeBox(x: Float, y: Float, column: Float, row: Float): Box {
    val w = (column * .41f).coerceAtMost(70f)
    val h = (row * .39f).coerceAtMost(14f)
    return Box(x - w, y - h, x + w, y + h)
}

private fun connection(a: Box, b: Box): Pair<Pt, Pt> = when {
    b.left >= a.right -> Pt(a.right, a.cy) to Pt(b.left, b.cy)
    a.left >= b.right -> Pt(a.left, a.cy) to Pt(b.right, b.cy)
    b.cy >= a.cy -> Pt(a.cx, a.bottom) to Pt(b.cx, b.top)
    else -> Pt(a.cx, a.top) to Pt(b.cx, b.bottom)
}

internal fun diagramEdges(data: JSONObject, ids: Map<Int, String>): List<DiagramEdge> =
    data.optJSONArray("edges")?.entries(MAX_EDGES).orEmpty().mapIndexedNotNull { index, item ->
        val from = diagramRef(when (item) {
            is JSONArray -> item.opt(0)
            is JSONObject -> item.opt("from")
            else -> null
        }, ids)
        val to = diagramRef(when (item) {
            is JSONArray -> item.opt(1)
            is JSONObject -> item.opt("to")
            else -> null
        }, ids)
        if (from == null || to == null || from == to) null else DiagramEdge(index + 1, from, to)
    }.distinctBy { it.from to it.to }

internal fun diagramRef(ref: Any?, ids: Map<Int, String>): String? {
    if (ref is String && ref in ids.values) return ref
    val number = ref.number() ?: return null
    val index = number.toInt()
    return ids[index].takeIf { index.toDouble() == number }
}

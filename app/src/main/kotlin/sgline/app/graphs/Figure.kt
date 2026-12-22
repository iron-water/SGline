package sgline.app.graphs

import org.json.JSONArray
import org.json.JSONObject
import sgline.scene.Box
import sgline.scene.Pt
import kotlin.math.abs

private const val MAX_VERTICES = 32

private enum class Motion { FREE, FIXED, HORIZONTAL, VERTICAL, SEGMENT }
private data class Vertex(val id: String, val label: String, val index: Int, val original: XY, val motion: Motion,
                          val locked: Boolean, val constraint: JSONObject?)
private data class Rail(val from: XY, val to: XY, val fraction: Double)
private data class Pose(val point: XY, val rail: Rail? = null)
private data class World(val x: Span, val y: Span)

internal fun figure(data: JSONObject, width: Float, height: Float): GraphLayout {
    val vertices = requireNotNull(data.optJSONArray("points")).entries(MAX_VERTICES).mapIndexedNotNull { index, entry ->
        val at = entry.pair() ?: return@mapIndexedNotNull null
        val opt = entry as? JSONObject
        val id = opt?.word("id", "label").graphId() ?: "point${index + 1}"
        val label = opt?.word("label", "id") ?: if (index < 26) ('A' + index).toString() else "${index + 1}"
        val constraint = opt?.optJSONObject("constraint")
        val motion = when (constraint?.optString("type") ?: opt?.opt("constraint")) {
            null, "free" -> Motion.FREE
            "segment", "onSegment" -> Motion.SEGMENT
            "horizontal" -> Motion.HORIZONTAL
            "vertical" -> Motion.VERTICAL
            else -> Motion.FIXED
        }
        Vertex(id, label, index, at, motion, opt?.optBoolean("fixed") == true || opt?.optBoolean("draggable", true) == false,
            constraint)
    }.distinctBy { it.id }
    require(vertices.isNotEmpty())
    val byIndex = vertices.associate { it.index to it.id }
    val edges = diagramEdges(data, byIndex)
    val poses = solve(vertices, byIndex)
    val world = readWorld(data.optJSONArray("bounds")) ?: worldAround(poses.values.map { it.point })
    val area = Box(21f, 16f, width - 19f, height - 19f)
    val plane = world.fit(area)
    val whole = Box(0f, 0f, width, height)
    val onPage = poses.filterValues { pose ->
        pose.point.x in plane.x.low..plane.x.high && pose.point.y in plane.y.low..plane.y.high
    }.mapValues { (_, pose) -> plane.project(pose.point) }

    return GraphLayout().apply {
        for (edge in edges) {
            val a = onPage[edge.from] ?: continue
            val b = onPage[edge.to] ?: continue
            line(a.x, a.y, b.x, b.y)
            a.bounds(b, 3f).clippedTo(whole)?.let { parts["edge.${edge.number}"] = it }
        }
        for (vertex in vertices) {
            val p = onPage[vertex.id] ?: continue
            val pose = poses.getValue(vertex.id)
            val movable = !vertex.locked && when (vertex.motion) {
                Motion.FREE, Motion.HORIZONTAL, Motion.VERTICAL -> true
                Motion.SEGMENT -> pose.rail?.let { it.from != it.to } == true
                Motion.FIXED -> false
            }
            dot(p.x, p.y, if (movable) 4.6f else 3f, filled = !movable)
            label(vertex.label, p.x + 7f, p.y - 6f, 11f, (width - p.x - 8f).coerceAtMost(64f))
            val hit = p.bounds(p, if (movable) 9f else 6f).clippedTo(whole) ?: continue
            if (movable) control(vertex.id, hit) { body, start, end ->
                editPoint(body, vertex, start, end, plane, world, vertices, byIndex, poses)
            } else parts[vertex.id] = hit
        }
    }
}

/** A dependent point keeps its fraction on a segment when either endpoint moves. */
private fun solve(vertices: List<Vertex>, byIndex: Map<Int, String>, moved: Map<String, XY> = emptyMap(),
                  fractions: Map<String, Double> = emptyMap()): Map<String, Pose> {
    val byId = vertices.associateBy { it.id }
    val poses = mutableMapOf<String, Pose>()
    val visiting = hashSetOf<String>()

    fun resolve(vertex: Vertex): Pose? {
        poses[vertex.id]?.let { return it }
        if (!visiting.add(vertex.id)) return null
        val input = moved[vertex.id] ?: vertex.original
        val constraint = vertex.constraint
        var pose = Pose(input)
        if (vertex.motion == Motion.SEGMENT && constraint != null) {
            fun endpoint(key: String): XY? {
                val anchor = byId[diagramRef(constraint.opt(key), byIndex)] ?: return null
                val resolved = resolve(anchor) ?: return null
                return resolved.point.takeUnless { anchor.motion == Motion.SEGMENT && resolved.rail == null }
            }
            val a = endpoint("from")
            val b = endpoint("to")
            if (a != null && b != null) {
                val t = fractions[vertex.id] ?: constraint.opt("t").number()?.coerceIn(0.0, 1.0)
                    ?: if (a == b) .5 else projectFraction(input, a, b)
                pose = Pose(XY(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t), Rail(a, b, t))
            }
        }
        visiting.remove(vertex.id)
        poses[vertex.id] = pose
        return pose
    }

    vertices.forEach { resolve(it) }
    return poses
}

private fun editPoint(body: String, vertex: Vertex, start: Pt, end: Pt, plane: Plane, world: World,
                      vertices: List<Vertex>, byIndex: Map<Int, String>, poses: Map<String, Pose>): String? {
    val pose = poses.getValue(vertex.id)
    val startAt = plane.input(start)
    val endAt = plane.input(end)
    val aimed = XY(plane.x.clamp(pose.point.x + (endAt.x - startAt.x)), plane.y.clamp(pose.point.y + (endAt.y - startAt.y)))
    val fractions = poses.mapNotNull { (id, p) -> p.rail?.let { id to it.fraction } }.toMap().toMutableMap()
    val updated = when (vertex.motion) {
        Motion.FREE -> aimed
        Motion.HORIZONTAL -> XY(aimed.x, pose.point.y)
        Motion.VERTICAL -> XY(pose.point.x, aimed.y)
        Motion.SEGMENT -> {
            val rail = pose.rail ?: return null
            val fraction = projectFraction(aimed, rail.from, rail.to)
            if (abs(fraction - rail.fraction) < 1e-9) return null
            fractions[vertex.id] = fraction
            pose.point
        }
        Motion.FIXED -> return null
    }
    if (pose.rail == null && updated == pose.point) return null
    val next = solve(vertices, byIndex, mapOf(vertex.id to updated), fractions)
    return JSONObject(body).apply {
        val points = getJSONArray("points")
        for (point in vertices) {
            val after = next.getValue(point.id)
            val before = poses.getValue(point.id)
            if (after == before) continue
            val entry = points.opt(point.index)
            if (entry is JSONObject) {
                entry.put("x", after.point.x).put("y", after.point.y)
                after.rail?.let { entry.getJSONObject("constraint").put("t", it.fraction) }
            } else if (entry is JSONArray) {
                entry.put(0, after.point.x).put(1, after.point.y)
            }
        }
        if (readWorld(optJSONArray("bounds")) == null) put("bounds", JSONArray()
            .put(world.x.low).put(world.y.low).put(world.x.high).put(world.y.high))
    }.toString()
}

private fun projectFraction(p: XY, a: XY, b: XY): Double {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val scale = maxOf(abs(dx), abs(dy))
    val ux = dx / scale
    val uy = dy / scale
    return (((p.x - a.x) * ux + (p.y - a.y) * uy) / (scale * (ux * ux + uy * uy))).coerceIn(0.0, 1.0)
}

private fun readWorld(bounds: JSONArray?): World? {
    if (bounds == null) return null
    val x = JSONArray().put(bounds.opt(0)).put(bounds.opt(2)).span() ?: return null
    val y = JSONArray().put(bounds.opt(1)).put(bounds.opt(3)).span() ?: return null
    return World(x, y)
}

private fun worldAround(points: List<XY>): World {
    fun span(low: Double, high: Double): Span {
        val pad = if (low == high) maxOf(.5, abs(low) * .1) else maxOf((high - low) * .1, 1e-20, Math.ulp(low), Math.ulp(high))
        return Span(low - pad, high + pad)
    }
    return World(span(points.minOf { it.x }, points.maxOf { it.x }), span(points.minOf { it.y }, points.maxOf { it.y }))
}

private fun World.fit(area: Box): Plane {
    val units = maxOf(x.length / area.width, y.length / area.height, 1e-300)
    fun fill(span: Span, length: Float): Span {
        val extra = ((units * length - span.length) / 2).coerceAtLeast(0.0)
        return Span(span.low - extra, span.high + extra)
    }
    return Plane(area, fill(x, area.width), fill(y, area.height))
}

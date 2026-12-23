package sgline.app.courses

import java.util.concurrent.TimeUnit

internal fun shouldOrganize(idle: Boolean, charging: Boolean, pluggedIn: Boolean, lastActivity: Long, now: Long) =
    (charging && pluggedIn) || (idle && lastActivity > 0 && now - lastActivity >= TimeUnit.MINUTES.toMillis(30))

/** Finite layout even for imported cycles. A cycle remains visible and editable in the final column. */
internal fun graphPositions(edges: Map<String, List<String>>): Map<String, Pair<Int, Int>> {
    val pending = edges.mapValues { (_, deps) -> deps.count { it in edges } }.toMutableMap()
    val following = mutableMapOf<String, MutableList<String>>()
    edges.forEach { (id, deps) -> deps.forEach { following.getOrPut(it) { mutableListOf() }.add(id) } }
    val positions = linkedMapOf<String, Pair<Int, Int>>()
    var layer = pending.filterValues { it == 0 }.keys.toList()
    var column = 0
    while (layer.isNotEmpty()) {
        val next = mutableListOf<String>()
        layer.forEachIndexed { row, id ->
            positions[id] = column to row
            for (child in following[id].orEmpty()) {
                val count = pending.getValue(child) - 1
                pending[child] = count
                if (count == 0) next += child
            }
        }
        column++
        layer = next
    }
    edges.keys.filterNot(positions::containsKey).forEachIndexed { row, id -> positions[id] = column to row }
    return positions
}

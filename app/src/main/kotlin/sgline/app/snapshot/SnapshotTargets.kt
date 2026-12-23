package sgline.app.snapshot

import org.json.JSONArray
import org.json.JSONObject
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Targets
import sgline.scene.Tool

internal data class SnapshotTarget(val id: String, val box: Box) {
    fun json(): JSONObject = JSONObject().put("id", id).put("box", box.json())
}

internal class SnapshotTargets(items: List<Item>, index: Map<String, Box>) {
    private val front = items.filter { it.side == Side.FRONT }
    private val objectItems = front.filterIsInstance<Obj>().filter { it.box.hasArea() }
    private val objectIds = objectItems.mapTo(hashSetOf(), Obj::id)
    private val lineOwners = front.filterIsInstance<Stroke>()
        .filter { it.author == Author.USER && it.brush.tool == Tool.PEN && it.line.isNotBlank() }
        .associateBy(Stroke::line)
    private val lineIds = lineOwners.keys
    // Rebuild with public inputs so a caller's stale index cannot disclose a back-side line.
    private val numbered = Targets.index(front).filterValues(Box::hasArea)
    private val wholeLines = numbered.filterKeys { it in lineIds && it !in objectIds }
    private val groups = numbered.entries.filter { it.key !in objectIds && it.key.substringBeforeLast('.') in wholeLines && '.' in it.key }
        .groupBy { it.key.substringBeforeLast('.') }
    private val formulaParts = index.entries.filter { '.' in it.key && it.key !in numbered && it.value.hasArea() }
        .groupBy { it.key.substringBefore('.') }

    fun labels(layout: OpenStrips) = wholeLines.map { (id, box) -> SnapshotTarget(id, layout.projectObject(box, lineOwners.getValue(id))) } +
        objectItems.map { SnapshotTarget(it.id, layout.projectObject(it.box, it)) }

    fun metadata(pinned: String, page: Int): JSONObject = JSONObject()
        .put("lines", JSONArray().apply {
            for ((id, box) in wholeLines) {
                val children = JSONArray()
                for ((group, bounds) in groups[id].orEmpty()) children.put(SnapshotTarget(group, bounds).json())
                val row = SnapshotTarget(id, box).json().put("groups", children)
                lineOwners[id]?.seam?.let { row.put("seam", it.toDouble()) }
                put(row)
            }
        })
        .put("objects", JSONArray().apply {
            for (obj in objectItems) {
                val entry = SnapshotTarget(obj.id, obj.box).json().put("kind", obj.kind)
                obj.seam?.takeIf(Float::isFinite)?.let { entry.put("seam", it.toDouble()) }
                if (obj.kind == "formula" || obj.id in formulaParts) {
                    val parts = JSONArray()
                    for ((id, box) in parts(obj)) parts.put(SnapshotTarget(id, box).json())
                    if (obj.kind == "formula") entry.put("tex", obj.body)
                    entry.put("parts", parts)
                }
                put(entry)
            }
        })
        .put("pinned", pinned)
        .put("page", page)

    /** An indexed object or formula part follows its painting transform in the model image. */
    fun focus(box: Box, layout: OpenStrips, target: String? = null): Box {
        val root = target?.substringBefore('.')
        val owner = objectItems.firstOrNull { it.id == root } ?: lineOwners[root]
        if (owner != null) return layout.projectObject(box, owner)
        val obj = objectItems.firstOrNull { it.box == box || parts(it).any { part -> part.value == box } }
        return if (obj == null) layout.projectPage(box) else layout.projectObject(box, obj)
    }

    private fun parts(obj: Obj): List<Map.Entry<String, Box>> {
        val outline = obj.box.pad(.5f)
        return formulaParts[obj.id].orEmpty().filter { (_, box) ->
            outline.contains(box.left, box.top) && outline.contains(box.right, box.bottom)
        }
    }
}

internal fun Box.hasArea(): Boolean = width.isFinite() && height.isFinite() && width > 0f && height > 0f

private fun Box.json(): JSONObject = JSONObject()
    .put("left", left.toDouble())
    .put("top", top.toDouble())
    .put("right", right.toDouble())
    .put("bottom", bottom.toDouble())

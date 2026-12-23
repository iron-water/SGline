package sgline.app

import sgline.app.route.EditorPanel
import sgline.scene.*

internal fun Notebook.stroke(points: List<Pt>, style: Brush, started: Long, seam: Float? = null): Stroke? {
    val d = doc ?: return null
    if (points.isEmpty()) return null
    cursorSeam = seam
    if (move && selected.isNotEmpty()) {
        if (selected.any { it.seam != seam }) { notice(ui.sameLayer); return null }
        val delta = points.last()
        val b = selected.map { it.box }.reduce(Box::union)
        val edit = Editing.moveInLayer(selected, delta.x - b.cx, delta.y - b.cy)
        if (edit.put.isEmpty()) notice(ui.stayOnPaper) else commit(edit)
        return null
    }
    when (style.tool) {
        Tool.ERASER, Tool.PARTIAL -> commit(Editing.erase(shown.filter { it.seam == seam }, points, style.tool == Tool.PARTIAL) { d.fresh("S") })
        Tool.LASSO -> select(Editing.lasso(shown.filter { it.seam == seam }, points))
        Tool.PAN -> Unit
        else -> {
            val raw = Stroke(d.fresh("S"), points, style, started, side = side, seam = seam)
            val stroke = raw.copy(line = Targets.line(page.items, raw, d.fresh("L")))
            commit(Edit(listOf(stroke), action = "ink"))
            return stroke
        }
    }
    return null
}

internal fun Notebook.toggleSeam(seam: Float) {
    commit(Editing.toggleSeam(page.visible(side), seam))
}

internal fun Notebook.select(items: List<Item>) {
    resetSelection(); selected = items
    highlight = items.map { it.box }.reduceOrNull(Box::union)
    target = items.firstOrNull()?.targetId()
    if (items.isEmpty()) notice(ui.nothingSelected)
}
internal fun Notebook.tap(p: Pt, seam: Float? = null): Boolean {
    cursorSeam = seam
    val layer = shown.filter { it.seam == seam }
    cursor = p
    if (move) return false
    val at = layer.filterIsInstance<Obj>().lastOrNull { it.box.contains(p.x, p.y) }
    if (at != null && panel != EditorPanel.Correct && interact(at,p)) return true
    if (at != null && at.qa.isNotEmpty()) { answer = at.qa; return true }
    if (panel == EditorPanel.Correct || target != null) {
        val parts = objects.parts(layer)
        val id = parts.entries.asSequence().filter { it.value.contains(p.x, p.y) }
            .minByOrNull { it.value.width * it.value.height }?.key
            ?: Targets.pick(layer, emptyList(), p)
        if (id != null) {
            val correcting = panel == EditorPanel.Correct; panel = EditorPanel.None
            flash(id, parts[id] ?: Targets.index(layer)[id]); if (correcting) dialog?.ask("ask")
            return true
        }
    }
    return false
}
internal fun Notebook.hold(p: Pt, seam: Float? = null): Boolean {
    val at = shown.lastOrNull { it.seam == seam && it.box.pad(3f).contains(p.x, p.y) } ?: return false
    cursorSeam = seam
    select(listOf(at))
    return true
}
internal fun Notebook.rewind(count: Int) {
    val d = doc ?: return
    val steps = count.coerceIn(-100000, d.history.depth)
    repeat(kotlin.math.abs(steps)) {
        val edit = (if (steps >= 0) d.history.undo() else d.history.redo()) ?: return
        commit(edit)
    }
}

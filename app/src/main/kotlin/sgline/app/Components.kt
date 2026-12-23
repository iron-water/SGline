package sgline.app

import sgline.app.i18n.UiLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.graphs.Graphs
import sgline.app.quiz.Quiz
import sgline.app.route.EditorPanel
import sgline.scene.*

internal fun componentNames(ui: UiLanguage) = linkedMapOf("choice" to ui.choice, "fill" to ui.fill, "steps" to ui.steps, "plot" to ui.plot, "figure" to ui.figure, "mindmap" to ui.mindMap, "component" to ui.custom)

internal fun Notebook.insertComponent(kind: String) {
    val d = doc ?: return
    val cache = objects
    val face = side
    val language = ui
    task {
        val data = withContext(Dispatchers.Default) {
            when (kind) {
                "choice", "fill", "steps" -> Quiz.sample(kind, language)
                "component" -> cache.custom.sample(language)
                else -> Graphs.sample(kind, language)
            }
        }
        if (doc === d && face == side) insert(kind,data)
    }
}

internal fun Notebook.updateObject(before: Obj, operation: () -> Obj?) {
    val d = doc ?: return
    val cache = objects
    task {
        val after = withContext(Dispatchers.Default) { operation()?.also(cache::prepare) } ?: return@task
        if (d === doc && side == before.side && before in page.items && after != before) {
            commit(Edit(listOf(after),action="answer"))
        }
    }
}
internal fun Notebook.interact(o: Obj, p: Pt): Boolean {
    if (o.kind in Quiz.kinds && !Quiz.hit(o,p)) return false
    when (o.kind) {
        "choice", "steps" -> updateObject(o) { Quiz.tap(o,p) }
        "fill" -> {
            if (Quiz.answerBox(o)?.contains(p.x,p.y) == true) {
                editing = o; input = ""; panel = EditorPanel.FillAnswer
            } else updateObject(o) { Quiz.tap(o,p) }
        }
        "component" -> {
            val custom = objects.custom
            if (custom.controlAt(o,p) == null) return false
            val part = custom.fillTarget(o,p)
            if (part == null) updateObject(o) { custom.tap(o,p) }
            else { editing = o; input = ""; fillPart = part; panel = EditorPanel.FillAnswer }
        }
        else -> return false
    }
    return true
}
internal fun Notebook.controlDrag(start: Pt, end: Pt, seam: Float? = null): Boolean {
    if (brush.tool !in listOf(Tool.PEN, Tool.HIGHLIGHTER) || selected.isNotEmpty()) return false
    val custom = objects.custom
    val control = shown.filterIsInstance<Obj>().filter { it.seam == seam }.lastOrNull { it.kind == "component" && custom.canDrag(it,start) }
    if (control != null) { updateObject(control) { custom.drag(control,start,end) }; return true }
    val o = shown.filterIsInstance<Obj>().filter { it.seam == seam }.lastOrNull {
        it.kind in listOf("plot","figure","mindmap") && it.box.contains(start.x,start.y) && Graphs.canDrag(it,start)
    } ?: return false
    updateObject(o) { Graphs.drag(o,start,end) }
    return true
}

internal fun Notebook.editSelection(what: String) {
    val obj = selected.filterIsInstance<Obj>().singleOrNull() ?: return
    val cache = objects
    when (what) {
        "editObject" -> { editing = obj; input = obj.body; panel = EditorPanel.EditObject }
        "saveComponent" -> if (side == Side.FRONT && obj.kept) task {
            val name = withContext(Dispatchers.IO) { cache.custom.save(obj) }
            notice(ui.savedComponent(name))
        } else notice(ui.keepFirst)
        "source" -> {
            val page = obj.source.substringBefore('#').toIntOrNull() ?: return
            jump(doc?.book?.id ?: return, page, obj.source.substringAfter('#'))
        }
    }
}

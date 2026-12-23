package sgline.app

import sgline.app.chrome.InkColors
import sgline.app.route.AppRoute
import sgline.app.route.EditorPanel
import sgline.scene.*

internal fun Notebook.action(key: String, amount: Float = 0f, disk: Boolean = false) {
    if (doc?.contact?.value == true && key in setOf("back", "search", "settings", "courses", "menu", "more")) return
    if (side == Side.BACK && key in setOf("pin", "pinImage", "transfer", "sync", "keep", "drop", "correct")) {
        return notice(ui.frontFirst)
    }
    when (key) {
        "settings" -> { needsKey = false; return navigate(AppRoute.Settings) }
        "dismissNotice" -> { needsKey = false; message = ""; return }
        "courses" -> return navigate(AppRoute.Courses)
        "search" -> return navigate(AppRoute.Search)
        "shelf" -> return navigate(AppRoute.Shelf)
        "cancelAI" -> { dialog?.cancel(); return }
        "disk" -> if (!diskEnabled) return notice(ui.diskDisabled)
    }
    val d = doc ?: return
    val mark = cursor
    panel = EditorPanel.None
    val line = if (disk || selected.isEmpty()) Targets.pick(shown.filter { it.seam == cursorSeam }, emptyList(), mark) else selected.firstOrNull()?.targetId()
    val relevant = selected.ifEmpty { shown.filter { it.targetId() == line } }
    when (key) {
        "ask", "check", "draw", "hint", "explain" -> if (side == Side.FRONT) { mine = false; dialog?.ask(key, if (disk) mark else null) } else notice(ui.noDraftSend)
        "undo" -> rewind(1)
        "redo" -> rewind(-1)
        "rewind" -> if (amount == 0f) panel = EditorPanel.Rewind else rewind(amount.toInt())
        "newPage" -> open(d.book.id,d.book.pages + 1)
        "prev" -> open(d.book.id,d.number - 1)
        "next" -> open(d.book.id,d.number + 1)
        "organize" -> organize()
        "editObject", "source", "saveComponent" -> editSelection(key)
        in componentNames(ui) -> insertComponent(key)
        "back" -> {
            dialog?.cancel(); resetSelection()
            cursor = null; cursorSeam = null
            side = if (side == Side.FRONT) Side.BACK else Side.FRONT
        }
        "black", "red", "blue", "highlight" -> {
            val color = when (key) { "red" -> InkColors.RED; "blue" -> InkColors.BLUE; "highlight" -> InkColors.HIGHLIGHT; else -> InkColors.BLACK }
            if (selected.isNotEmpty()) {
                commit(Edit(selected.filterIsInstance<Stroke>().filter { it.author == Author.USER }.map { it.copy(brush = it.brush.copy(color = color)) }, action = "color"))
            } else if (color == brush.color && brush.tool in listOf(Tool.PEN,Tool.HIGHLIGHTER)) panel = EditorPanel.Width
            else brush = if (key == "highlight") Brush(Tool.HIGHLIGHTER,color,10f) else Brush(Tool.PEN,color,if (brush.tool == Tool.PEN) brush.width else 1.6f)
        }
        "width" -> if (amount > 0f) brush = brush.copy(width = amount * 72f / 25.4f) else panel = EditorPanel.Width
        "erase", "partial", "lasso", "pan" -> { resetSelection(); brush = brush.copy(tool = when(key) { "erase" -> Tool.ERASER; "partial" -> Tool.PARTIAL; "pan" -> Tool.PAN; else -> Tool.LASSO }) }
        "line" -> select(relevant)
        "copy" -> commit(Editing.moveInLayer(relevant,10f,18f) { d.fresh("C") })
        "move" -> { move = true; notice(ui.dragToMove) }
        "delete", "eraseLine" -> commit(Edit(remove = relevant.map(Item::id), action = "erase"))
        "eraseAI" -> commit(Edit(remove = visible.filter { it.author == Author.AI }.map(Item::id), action = "erase"))
        "keep" -> commit(Edit(answerItems.map { it.retain(true) }, action = "keep"))
        "drop" -> { commit(Edit(remove = answerItems.map(Item::id), action = "erase")); answer = "" }
        "fold" -> {
            val anchors = answerItems.mapNotNull { it.seam }.distinct()
            val affected = visible.filter { it.seam in anchors }
            val fold = affected.none { it.folded }
            commit(Edit(put = affected.map { item -> when (item) {
                is Stroke -> item.copy(folded = fold)
                is Obj -> item.copy(folded = fold)
            } }, action = "fold"))
        }
        "convert", "formula", "text", "title", "pin" -> {
            val o = relevant.filterIsInstance<Obj>().firstOrNull()
            input = when (key) {
                "title" -> d.book.title
                "pin" -> if (o?.kind == "image") "@asset:${o.body}" else o?.body ?: pin
                "convert", "formula" -> if (o?.kind == "formula") o.body else if (key == "convert") "" else SAMPLE_FORMULA
                else -> ""
            }
            renameId = d.book.id; panel = EditorPanel.forCommand(key) ?: return notice(ui.unavailable)
        }
        "mine" -> { mine = !mine; resetSelection() }
        "dark" -> configure(settings.value.copy(dark = !dark))
        "left" -> configure(settings.value.copy(left = !left))
        "paper" -> configure(settings.value.copy(paper = Paper.entries[(paper.ordinal + 1) % Paper.entries.size]))
        else -> panel = EditorPanel.forCommand(key) ?: return notice(ui.unavailable)
    }
}

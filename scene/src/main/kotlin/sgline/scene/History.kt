package sgline.scene

/** Rebuild undo stacks from the same immutable records that reconstruct the page. */
class History(edits: List<Edit> = emptyList()) {
    private data class Change(val undo: Edit, val redo: Edit)
    private val past = ArrayDeque<Change>()
    private val future = ArrayDeque<Change>()
    val depth get() = past.size
    var page = Page()
        private set

    init { edits.forEach(::record) }

    fun record(edit: Edit) {
        when (edit.action) {
            "undo" -> past.removeLastOrNull()?.let { future.addLast(it) }
            "redo" -> future.removeLastOrNull()?.let { past.addLast(it) }
            else -> {
                past.addLast(Change(Editing.inverse(page, edit), edit.copy(answer = null)))
                future.clear()
            }
        }
        page = page.apply(edit)
    }

    fun undo(): Edit? = past.lastOrNull()?.undo?.copy(action = "undo", time = System.currentTimeMillis())
    fun redo(): Edit? = future.lastOrNull()?.redo?.copy(action = "redo", time = System.currentTimeMillis())
}

fun Item.retain(value: Boolean): Item = when (this) {
    is Obj -> copy(kept = value)
    is Stroke -> copy(kept = value)
}

fun Item.targetId(): String = if (this is Stroke && line.isNotEmpty()) line else id

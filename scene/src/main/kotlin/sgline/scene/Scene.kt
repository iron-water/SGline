package sgline.scene

const val PAGE_W = 595f
const val PAGE_H = 842f

data class Pt(val x: Float, val y: Float, val pressure: Float = .5f, val tilt: Float = 0f, val ms: Int = 0)
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
    fun intersects(b: Box) = left <= b.right && right >= b.left && top <= b.bottom && bottom >= b.top
    fun translate(dx: Float, dy: Float) = Box(left + dx, top + dy, right + dx, bottom + dy)
    fun pad(n: Float) = Box(left - n, top - n, right + n, bottom + n)
    fun union(b: Box) = Box(minOf(left,b.left), minOf(top,b.top), maxOf(right,b.right), maxOf(bottom,b.bottom))
}
enum class Author { USER, AI }
enum class Side { FRONT, BACK }
enum class Tool { PEN, HIGHLIGHTER, ERASER, LASSO, PAN, PARTIAL }
enum class Paper { DOTS, LINES, GRID, PLAIN }
data class Brush(val tool: Tool = Tool.PEN, val color: Int = 0xff232323.toInt(), val width: Float = 1.6f)
sealed interface Item {
    val id: String
    val box: Box
    val author: Author
    val side: Side
    val qa: String
    val kept: Boolean
    /** Null on the base sheet. Strip coordinates include their own anchor, never other openings or scroll. */
    val seam: Float?
    val folded: Boolean
}
data class Stroke(override val id: String, val points: List<Pt>, val brush: Brush = Brush(),
    val started: Long = 0, override val author: Author = Author.USER, override val side: Side = Side.FRONT,
    override val qa: String = "", override val kept: Boolean = true, val line: String = "",
    override val seam: Float? = null, override val folded: Boolean = false) : Item {
    init {
        require(points.isNotEmpty())
        require(if (seam == null) !folded else seam > 0f && seam < PAGE_H)
    }
    override val box = Box(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y }).pad(brush.width / 2)
}
// kind = text, formula, image, choice, fill, steps, plot, figure, mindmap, component or source.
// body is plain text, LaTeX, an asset basename or component JSON. seam is a page y-coordinate.
data class Obj(override val id: String, val kind: String, override val box: Box, val body: String,
    override val author: Author = Author.USER, override val side: Side = Side.FRONT, override val qa: String = "",
    override val kept: Boolean = true, override val seam: Float? = null, override val folded: Boolean = false,
    val source: String = "") : Item

data class QA(val id: String, val target: String, val calls: String)
// A single record is an atomic editing transaction. An undo is another transaction.
data class Edit(val put: List<Item> = emptyList(), val remove: List<String> = emptyList(), val answer: QA? = null,
    val action: String = "edit", val time: Long = System.currentTimeMillis())

data class Page(val items: List<Item> = emptyList(), val answers: List<QA> = emptyList()) {
    fun apply(edit: Edit): Page {
        val replaced = edit.put.mapTo(edit.remove.toMutableSet()) { it.id }
        return Page(items.filterNot { it.id in replaced } + edit.put, edit.answer?.let { answers + it } ?: answers)
    }
    fun visible(side: Side, mine: Boolean = false) = items.filter { it.side == side && (!mine || it.author == Author.USER) }
    fun exportable() = visible(Side.FRONT).filter { it.kept }
}
fun Iterable<Edit>.replay() = fold(Page(), Page::apply)

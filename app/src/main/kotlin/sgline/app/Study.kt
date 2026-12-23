package sgline.app

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import java.io.ByteArrayOutputStream
import java.util.UUID
import sgline.canvas.PaperRaster
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.courses.CoursePage
import sgline.app.courses.CoursesScreen
import sgline.app.notes.Notes
import sgline.app.route.AppRoute
import sgline.app.route.EditorPanel
import sgline.scene.*
import sgline.store.PageLog

internal fun Notebook.jump(book: String, number: Int, id: String) = open(book, number, id)

internal fun Notebook.organize() {
    val d = doc ?: return notice(ui.openBookFirst)
    if (side == Side.BACK) return notice(ui.noDraftReview)
    organizePage(d.book.id, d.number, selected.map { it.id }.toSet())
}

private fun Notebook.organizePage(book: String, number: Int, ids: Set<String>) {
    if (busy) return
    panel = EditorPanel.None
    busy = true
    task {
        val newNumber = try {
            doc?.awaitSaved()
            val source = withContext(storage) {
                val info = library.open(book)
                require(!info.trashed && number in 1..info.pages) { ui.noSource }
                PageLog(library.page(book, number)).readPage().exportable().filter {
                    ids.isEmpty() || it.id in ids || it.targetId() in ids
                }
            }
            check(source.isNotEmpty()) { ui.emptyReview }
            val draft = withContext(Dispatchers.Default) {
                val layout = Notes.organize(mapOf(number to Page(source)), ui) { prefix -> "$prefix${UUID.randomUUID()}" }
                val lines = source.filterIsInstance<Stroke>().filter { it.author == Author.USER }.groupBy(Item::targetId)
                layout.copy(put = layout.put.map { item ->
                    if (item !is Obj || item.kind != "source") return@map item
                    val ink = lines[item.source.substringAfter('#')] ?: return@map item
                    val bytes = inkExcerpt(ink)
                    val name = "ink-${UUID.randomUUID()}.png"
                    withContext(Dispatchers.IO) { library.asset(book, name).replaceAtomically(bytes) }
                    item.copy(kind = "image", body = name)
                })
            }
            check(draft.put.isNotEmpty()) { ui.emptyReview }
            withContext(storage) {
                val n = library.open(book).pages + 1
                library.ensurePage(book, n)
                PageLog(library.page(book, n)).append(draft)
                n
            }
        } finally { busy = false }
        open(book, newNumber)
        notice(ui.draftSaved)
    }
}

/** Only the selected front strokes are rendered. Never crop neighboring ink or an overlapping layer. */
private fun inkExcerpt(strokes: List<Stroke>): ByteArray {
    val bounds = strokes.map { it.box }.reduce(Box::union).pad(3f)
    val scale = minOf(1f, PAGE_W / bounds.width, PAGE_H / bounds.height)
    val local = strokes.map { stroke ->
        stroke.copy(seam = null, folded = false, brush = stroke.brush.copy(width = stroke.brush.width * scale),
            points = stroke.points.map { it.copy(x = (it.x - bounds.left) * scale, y = (it.y - bounds.top) * scale) })
    }
    val image = PaperRaster.render(local, Paper.PLAIN, { _, _ -> }, scale = 3f, maxEdge = 1200,
        region = Box(0f, 0f, bounds.width * scale, bounds.height * scale))
    return try {
        ByteArrayOutputStream().use { stream ->
            check(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
            stream.toByteArray()
        }
    } finally { image.recycle() }
}

@Composable
internal fun Study(vm: Notebook) {
    val d = vm.doc
    val current = if (d != null && vm.side == Side.FRONT) {
        val chosen = vm.selected.map { it.id }.toSet()
        CoursePage(d.book.id, d.number, vm.page.exportable().filter { chosen.isEmpty() || it.id in chosen })
    } else null
    CoursesScreen(library = vm.library, onJump = vm::jump, onBack = vm::back,
        onOrganizePage = vm::organize, current = current, showHistory = vm.courseHistory,
        onSettings = { vm.navigate(AppRoute.Settings) },
        onOrganizeRef = { book, page, id -> vm.organizePage(book, page, setOf(id)) })
}

package sgline.app.courses

import sgline.app.courses.model.CourseRef
import sgline.app.courses.model.RefAuthor
import sgline.app.courses.model.RefTag
import sgline.app.courses.model.SourceMeta
import sgline.app.library.Library
import sgline.scene.Author
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Stroke
import sgline.scene.Tool
import sgline.store.PageLog

/** A front page or the exact selection supplied by the editor, never serialized as a second index. */
internal data class CoursePage(val bookId: String, val number: Int, val items: List<Item>) {
    fun sources(): List<CourseSource> = Page(items).exportable()
        .groupBy { item ->
            if (item is Stroke && item.author == Author.USER && item.brush.tool == Tool.PEN) {
                item.line.ifBlank { item.id }
            } else item.id
        }
        .mapNotNull { (target, group) ->
            val address = CourseAddress.parse("$bookId#p$number#$target") ?: return@mapNotNull null
            if (address.bookId != bookId || address.target != target) return@mapNotNull null
            val obj = group.first() as? Obj
            val author = when {
                group.any { it.author == Author.AI } -> RefAuthor.AI
                obj?.kind == "image" && !(obj.source.contains('#') && obj.body.startsWith("ink-")) -> RefAuthor.ARTICLE
                else -> RefAuthor.ME
            }
            val quote = when (obj?.kind) {
                "text", "formula", "source" -> obj.body.trim().take(640)
                else -> ""
            }
            CourseSource(address, author, quote, group)
        }.sortedBy { source -> source.items.minOf { it.box.top } }
}

internal data class CourseAddress(val bookId: String, val number: Int, val target: String) {
    val src get() = "$bookId#p$number#$target"

    companion object {
        private val address = Regex("([A-Za-z0-9][A-Za-z0-9_-]{0,127})#p([1-9][0-9]{0,9})#([^#\\s/\\\\]{1,192})")

        fun parse(src: String): CourseAddress? {
            val parts = address.matchEntire(src)?.groupValues ?: return null
            return CourseAddress(parts[1], parts[2].toIntOrNull() ?: return null, parts[3])
        }
    }
}

internal class CourseSource(
    val address: CourseAddress,
    val by: RefAuthor,
    val quote: String,
    val items: List<Item>,
) {
    val meta get() = SourceMeta(address.src, by = by)
    val description get() = quote.ifBlank {
        if (items.first() is Stroke) "手写 · ${items.size} 笔" else "纸面对象 · ${address.target}"
    }

    fun reference(tag: RefTag, at: Long) = CourseRef(
        id = newCourseId(), src = address.src, tag = tag, by = by, quote = quote, at = at,
    )
}

/** Validate against the stored front before linking or jumping. Opening a missing page would create it. */
internal fun Library.coursePage(bookId: String, number: Int): CoursePage {
    val book = open(bookId)
    require(!book.trashed && number in 1..book.pages) { "原稿已移除或在回收站中" }
    val file = page(bookId, number)
    require(file.isFile) { "原页已移除" }
    return CoursePage(bookId, number, PageLog(file).readPage().exportable())
}

internal fun Library.verifiedSources(page: CoursePage): List<CourseSource> {
    val saved = coursePage(page.bookId, page.number).items.associateBy(Item::id)
    val selected = Page(page.items).exportable()
    if (selected.any { saved[it.id] != it }) return emptyList()
    return page.copy(items = selected).sources()
}

internal fun Library.resolveSource(src: String): CourseSource {
    val at = requireNotNull(CourseAddress.parse(src)) { "此引用没有可打开的原页" }
    return requireNotNull(coursePage(at.bookId, at.number).sources().firstOrNull { it.address == at }) {
        "原笔迹已移除或未保留"
    }
}

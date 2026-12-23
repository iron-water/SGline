package sgline.app.courses

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import sgline.app.courses.model.Course
import sgline.app.library.Library
import sgline.store.PageLog

/** Device permissions and progress are deliberately outside the portable course and its snapshots. */
internal interface CourseAccess {
    fun books(courseId: String): Set<String>
    fun setBooks(courseId: String, selected: Set<String>)
    fun progress(courseId: String, book: String, page: Int, version: String): Int
    fun record(courseId: String, book: String, page: Int, version: String, count: Int)
}

private const val SOURCE_LIMIT = 64
private const val PAGE_LIMIT = 16
private const val FINISHED = Int.MAX_VALUE
private fun File.version() = "${lastModified()}-${length()}"

/** Process a bounded batch using real stored fronts. Never enumerate or open a non-granted notebook. */
internal suspend fun organizeLinkedPages(
    course: Course,
    repository: CourseRepository,
    library: Library,
    access: CourseAccess,
    ready: () -> Boolean,
    request: suspend (system: String, user: String) -> String,
) {
    val grants = access.books(course.id)
    if (grants.isEmpty() || !ready()) return
    val sources = mutableListOf<CourseSource>()
    val pending = mutableListOf<() -> Unit>()
    val checks = mutableListOf<() -> Boolean>()
    var scanned = 0
    for (bookId in grants.sorted()) {
        if (!ready() || grants != access.books(course.id)) return
        val book = try { library.open(bookId) } catch (_: NoSuchElementException) { continue }
        if (book.trashed) continue
        val directory = library.page(bookId, 1).parentFile ?: continue
        if (Files.isSymbolicLink(directory.toPath())) continue
        val numbers = directory.listFiles().orEmpty().asSequence()
            .filter { it.extension == "sgp" && it.isFile && !Files.isSymbolicLink(it.toPath()) }
            .mapNotNull { it.nameWithoutExtension.toIntOrNull() }.filter { it in 1..book.pages }.sorted()
        for (number in numbers) {
            currentCoroutineContext().ensureActive()
            if (scanned >= PAGE_LIMIT || sources.size == SOURCE_LIMIT) break
            val file = library.page(bookId, number)
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
            val version = file.version()
            val offset = access.progress(course.id, bookId, number, version)
            if (offset == FINISHED) continue
            scanned++
            val page = CoursePage(bookId, number, PageLog(file).readPage().exportable())
            val rows = page.sources()
            val part = rows.drop(offset).take(SOURCE_LIMIT - sources.size)
            val count = if (offset + part.size >= rows.size) FINISHED else offset + part.size
            if (part.isEmpty()) {
                access.record(course.id, bookId, number, version, count)
                continue
            }
            sources += part
            checks += { file.isFile && !Files.isSymbolicLink(file.toPath()) && file.version() == version }
            pending += { access.record(course.id, bookId, number, version, count) }
        }
        if (scanned >= PAGE_LIMIT || sources.size == SOURCE_LIMIT) break
    }
    if (sources.isEmpty()) return
    val used = sources.map { it.address.bookId }.toSet()
    fun authorized() = ready() && access.books(course.id) == grants && used.all { it in grants && !library.open(it).trashed } &&
        checks.all { it() }
    if (!authorized()) return
    val organizer = CourseOrganizer(repository) { system, user ->
        // Waiters on the shared request mutex must recheck permissions immediately before dispatch.
        check(authorized()) { "笔记本授权或自动整理条件已经改变" }
        request(system, user).also { check(authorized()) { "原稿或授权已经改变，未写入整理结果" } }
    }
    organizer.organize(course, sources, automatic = true)
    pending.forEach { it() }
}

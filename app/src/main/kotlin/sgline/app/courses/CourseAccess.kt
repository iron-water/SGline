package sgline.app.courses

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.courses.model.Course
import sgline.app.library.Library
import sgline.app.shelf.Book

/** Only an explicit save in the consent dialog can add ids. Referencing or moving an item grants nothing. */
internal class LocalCourseAccess(context: Context) : CourseAccess {
    private val data = context.applicationContext.getSharedPreferences("sgline.courses.links", Context.MODE_PRIVATE)

    override fun books(courseId: String): Set<String> =
        data.getStringSet("books.$courseId", emptySet()).orEmpty().toSet()

    override fun setBooks(courseId: String, selected: Set<String>) = synchronized(lock) {
        val removed = books(courseId) - selected
        val editor = data.edit()
        if (removed.isNotEmpty()) {
            val prefixes = removed.map { "progress.$courseId.$it." }
            data.all.keys.filter { key -> prefixes.any(key::startsWith) }.forEach(editor::remove)
        }
        if (selected.isEmpty()) editor.remove("books.$courseId")
        else editor.putStringSet("books.$courseId", selected.toSet())
        check(editor.commit()) { "未能保存笔记本授权，请检查存储空间" }
    }

    override fun progress(courseId: String, book: String, page: Int, version: String): Int {
        val saved = data.getString("progress.$courseId.$book.$page", null) ?: return 0
        if (saved.substringBefore(':') != version) return 0
        return saved.substringAfter(':').toIntOrNull()?.coerceAtLeast(0) ?: 0
    }

    override fun record(courseId: String, book: String, page: Int, version: String, count: Int) = synchronized(lock) {
        if (book in books(courseId)) {
            data.edit().putString("progress.$courseId.$book.$page", "$version:$count").apply()
        }
    }

    private companion object { val lock = Any() }
}

@Composable
internal fun BookAccessForm(course: Course, library: Library, access: CourseAccess, dismiss: () -> Unit,
    save: (Set<String>) -> Unit) {
    var books by remember { mutableStateOf<List<Book>?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(course.id) {
        try {
            val (options, allowed) = withContext(Dispatchers.IO) {
                library.list().filterNot { it.trashed } to access.books(course.id)
            }
            selected = allowed.intersect(options.map { it.id }.toSet())
            books = options
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    CourseForm("关联笔记本", dismiss, { save(selected) }, enabled = books != null,
        action = if (selected.isEmpty()) "取消全部授权" else "授权所选笔记本") {
        Text("仅用于《${course.title}》的自动整理。还需在设置中开启空闲或充电整理。")
        Text("开启后，会把课程内容和所选笔记本已有及后续更新的正面文字、公式、手写位置发送给设置中的 AI，可能产生费用。不会发送背面、原图或手写图像。",
            style = MaterialTheme.typography.bodyMedium)
        Text("取消勾选并保存可停止后续发送。手动引用不会自动授权。", style = MaterialTheme.typography.bodyMedium)
        when {
            failed -> Text("无法读取笔记本", color = MaterialTheme.colorScheme.error)
            books == null -> Text("正在读取笔记本…")
            books.isNullOrEmpty() -> Text("书架上没有可关联的笔记本")
            else -> books.orEmpty().forEach { book ->
                val title = book.title.ifBlank { "未命名笔记" }
                ToggleRow("$title · ${book.pages} 页 · ${book.id.take(6)}", book.id in selected) {
                    selected = if (it) selected + book.id else selected - book.id
                }
            }
        }
    }
}

package sgline.app.courses

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.courses.model.RefTag
import sgline.app.library.Library
import sgline.app.shelf.Book

/** Explicit source scope. Selecting a notebook never silently shares other pages with the model. */
@Composable
internal fun CourseSourcesForm(
    library: Library,
    current: CoursePage?,
    forAi: Boolean,
    dismiss: () -> Unit,
    submit: (List<CourseSource>, RefTag) -> Unit,
) {
    var books by remember { mutableStateOf<List<Book>>(emptyList()) }
    var selectedBook by remember { mutableStateOf<Book?>(null) }
    var page by remember { mutableStateOf("1") }
    var include by remember { mutableStateOf(!forAi) }
    var useCurrent by remember { mutableStateOf(current != null) }
    var tag by remember { mutableStateOf(RefTag.NOTE) }
    var error by remember { mutableStateOf("") }
    var sources by remember { mutableStateOf<List<CourseSource>?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(library) {
        try {
            books = withContext(Dispatchers.IO) { library.list().filterNot { it.trashed } }
            selectedBook = books.firstOrNull { it.id == current?.bookId } ?: books.firstOrNull()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "未能读取笔记本" }
    }
    val book = selectedBook
    val number = page.toIntOrNull()
    LaunchedEffect(include, useCurrent, current, book, number) {
        sources = null
        selected = emptySet()
        error = ""
        if (!include) return@LaunchedEffect
        if (!useCurrent && (book == null || number == null || number !in 1..book.pages)) return@LaunchedEffect
        try {
            val rows = withContext(Dispatchers.IO) {
                if (useCurrent && current != null) library.verifiedSources(current)
                else library.coursePage(checkNotNull(book).id, checkNotNull(number)).sources()
            }
            sources = rows
            if (useCurrent) selected = rows.map { it.address.src }.toSet()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "无法读取原页，请检查笔记是否仍在书架" }
    }
    val chosen = sources.orEmpty().filter { it.address.src in selected }
    CourseForm(if (forAi) "AI 整理" else "引用原稿", dismiss,
        { submit(if (include) chosen else emptyList(), tag) }, enabled = !include || chosen.isNotEmpty(),
        action = if (forAi) "开始整理" else "引用 ${chosen.size} 则") {
        if (forAi) {
            Text("将这门课程与勾选的正面摘录发送给设置中的 AI。手写仅提供位置，保留修改前的快照。")
            ToggleRow("附上原稿摘录", include) { include = it }
        } else {
            Choice("引用分组", tag.label, RefTag.entries.map { it.label }) { tag = RefTag.entries[it] }
        }
        if (include) {
            if (current != null) ToggleRow("使用当前页或选区", useCurrent) { useCurrent = it }
            if (!useCurrent) {
                if (book == null) Text("没有可用笔记") else {
                    Choice("笔记本", book.title.ifBlank { "未命名笔记" },
                        books.map { it.title.ifBlank { "未命名笔记" } }) {
                        selectedBook = books[it]; page = "1"
                    }
                    OutlinedTextField(page, { input -> page = input.filter(Char::isDigit).take(9) },
                        Modifier.fillMaxWidth(), label = { Text("正面页码 · 共 ${book.pages} 页") }, singleLine = true,
                        isError = number == null || number !in 1..book.pages)
                }
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            val rows = sources
            if (rows != null) {
                if (rows.isEmpty()) Text("没有已保存并保留的正面内容")
                else ToggleRow("全选 · ${rows.size} 则", selected.size == rows.size) { check ->
                    selected = if (check) rows.map { it.address.src }.toSet() else emptySet()
                }
                for (source in rows) {
                    val id = source.address.src
                    ToggleRow("${source.by.label} · ${source.address.target} · ${source.description.take(80)}", id in selected) {
                        selected = if (it) selected + id else selected - id
                    }
                }
            }
        }
    }
}

package sgline.app.courses

import sgline.app.i18n.LocalUiLanguage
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
    val ui = LocalUiLanguage.current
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
        catch (_: Exception) { error = ui.bookLoadFailure }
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
        catch (_: Exception) { error = ui.pageLoadFailure }
    }
    val chosen = sources.orEmpty().filter { it.address.src in selected }
    CourseForm(if (forAi) ui.aiReview else ui.citeSource, dismiss,
        { submit(if (include) chosen else emptyList(), tag) }, enabled = !include || chosen.isNotEmpty(),
        action = if (forAi) ui.startReview else ui.citeCount(chosen.size)) {
        if (forAi) {
            Text(ui.reviewConsent)
            ToggleRow(ui.attachSource, include) { include = it }
        } else {
            Choice(ui.sourceGroup, tag.label(ui), RefTag.entries.map { it.label(ui) }) { tag = RefTag.entries[it] }
        }
        if (include) {
            if (current != null) ToggleRow(ui.useSelection, useCurrent) { useCurrent = it }
            if (!useCurrent) {
                if (book == null) Text(ui.noNotes) else {
                    Choice(ui.notebook, book.title.ifBlank { ui.untitledBook },
                        books.map { it.title.ifBlank { ui.untitledBook } }) {
                        selectedBook = books[it]; page = "1"
                    }
                    OutlinedTextField(page, { input -> page = input.filter(Char::isDigit).take(9) },
                        Modifier.fillMaxWidth(), label = { Text(ui.frontPages(book.pages)) }, singleLine = true,
                        isError = number == null || number !in 1..book.pages)
                }
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            val rows = sources
            if (rows != null) {
                if (rows.isEmpty()) Text(ui.noSavedFront)
                else ToggleRow(ui.selectAll(rows.size), selected.size == rows.size) { check ->
                    selected = if (check) rows.map { it.address.src }.toSet() else emptySet()
                }
                for (source in rows) {
                    val id = source.address.src
                    ToggleRow("${source.by.label(ui)} · ${source.address.target} · ${source.description(ui).take(80)}", id in selected) {
                        selected = if (it) selected + id else selected - id
                    }
                }
            }
        }
    }
}

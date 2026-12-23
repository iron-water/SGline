package sgline.app.courses

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.courses.model.Course
import sgline.app.courses.model.CourseSnapshot

@Composable
internal fun HistoryForm(
    repository: CourseRepository,
    initial: Course,
    active: List<Course>,
    dismiss: () -> Unit,
    restore: (Course, String, Boolean) -> Unit,
) {
    val ui = LocalUiLanguage.current
    var deleted by remember { mutableStateOf<List<Course>>(emptyList()) }
    var course by remember { mutableStateOf(initial) }
    var snapshots by remember(course) { mutableStateOf<List<CourseSnapshot>?>(null) }
    var choice by remember(course) { mutableStateOf<CourseSnapshot?>(null) }
    var failed by remember(course) { mutableStateOf(false) }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM) }
    val options = active + deleted
    LaunchedEffect(course.id) {
        try {
            deleted = withContext(Dispatchers.IO) { repository.deleted() }
            snapshots = withContext(Dispatchers.IO) { repository.history(course.id) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    CourseForm(ui.history, dismiss, { choice?.let { restore(course, it.name, course in deleted) } },
        enabled = choice != null, action = ui.restoreVersion) {
        Choice(ui.courses, course.displayTitle(ui), options.map { if (it in deleted) ui.deletedTitle(it.displayTitle(ui)) else it.displayTitle(ui) }) {
            course = options[it]
        }
        Text(ui.historyHelp, style = MaterialTheme.typography.bodyMedium)
        when {
            failed -> Text(ui.historyError, color = MaterialTheme.colorScheme.error)
            snapshots == null -> Text(ui.loading)
            snapshots.isNullOrEmpty() -> Text(ui.emptyHistory)
            else -> snapshots.orEmpty().forEachIndexed { index, snap ->
                TextButton(onClick = { choice = snap }, modifier = Modifier.fillMaxWidth()) {
                    val selected = if (choice == snap) "✓ " else ""
                    Text("$selected${index + 1} · ${date.format(Date(snap.savedAt))} · ${snap.bytes} B")
                }
            }
        }
    }
}

package sgline.app.courses

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import sgline.app.courses.model.*
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineSpacing as Space
import sgline.app.design.sgClickable

@Composable
internal fun CourseForm(
    title: String,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    enabled: Boolean = true,
    action: String = "保存",
    body: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Space.sm), content = body)
    }, confirmButton = { Button(onClick = onSave, enabled = enabled) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
internal fun Choice(label: String, selected: String, options: List<String>, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).sgClickable { expanded = true },
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = Space.md))
            Text(selected, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(SGlineIcons.ChevronDown, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEachIndexed { index, text ->
                DropdownMenuItem(text = { Text(text) }, onClick = { expanded = false; onSelect(index) })
            }
        }
    }
}

@Composable
internal fun ToggleRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).sgClickable { change(!checked) },
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, Modifier.padding(start = Space.md), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StatusFields(
    status: CourseStatus, note: String, locked: Boolean,
    onEdit: (CourseStatus, String, Boolean) -> Unit,
) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        CourseStatus.entries.forEach { option ->
            FilterChip(status == option, onClick = { if (option != status) onEdit(option, note, true) },
                label = { Text(option.label) })
        }
    }
    OutlinedTextField(note, { onEdit(status, it, true) }, Modifier.fillMaxWidth(),
        label = { Text("一句短评") }, singleLine = true)
    ToggleRow("锁定状态和短评", locked) { onEdit(status, note, it) }
}

@Composable
internal fun CourseEditor(course: Course?, dismiss: () -> Unit, save: (String, String) -> Unit) {
    var title by remember { mutableStateOf(course?.title.orEmpty()) }
    var summary by remember { mutableStateOf(course?.summary.orEmpty()) }
    CourseForm(if (course == null) "新建课程" else "编辑课程", dismiss,
        { save(title.trim(), summary.trim()) }, title.isNotBlank()) {
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("课程名称") },
            readOnly = course?.id == Course.INBOX_ID, singleLine = true)
        OutlinedTextField(summary, { summary = it }, Modifier.fillMaxWidth(),
            label = { Text("学习进度与困难") }, minLines = 3)
    }
}

@Composable
internal fun ChapterEditor(
    course: Course,
    original: CourseChapter?,
    dismiss: () -> Unit,
    save: (Course) -> Unit,
    delete: () -> Unit,
) {
    var chapter by remember { mutableStateOf(original ?: CourseChapter(newCourseId(), "", course.chapters.size)) }
    var index by remember { mutableIntStateOf(chapter.order) }
    val others = course.chapters.filterNot { it.id == chapter.id }
    CourseForm(if (original == null) "添加章节" else "编辑章节", dismiss,
        { save(course.withChapter(chapter.copy(title = chapter.title.trim()), index)) }, chapter.title.isNotBlank()) {
        OutlinedTextField(chapter.title, { chapter = chapter.copy(title = it) }, Modifier.fillMaxWidth(),
            label = { Text("章节名称") }, singleLine = true)
        if (others.isNotEmpty()) {
            Choice("顺序", "第 ${index + 1} 章", (1..others.size + 1).map { "第 $it 章" }) { index = it }
        }
        StatusFields(chapter.status, chapter.statusNote, chapter.statusLocked) { status, note, lock ->
            chapter = chapter.copy(status = status, statusNote = note, statusLocked = lock)
        }
        if (others.isNotEmpty()) Text("先修章节", style = MaterialTheme.typography.titleSmall)
        for (other in others) {
            ToggleRow(other.title, other.id in chapter.prereqs) { selected ->
                chapter = chapter.copy(prereqs = if (selected) chapter.prereqs + other.id else chapter.prereqs - other.id)
            }
        }
        if (original != null) TextButton(onClick = delete) { Text("删除章节", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun ItemEditor(
    course: Course,
    original: CourseItem?,
    chapterId: String?,
    dismiss: () -> Unit,
    save: (Course, String) -> Unit,
    delete: () -> Unit,
) {
    var item by remember { mutableStateOf(original ?: CourseItem(newCourseId(), "")) }
    var destination by remember { mutableStateOf(chapterId ?: course.chapters.firstOrNull()?.id) }
    val chapter = course.chapters.firstOrNull { it.id == destination }
    val others = chapter?.items.orEmpty() - item.id
    var index by remember(destination) {
        mutableIntStateOf(chapter?.items?.indexOf(item.id)?.takeIf { it >= 0 } ?: others.size)
    }
    CourseForm(if (original == null) "添加条目" else "编辑条目", dismiss,
        { save(course.withItem(item.copy(title = item.title.trim()), destination, index), item.id) },
        item.title.isNotBlank()) {
        OutlinedTextField(item.title, { item = item.copy(title = it) }, Modifier.fillMaxWidth(),
            label = { Text("条目名称") }, singleLine = true)
        if (chapter != null) {
            Choice("所在章节", chapter.title, course.chapters.map { it.title }) { destination = course.chapters[it].id }
        }
        if (others.isNotEmpty()) {
            Choice("顺序", "第 ${index + 1} 项", (1..others.size + 1).map { "第 $it 项" }) { index = it }
        }
        StatusFields(item.status, item.statusNote, item.statusLocked) { status, note, lock ->
            item = item.copy(status = status, statusNote = note, statusLocked = lock)
        }
        OutlinedTextField(item.wiki, { item = item.copy(wiki = it, wikiLocked = true) },
            Modifier.fillMaxWidth(), minLines = 4, label = { Text("Wiki · Markdown / LaTeX") })
        ToggleRow("锁定 Wiki", item.wikiLocked) { item = item.copy(wikiLocked = it) }
        if (course.items.keys.any { it != item.id }) {
            Text("先修条目", style = MaterialTheme.typography.titleSmall)
            for (other in course.items.values) {
                if (other.id == item.id) continue
                val edge = item.prereqs.find { it.id == other.id }
                ToggleRow(other.title, edge != null) { selected ->
                    item = item.copy(prereqs = if (selected) item.prereqs + ItemPrereq(other.id)
                        else item.prereqs.filterNot { it.id == other.id })
                }
                if (edge != null) OutlinedTextField(edge.why, { reason ->
                    item = item.copy(prereqs = item.prereqs.map { if (it == edge) it.copy(why = reason) else it })
                }, Modifier.fillMaxWidth(), label = { Text("为什么要先学？") })
            }
        }
        if (item.refs.isNotEmpty()) Text("引用分组", style = MaterialTheme.typography.titleSmall)
        item.refs.forEachIndexed { idx, ref ->
            Text(ref.quote.ifBlank { ref.src }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Choice(ref.by.label, ref.tag.label, RefTag.entries.map { it.label } + "移除引用") { choice ->
                val refs = item.refs.toMutableList()
                if (choice == RefTag.entries.size) refs.removeAt(idx)
                else refs[idx] = ref.copy(tag = RefTag.entries[choice])
                item = item.copy(refs = refs)
            }
        }
        if (original != null) TextButton(onClick = delete) { Text("删除条目", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun MoveItemForm(choices: List<Course>, dismiss: () -> Unit, move: (Course, String?) -> Unit) {
    var target by remember { mutableStateOf(choices.first()) }
    var chapter by remember(target) { mutableStateOf(target.chapters.firstOrNull()) }
    CourseForm("移至其他课程", dismiss, { move(target, chapter?.id) }, action = "移动") {
        Choice("目标课程", target.title, choices.map { it.title }) { target = choices[it] }
        if (target.chapters.isNotEmpty()) Choice("目标章节", chapter?.title.orEmpty(), target.chapters.map { it.title }) {
            chapter = target.chapters[it]
        }
        Text("保留 Wiki、学习状态和原稿引用。跨课程的先修关系将移除，两门课程都会保留快照。")
    }
}

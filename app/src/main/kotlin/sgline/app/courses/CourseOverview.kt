package sgline.app.courses

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sgline.app.courses.model.Course
import sgline.app.courses.model.CourseChapter
import sgline.app.courses.model.CourseStatus
import sgline.app.design.LocalSGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing as Space
import sgline.app.design.sgClickable

@Composable
internal fun CourseStatus.ink(): Color = when (this) {
    CourseStatus.TODO -> MaterialTheme.colorScheme.onSurfaceVariant
    CourseStatus.LEARNING -> MaterialTheme.colorScheme.onSurface
    CourseStatus.WEAK -> MaterialTheme.colorScheme.error
    CourseStatus.DONE -> MaterialTheme.colorScheme.primary
}

@Composable
internal fun CourseOverview(
    course: Course,
    graph: Boolean,
    toggleGraph: (Boolean) -> Unit,
    editChapter: (CourseChapter?) -> Unit,
    newItem: (String?) -> Unit,
    openItem: (String) -> Unit,
) {
    val done = course.items.values.count { it.status == CourseStatus.DONE }
    val weak = course.items.values.count { it.status == CourseStatus.WEAK }
    Column(Modifier.fillMaxSize().padding(horizontal = Space.lg)) {
        if (course.summary.isNotBlank()) {
            Text(course.summary, style = MaterialTheme.typography.bodyLarge, maxLines = 3,
                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (course.items.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(vertical = Space.sm),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                Text("条目已掌握 $done / ${course.items.size}", style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(progress = { done.toFloat() / course.items.size }, modifier = Modifier.weight(1f),
                    drawStopIndicator = {})
                if (weak > 0) Text("薄弱 $weak", color = CourseStatus.WEAK.ink(), style = MaterialTheme.typography.labelMedium)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!graph, { toggleGraph(false) }, { Text("章节列表") })
            FilterChip(graph, { toggleGraph(true) }, { Text("星图") })
            TextButton(onClick = { editChapter(null) }) {
                Icon(SGlineIcons.Plus, null, Modifier.size(18.dp))
                Text("添加章节")
            }
        }
        Crossfade(graph, Modifier.weight(1f), SGlineMotion.tween(), label = "课程视图") { stars ->
            when {
                course.chapters.isEmpty() -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(vertical = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Space.md)) {
                    Icon(SGlineIcons.Courses, null, Modifier.size(52.dp))
                    Text("从第一条笔记开始", style = MaterialTheme.typography.titleLarge)
                    Text("添加条目后，可以关联原笔迹、记录掌握程度和编辑 Wiki。")
                    FilledTonalButton(onClick = { newItem(null) }) { Text("添加条目") }
                }
                stars -> StarMap(course, { editChapter(it) }, openItem)
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = Space.md),
                    verticalArrangement = Arrangement.spacedBy(Space.md)) {
                    items(course.chapters, key = { it.id }) { chapter ->
                        ChapterBlock(course, chapter, { editChapter(chapter) }, { newItem(chapter.id) }, openItem)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChapterBlock(course: Course, chapter: CourseChapter, edit: () -> Unit,
    add: () -> Unit, open: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(colors.surfaceContainerLow)
        .animateContentSize(SGlineMotion.tween()).padding(Space.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).sgClickable { expanded = !expanded }.padding(vertical = Space.xs)) {
                Text("第 ${chapter.order + 1} 章 · ${chapter.status.label} · ${chapter.items.size} 项",
                    style = MaterialTheme.typography.labelMedium, color = chapter.status.ink())
                Text(chapter.title, style = MaterialTheme.typography.titleLarge)
            }
            TextButton(onClick = edit) { Text("编辑") }
            IconButton(onClick = { expanded = !expanded }) {
                Icon(if (expanded) SGlineIcons.ChevronDown else SGlineIcons.ChevronRight,
                    if (expanded) "收起章节" else "展开章节")
            }
        }
        if (chapter.statusNote.isNotBlank()) Text(chapter.statusNote, color = colors.onSurfaceVariant)
        if (chapter.prereqs.isNotEmpty()) {
            val prerequisites = course.chapters.filter { it.id in chapter.prereqs }.joinToString("、") { it.title }
            Text("先修 · $prerequisites", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (expanded) {
            chapter.items.mapNotNull(course.items::get).forEach { item ->
                HorizontalDivider(Modifier.padding(vertical = Space.xs))
                Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).sgClickable { open(item.id) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                    Text(item.status.label, color = item.status.ink(), style = MaterialTheme.typography.labelMedium)
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall)
                        if (item.statusNote.isNotBlank()) Text(item.statusNote, style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (item.refs.isNotEmpty()) Text("${item.refs.size} 则", style = MaterialTheme.typography.bodySmall)
                    Icon(SGlineIcons.ChevronRight, "查看条目")
                }
            }
            TextButton(onClick = add) { Icon(SGlineIcons.Plus, null, Modifier.size(18.dp)); Text("添加条目") }
        }
    }
}

@Composable
private fun StarMap(course: Course, chapter: (CourseChapter) -> Unit, item: (String) -> Unit) {
    var details by rememberSaveable { mutableStateOf(false) }
    val edges = remember(course, details) {
        if (details) course.items.mapValues { it.value.prereqs.map { link -> link.id } }
        else course.chapters.associate { it.id to it.prereqs }
    }
    val positions = remember(edges) { graphPositions(edges) }
    val line = MaterialTheme.colorScheme.outline
    val stride = 218.dp
    val height = 94.dp
    val width = 158.dp
    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!details, { details = false }, { Text("章节") })
            FilterChip(details, { details = true }, { Text("条目") }, enabled = course.items.isNotEmpty())
            Text("先修 → 后续", style = MaterialTheme.typography.labelMedium)
        }
        if (edges.values.all { it.isEmpty() }) Text("尚无先修关系，可在编辑中添加。")
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
            Box(Modifier.size(stride * (positions.values.maxOfOrNull { it.first + 1 } ?: 1),
                height * (positions.values.maxOfOrNull { it.second + 1 } ?: 1))) {
                Canvas(Modifier.matchParentSize()) {
                    for ((id, required) in edges) {
                        val (x, y) = positions.getValue(id)
                        val end = Offset((stride * x + Space.xl).toPx(), (height * y + height / 2).toPx())
                        for (dependency in required) {
                            val (dx, dy) = positions[dependency] ?: continue
                            val start = Offset((stride * dx + Space.xl + width).toPx(), (height * dy + height / 2).toPx())
                            val control = 30.dp.toPx()
                            drawPath(Path().apply {
                                moveTo(start.x, start.y)
                                cubicTo(start.x + control, start.y, end.x - control, end.y, end.x, end.y)
                                moveTo(end.x - 7.dp.toPx(), end.y - 4.dp.toPx())
                                lineTo(end.x, end.y)
                                lineTo(end.x - 7.dp.toPx(), end.y + 4.dp.toPx())
                            }, line, style = Stroke(1.5.dp.toPx()))
                        }
                    }
                }
                positions.forEach { (id, pos) ->
                    val ch = if (details) null else course.chapters.first { it.id == id }
                    val entry = if (details) course.items.getValue(id) else null
                    val status = ch?.status ?: checkNotNull(entry).status
                    Column(Modifier.offset(stride * pos.first + Space.xl, height * pos.second + 10.dp)
                        .size(width, height - 20.dp).clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .sgClickable { if (ch != null) chapter(ch) else item(id) }.padding(horizontal = Space.md),
                        verticalArrangement = Arrangement.Center) {
                        Text(status.label, style = MaterialTheme.typography.labelSmall, color = status.ink())
                        Text(ch?.title ?: entry?.title.orEmpty(), style = MaterialTheme.typography.titleSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

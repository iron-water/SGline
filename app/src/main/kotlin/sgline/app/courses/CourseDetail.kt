package sgline.app.courses

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.courses.model.*
import sgline.app.design.LocalSGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineSpacing as Space
import sgline.app.design.sgClickable
import sgline.app.library.Library
import sgline.math.Formula
import sgline.math.FormulaEngine
import sgline.scene.Box as Bounds
import sgline.scene.Stroke

@Composable
internal fun CourseDetail(
    course: Course, entry: CourseItem, library: Library,
    edit: () -> Unit, move: (() -> Unit)?, link: () -> Unit,
    open: (String) -> Unit, jump: (String) -> Unit, organize: (String) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.md)) {
        item {
            Text(entry.title, style = MaterialTheme.typography.headlineMedium)
            Text(entry.status.label + if (entry.statusLocked) " · 已锁定" else "", color = entry.status.ink())
            if (entry.statusNote.isNotBlank()) Text(entry.statusNote, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                FilledTonalButton(onClick = edit) { Text("编辑条目") }
                OutlinedButton(onClick = link) { Text("引用原稿") }
                if (move != null) TextButton(onClick = move) { Text("移至其他课程") }
            }
        }
        if (entry.prereqs.isNotEmpty()) item {
            Text("先修条目", style = MaterialTheme.typography.titleMedium)
            for (edge in entry.prereqs) {
                val other = course.items[edge.id] ?: continue
                TextButton(onClick = { open(other.id) }) {
                    Text(other.title + if (edge.why.isBlank()) "" else " · ${edge.why}")
                }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(bottom = Space.md))
            Text(if (entry.wikiLocked) "Wiki · 已锁定" else "Wiki", style = MaterialTheme.typography.titleMedium)
            if (entry.wiki.isBlank()) Text("编辑条目可以补充笔记与公式。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else CourseWiki(entry.wiki)
        }
        if (entry.refs.isEmpty()) item {
            Text("还没有原稿引用。添加后可直接回到原笔迹。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        for ((tag, refs) in entry.refs.groupBy { it.tag }) {
            item { Text("${tag.label} · ${refs.size}", style = MaterialTheme.typography.titleMedium) }
            items(refs) { ref -> ReferenceCard(library, ref, { jump(ref.src) }, { organize(ref.src) }) }
        }
    }
}

@Composable
private fun ReferenceCard(library: Library, ref: CourseRef, jump: () -> Unit, organize: () -> Unit) {
    val address = remember(ref.src) { CourseAddress.parse(ref.src) }
    val source by produceState<CourseSource?>(null, library, ref.src) {
        if (address != null) value = withContext(Dispatchers.IO) {
            runCatching { library.resolveSource(ref.src) }.getOrNull()
        }
    }
    val color = if (ref.by == RefAuthor.AI) LocalSGlineColors.current.ai else MaterialTheme.colorScheme.onSurface
    OutlinedCard(Modifier.fillMaxWidth().sgClickable(enabled = address != null, onClickLabel = "返回原稿", onClick = jump)) {
        Column(Modifier.padding(Space.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ref.by.label, color = color, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.width(Space.md))
                Text(address?.let { "第 ${it.number} 页 · ${it.target}" } ?: ref.src, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (address != null) Icon(SGlineIcons.ChevronRight, "返回原稿")
            }
            if (ref.quote.isNotBlank()) Text(ref.quote, color = color)
            val ink = source?.items?.filterIsInstance<Stroke>().orEmpty()
            if (ink.isNotEmpty()) InkExcerpt(ink)
            else if (ref.quote.isBlank()) Text(source?.description ?: "查看原稿", color = color)
            if (source != null) TextButton(onClick = organize) { Text("整理一页") }
        }
    }
}

@Composable
private fun InkExcerpt(ink: List<Stroke>) {
    val bounds = remember(ink) { ink.map { it.box }.reduce(Bounds::union).pad(3f) }
    val color = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(84.dp)) {
        val factor = minOf(size.width / bounds.width, size.height / bounds.height, 4f)
        fun point(x: Float, y: Float) = Offset((x - bounds.left) * factor, size.height / 2 + (y - bounds.cy) * factor)
        for (stroke in ink) {
            val width = (stroke.brush.width * factor).coerceAtLeast(1f)
            val first = stroke.points.first()
            drawCircle(color, width / 2, point(first.x, first.y))
            for (index in 1 until stroke.points.size) {
                val start = stroke.points[index - 1]
                val end = stroke.points[index]
                drawLine(color, point(start.x, start.y), point(end.x, end.y), width, StrokeCap.Round)
            }
        }
    }
}

private val mathBlock = Regex("""(?s)([$]{1,2})(.+?)\1""")
private val bold = Regex("""\*\*(.+?)\*\*""")

@Composable
private fun CourseWiki(text: String) {
    val app = LocalContext.current.applicationContext
    val engine = remember(app) { lazy { FormulaEngine(app) } }
    val parts = remember(text) { mathBlock.findAll(text).toList() }
    var cursor = 0
    for (match in parts) {
        WikiText(text.substring(cursor, match.range.first))
        val latex = match.groupValues[2].trim()
        val density = LocalDensity.current
        val px = with(density) { 18.sp.toPx() }
        val formula by produceState<Formula?>(null, latex, px) {
            value = withContext(Dispatchers.Default) { runCatching { engine.value.layout(latex, px) }.getOrNull() }
        }
        val color = MaterialTheme.colorScheme.onSurface.toArgb()
        val result = formula
        if (result == null) Text(latex) else {
            Box(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = Space.sm)) {
                Canvas(Modifier.size(with(density) { result.width.toDp() }, with(density) { result.height.toDp() })) {
                    result.draw(drawContext.canvas.nativeCanvas, 0f, 0f, color)
                }
            }
        }
        cursor = match.range.last + 1
    }
    WikiText(text.substring(cursor))
}

@Composable
private fun WikiText(source: String) {
    if (source.isBlank()) return
    source.trim().lines().forEach { line ->
        val heading = line.startsWith("#") && line.trimStart('#').startsWith(' ')
        val content = when {
            heading -> line.trimStart('#').trimStart()
            line.startsWith("- ") || line.startsWith("* ") -> "• ${line.drop(2)}"
            else -> line
        }
        Text(buildAnnotatedString {
            var index = 0
            for (match in bold.findAll(content)) {
                append(content.substring(index, match.range.first))
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(match.groupValues[1]) }
                index = match.range.last + 1
            }
            append(content.substring(index))
        }, style = if (heading) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge)
    }
}

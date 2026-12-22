package sgline.app.notes

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import sgline.app.library.Library
import sgline.scene.Pt
import sgline.scene.Stroke
import kotlin.math.max
import kotlin.math.min

/**
 * 搜尋（設計稿「18 搜尋」）。
 *
 * 可以手寫式子或打字，兩者同時有效（[Notes.search] 的 `text` 與 `ink`）：
 * - 手寫：在上方的大框裡直接寫，每筆抬筆後加入查詢；「改用鍵盤」切到文字輸入。
 * - 文字：`OutlinedTextField`，Enter 不需要，停手 250 ms 自動搜尋。
 * - 結果：文字命中顯示片段並高亮查詢詞；手寫命中顯示該行筆跡的縮圖；
 *   點任一結果 → `onJump(book, number, id)`，由呼叫端跳到原稿的那一頁與編號。
 * - 只在正面搜尋（[Notes.search] 嚴格排除背面），回收筒的書不搜。
 * - 讀檔與比對在 IO 執行緒；離開畫面（協程取消）就不再搜。
 *
 * 配色取自設計稿：介面只有黑、白、灰，高亮是黃色；深色跟隨系統。
 */
@Composable
fun Search(library: Library, onJump: (String, Int, String) -> Unit, onBack: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val c = if (dark) DarkFind else LightFind
    val owner = LocalOnBackPressedDispatcherOwner.current
    if (owner != null) BackHandler(enabled = true) { onBack() }

    var keyboard by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val ink = remember { mutableStateListOf<Stroke>() }
    var live by remember { mutableStateOf<Stroke?>(null) }
    var found by remember { mutableStateOf(emptyList<Found>()) }
    var searching by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val inkList = ink.toList()

    LaunchedEffect(query, inkList) {
        if (SearchModel.isBlank(query, inkList)) {
            found = emptyList()
            searching = false
            done = false
            failed = false
            return@LaunchedEffect
        }
        searching = true
        failed = false
        delay(250)
        try {
            val results = withContext(Dispatchers.IO) { Notes.find(library, query, inkList) }
            found = results
            done = true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
            found = emptyList()
            done = false
        }
        searching = false
    }

    Box(Modifier.fillMaxSize().background(c.bar)) {
        Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 20.dp)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FindButton("‹ 返回", c, onBack)
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "搜尋",
                        color = c.ink,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 36.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        SearchModel.summary(searching, done, failed, found.size),
                        color = c.mute,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (keyboard) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.replace('\n', ' ').take(120) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("打字搜尋筆記", color = c.mute) },
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = c.ink,
                        unfocusedTextColor = c.ink,
                        cursorColor = c.ink,
                        focusedBorderColor = c.ink,
                        unfocusedBorderColor = c.line,
                        focusedContainerColor = c.paper,
                        unfocusedContainerColor = c.paper,
                        focusedPlaceholderColor = c.mute,
                        unfocusedPlaceholderColor = c.mute,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FindButton("改用手寫", c) { keyboard = false }
                    FindButton("清除", c) { query = ""; ink.clear() }
                }
            } else {
                InkPad(
                    ink = ink,
                    live = live,
                    c = c,
                    onLive = { live = it },
                    onAdd = { ink.add(it) },
                    onKeyboard = { keyboard = true },
                    onClear = { ink.clear() },
                )
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(found) { item ->
                    val hit = item.hit
                    val jump = { onJump(hit.book, hit.number, hit.id) }
                    if (item.strokes.isNotEmpty()) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.paper)
                                .clickable(onClick = jump).padding(horizontal = 20.dp, vertical = 14.dp),
                        ) {
                            InkPreview(item.strokes, c.ink, Modifier.fillMaxWidth().height(72.dp))
                            Spacer(Modifier.height(6.dp))
                            Text(
                                SearchModel.from(item.title, hit.number) + " · " + hit.snippet,
                                color = c.mute,
                                fontSize = 14.sp,
                            )
                        }
                    } else {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.paper)
                                .clickable(onClick = jump).padding(horizontal = 24.dp, vertical = 16.dp),
                        ) {
                            Text(
                                highlighted(hit.snippet, item.terms, c),
                                color = c.ink,
                                fontSize = 18.sp,
                                lineHeight = 26.sp,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(SearchModel.from(item.title, hit.number), color = c.mute, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}

/** 手寫查詢框：直接寫，抬筆即加入 [ink]；右下角切換鍵盤或清除。 */
@Composable
private fun InkPad(
    ink: SnapshotStateList<Stroke>,
    live: Stroke?,
    c: FindColors,
    onLive: (Stroke?) -> Unit,
    onAdd: (Stroke) -> Unit,
    onKeyboard: () -> Unit,
    onClear: () -> Unit,
) {
    val currentOnLive by rememberUpdatedState(onLive)
    val currentOnAdd by rememberUpdatedState(onAdd)
    Box(
        Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(24.dp))
            .background(c.paper).border(2.dp, c.ink, RoundedCornerShape(24.dp)),
    ) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    var points = ArrayList<Pt>()
                    var started = 0L
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.pressed }
                            ?: event.changes.firstOrNull()
                            ?: continue
                        if (change.isConsumed) continue
                        val position = change.position
                        when (event.type) {
                            PointerEventType.Press -> {
                                points = ArrayList()
                                points.add(Pt(position.x, position.y))
                                started = System.currentTimeMillis()
                                currentOnLive(Stroke("live", points.toList(), started = started))
                            }

                            PointerEventType.Move -> if (points.isNotEmpty()) {
                                points.add(Pt(position.x, position.y))
                                currentOnLive(Stroke("live", points.toList(), started = started))
                            }

                            PointerEventType.Release -> if (points.isNotEmpty()) {
                                if (points.size == 1) points.add(Pt(position.x, position.y))
                                currentOnAdd(Stroke("q${ink.size + 1}", points.toList(), started = started))
                                points = ArrayList()
                                currentOnLive(null)
                            }
                        }
                        change.consume()
                    }
                }
            },
        ) {
            val shown: List<Stroke> = if (live == null) ink else ink + live
            for (stroke in shown) drawInk(stroke, c.ink, 2.4.dp.toPx())
        }
        if (ink.isEmpty() && live == null) {
            Text(
                "用筆在這裡寫下要搜尋的式子或文字",
                Modifier.align(Alignment.CenterStart).padding(24.dp),
                color = c.mute,
                fontSize = 16.sp,
            )
        }
        Row(
            Modifier.align(Alignment.BottomEnd).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FindButton("改用鍵盤", c, onKeyboard)
            FindButton("清除", c, onClear)
        }
    }
}

/** 手寫命中結果的筆跡縮圖：把整行筆跡按外框等比縮進這個 Canvas。 */
@Composable
private fun InkPreview(strokes: List<Stroke>, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        if (strokes.isEmpty()) return@Canvas
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (stroke in strokes) {
            for (point in stroke.points) {
                if (point.x < minX) minX = point.x
                if (point.x > maxX) maxX = point.x
                if (point.y < minY) minY = point.y
                if (point.y > maxY) maxY = point.y
            }
        }
        val width = maxX - minX
        val height = maxY - minY
        val pad = 6f
        val scale = min(
            (size.width - 2 * pad) / max(width, 1f),
            (size.height - 2 * pad) / max(height, 1f),
        )
        val offsetX = (size.width - width * scale) / 2f - minX * scale
        val offsetY = (size.height - height * scale) / 2f - minY * scale
        val line = 1.8.dp.toPx()
        for (stroke in strokes) {
            val path = Path()
            stroke.points.forEachIndexed { index, point ->
                val x = point.x * scale + offsetX
                val y = point.y * scale + offsetY
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (stroke.points.size == 1) {
                path.lineTo(stroke.points[0].x * scale + offsetX + 0.5f, stroke.points[0].y * scale + offsetY)
            }
            drawPath(path, color, style = DrawStroke(width = line, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun FindButton(label: String, c: FindColors, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(14.dp)).background(c.sel)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

private fun DrawScope.drawInk(stroke: Stroke, color: Color, width: Float) {
    val points = stroke.points
    if (points.isEmpty()) return
    val path = Path()
    points.forEachIndexed { index, point ->
        if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
    }
    if (points.size == 1) path.lineTo(points[0].x + 0.5f, points[0].y)
    drawPath(path, color, style = DrawStroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun highlighted(snippet: String, terms: List<String>, c: FindColors): AnnotatedString {
    val ranges = SearchModel.highlight(snippet, terms)
    if (ranges.isEmpty()) return AnnotatedString(snippet)
    return buildAnnotatedString {
        var cursor = 0
        for (range in ranges) {
            if (range.first > cursor) append(snippet.substring(cursor, range.first))
            pushStyle(SpanStyle(background = c.mark, color = c.ink))
            append(snippet.substring(range.first, range.last + 1))
            pop()
            cursor = range.last + 1
        }
        if (cursor < snippet.length) append(snippet.substring(cursor))
    }
}

private data class FindColors(
    val bar: Color,
    val paper: Color,
    val ink: Color,
    val mute: Color,
    val line: Color,
    val sel: Color,
    val mark: Color,
)

private val LightFind = FindColors(
    bar = Color(0xFFECECEC),
    paper = Color(0xFFFFFFFF),
    ink = Color(0xFF191919),
    mute = Color(0xFF5A5A5A),
    line = Color(0xFFCACACA),
    sel = Color(0xFFD9D9D9),
    mark = Color(0xFFD4D4D4),
)

private val DarkFind = FindColors(
    bar = Color(0xFF202020),
    paper = Color(0xFF292929),
    ink = Color(0xFFEEEEEE),
    mute = Color(0xFFAAAAAA),
    line = Color(0xFF454545),
    sel = Color(0xFF3C3C3C),
    mark = Color(0xFF545454),
)

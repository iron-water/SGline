package sgline.app.learn

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

/**
 * 課程格子、主題頁與「AI 記得的」（設計稿畫面 15、16、17）。
 *
 * 只讀 [state]（Starry `rebuild` 的結果，加 F-core 的 `sources` 與 `chapterMembers`）與
 * [rememberItems]（F-core `remember()` 的列），不寫資料層；所有動作往外送：
 * - [onEdit] `(id, action, value)`：改名 `rename`、隱藏／撤回 `delete`／`undo`、自證 `mastered`
 *   （`remember()` 的列用 `memory:<節點ID>` 當 id，主題用節點 id）。
 * - [onJump] `(book, number, itemId)`：點原筆跡卡片跳回原稿。
 * - [onRecord] `(topic, nature)`：從目前這頁追加一筆證據，`nature` 是
 *   `def` / `example` / `asked` / `wrote` / `wrong` / `fix` / `right`，命題可帶條件下標 `wrong:1`。
 * - [onOrganize]：主題頁右上「整理成一頁」。
 * - [onBack]：往外一層（主題頁回課程；課程與 AI 記得的回上一層）。
 * - [onNew]：右下「新的一頁」與底欄「頁」；[onSearch]：課程格的搜尋圖示。
 *
 * [screen] 是進來的畫面：`courses` / `topic` / `memory`；切換（課程 ↔ 主題 ↔ AI 記得的）在內部做。
 * 深色模式跟隨 MaterialTheme 的 surface 明度（與 chrome 工具條一致）。
 */
@Composable
fun Learn(
    screen: String,
    state: JSONObject,
    rememberItems: JSONArray,
    onEdit: (String, String, String) -> Unit,
    onJump: (String, Int, String) -> Unit,
    onRecord: (String, String) -> Unit,
    onOrganize: () -> Unit,
    onBack: () -> Unit,
    onNew: () -> Unit = onBack,
    onSearch: () -> Unit = onBack,
) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val c = learnColors(dark)
    val parsed = remember(state) { LearnModel.parse(state) }
    val catalog = remember(parsed) { LearnModel.catalog(parsed) }
    val memories = remember(rememberItems, parsed) { LearnModel.memoryItems(rememberItems, parsed) }
    LearnTheme(c, dark) {
        var viewName by rememberSaveable(screen) { mutableStateOf(LearnModel.screenOf(screen).name) }
        val view = LearnView.entries.firstOrNull { it.name == viewName } ?: LearnView.COURSES
        var courseName by rememberSaveable { mutableStateOf("") }
        var cellId by rememberSaveable { mutableStateOf("") }
        var topicId by rememberSaveable { mutableStateOf("") }

        val course = catalog.courses.firstOrNull { it.name == courseName }
            ?: catalog.courses.firstOrNull { it.cells.isNotEmpty() }
            ?: catalog.courses.firstOrNull()
        val cells = course?.cells.orEmpty()
        val selected = parsed.node(cellId)?.takeIf { n -> cells.any { it.id == n.id } }
            ?: cells.firstOrNull { it.wrong || it.level > 0 }
            ?: cells.firstOrNull()
        val topic = parsed.node(topicId) ?: selected
        val deps = remember(selected?.id, parsed) { selected?.let { LearnModel.dependencies(it, parsed) }.orEmpty() }
        val card = remember(selected?.id, parsed) { selected?.let { LearnModel.card(it, parsed) } }
        val groups = remember(topic?.id, parsed) { topic?.let { LearnModel.topicGroups(it, parsed) }.orEmpty() }

        val back: () -> Unit = { if (view == LearnView.TOPIC) viewName = LearnView.COURSES.name else onBack() }
        val openTopic: (String) -> Unit = { id -> topicId = id; viewName = LearnView.TOPIC.name }
        val header = when (view) {
            LearnView.COURSES -> (course?.name ?: "課程") to (course?.let { "${it.total} 格裡碰過 ${it.seen} 格" } ?: "")
            LearnView.TOPIC -> (topic?.name ?: "主題") to (topic?.let { topicSub(it, parsed) } ?: "")
            LearnView.MEMORY -> "AI 記得的" to "只記你做過的事，每條都能改或刪"
        }

        Box(Modifier.fillMaxSize().background(c.bar)) {
            Column(Modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, top = 20.dp, bottom = 112.dp)) {
                LearnHeader(
                    title = header.first,
                    sub = header.second,
                    c = c,
                    action = if (view == LearnView.TOPIC && topic != null) "整理成一頁" else null,
                    search = view == LearnView.COURSES,
                    onBack = back,
                    onAction = onOrganize,
                    onSearch = onSearch,
                )
                Spacer(Modifier.height(20.dp))
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when (view) {
                        LearnView.COURSES -> CoursesScreen(
                            course = course,
                            catalog = catalog,
                            selected = selected,
                            deps = deps,
                            card = card,
                            c = c,
                            onCourse = { courseName = it },
                            onPick = { cellId = it },
                            onTopic = { selected?.let { openTopic(it.id) } },
                        )
                        LearnView.TOPIC -> if (topic != null) {
                            TopicScreen(topic, groups, c, onJump = onJump, onRecord = onRecord)
                        } else {
                            LearnEmpty("還沒有主題。問過或寫過的東西沉澱後，這裡會列出全部證據。", c)
                        }
                        LearnView.MEMORY -> MemoryScreen(memories, c, onEdit = onEdit, onJump = onJump)
                    }
                }
            }
            LearnNav(
                view = view,
                c = c,
                onShelf = onBack,
                onCourses = { viewName = LearnView.COURSES.name },
                onTopic = {
                    selected?.let { topicId = it.id }
                    viewName = LearnView.TOPIC.name
                },
                onPage = onNew,
            )
            NewPageButton(c, onNew)
        }
    }
}

/** 主題頁的副標：「課程，章節」（沒有章節就只寫課程或「沒有章節」）。 */
private fun topicSub(node: LearnNode, state: LearnState): String {
    val chapter = LearnModel.chapterIds(node, state).firstNotNullOfOrNull { state.nodes[it] } ?: return "沒有章節"
    return listOf(chapter.course, chapter.name).filter { it.isNotBlank() }.joinToString("，")
}

@Composable
internal fun LearnEmpty(text: String, c: LearnColors) {
    Text(text, color = c.mute, fontSize = 16.sp, lineHeight = 26.sp, modifier = Modifier.padding(vertical = 24.dp))
}

@Composable
private fun LearnHeader(
    title: String,
    sub: String,
    c: LearnColors,
    action: String?,
    search: Boolean,
    onBack: () -> Unit,
    onAction: () -> Unit,
    onSearch: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(38.dp).height(52.dp)) {
            Box(
                Modifier
                    .offset(x = (-14).dp)
                    .size(52.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .semantics { contentDescription = "返回" }
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) { LearnIcon("back", c.ink, Modifier.size(26.dp)) }
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = c.ink,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 36.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (sub.isNotBlank()) {
                Text(sub, color = c.mute, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (action != null) {
            Box(
                Modifier
                    .height(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.ink)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(action, color = c.paper, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (search) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .semantics { contentDescription = "搜尋" }
                    .clickable(onClick = onSearch),
                contentAlignment = Alignment.Center,
            ) { LearnIcon("search", c.ink, Modifier.size(26.dp)) }
        }
    }
}

@Composable
private fun BoxScope.LearnNav(
    view: LearnView,
    c: LearnColors,
    onShelf: () -> Unit,
    onCourses: () -> Unit,
    onTopic: () -> Unit,
    onPage: () -> Unit,
) {
    Row(
        Modifier
            .align(Alignment.BottomStart)
            .padding(start = 28.dp, bottom = 28.dp)
            .height(60.dp)
            .shadow(12.dp, RoundedCornerShape(30.dp), ambientColor = c.shade, spotColor = c.shade)
            .clip(RoundedCornerShape(30.dp))
            .background(c.ink)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavPill("書架", view == LearnView.MEMORY, c, onShelf)
        NavPill("課程", view == LearnView.COURSES, c, onCourses)
        NavPill("主題", view == LearnView.TOPIC, c, onTopic)
        NavPill("頁", false, c, onPage)
    }
}

@Composable
private fun NavPill(label: String, on: Boolean, c: LearnColors, onClick: () -> Unit) {
    val bg = if (on) c.paper else Color.Transparent
    val fg = if (on) c.ink else c.paper
    Box(
        Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(bg)
            .semantics {
                contentDescription = label
                this.selected = on
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 16.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
    }
}

@Composable
private fun BoxScope.NewPageButton(c: LearnColors, onClick: () -> Unit) {
    Box(
        Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 28.dp, bottom = 28.dp)
            .height(60.dp)
            .shadow(12.dp, RoundedCornerShape(20.dp), ambientColor = c.shade, spotColor = c.shade)
            .clip(RoundedCornerShape(20.dp))
            .background(c.ink)
            .clickable(onClick = onClick)
            .padding(horizontal = 30.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("新的一頁", color = c.paper, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

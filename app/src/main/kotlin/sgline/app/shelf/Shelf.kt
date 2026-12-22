package sgline.app.shelf

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId

/**
 * 書架與回收筒（設計稿「14 書架」）。
 *
 * 書架不保存任何書目：全部內容都從 [books] 推出來，使用者的動作往外送。
 * - 點「繼續寫」或任一書卡 → `onOpen(book.id)`。
 * - 點「新的一頁」 → `onNew()`。
 * - 其餘動作 → `onAction(action, id)`，動作名稱見 [ShelfAction]：
 *   - 書卡「⋮」：改名（rename）、課程格子（courses）、移到回收筒（trash）。
 *   - 標題列「回收筒 N」：切到書架內層的回收筒；每列「還原」發 restore。
 *   - 標題列「搜尋」：搜尋（search）。
 *   - 散頁區「AI 記得的」：memory。
 *   - 底部「課程」：courses，id 是「繼續寫」那本的 id（沒有筆記時為空字串）。
 *
 * 書架自己負責的只有顯示層：目前在哪一層（書架／回收筒）與書卡選單開合。
 * 深色模式跟著系統（[isSystemInDarkTheme]）。
 *
 * 設計稿上的「從電腦接著」需要電腦端連線狀態，不在 [Book] 與凍結介面裡，這裡不畫。
 */
@Composable
fun Shelf(
    books: List<Book>,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onAction: (String, String) -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val c = shelfColors(dark)
    ShelfTheme(c, dark) {
        var viewName by rememberSaveable { mutableStateOf(ShelfView.SHELF.name) }
        val view = ShelfView.entries.firstOrNull { it.name == viewName } ?: ShelfView.SHELF
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val alive = ShelfLogic.alive(books)
        val trashed = ShelfLogic.trashed(books)
        val continuing = alive.firstOrNull()
        val today = ShelfLogic.writtenToday(books, now, zone)

        Box(Modifier.fillMaxSize().background(c.bar)) {
            Column(Modifier.fillMaxSize()) {
                ShelfHeader(
                    view = view,
                    trashedCount = trashed.size,
                    c = c,
                    onBack = { viewName = ShelfView.SHELF.name },
                    onSearch = { onAction(ShelfAction.SEARCH, "") },
                    onTrash = { viewName = ShelfView.TRASH.name },
                )
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when (view) {
                        ShelfView.SHELF -> ShelfBody(
                            alive = alive,
                            continuing = continuing,
                            today = today,
                            c = c,
                            now = now,
                            zone = zone,
                            onOpen = onOpen,
                            onAction = onAction,
                        )

                        ShelfView.TRASH -> TrashBody(
                            trashed = trashed,
                            c = c,
                            now = now,
                            zone = zone,
                            onRestore = { id -> onAction(ShelfAction.RESTORE, id) },
                        )
                    }
                }
                if (view == ShelfView.SHELF) {
                    ShelfBottomBar(
                        c = c,
                        onCourses = { onAction(ShelfAction.COURSES, continuing?.id ?: "") },
                        onNew = onNew,
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfHeader(
    view: ShelfView,
    trashedCount: Int,
    c: ShelfColors,
    onBack: () -> Unit,
    onSearch: () -> Unit,
    onTrash: () -> Unit,
) {
    val title: String
    val sub: String
    when (view) {
        ShelfView.SHELF -> {
            title = "筆記"
            sub = ""
        }

        ShelfView.TRASH -> {
            title = "回收筒"
            sub = "$trashedCount 本筆記，30 天後才真正刪掉"
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 20.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (view != ShelfView.SHELF) {
            HeaderTextButton("‹ 返回", c, onBack)
            Spacer(Modifier.width(4.dp))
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
            if (sub.isNotEmpty()) {
                Text(
                    sub,
                    color = c.mute,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (view == ShelfView.SHELF) {
            HeaderTextButton("搜尋", c, onSearch)
            if (trashedCount > 0) {
                Spacer(Modifier.width(4.dp))
                HeaderTextButton("回收筒 $trashedCount", c, onTrash)
            }
        }
    }
}

@Composable
private fun HeaderTextButton(label: String, c: ShelfColors, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ShelfBody(
    alive: List<Book>,
    continuing: Book?,
    today: List<Book>,
    c: ShelfColors,
    now: Long,
    zone: ZoneId,
    onOpen: (String) -> Unit,
    onAction: (String, String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 28.dp, end = 28.dp, top = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (continuing != null) {
            ContinueCard(continuing, c) { onOpen(continuing.id) }
        }
        TodaySection(today, c) { onAction(ShelfAction.MEMORY, "") }
        if (alive.isEmpty()) {
            EmptyShelf(c)
        } else {
            BooksGrid(alive, c, now, zone, onOpen, onAction)
        }
    }
}

@Composable
private fun ShelfBottomBar(c: ShelfColors, onCourses: () -> Unit, onNew: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 8.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.height(60.dp).clip(RoundedCornerShape(30.dp)).background(c.ink).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PillButton("書架", selected = true, c = c, onClick = null)
            PillButton("課程", selected = false, c = c, onClick = onCourses)
        }
        Spacer(Modifier.weight(1f))
        val shape = RoundedCornerShape(20.dp)
        Box(
            Modifier
                .height(60.dp)
                .shadow(12.dp, shape, ambientColor = c.shade, spotColor = c.shade)
                .clip(shape)
                .background(c.ink)
                .clickable(onClick = onNew)
                .padding(horizontal = 30.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("新的一頁", color = c.paper, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun PillButton(label: String, selected: Boolean, c: ShelfColors, onClick: (() -> Unit)?) {
    val bg = if (selected) c.paper else Color.Transparent
    val fg = if (selected) c.ink else c.paper
    var m = Modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(bg)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Box(m.padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
        Text(
            label,
            color = fg,
            fontSize = 16.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

/** 書架上的主要按鈕（AI 記得的、還原）。 */
@Composable
internal fun ActionButton(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

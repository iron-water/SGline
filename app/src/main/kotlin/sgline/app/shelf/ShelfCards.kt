package sgline.app.shelf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId

/** 「繼續寫」卡片：最後改動的那本筆記，點一下回到書寫。 */
@Composable
internal fun ContinueCard(book: Book, c: ShelfColors, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.paper).clickable(onClick = onOpen),
    ) {
        PagePreview(book, c, Modifier.fillMaxWidth().height(146.dp), maxWidthPx = 1200)
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("繼續寫", color = c.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(16.dp))
            Text(
                ShelfLogic.continueCaption(book),
                color = c.mute,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 頁面快照；沒有快照就畫三條灰線，不假造內容。 */
@Composable
internal fun PagePreview(book: Book, c: ShelfColors, modifier: Modifier, maxWidthPx: Int) {
    val bitmap = rememberPreview(book, maxWidthPx)
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop,
            alignment = Alignment.Center,
        )
    } else {
        Box(
            modifier.background(c.paper).padding(horizontal = 24.dp, vertical = 18.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            InkLines(c, listOf(0.62f, 0.44f, 0.72f))
        }
    }
}

/** 快照佔位與散頁小卡用的灰線（裝飾，不含文字）。 */
@Composable
internal fun InkLines(c: ShelfColors, widths: List<Float>) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        widths.forEach { fraction ->
            Spacer(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(c.line),
            )
        }
    }
}

/** 散頁區：今天動過的筆記排成一疊小卡，右邊是「AI 記得的」入口。 */
@Composable
internal fun TodaySection(today: List<Book>, c: ShelfColors, onMemory: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(c.sel)
            .padding(horizontal = 28.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (today.isNotEmpty()) {
            TodayFan(today, c, Modifier.width(232.dp).height(168.dp))
            Spacer(Modifier.width(24.dp))
        } else {
            Spacer(Modifier.width(4.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                ShelfLogic.todayHeadline(today.size),
                color = c.ink,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text("在課程與主題記錄學習進度", color = c.mute, fontSize = 15.sp)
            Spacer(Modifier.height(14.dp))
            ActionButton("AI 記得的", bg = c.ink, fg = c.paper, onClick = onMemory)
        }
    }
}

private val FAN_ROT = floatArrayOf(-5f, 2f, -2f, 3f, 5f)
private val FAN_DY = intArrayOf(0, -6, 2, -4, 4)

@Composable
private fun TodayFan(books: List<Book>, c: ShelfColors, modifier: Modifier) {
    Box(modifier) {
        books.take(FAN_ROT.size).forEachIndexed { i, book ->
            MiniPage(
                book = book,
                c = c,
                modifier = Modifier
                    .offset(x = (4 + i * 38).dp, y = (28 + FAN_DY[i]).dp)
                    .rotate(FAN_ROT[i]),
            )
        }
    }
}

@Composable
private fun MiniPage(book: Book, c: ShelfColors, modifier: Modifier) {
    val bitmap = rememberPreview(book, 200)
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier
            .width(76.dp)
            .height(104.dp)
            .shadow(2.dp, shape)
            .clip(shape)
            .background(c.paper)
            .border(1.dp, c.edge, shape),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize().padding(9.dp), contentAlignment = Alignment.TopStart) {
                InkLines(c, listOf(0.7f, 0.45f, 0.8f))
            }
        }
    }
}

/** 兩欄書卡；最後落單的一本靠左，右邊留空。 */
@Composable
internal fun BooksGrid(
    books: List<Book>,
    c: ShelfColors,
    now: Long,
    zone: ZoneId,
    onOpen: (String) -> Unit,
    onAction: (String, String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        books.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                pair.forEach { book ->
                    BookCard(book, c, now, zone, Modifier.weight(1f), onOpen, onAction)
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BookCard(
    book: Book,
    c: ShelfColors,
    now: Long,
    zone: ZoneId,
    modifier: Modifier,
    onOpen: (String) -> Unit,
    onAction: (String, String) -> Unit,
) {
    val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 24.dp, bottomEnd = 24.dp, bottomStart = 10.dp)
    Box(modifier.height(256.dp).clip(shape).background(c.paper).clickable { onOpen(book.id) }) {
        Row(Modifier.fillMaxSize()) {
            Spacer(Modifier.width(14.dp).fillMaxHeight().background(c.spines[ShelfLogic.spineTone(book)]))
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.fillMaxWidth().height(132.dp)) {
                    PagePreview(book, c, Modifier.fillMaxSize(), maxWidthPx = 512)
                    BookMenu(book, c, onAction, Modifier.align(Alignment.TopEnd).padding(6.dp))
                }
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 12.dp)) {
                    Text(
                        ShelfLogic.displayTitle(book),
                        color = c.ink,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        ShelfLogic.meta(book, now, zone),
                        color = c.mute,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 書卡的「⋮」：改名、課程格子、移到回收筒。 */
@Composable
private fun BookMenu(book: Book, c: ShelfColors, onAction: (String, String) -> Unit, modifier: Modifier) {
    var open by remember(book.id) { mutableStateOf(false) }
    Box(modifier) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(c.paper)
                .clickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Text("⋮", color = c.mute, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("改名") },
                onClick = {
                    open = false
                    onAction(ShelfAction.RENAME, book.id)
                },
            )
            DropdownMenuItem(
                text = { Text("課程格子") },
                onClick = {
                    open = false
                    onAction(ShelfAction.COURSES, book.id)
                },
            )
            DropdownMenuItem(
                text = { Text("移到回收筒") },
                onClick = {
                    open = false
                    onAction(ShelfAction.TRASH, book.id)
                },
            )
        }
    }
}

/** 一本筆記都沒有的空書架。 */
@Composable
internal fun EmptyShelf(c: ShelfColors) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(c.paper)
            .padding(horizontal = 28.dp, vertical = 36.dp),
    ) {
        Text("還沒有筆記", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text("點右下角「新的一頁」，直接開始寫。", color = c.mute, fontSize = 15.sp)
    }
}

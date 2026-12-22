package sgline.app.shelf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId

/**
 * 回收筒：刪掉的筆記先放這裡，30 天內都能還原。
 * 逐列「還原」發 `onAction("restore", book.id)`。
 */
@Composable
internal fun TrashBody(
    trashed: List<Book>,
    c: ShelfColors,
    now: Long,
    zone: ZoneId,
    onRestore: (String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 28.dp, end = 28.dp, top = 20.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (trashed.isEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(c.paper)
                    .padding(horizontal = 28.dp, vertical = 36.dp),
            ) {
                Text("回收筒是空的", color = c.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text("刪掉的筆記會先放在這裡，30 天內都能還原。", color = c.mute, fontSize = 15.sp)
            }
        } else {
            trashed.forEach { book ->
                TrashRow(book, c, now, zone) { onRestore(book.id) }
            }
            Text("還原後回到書架；30 天後才真正刪掉。", color = c.mute, fontSize = 14.sp)
        }
    }
}

@Composable
private fun TrashRow(book: Book, c: ShelfColors, now: Long, zone: ZoneId, onRestore: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.paper).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val bitmap = rememberPreview(book, 160)
        val shape = RoundedCornerShape(8.dp)
        Box(Modifier.width(56.dp).height(74.dp).clip(shape).background(c.bar).border(1.dp, c.edge, shape)) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 18.dp, end = 12.dp)) {
            Text(
                ShelfLogic.displayTitle(book),
                color = c.ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                ShelfLogic.meta(book, now, zone),
                color = c.mute,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ActionButton("還原", bg = c.ink, fg = c.paper, onClick = onRestore)
    }
}

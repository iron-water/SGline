package sgline.app.learn

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 「AI 記得的」（畫面 17）：只記使用者做過的事，每條都能改或刪。
 * - 改 → 開啟對話框改這條摘要，送出 `onEdit(id, "rename", 新文字)`。
 * - 刪除 → `onEdit(id, "delete", "")`（只隱藏這一列，主題與原始證據仍在主題頁）。
 * - 點左邊原筆跡 → `onJump(book, number, itemId)` 跳回原稿（範例來源沒有落點，不可點）。
 */
@Composable
internal fun MemoryScreen(
    items: List<MemoryItem>,
    c: LearnColors,
    onEdit: (String, String, String) -> Unit,
    onJump: (String, Int, String) -> Unit,
) {
    var editing by remember { mutableStateOf<MemoryItem?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (items.isEmpty()) {
            LearnEmpty("還沒有記得的內容。你問過、寫過、做錯過的東西沉澱後會列在這裡。", c)
        }
        for (item in items) {
            MemoryRow(
                item = item,
                c = c,
                onJump = onJump,
                onRename = { editing = item },
                onDelete = { onEdit(item.id, "delete", "") },
            )
        }
        Text("背面的草稿不送出，也不會記在這裡。", color = c.mute, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
    }
    val target = editing
    if (target != null) {
        EditMemoryDialog(
            item = target,
            c = c,
            onDismiss = { editing = null },
            onConfirm = { value ->
                editing = null
                onEdit(target.id, "rename", value)
            },
        )
    }
}

@Composable
private fun MemoryRow(
    item: MemoryItem,
    c: LearnColors,
    onJump: (String, Int, String) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.sel)
            .padding(start = 14.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Snapshot(item, c, onJump, Modifier.weight(0.42f))
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.what,
                color = c.ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 26.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.from.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(item.from, color = c.mute, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MemoryButton("改", c, onRename)
                MemoryButton("刪除", c, onDelete)
            }
        }
    }
}

@Composable
private fun Snapshot(item: MemoryItem, c: LearnColors, onJump: (String, Int, String) -> Unit, modifier: Modifier) {
    val jump = item.jump
    val box = modifier
        .heightIn(min = 112.dp)
        .clip(RoundedCornerShape(8.dp))
        .background(c.paper)
        .then(if (jump != null) Modifier.clickable { onJump(jump.book, jump.number, jump.item) } else Modifier)
        .padding(horizontal = 16.dp, vertical = 14.dp)
        .then(if (item.wrong) Modifier.redLoop(c.red) else Modifier)
    val image = rememberSnapshot(item.image)
    Box(box, contentAlignment = Alignment.CenterStart) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = "原筆跡",
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Column {
                for (line in item.lines) {
                    Text(
                        line,
                        color = c.ink,
                        fontSize = 19.sp,
                        lineHeight = 30.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryButton(label: String, c: LearnColors, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.paper)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun EditMemoryDialog(item: MemoryItem, c: LearnColors, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember(item.id) { mutableStateOf(item.what) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("改這一條", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("AI 記得的只有這一列；改的是它寫給你看的摘要。", color = c.mute, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.take(400) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                    label = { Text("摘要") },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (value.isNotBlank()) onConfirm(value.trim()) }) { Text("改") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

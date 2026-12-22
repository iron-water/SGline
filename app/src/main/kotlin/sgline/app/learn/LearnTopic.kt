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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 主題頁可以追加的證據種類（對應 F-core `record` 的 nature）。 */
private val RECORD_NATURES = listOf(
    "def" to "讀過",
    "example" to "例子",
    "asked" to "問過",
    "wrote" to "寫過",
    "wrong" to "做錯",
    "fix" to "訂正",
    "right" to "做對",
)

/**
 * 主題頁（畫面 16）：一個概念或命題的全部落點，剪出原筆跡，加上 Wiki。
 * 分組：定義、懂的說法（AI 說的標綠）、做錯過（紅圈）、例子、做對、寫過、問過的。
 * 點一張卡 → [onJump] 跳回原稿；頁尾「從現在這頁記一筆」→ [onRecord] 追加證據。
 */
@Composable
internal fun TopicScreen(
    node: LearnNode,
    groups: List<TopicGroup>,
    c: LearnColors,
    onJump: (String, Int, String) -> Unit,
    onRecord: (String, String) -> Unit,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (groups.isEmpty()) {
            LearnEmpty("這個主題還沒有落點。碰過、問過之後，這裡會列出全部證據。", c)
        }
        for (g in groups) GroupView(g, c, onJump)
        Spacer(Modifier.height(22.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Spacer(Modifier.height(14.dp))
        RecordRow(node, c, onRecord)
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun GroupView(group: TopicGroup, c: LearnColors, onJump: (String, Int, String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Text(
            group.title,
            color = c.ink,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 24.sp,
            modifier = Modifier.width(92.dp).padding(top = 16.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (group.twoCols) {
                for (pair in group.cards.chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        for (card in pair) TopicCardView(card, c, Modifier.weight(1f), onJump)
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                for (card in group.cards) TopicCardView(card, c, Modifier.fillMaxWidth(), onJump)
            }
        }
    }
}

@Composable
private fun TopicCardView(card: TopicCard, c: LearnColors, modifier: Modifier, onJump: (String, Int, String) -> Unit) {
    val stack = card.stack
    Column(
        modifier
            .drawBehind { drawStack(c, stack) }
            .padding(bottom = if (stack > 1) 14.dp else 0.dp),
    ) {
        val jump = card.jump
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(c.paper)
                .then(
                    if (jump != null) Modifier.clickable { onJump(jump.book, jump.number, jump.item) } else Modifier,
                ),
        ) {
            val image = rememberSnapshot(card.image)
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = "原筆跡",
                    modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp)
                        .then(if (card.red) Modifier.redLoop(c.red) else Modifier),
                ) {
                    for (line in card.lines) {
                        Text(
                            line,
                            color = if (card.ai) c.ai else c.ink,
                            fontSize = 21.sp,
                            lineHeight = 32.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp)) {
                Text(
                    card.from,
                    color = c.mute,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (card.note.isNotBlank()) {
                    Spacer(Modifier.width(10.dp))
                    Text(card.note, color = c.mute, fontSize = 14.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun RecordRow(node: LearnNode, c: LearnColors, onRecord: (String, String) -> Unit) {
    var condIdx by remember(node.id) { mutableStateOf(-1) }
    val conds = if (node.kind == "proposition") node.conds else emptyList()
    Column(Modifier.fillMaxWidth()) {
        Text("從現在這頁記一筆（追加證據）", color = c.mute, fontSize = 14.sp)
        if (conds.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            WrapRow(Modifier.fillMaxWidth(), gap = 8.dp) {
                RecordChip("整條", condIdx < 0, c) { condIdx = -1 }
                for ((i, cond) in conds.withIndex()) {
                    RecordChip(cond.text.ifBlank { "條件 ${i + 1}" }, condIdx == i, c) { condIdx = i }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        WrapRow(Modifier.fillMaxWidth(), gap = 8.dp) {
            for ((nature, label) in RECORD_NATURES) {
                RecordChip(label, false, c) {
                    onRecord(node.id, if (condIdx >= 0) "$nature:$condIdx" else nature)
                }
            }
        }
    }
}

@Composable
private fun RecordChip(label: String, on: Boolean, c: LearnColors, onClick: () -> Unit) {
    Box(
        Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (on) c.ink else c.sel)
            .semantics {
                contentDescription = label
                this.selected = on
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (on) c.paper else c.ink, fontSize = 15.sp, maxLines = 1)
    }
}

package sgline.app.learn

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 課程格子（畫面 15）：一門課按章節排成格子，越深表示越熟，紅邊表示做錯過還沒做對，不畫連線。
 * 點一格標出它依賴的格子（細灰框），下方列出條件和使用者在每個條件上的情況。
 * 沒有章節的內容按問題分列（[LearnCourse.rows]）。
 */
@Composable
internal fun CoursesScreen(
    course: LearnCourse?,
    catalog: LearnCatalog,
    selected: LearnNode?,
    deps: Set<String>,
    card: LearnCard?,
    c: LearnColors,
    onCourse: (String) -> Unit,
    onPick: (String) -> Unit,
    onTopic: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (catalog.courses.size > 1) {
            WrapRow(Modifier.fillMaxWidth().padding(bottom = 12.dp), gap = 8.dp) {
                for (co in catalog.courses) {
                    val on = co.name == course?.name
                    Box(
                        Modifier
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (on) c.ink else c.sel)
                            .semantics {
                                contentDescription = "課程 ${co.name}"
                                this.selected = on
                            }
                            .clickable { onCourse(co.name) }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            co.name,
                            color = if (on) c.paper else c.ink,
                            fontSize = 15.sp,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Legend(c)
        Spacer(Modifier.height(6.dp))
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            if (course == null || course.cells.isEmpty()) {
                LearnEmpty("還沒有沉澱的內容。問過、寫過的東西整理後才會出現在這裡。", c)
            } else {
                for (ch in course.chapters) ChapterRow(ch.name, ch.cells, selected?.id, deps, c, onPick)
                for (row in course.rows) ChapterRow(row.title, row.cells, selected?.id, deps, c, onPick)
            }
        }
        if (card != null) {
            Spacer(Modifier.height(12.dp))
            CourseCard(card, c, onTopic)
        }
    }
}

@Composable
private fun Legend(c: LearnColors) {
    WrapRow(Modifier.fillMaxWidth(), gap = 18.dp, lineGap = 8.dp) {
        for (lv in 0..4) LegendItem(LEARN_LEVELS[lv], lv, false, c)
        LegendItem("做錯過，還沒做對", 1, true, c)
    }
}

@Composable
private fun LegendItem(name: String, level: Int, wrong: Boolean, c: LearnColors) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        var swatch = Modifier.size(width = 26.dp, height = 20.dp)
        swatch = if (level == 0) {
            swatch.dashedBorder(c.edge, 2.dp, 6.dp)
        } else {
            swatch.background(c.levelBg[level], RoundedCornerShape(6.dp))
        }
        if (wrong) swatch = swatch.insetRing(c.red, 3.dp, 6.dp)
        Spacer(swatch)
        Spacer(Modifier.width(8.dp))
        Text(name, color = c.ink, fontSize = 15.sp, maxLines = 1)
    }
}

@Composable
private fun ChapterRow(
    title: String,
    cells: List<LearnNode>,
    selectedId: String?,
    deps: Set<String>,
    c: LearnColors,
    onPick: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Text(
                title,
                color = c.ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 22.sp,
                modifier = Modifier.width(116.dp).padding(top = 11.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(12.dp))
            WrapRow(Modifier.weight(1f), gap = 8.dp) {
                for (n in cells) {
                    CellChip(n, n.id == selectedId, n.id in deps, c) { onPick(n.id) }
                }
            }
        }
    }
}

@Composable
private fun CellChip(node: LearnNode, on: Boolean, dep: Boolean, c: LearnColors, onClick: () -> Unit) {
    val lv = node.level.coerceIn(0, 4)
    val bg = if (lv == 0) Color.Transparent else c.levelBg[lv]
    val ink = if (lv == 0) c.mute else c.levelInk[lv]
    var m = Modifier.height(48.dp)
    m = if (lv == 0) m.dashedBorder(c.edge, 2.dp, 12.dp) else m.background(bg, RoundedCornerShape(12.dp))
    if (node.wrong) m = m.insetRing(c.red, 3.dp, 12.dp)
    m = when {
        on -> m.outlineRing(c.ink, 3.dp, 15.dp, 3.dp)
        dep -> m.outlineRing(c.mute, 2.dp, 15.dp, 3.dp)
        else -> m
    }
    Box(
        m.semantics {
            contentDescription = "${node.name}，${LearnModel.statusLabel(node)}"
            this.selected = on
        }.clickable(onClick = onClick).padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            node.name,
            color = ink,
            fontSize = 16.sp,
            fontWeight = if (lv >= 3) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CourseCard(card: LearnCard, c: LearnColors, onTopic: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 132.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(c.paper)
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                card.name,
                color = c.ink,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                card.kind,
                color = c.mute,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .height(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.sel)
                    .clickable(onClick = onTopic)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("看原筆跡", color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }
        for (row in card.rows) {
            Box(Modifier.fillMaxWidth().padding(top = 10.dp).height(1.dp).background(c.divider))
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Text(
                    row.text,
                    color = c.ink,
                    fontSize = 17.sp,
                    lineHeight = 26.sp,
                    modifier = Modifier.weight(1f),
                )
                if (row.label.isNotBlank()) {
                    Spacer(Modifier.width(16.dp))
                    Text(
                        row.label,
                        color = if (row.warn) c.red else c.mute,
                        fontSize = 16.sp,
                        maxLines = 1,
                    )
                }
            }
        }
        if (card.then.isNotBlank()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
            Text(
                card.then,
                color = c.ink,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 26.sp,
                modifier = Modifier.padding(top = 11.dp),
            )
        }
        if (card.ways.isNotBlank()) {
            Text(
                card.ways,
                color = c.mute,
                fontSize = 16.sp,
                lineHeight = 24.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

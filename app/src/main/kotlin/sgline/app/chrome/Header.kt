package sgline.app.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sgline.app.design.LocalSGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineSpacing
import sgline.app.design.sgClickable

/** 固定第一行。窄分屏允許捲動，不壓縮相鄰按鈕的命中範圍。 */
@Composable
fun Header(title: String, number: Int, count: Int, onAction: (String) -> Unit) {
    val palette = LocalSGlineColors.current
    BoxWithConstraints(Modifier.fillMaxWidth().height(headerHeight).background(palette.bar)) {
        val compact = maxWidth < 420.dp
        val button = SGlineSpacing.touch
        val scroll = rememberScrollState()
        val minWidth = 360.dp
        Row(
            Modifier
                .then(if (maxWidth < minWidth) Modifier.horizontalScroll(scroll) else Modifier)
                .width(maxOf(minWidth, maxWidth))
                .height(headerHeight)
                .padding(horizontal = if (compact) SGlineSpacing.xs else SGlineSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeIconButton(
                icon = SGlineIcons.Menu,
                description = "側欄",
                onClick = { onAction("menu") },
                palette = palette,
                width = button,
            )
            Box(
                Modifier.weight(1f).height(button).clip(MaterialTheme.shapes.small)
                    .sgClickable(onClickLabel = "標題選項") { onAction("title") }
                    .padding(horizontal = if (compact) SGlineSpacing.xs else SGlineSpacing.sm),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = title.ifBlank { "未命名" },
                    color = if (title.isBlank()) palette.mute else palette.ink,
                    style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ChromeIconButton(
                icon = SGlineIcons.ChevronLeft,
                description = "上一頁",
                onClick = { onAction("prev") },
                palette = palette,
                width = button,
                iconSize = 20.dp,
                tint = palette.mute,
                enabled = number > 1,
            )
            Text(
                text = "$number / $count",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = palette.mute,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = if (compact) 64.dp else 136.dp)
                    .clearAndSetSemantics { contentDescription = "第 $number 頁，共 $count 頁" },
            )
            val atEnd = number >= count
            ChromeIconButton(
                icon = if (atEnd) SGlineIcons.PageAdd else SGlineIcons.ChevronRight,
                description = if (atEnd) "新增一頁" else "下一頁",
                onClick = { onAction("next") },
                palette = palette,
                width = button,
                iconSize = 20.dp,
                tint = if (atEnd) palette.ink else palette.mute,
            )
            ChromeIconButton(
                icon = SGlineIcons.Transfer,
                description = "傳到電腦",
                onClick = { onAction("transfer") },
                palette = palette,
                width = button,
            )
            ChromeIconButton(
                icon = SGlineIcons.More,
                description = "更多",
                onClick = { onAction("more") },
                palette = palette,
                width = button,
            )
        }
    }
}

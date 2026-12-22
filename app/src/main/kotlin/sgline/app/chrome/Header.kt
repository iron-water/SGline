package sgline.app.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 頂欄（依《總設計》畫面 02）：側欄、標題、上一頁、頁碼、下一頁、傳到電腦、更多。
 * 平常不顯示狀態；沒有底色以外的裝飾，也不浮動。窄視窗時按鈕與字級整體縮一級。
 *
 * onAction 依次回報：
 * * `menu` 側欄　`title` 標題　`prev` 上一頁　`next` 下一頁　`transfer` 傳到電腦　`more` 更多
 *
 * [number] 是目前頁碼（1 起），[count] 是總頁數；首頁會停用上一頁。
 * 下一頁永遠可用：在最後一頁（[number] >= [count]）時換成「新增一頁」圖示並以「新增一頁」為語義，
 * 仍回報 `next`，由總控自動追加新頁。
 */
@Composable
fun Header(title: String, number: Int, count: Int, onAction: (String) -> Unit) {
    val palette = chromePalette()
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().background(palette.bar)) {
        val dense = maxWidth < 420.dp
        val rowHeight = if (dense) 48.dp else 52.dp
        val buttonWidth = if (dense) 44.dp else 52.dp
        val buttonHeight = if (dense) 44.dp else 48.dp
        val iconSize = if (dense) 22.dp else 24.dp
        val stepWidth = if (dense) 30.dp else 36.dp
        val stepIcon = if (dense) 18.dp else 20.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(rowHeight)
                .padding(horizontal = if (dense) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChromeIconButton(
                icon = ChromeIcons.Menu,
                description = "側欄",
                onClick = { onAction("menu") },
                palette = palette,
                width = buttonWidth,
                height = buttonHeight,
                iconSize = iconSize,
            )
            val blank = title.isBlank()
            val shown = if (blank) "未命名" else title
            Text(
                text = shown,
                color = if (blank) palette.mute else palette.ink,
                fontSize = if (dense) 16.sp else 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (dense) 2.dp else 8.dp, end = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClickLabel = "標題選項") { onAction("title") }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
            ChromeIconButton(
                icon = ChromeIcons.ChevronLeft,
                description = "上一頁",
                onClick = { onAction("prev") },
                palette = palette,
                width = stepWidth,
                height = buttonHeight,
                iconSize = stepIcon,
                tint = palette.mute,
                enabled = number > 1,
            )
            Text(
                text = "$number / $count",
                style = LocalTextStyle.current.copy(
                    color = palette.mute,
                    fontSize = if (dense) 14.sp else 16.sp,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
                modifier = Modifier
                    .padding(horizontal = if (dense) 1.dp else 4.dp)
                    .clearAndSetSemantics { contentDescription = "第 $number 頁，共 $count 頁" },
            )
            val atEnd = number >= count
            ChromeIconButton(
                icon = if (atEnd) ChromeIcons.PageAdd else ChromeIcons.ChevronRight,
                description = if (atEnd) "新增一頁" else "下一頁",
                onClick = { onAction("next") },
                palette = palette,
                width = stepWidth,
                height = buttonHeight,
                iconSize = stepIcon,
                tint = if (atEnd) palette.ink else palette.mute,
            )
            ChromeIconButton(
                icon = ChromeIcons.Transfer,
                description = "傳到電腦",
                onClick = { onAction("transfer") },
                palette = palette,
                width = buttonWidth,
                height = buttonHeight,
                iconSize = iconSize,
            )
            ChromeIconButton(
                icon = ChromeIcons.More,
                description = "更多",
                onClick = { onAction("more") },
                palette = palette,
                width = buttonWidth,
                height = buttonHeight,
                iconSize = iconSize,
            )
        }
    }
}

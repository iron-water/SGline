package sgline.app.chrome

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import sgline.scene.Brush

/**
 * 工具條與頂欄共用的小按鈕：52 左右的圓角方塊、Material3 水波、無障礙中文語義。
 * [selected] 為 null 時是普通按鈕；true／false 時是可選取工具，選中會加上畫面 02 的墨色外框。
 */
@Composable
internal fun ChromeIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    palette: ChromePalette,
    modifier: Modifier = Modifier,
    width: Dp = 52.dp,
    height: Dp = 48.dp,
    iconSize: Dp = 24.dp,
    tint: Color = palette.ink,
    enabled: Boolean = true,
    selected: Boolean? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    val content = if (enabled) tint else tint.copy(alpha = 0.35f)
    val interaction = if (selected == null) {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    } else if (selected) {
        Modifier
            .background(palette.slot)
            .border(2.dp, palette.slotline, shape)
            .selectable(selected = true, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    } else {
        Modifier.selectable(selected = false, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    }
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(shape)
            .then(interaction)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = content, modifier = Modifier.size(iconSize))
    }
}

@Composable
internal fun ToolDivider(vertical: Boolean, palette: ChromePalette, m: ToolMetrics) {
    Box(
        Modifier
            .size(width = if (vertical) m.divider else 1.dp, height = if (vertical) 1.dp else m.divider)
            .background(palette.line, RoundedCornerShape(1.dp)),
    )
}

/**
 * 以真實顏色與毫米粗細畫出一筆樣本（24×20 視框，對應畫面 02 的 42×35 dp）。
 * 筆的樣本寬度 = 1 + 1.6×毫米；螢光筆是 3 + 毫米的平頭粗線。
 */
@Composable
internal fun PenSample(color: Color, widthMm: Float, highlight: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val k = minOf(size.width / 24f, size.height / 20f)
        val left = (size.width - 24f * k) / 2f
        val top = (size.height - 20f * k) / 2f
        val units = (if (highlight) 3f + widthMm else 1f + widthMm * 1.6f).coerceAtLeast(1f)
        val path = Path()
        if (highlight) {
            path.moveTo(left + 6f * k, top + 10f * k)
            path.lineTo(left + 18f * k, top + 10f * k)
        } else {
            path.moveTo(left + 1f * k, top + 13f * k)
            path.relativeCubicTo(2.6f * k, -6.6f * k, 5.4f * k, -7.6f * k, 5.8f * k, -4.2f * k)
            path.relativeCubicTo(0.4f * k, 3.4f * k, -1.6f * k, 6.4f * k, 0.8f * k, 6f * k)
            path.relativeCubicTo(2.4f * k, -0.4f * k, 3.6f * k, -6.4f * k, 5.6f * k, -6.2f * k)
            path.relativeCubicTo(2f * k, 0.2f * k, -0.2f * k, 5.4f * k, 2f * k, 5.4f * k)
            path.relativeCubicTo(2.2f * k, 0f, 3.2f * k, -2f * k, 4.6f * k, -3.6f * k)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = units * k, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun PenButton(
    slot: PenSlot,
    brush: Brush,
    selected: Boolean,
    palette: ChromePalette,
    m: ToolMetrics,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val color = if (selected) {
        Color(brush.color)
    } else {
        when (slot) {
            PenSlot.BLACK -> palette.ink
            PenSlot.BLUE -> palette.blue
            PenSlot.RED -> palette.red
            PenSlot.HIGHLIGHT -> palette.highlight
        }
    }
    val widthMm = if (selected) {
        brush.width
    } else {
        when (slot) {
            PenSlot.BLACK -> 0.5f
            PenSlot.BLUE -> 0.5f
            PenSlot.RED -> 0.7f
            PenSlot.HIGHLIGHT -> 4f
        }
    }
    val highlight = slot == PenSlot.HIGHLIGHT
    Box(
        modifier = Modifier
            .size(m.button)
            .clip(shape)
            .then(
                if (selected) Modifier.background(palette.slot).border(2.dp, palette.slotline, shape) else Modifier,
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = slot.label },
        contentAlignment = Alignment.Center,
    ) {
        PenSample(
            color = color,
            widthMm = widthMm,
            highlight = highlight,
            modifier = Modifier.size(m.penWidth, m.penHeight),
        )
    }
}

/** 四支筆一組，選中那支用真實的顏色與粗細畫樣本，其餘維持各自的墨色。 */
@Composable
internal fun PenGroup(
    brush: Brush,
    palette: ChromePalette,
    m: ToolMetrics,
    vertical: Boolean,
    onAction: (String) -> Unit,
) {
    val current = penSlot(brush)
    if (vertical) {
        Column(
            modifier = Modifier.selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(m.gap),
        ) {
            for (slot in PenSlot.entries) {
                PenButton(slot, brush, slot == current, palette, m) { onAction(slot.action) }
            }
        }
    } else {
        Row(
            modifier = Modifier.selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(m.gap),
        ) {
            for (slot in PenSlot.entries) {
                PenButton(slot, brush, slot == current, palette, m) { onAction(slot.action) }
            }
        }
    }
}

/**
 * 「問」與旁邊的小箭頭常在。[ready] 在停筆後加深按鈕底色。
 * 兩種狀態都仍然按得下去（總控決定收到 ask 後怎麼處理），ready 只改變視覺與無障礙狀態描述。
 */
@Composable
internal fun AskGroup(
    vertical: Boolean,
    ready: Boolean,
    palette: ChromePalette,
    m: ToolMetrics,
    onAction: (String) -> Unit,
) {
    val container by animateColorAsState(
        targetValue = if (ready) palette.ink else palette.ink.copy(alpha = 0.16f),
        label = "askContainer",
    )
    val content by animateColorAsState(
        targetValue = if (ready) palette.slot else palette.ink,
        label = "askContent",
    )
    val iconSize = m.button * 0.42f
    if (vertical) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            AskButton(
                width = m.button,
                height = m.button,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 6.dp, bottomStart = 6.dp),
                container = container,
                content = content,
                font = m.askFont,
                ready = ready,
            ) { onAction("ask") }
            AskOptionsButton(
                width = m.button,
                height = m.askArrowHeight,
                shape = RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomEnd = 16.dp, bottomStart = 16.dp),
                container = container,
                content = content,
                iconSize = iconSize,
            ) { onAction("askOptions") }
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            AskButton(
                width = m.askWidth,
                height = m.button,
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 6.dp, bottomEnd = 6.dp, bottomStart = 16.dp),
                container = container,
                content = content,
                font = m.askFont,
                ready = ready,
            ) { onAction("ask") }
            AskOptionsButton(
                width = m.askArrowWidth,
                height = m.button,
                shape = RoundedCornerShape(topStart = 6.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 6.dp),
                container = container,
                content = content,
                iconSize = iconSize,
            ) { onAction("askOptions") }
        }
    }
}

@Composable
private fun AskButton(
    width: Dp,
    height: Dp,
    shape: Shape,
    container: Color,
    content: Color,
    font: TextUnit,
    ready: Boolean,
    onAsk: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(container)
            .clickable(role = Role.Button, onClick = onAsk)
            .semantics {
                contentDescription = "問 AI"
                stateDescription = if (ready) "可以提問" else "停筆後可問"
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "問",
            color = content,
            fontSize = font,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

@Composable
private fun AskOptionsButton(
    width: Dp,
    height: Dp,
    shape: Shape,
    container: Color,
    content: Color,
    iconSize: Dp,
    onOptions: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(container)
            .clickable(role = Role.Button, onClick = onOptions)
            .semantics { contentDescription = "AI 設定" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = ChromeIcons.ChevronDown,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(iconSize),
        )
    }
}

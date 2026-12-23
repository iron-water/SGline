package sgline.app.chrome

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import sgline.app.design.SGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineMotion
import sgline.app.design.sgClickable
import sgline.app.design.sgSelectable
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
    palette: SGlineColors,
    modifier: Modifier = Modifier,
    width: Dp = 52.dp,
    height: Dp = 48.dp,
    iconSize: Dp = 24.dp,
    tint: Color = palette.ink,
    enabled: Boolean = true,
    selected: Boolean? = null,
) {
    val shape = MaterialTheme.shapes.medium
    val content = if (enabled) tint else tint.copy(alpha = 0.35f)
    val interaction = if (selected == null) {
        Modifier.sgClickable(enabled = enabled, onClick = onClick)
    } else if (selected) {
        Modifier
            .background(palette.paper)
            .border(2.dp, palette.ink, shape)
            .sgSelectable(selected = true, enabled = enabled, onClick = onClick)
    } else {
        Modifier.sgSelectable(selected = false, enabled = enabled, onClick = onClick)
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
internal fun ToolDivider(vertical: Boolean, palette: SGlineColors, m: ToolMetrics) {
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
    val path = remember(highlight) { SGlineIcons.penSample(highlight, halfLength = 6f) }
    Canvas(modifier) {
        val k = minOf(size.width / 24f, size.height / 20f)
        val units = (if (highlight) 3f + widthMm else 1f + widthMm * 1.6f).coerceAtLeast(1f)
        withTransform({
            translate(size.width / 2f, size.height / 2f)
            scale(k, k, Offset.Zero)
        }) {
            drawPath(path, color, style = Stroke(width = units, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun PenButton(
    slot: PenSlot,
    brush: Brush,
    selected: Boolean,
    palette: SGlineColors,
    m: ToolMetrics,
    onClick: () -> Unit,
) {
    val ui = LocalUiLanguage.current
    val shape = MaterialTheme.shapes.medium
    val color = when (slot) {
        PenSlot.BLACK -> if (selected && brush.color != InkColors.BLACK) Color(brush.color) else palette.ink
        PenSlot.BLUE -> palette.blue
        PenSlot.RED -> palette.red
        PenSlot.HIGHLIGHT -> palette.highlight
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
                if (selected) Modifier.background(palette.paper).border(2.dp, palette.ink, shape) else Modifier,
            )
            .sgSelectable(selected = selected, onClick = onClick)
            .semantics { contentDescription = slot.label(ui) },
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
    palette: SGlineColors,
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
    palette: SGlineColors,
    m: ToolMetrics,
    onAction: (String) -> Unit,
) {
    val container by animateColorAsState(
        targetValue = if (ready) palette.ink else palette.ink.copy(alpha = 0.16f),
        animationSpec = SGlineMotion.tween(SGlineMotion.Fast),
        label = "askContainer",
    )
    val content by animateColorAsState(
        targetValue = if (ready) palette.paper else palette.ink,
        animationSpec = SGlineMotion.tween(SGlineMotion.Fast),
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
    val ui = LocalUiLanguage.current
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(container)
            .sgClickable(onClick = onAsk)
            .semantics {
                contentDescription = ui.askAi
                stateDescription = if (ready) ui.askReady else ui.pauseToAsk
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = ui.ask,
            color = content,
            style = MaterialTheme.typography.titleLarge,
            fontSize = if (ui.ask.length > 1) font * .76f else font,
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
    val ui = LocalUiLanguage.current
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(container)
            .sgClickable(onClick = onOptions)
            .semantics { contentDescription = ui.aiSettings },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = SGlineIcons.ChevronDown,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(iconSize),
        )
    }
}

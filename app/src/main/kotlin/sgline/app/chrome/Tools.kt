package sgline.app.chrome

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.withTimeoutOrNull
import sgline.app.design.LocalSGlineColors
import sgline.app.design.SGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.sgPress
import sgline.scene.Brush
import sgline.scene.Tool

/**
 * 工具條（依《總設計》畫面 02）：復原、重做、四支筆、橡皮、套索、插入，最後是常駐的「問」。
 *
 * [vertical] = true 時是橫屏左側的豎排（總控在橫屏版面呼叫）；false 是豎屏頂部橫排。
 * 工具本身不浮動：頂欄之下、紙之上各佔一行。窄視窗時按鈕縮一級、工具區可捲動，「問」永遠釘在末端。
 * 筆按真實的顏色與毫米粗細畫樣本；[ready] 表示停筆可問（只影響「問」的視覺與無障礙狀態）。
 *
 * onAction 回報：`undo` `redo` `black` `blue` `red` `highlight` `erase` `lasso` `insert` `ask` `askOptions`。
 * 按著「復原」拖動則進入倒帶，鬆手用 [onRewind] 交出相對步數（負數是回到過去，正數是重做）。
 */
@Composable
fun Tools(brush: Brush, vertical: Boolean, ready: Boolean, onAction: (String) -> Unit, onRewind: (Int) -> Unit) {
    val palette = LocalSGlineColors.current
    if (vertical) {
        VerticalTools(brush, ready, palette, onAction, onRewind)
    } else {
        HorizontalTools(brush, ready, palette, onAction, onRewind)
    }
}

@Composable
private fun HorizontalTools(
    brush: Brush,
    ready: Boolean,
    palette: SGlineColors,
    onAction: (String) -> Unit,
    onRewind: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.background(palette.bar)) {
        val m = toolMetrics(horizontalButtonSize(maxWidth), vertical = false)
        val bounded = constraints.hasBoundedWidth
        val scroll = rememberScrollState()
        Row(
            modifier = Modifier
                .then(if (bounded) Modifier.fillMaxWidth() else Modifier)
                .height(m.barThickness)
                .padding(horizontal = m.padH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(m.gap),
        ) {
            Row(
                modifier = (if (bounded) Modifier.weight(1f) else Modifier).horizontalScroll(scroll),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(m.gap),
            ) {
                ToolItems(brush, palette, m, vertical = false, onAction = onAction, onRewind = onRewind)
            }
            AskGroup(vertical = false, ready = ready, palette = palette, m = m, onAction = onAction)
        }
    }
}

@Composable
private fun VerticalTools(
    brush: Brush,
    ready: Boolean,
    palette: SGlineColors,
    onAction: (String) -> Unit,
    onRewind: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.background(palette.bar)) {
        val m = toolMetrics(verticalButtonSize(maxHeight), vertical = true)
        val bounded = constraints.hasBoundedHeight
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .then(if (bounded) Modifier.fillMaxHeight() else Modifier)
                .width(m.railWidth)
                .padding(top = 4.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(m.gap),
        ) {
            Column(
                modifier = (if (bounded) Modifier.weight(1f) else Modifier)
                    .verticalScroll(scroll)
                    .padding(horizontal = m.padH),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(m.gap),
            ) {
                ToolItems(brush, palette, m, vertical = true, onAction = onAction, onRewind = onRewind)
            }
            AskGroup(vertical = true, ready = ready, palette = palette, m = m, onAction = onAction)
        }
    }
}

@Composable
private fun ToolItems(
    brush: Brush,
    palette: SGlineColors,
    m: ToolMetrics,
    vertical: Boolean,
    onAction: (String) -> Unit,
    onRewind: (Int) -> Unit,
) {
    val ui = LocalUiLanguage.current
    UndoButton(vertical, palette, m, onAction, onRewind)
    ChromeIconButton(
        icon = SGlineIcons.Redo,
        description = ui.redo,
        onClick = { onAction("redo") },
        palette = palette,
        width = m.button,
        height = m.button,
        iconSize = m.icon,
    )
    ToolDivider(vertical, palette, m)
    PenGroup(brush, palette, m, vertical, onAction)
    ToolDivider(vertical, palette, m)
    ChromeIconButton(
        icon = SGlineIcons.Eraser,
        description = ui.eraser,
        onClick = { onAction("erase") },
        palette = palette,
        width = m.button,
        height = m.button,
        iconSize = m.icon,
        selected = brush.tool == Tool.ERASER || brush.tool == Tool.PARTIAL,
    )
    ChromeIconButton(
        icon = SGlineIcons.Lasso,
        description = ui.lasso,
        onClick = { onAction("lasso") },
        palette = palette,
        width = m.button,
        height = m.button,
        iconSize = m.icon,
        selected = brush.tool == Tool.LASSO,
    )
    ChromeIconButton(
        icon = SGlineIcons.Plus,
        description = ui.insert,
        onClick = { onAction("insert") },
        palette = palette,
        width = m.button,
        height = m.button,
        iconSize = m.icon,
    )
}

/**
 * 復原：點一下回報 `undo`；按住越過長按門檻後進入倒帶，拖動位置換算成相對步數，
 * 拖動中顯示「倒回 n 步／重做 n 步」提示，鬆手才提交；按住沒拖動則仍視為一次 undo。
 */
@Composable
private fun UndoButton(
    vertical: Boolean,
    palette: SGlineColors,
    m: ToolMetrics,
    onAction: (String) -> Unit,
    onRewind: (Int) -> Unit,
) {
    val ui = LocalUiLanguage.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val stepPx = with(density) { REWIND_STEP_DP.dp.toPx() }
    val currentAction by rememberUpdatedState(onAction)
    val currentRewind by rememberUpdatedState(onRewind)
    var pressed by remember { mutableStateOf(false) }
    var rewind by remember { mutableStateOf<Int?>(null) }
    Box {
        Box(
            modifier = Modifier
                .size(m.button)
                .clip(MaterialTheme.shapes.medium)
                .background(if (pressed || rewind != null) palette.line.copy(alpha = 0.5f) else Color.Transparent)
                .pointerInput(vertical, stepPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressed = true
                        var cancelled = false
                        var released = false
                        val beforeTimeout = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed) {
                                    released = true
                                    break
                                }
                                // 先移開（例如想捲動工具列）就不算長按，讓外層捲動接手。
                                if (change.isConsumed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    cancelled = true
                                    break
                                }
                            }
                        }
                        if (beforeTimeout != null) {
                            pressed = false
                            if (released && !cancelled) currentAction("undo")
                            return@awaitEachGesture
                        }
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        rewind = 0
                        var last = 0
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                change?.consume()
                                break
                            }
                            change.consume()
                            val steps = rewindSteps(
                                dxPx = change.position.x - down.position.x,
                                dyPx = change.position.y - down.position.y,
                                vertical = vertical,
                                stepPx = stepPx,
                            )
                            if (steps != last) {
                                last = steps
                                rewind = steps
                                if (steps != 0) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                        pressed = false
                        rewind = null
                        if (last != 0) currentRewind(last) else currentAction("undo")
                    }
                }
                .sgPress(pressed)
                .semantics {
                    contentDescription = ui.undoHint
                    role = Role.Button
                    onClick(label = ui.undo) {
                        currentAction("undo")
                        true
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = SGlineIcons.Undo,
                contentDescription = null,
                tint = palette.ink,
                modifier = Modifier.size(m.icon),
            )
            val steps = rewind
            if (steps != null) {
                Popup(
                    popupPositionProvider = remember(vertical) { RewindTipPosition(vertical) },
                    properties = PopupProperties(focusable = false, clippingEnabled = false),
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.ink,
                        contentColor = palette.bar,
                        shadowElevation = 4.dp,
                    ) {
                        Text(
                            text = rewindLabel(steps, ui),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 倒帶提示貼在按鈕旁：橫排時在上方，豎排時在右側。 */
private class RewindTipPosition(private val vertical: Boolean) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val gap = 8
        val width = anchorBounds.right - anchorBounds.left
        val height = anchorBounds.bottom - anchorBounds.top
        return if (vertical) {
            IntOffset(
                x = (anchorBounds.right + gap)
                    .coerceAtMost(windowSize.width - popupContentSize.width)
                    .coerceAtLeast(0),
                y = (anchorBounds.top + height / 2 - popupContentSize.height / 2)
                    .coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
            )
        } else {
            IntOffset(
                x = (anchorBounds.left + width / 2 - popupContentSize.width / 2)
                    .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                y = (anchorBounds.top - popupContentSize.height - gap).coerceAtLeast(0),
            )
        }
    }
}

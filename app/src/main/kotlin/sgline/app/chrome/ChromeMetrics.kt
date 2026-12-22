package sgline.app.chrome

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** 按住「復原」拖動時，每走 24 dp 算一步。 */
internal const val REWIND_STEP_DP = 24f

/**
 * 相對倒帶步數：看工具條方向的位移（工具列豎放時看上下，否則看左右）。
 * 往左／往上（負方向）回到過去，回報負數；往右／往下是重做，回報正數。
 */
internal fun rewindSteps(dxPx: Float, dyPx: Float, vertical: Boolean, stepPx: Float): Int {
    if (stepPx <= 0f || !dxPx.isFinite() || !dyPx.isFinite()) return 0
    val travel = if (vertical) dyPx else dxPx
    return (travel / stepPx).roundToInt()
}

/** 倒帶提示文字（鬆手提交前的預覽）。 */
internal fun rewindLabel(steps: Int): String = when {
    steps < 0 -> "倒回 ${-steps} 步"
    steps > 0 -> "重做 $steps 步"
    else -> "拖動倒帶"
}

/** 橫向工具列的按鈕邊長：平板（≥760 dp）用畫面 02 的 52 dp，越窄越小。 */
internal fun horizontalButtonSize(available: Dp): Dp = when {
    available >= 760.dp -> 52.dp
    available >= 560.dp -> 48.dp
    available >= 400.dp -> 44.dp
    else -> 40.dp
}

/** 豎向工具列（橫屏左側）的按鈕邊長：隨可用高度縮小。 */
internal fun verticalButtonSize(available: Dp): Dp = when {
    available >= 720.dp -> 52.dp
    available >= 560.dp -> 48.dp
    available >= 440.dp -> 44.dp
    else -> 40.dp
}

/** 由按鈕邊長推出的整組尺寸，以畫面 02 的 52 dp 為基準等比縮放。 */
internal data class ToolMetrics(
    val button: Dp,
    val icon: Dp,
    val gap: Dp,
    val penWidth: Dp,
    val penHeight: Dp,
    val askWidth: Dp,
    val askArrowWidth: Dp,
    val askArrowHeight: Dp,
    val askFont: TextUnit,
    val divider: Dp,
    val padH: Dp,
    val barThickness: Dp,
    val railWidth: Dp,
)

internal fun toolMetrics(button: Dp, vertical: Boolean): ToolMetrics {
    val k = button / 52.dp
    return ToolMetrics(
        button = button,
        icon = button * 0.5f,
        gap = if (k >= 0.9f) 4.dp else 2.dp,
        penWidth = (42f * k).dp,
        penHeight = (35f * k).dp,
        askWidth = (84f * k).dp,
        askArrowWidth = (44f * k).dp,
        askArrowHeight = (30f * k).dp,
        askFont = (21f * k).coerceAtLeast(16f).sp,
        divider = (32f * k).dp,
        padH = if (vertical) 8.dp else if (k >= 0.9f) 12.dp else 6.dp,
        barThickness = button + 8.dp,
        railWidth = button + 16.dp,
    )
}

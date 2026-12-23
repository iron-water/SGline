package sgline.app.chrome

import sgline.app.i18n.UiLanguage
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import sgline.app.design.SGlineSpacing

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
internal fun rewindLabel(steps: Int, ui: UiLanguage = UiLanguage.Chinese): String = when {
    steps < 0 -> ui.stepsBack(-steps)
    steps > 0 -> ui.stepsAhead(steps)
    else -> ui.rewindHelp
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

/** 視窗縮小時只縮圖樣。按鈕本身至少 48 dp，避免系統擴大觸控區後覆蓋鄰鍵。 */
internal val headerHeight = 52.dp
internal val toolbarHeight = 60.dp
internal val toolbarWidth = 68.dp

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
        button = maxOf(button, SGlineSpacing.touch),
        icon = button * 0.5f,
        gap = if (k >= 0.9f) 4.dp else 2.dp,
        penWidth = (42f * k).dp,
        penHeight = (35f * k).dp,
        askWidth = (84f * k).dp,
        askArrowWidth = SGlineSpacing.touch,
        askArrowHeight = SGlineSpacing.touch,
        askFont = (21f * k).coerceAtLeast(16f).sp,
        divider = (32f * k).dp,
        padH = if (vertical) 8.dp else if (k >= 0.9f) 12.dp else 6.dp,
        barThickness = toolbarHeight,
        railWidth = toolbarWidth,
    )
}

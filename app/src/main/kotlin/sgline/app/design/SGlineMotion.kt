package sgline.app.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring as composeSpring
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role

/**
 * 只用 Compose 的動畫時鐘。Android 的 MotionDurationScale 已跟隨 ANIMATOR_DURATION_SCALE，
 * 包含執行中改為 0 的情況。這裡不再乘一次倍率，也不以 delay 阻擋手勢或提交動作。
 */
object SGlineMotion {
    const val Fast = 140
    const val Standard = 240
    const val Slow = 360
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun <T> tween(durationMillis: Int = Standard): TweenSpec<T> =
        composeTween(durationMillis = durationMillis, easing = Emphasized)

    // Text on the departing page must be gone before text at the same position appears.
    const val Exit = 80
    fun <T> enter(): TweenSpec<T> = composeTween(durationMillis = Standard - Exit, delayMillis = Exit, easing = Emphasized)

    fun <T> spring(): SpringSpec<T> = composeSpring(dampingRatio = 0.83f, stiffness = 560f)
}

/** 在輸入節點內縮放內容，保留完整觸控範圍和原有無障礙語義。 */
@Composable
internal fun Modifier.sgPress(pressed: Boolean): Modifier {
    val scale = animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = if (pressed) SGlineMotion.tween(80) else SGlineMotion.spring(),
        label = "press",
    )
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

fun Modifier.sgClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = Role.Button,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    clickable(
        interactionSource = source,
        indication = LocalIndication.current,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = onClick,
    ).sgPress(pressed)
}

fun Modifier.sgSelectable(
    selected: Boolean,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    selectable(
        selected = selected,
        interactionSource = source,
        indication = LocalIndication.current,
        enabled = enabled,
        role = role,
        onClick = onClick,
    ).sgPress(pressed)
}

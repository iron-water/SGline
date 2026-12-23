package sgline.app.disk

import sgline.app.i18n.LocalUiLanguage
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import sgline.app.design.SGlineMotion

/**
 * 與 [Disk] 功能等價的 Material 3 選單，給沒有側鍵／懸空事件的模擬器與滑鼠用：
 * 圓盤上的每一個動作這裡都按得到，動作文案與 [DiskModel.groups] 共用同一份。
 *
 * - 條目組（問／套索／插入／橡皮／筆）直接列出圓盤第二圈的每一格，按下即 `onAction(action, 0f)`。
 * - 粗細：滑桿 0.2～1.6 mm（每階 0.05）＋「套用粗細」送出 `onAction("width", mm)`；
 *   「切換粗細」送出與圓盤短推相同的 `onAction("width", 1.0 mm)`。
 * - 復原與倒帶：滑桿 −7～+7 步＋「倒帶套用」送出 `onAction("rewind", 相對步數)`（正 = 重做、負 = 倒回）；
 *   「復原一步」送出 `onAction("undo", 0f)`。
 * - 取消（按鈕、點卡片外或系統返回）只呼叫 [onDismiss]，不送出任何動作。
 */
@Composable
fun DiskMenu(onAction: (String, Float) -> Unit, onDismiss: () -> Unit) {
    val ui = LocalUiLanguage.current
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) { entrance.animateTo(1f, SGlineMotion.tween()) }
    val scheme = MaterialTheme.colorScheme
    var widthMm by remember { mutableStateOf(DiskModel.WIDTH_DEFAULT_MM) }
    var rewindSteps by remember { mutableIntStateOf(0) }

    val backOwner = LocalOnBackPressedDispatcherOwner.current
    if (backOwner != null) {
        BackHandler(enabled = true) { onDismiss() }
    }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer { alpha = entrance.value }
                .background(scheme.scrim.copy(alpha = 0.32f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(24.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = entrance.value
                    scaleX = 0.94f + 0.06f * entrance.value
                    scaleY = scaleX
                },
            shape = MaterialTheme.shapes.extraLarge,
            color = scheme.surface,
            contentColor = scheme.onSurface,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
        ) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Text(ui.diskMenu, style = MaterialTheme.typography.titleMedium)
                Text(
                    ui.diskActions,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                DiskModel.groups(ui).filter { it.dial == DiskDial.NONE }.forEach { group ->
                    MenuDivider(scheme)
                    ChoiceSection(group, onAction)
                }
                MenuDivider(scheme)
                WidthSection(widthMm, { widthMm = DiskModel.snapWidth(it) }, onAction)
                MenuDivider(scheme)
                RewindSection(rewindSteps, { rewindSteps = it }, onAction)
                MenuDivider(scheme)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(ui.cancel) }
                }
            }
        }
    }
}

@Composable
private fun MenuDivider(scheme: ColorScheme) {
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = scheme.outlineVariant)
}

@Composable
private fun ChoiceSection(group: DiskGroup, onAction: (String, Float) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            group.title,
            modifier = Modifier.padding(bottom = 3.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        group.choices.chunked(3).forEach { row ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { choice ->
                    OutlinedButton(
                        onClick = { onAction(choice.action, 0f) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        Text(choice.label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun WidthSection(
    widthMm: Float,
    onWidthChange: (Float) -> Unit,
    onAction: (String, Float) -> Unit,
) {
    val ui = LocalUiLanguage.current
    Column(Modifier.fillMaxWidth()) {
        Text(
            ui.width,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "${DiskModel.formatMm(widthMm)} mm",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = widthMm,
            onValueChange = onWidthChange,
            valueRange = DiskModel.WIDTH_MIN_MM..DiskModel.WIDTH_MAX_MM,
            steps = DiskModel.WIDTH_SLIDER_STEPS,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { onAction(DiskAction.WIDTH, widthMm) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Text(ui.applyWidth, maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = { onAction(DiskAction.WIDTH, DiskModel.WIDTH_PRESET_MM) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Text(ui.toggleWidth, maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun RewindSection(
    steps: Int,
    onStepsChange: (Int) -> Unit,
    onAction: (String, Float) -> Unit,
) {
    val ui = LocalUiLanguage.current
    val range = DiskModel.REWIND_MENU_RANGE
    Column(Modifier.fillMaxWidth()) {
        Text(
            ui.undoAndRewind,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            DiskModel.rewindLabel(steps, ui),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = steps.toFloat(),
            onValueChange = { onStepsChange(it.roundToInt().coerceIn(-range, range)) },
            valueRange = -range.toFloat()..range.toFloat(),
            steps = range * 2 - 1,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = { onAction(DiskAction.UNDO, 0f) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Text(ui.undoOne, maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = { onAction(DiskAction.REWIND, steps.toFloat()) },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Text(ui.applyRewind, maxLines = 1, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

package sgline.app.disk

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * 筆尖圓盤（設計稿「05 圓盤試用」～「09 圓盤 倒帶」）。
 *
 * 圓盤由呼叫端（app 的接線）在「該打開的時候」掛上，這裡就是全螢幕 Box，座標用螢幕像素：
 * - [center]：圓盤打開的位置（筆尖或游標，螢幕像素）。貼近螢幕邊緣時圓盤本體往內夾，
 *   判定中心是夾過後的圓盤中心（每次繪製與指標事件都直接用當下的畫布尺寸換算）。
 * - [leftHanded]：左手模式，左右對調（只鏡射 x，文字保持正立）。
 * - [onAction]：提交的動作。動作名見 [DiskAction]；[DiskAction.WIDTH] 的值是 mm，
 *   [DiskAction.REWIND] 的值是相對步數（正 = 重做、負 = 倒回），其餘為 0f。
 * - [onDismiss]：取消（放開在中心 20 dp 內、或在右下 135° 空方向，或按系統返回）。
 *   取消不提交任何動作；提交動作後不再呼叫 [onDismiss]，由呼叫端關掉圓盤。
 *
 * 操作（與原型 `Next` 的指標流程同構）：
 * - 按一下圓盤上的方向即選該組的預設（短推）；按住往外推超過 116 dp 展開第二圈，
 *   繼續滑到目標格再放開；推回中心放開即取消。
 * - 復原旋鈕繞圈每 24° 一步；粗細旋鈕沿 245°～385° 的弧連續調整 0.2～1.6 mm。
 * - 未按下的滑鼠移動只做預覽，按一下才提交。
 *
 * 繪製全部走 Compose 的 DrawScope（底帶陰影用三層半透明弧疊出來），不碰原生 Canvas；
 * 根節點帶語義描述「筆尖圓盤」，uiautomator 的 dump 看得到它是否已掛上。
 */
@Composable
fun Disk(
    center: Offset,
    leftHanded: Boolean,
    onAction: (String, Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = diskColors()
    val density = LocalDensity.current
    val u = density.density
    val state = remember { mutableStateOf(DiskState()) }
    val currentOnAction by rememberUpdatedState(onAction)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val styles = remember(density) {
        DiskTextStyles(
            group = TextStyle(fontSize = with(density) { 24.dp.toSp() }, fontWeight = FontWeight.Bold),
            item = TextStyle(fontSize = with(density) { 16.dp.toSp() }, fontWeight = FontWeight.Medium),
            centerName = TextStyle(fontSize = with(density) { 16.dp.toSp() }, fontWeight = FontWeight.Bold),
            centerSub = TextStyle(fontSize = with(density) { 13.dp.toSp() }),
        )
    }
    val paths = remember { DiskPaths() }
    val measurer = rememberTextMeasurer()

    val backOwner = LocalOnBackPressedDispatcherOwner.current
    if (backOwner != null) {
        BackHandler(enabled = true) { currentOnDismiss() }
    }

    Box(
        Modifier
            .fillMaxSize()
            .semantics { contentDescription = "筆尖圓盤" },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(center, leftHanded) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.pressed }
                                ?: event.changes.firstOrNull()
                                ?: continue
                            val c = clampedCenter(center, size.width.toFloat(), size.height.toFloat(), DiskModel.SCREEN_MARGIN * u)
                            val dx = (change.position.x - c.x) / u
                            val dy = (change.position.y - c.y) / u
                            when (event.type) {
                                PointerEventType.Press -> {
                                    state.value = DiskModel.point(state.value, dx, dy, leftHanded)
                                    change.consume()
                                }
                                PointerEventType.Move -> {
                                    state.value = DiskModel.point(state.value, dx, dy, leftHanded)
                                    change.consume()
                                }
                                PointerEventType.Release -> {
                                    val outcome = DiskModel.release(state.value, dx, dy, leftHanded)
                                    state.value = DiskState()
                                    change.consume()
                                    when (outcome) {
                                        is DiskOutcome.Commit -> currentOnAction(outcome.action, outcome.value)
                                        DiskOutcome.Cancel -> currentOnDismiss()
                                    }
                                }
                                PointerEventType.Exit -> if (!change.pressed) state.value = DiskState()
                                else -> Unit
                            }
                        }
                    }
                },
        ) {
            val c = clampedCenter(center, size.width, size.height, DiskModel.SCREEN_MARGIN * u)
            drawDisk(
                state = state.value,
                center = c,
                leftHanded = leftHanded,
                colors = colors,
                paths = paths,
                measurer = measurer,
                styles = styles,
                u = u,
            )
        }
    }
}

// ---- 繪製 ----

private class DiskTextStyles(
    val group: TextStyle,
    val item: TextStyle,
    val centerName: TextStyle,
    val centerSub: TextStyle,
)

/** 原型的 SVG 圖示路徑（座標同原型：鉛筆以原點為中心，其餘在 24×24 方格）。 */
private class DiskPaths {
    val pen: Path = parse("M-11 3c2.6-6.6 5.4-7.6 5.8-4.2s-1.6 6.4.8 6 3.6-6.4 5.6-6.2-.2 5.4 2 5.4 3.2-2 4.6-3.6")
    val flat: Path = parse("M-10 0H10")
    val eraser: Path = parse("M9.500 19.500 4 14 14 4l6 6-9.500 9.500zM9 9l6 6M9.500 19.500H20")
    val lasso: Path = parse("M12 4.500c5 0 8.500 2.200 8.500 5s-3.500 5-8.500 5-8.500-2.200-8.500-5 3.500-5 8.500-5zM7 14c-2.200.8-2.400 3.200-.3 3.400s2 2.200.3 3.100")
    val undo: Path = parse("M8 5 4 9l4 4M4 9h10a5 5 0 0 1 0 10H9")
    val taper: Path = parse("M3 12.600C8 10.500 14 8.500 21 6.500V18C14 16 8 14.200 3 13.400Z")
    val plus: Path = parse("M12 5v14M5 12h14")

    private fun parse(data: String): Path = PathParser().parsePathString(data).toPath()
}

/** 螢幕邊緣內縮後的圓盤中心（px）。畫布尺寸尚未量到時退回原點。 */
private fun clampedCenter(center: Offset, width: Float, height: Float, margin: Float): Offset {
    if (width <= 0f || height <= 0f) return center
    return Offset(DiskModel.clampAxis(center.x, width, margin), DiskModel.clampAxis(center.y, height, margin))
}

private fun displayAngle(angle: Float, leftHanded: Boolean): Float {
    val normalized = ((angle % 360f) + 360f) % 360f
    return if (leftHanded) (360f - normalized) % 360f else normalized
}

/** 羅盤角（0° 正上、順時針）轉成相對原點的位移；半徑已含 px。 */
private fun polar(angleDeg: Float, radius: Float): Offset {
    val a = Math.toRadians(angleDeg.toDouble())
    return Offset((sin(a) * radius).toFloat(), (-cos(a) * radius).toFloat())
}

/** 底帶柔邊的三層（外擴 dp 與陰影濃度比例），取代原型 SVG 的 drop-shadow(0 4 14)。 */
private val SHADOW_PASSES = listOf(18f to 0.20f, 11f to 0.35f, 5f to 0.55f)

private fun DrawScope.drawDisk(
    state: DiskState,
    center: Offset,
    leftHanded: Boolean,
    colors: DiskColors,
    paths: DiskPaths,
    measurer: TextMeasurer,
    styles: DiskTextStyles,
    u: Float,
) {
    val group = DiskModel.groupOf(state)
    val expanded = state.level == 2 && group != null
    val plain = group != null && (group.id == "pen" || group.dial == DiskDial.WIDTH)
    val lit = if (group == null || plain) null else colors.paper
    val hotFill = if (plain) colors.sel else colors.ink

    withTransform({ translate(center.x, center.y) }) {
        val inner = DiskModel.INNER_RADIUS * u
        val hot = DiskModel.HOT_BAND * u
        val outer = DiskModel.OUTER_RADIUS * u

        // 底帶（含柔邊）
        drawPaperBands(group, expanded, leftHanded, colors, u)

        // 第二圈：熱區、旋鈕與條目
        if (group != null && state.level == 2) {
            drawSecondRing(state, group, leftHanded, hotFill, lit, colors, paths, measurer, styles, u)
        }

        // 第一圈：熱區
        if (group != null) {
            arcStroke(
                radius = inner,
                start = displayAngle(group.angle, leftHanded) - DiskModel.HOT_HALF_ANGLE,
                sweep = DiskModel.HOT_HALF_ANGLE * 2f,
                color = hotFill,
                width = hot,
            )
        }
        // 第一圈：圖標與文字（第二圈展開時，未選中的組淡到 0.28）
        DiskModel.groups.forEachIndexed { index, spec ->
            val selected = state.groupIndex == index
            val p = polar(displayAngle(spec.angle, leftHanded), inner)
            val alpha = if (expanded && !selected) 0.28f else 1f
            val base = if (selected && lit != null) lit else colors.ink
            val color = base.copy(alpha = base.alpha * alpha)
            when (spec.id) {
                "ask" -> drawCenteredText(measurer, "問", p, color, styles.group)
                "pick" -> drawIcon(paths.lasso, p, 1.12f, color, 1.75f, u, fill = false)
                "insert" -> drawIcon(paths.plus, p, 1.12f, color, 1.75f, u, fill = false)
                "eraser" -> drawIcon(paths.eraser, p, 1.12f, color, 1.75f, u, fill = false)
                "undo" -> drawIcon(paths.undo, p, 1.12f, color, 1.75f, u, fill = false)
                "pen" -> drawPenGlyph(paths, DiskAction.BLACK, p, 1.5f, colors, u, alpha)
                "width" -> drawIcon(paths.taper, p, 1.12f, color, 0f, u, fill = true)
            }
        }

        // 中央圓與文字
        drawCircle(colors.paper, radius = DiskModel.CENTER_RADIUS * u)
        val label = DiskModel.centerLabel(state)
        val sub = DiskModel.centerSub(state)
        drawCenteredText(
            measurer,
            label,
            Offset(0f, if (sub.isEmpty()) 0f else -5f * u),
            colors.ink,
            styles.centerName,
        )
        if (sub.isNotEmpty()) {
            drawCenteredText(measurer, sub, Offset(0f, 13f * u), colors.mute, styles.centerSub)
        }
    }
}

/** 第二圈：條目組的熱區與圖文，或是復原／粗細兩個旋鈕（以圓盤中心為原點，半徑皆含 px）。 */
private fun DrawScope.drawSecondRing(
    state: DiskState,
    group: DiskGroup,
    leftHanded: Boolean,
    hotFill: Color,
    lit: Color?,
    colors: DiskColors,
    paths: DiskPaths,
    measurer: TextMeasurer,
    styles: DiskTextStyles,
    u: Float,
) {
    val outer = DiskModel.OUTER_RADIUS * u
    val hot = DiskModel.HOT_BAND * u
    when (group.dial) {
        DiskDial.NONE -> {
            val selectedIndex = state.choiceIndex.coerceIn(0, group.choices.lastIndex)
            val selected = group.choices[selectedIndex]
            val hotAngle = displayAngle(
                group.angle + selected.slot * DiskModel.ITEM_STEP_DEGREES, leftHanded,
            )
            arcStroke(
                radius = outer,
                start = hotAngle - DiskModel.ITEM_HOT_HALF_ANGLE,
                sweep = DiskModel.ITEM_HOT_HALF_ANGLE * 2f,
                color = hotFill,
                width = hot,
            )
            group.choices.forEachIndexed { index, choice ->
                val p = polar(
                    displayAngle(group.angle + choice.slot * DiskModel.ITEM_STEP_DEGREES, leftHanded),
                    outer,
                )
                if (group.id == "pen") {
                    drawPenGlyph(paths, choice.action, p, 1.6f, colors, u)
                } else {
                    val color = if (index == selectedIndex) (lit ?: colors.ink) else colors.ink
                    drawCenteredText(measurer, choice.label, p, color, styles.item)
                }
            }
        }
        DiskDial.UNDO -> {
            for (k in 0 until 15) {
                val a = state.angle + (k + 0.5f) * DiskModel.REWIND_STEP_DEGREES -
                    (state.sweep % DiskModel.REWIND_STEP_DEGREES)
                val ka = displayAngle(a, leftHanded)
                drawLine(
                    color = colors.edge,
                    start = polar(ka, 143f * u),
                    end = polar(ka, 161f * u),
                    strokeWidth = 2.5f * u,
                    cap = StrokeCap.Round,
                )
            }
            arcStroke(outer, displayAngle(state.angle, leftHanded) - 0.3f, 0.6f, colors.ink, 30f * u)
        }
        DiskDial.WIDTH -> {
            val steps = 24
            val outerPts = ArrayList<Offset>(steps + 1)
            val innerPts = ArrayList<Offset>(steps + 1)
            for (k in 0..steps) {
                val t = k.toFloat() / steps
                val a = displayAngle(
                    DiskModel.WIDTH_START_DEGREES + t * (DiskModel.WIDTH_END_DEGREES - DiskModel.WIDTH_START_DEGREES),
                    leftHanded,
                )
                val h = (1f + t * 11f) * u
                outerPts += polar(a, outer + h)
                innerPts += polar(a, outer - h)
            }
            val wedge = Path()
            wedge.moveTo(outerPts.first().x, outerPts.first().y)
            outerPts.drop(1).forEach { wedge.lineTo(it.x, it.y) }
            innerPts.reversed().forEach { wedge.lineTo(it.x, it.y) }
            wedge.close()
            drawPath(wedge, colors.ink)

            val delta = DiskModel.wrap(state.angle - DiskModel.WIDTH_CENTER_DEGREES)
                .coerceIn(-DiskModel.WIDTH_HALF_SWEEP, DiskModel.WIDTH_HALF_SWEEP)
            val knob = displayAngle(DiskModel.WIDTH_CENTER_DEGREES + delta, leftHanded)
            arcStroke(outer, knob - 0.3f, 0.6f, colors.ink, 30f * u)
        }
    }
}

/**
 * 兩圈底帶：先畫三層半透明加寬弧當柔邊（往下偏 3 dp，比照原型的 drop-shadow），
 * 再畫紙色的底帶本體。全部用 Compose 的 DrawScope 指令，不碰原生 Canvas。
 */
private fun DrawScope.drawPaperBands(
    group: DiskGroup?,
    expanded: Boolean,
    leftHanded: Boolean,
    colors: DiskColors,
    u: Float,
) {
    val inner = DiskModel.INNER_RADIUS * u
    val outer = DiskModel.OUTER_RADIUS * u
    val band = DiskModel.INNER_BAND * u
    val shade = colors.shade
    for ((grow, factor) in SHADOW_PASSES) {
        val color = shade.copy(alpha = shade.alpha * factor)
        val width = band + grow * u
        withTransform({ translate(0f, 3f * u) }) {
            arcStroke(inner, DiskModel.BAND_START_DEGREES, DiskModel.BAND_SWEEP_DEGREES, color, width)
            if (expanded && group != null) drawSecondBand(group, leftHanded, outer, color, width)
        }
    }
    arcStroke(inner, DiskModel.BAND_START_DEGREES, DiskModel.BAND_SWEEP_DEGREES, colors.paper, band)
    if (expanded && group != null) drawSecondBand(group, leftHanded, outer, colors.paper, band)
}

/** 第二圈底帶的形狀：復原＝整圈、粗細＝245°～385° 的弧、條目組＝依格位展開的弧。 */
private fun DrawScope.drawSecondBand(
    group: DiskGroup,
    leftHanded: Boolean,
    outer: Float,
    color: Color,
    width: Float,
) {
    when (group.dial) {
        DiskDial.UNDO -> drawCircle(color = color, radius = outer, style = Stroke(width = width, cap = StrokeCap.Round))
        DiskDial.WIDTH -> {
            val start = if (leftHanded) displayAngle(DiskModel.WIDTH_END_DEGREES, true) else DiskModel.WIDTH_START_DEGREES
            arcStroke(outer, start, DiskModel.WIDTH_END_DEGREES - DiskModel.WIDTH_START_DEGREES, color, width)
        }
        DiskDial.NONE -> {
            val a0 = group.angle + group.minSlot * DiskModel.ITEM_STEP_DEGREES
            val a1 = group.angle + group.maxSlot * DiskModel.ITEM_STEP_DEGREES
            val start = if (leftHanded) displayAngle(a1, true) else a0
            arcStroke(outer, start, a1 - a0, color, width)
        }
    }
}

/** 以目前原點為圓心畫一段圓弧（羅盤角，start 與 sweep 單位度；半徑與線寬都是 px）。 */
private fun DrawScope.arcStroke(radius: Float, start: Float, sweep: Float, color: Color, width: Float) {
    drawArc(
        color = color,
        startAngle = start - 90f,
        sweepAngle = sweep,
        useCenter = false,
        topLeft = Offset(-radius, -radius),
        size = Size(radius * 2f, radius * 2f),
        style = Stroke(width = width, cap = StrokeCap.Round),
    )
}

/** 24×24 方格的線條／填色圖示（原型 `mark(x, y, k)` 的 translate + scale）。 */
private fun DrawScope.drawIcon(
    path: Path,
    at: Offset,
    iconScale: Float,
    color: Color,
    stroke: Float,
    u: Float,
    fill: Boolean,
) {
    withTransform({
        translate(at.x - 12f * iconScale * u, at.y - 12f * iconScale * u)
        scale(iconScale * u, iconScale * u, Offset.Zero)
    }) {
        if (fill) drawPath(path, color)
        if (stroke > 0f) {
            drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** 筆的預覽圖示：顏色是墨水色，線寬依筆種（原型 `show()` 在預設筆寬下的值）。 */
private fun DrawScope.drawPenGlyph(
    paths: DiskPaths,
    action: String,
    at: Offset,
    iconScale: Float,
    colors: DiskColors,
    u: Float,
    alpha: Float = 1f,
) {
    val color = when (action) {
        DiskAction.HIGHLIGHT -> colors.highlight
        DiskAction.RED -> colors.red
        DiskAction.BLUE -> colors.blue
        else -> colors.ink
    }.copy(alpha = alpha)
    val stroke = when (action) {
        DiskAction.HIGHLIGHT -> 7f
        DiskAction.RED -> 2.12f
        else -> 1.8f
    }
    val path = if (action == DiskAction.HIGHLIGHT) paths.flat else paths.pen
    withTransform({
        translate(at.x, at.y)
        scale(iconScale * u, iconScale * u, Offset.Zero)
    }) {
        drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun DrawScope.drawCenteredText(
    measurer: TextMeasurer,
    text: String,
    center: Offset,
    color: Color,
    style: TextStyle,
) {
    val layout = measurer.measure(text, style)
    drawText(
        layout,
        color = color,
        topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f),
    )
}

package sgline.app.learn

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 手繪的返回箭頭與搜尋圖示（設計稿 24×24、線寬 1.75，禁止依賴擴展 icons）。 */
@Composable
internal fun LearnIcon(kind: String, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sw = w * 1.75f / 24f
        when (kind) {
            "back" -> drawPath(
                Path().apply {
                    moveTo(w * 14f / 24f, h * 6f / 24f)
                    lineTo(w * 8f / 24f, h * 12f / 24f)
                    lineTo(w * 14f / 24f, h * 18f / 24f)
                },
                color = color,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            "search" -> {
                drawCircle(color, radius = w * 6f / 24f, center = Offset(w * 10.5f / 24f, h * 10.5f / 24f), style = Stroke(sw))
                drawLine(color, Offset(w * 15f / 24f, h * 15f / 24f), Offset(w * 20f / 24f, h * 20f / 24f), strokeWidth = sw, cap = StrokeCap.Round)
            }
        }
    }
}

/** 虛線邊框（沒碰過的格子與圖例用），畫在元件自己的邊界內。 */
internal fun Modifier.dashedBorder(color: Color, width: Dp, radius: Dp): Modifier = drawWithContent {
    drawContent()
    val w = width.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(w / 2f, w / 2f),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius((radius.toPx() - w / 2f).coerceAtLeast(0f)),
        style = Stroke(width = w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
    )
}

/** 內縮的實線框（做錯過還沒做對的紅邊），畫在元件自己的邊界內。 */
internal fun Modifier.insetRing(color: Color, width: Dp, radius: Dp): Modifier = drawWithContent {
    drawContent()
    val w = width.toPx()
    val i = w / 2f
    drawRoundRect(
        color = color,
        topLeft = Offset(i, i),
        size = Size(size.width - w, size.height - w),
        cornerRadius = CornerRadius((radius.toPx() - i).coerceAtLeast(0f)),
        style = Stroke(width = w),
    )
}

/** 往外擴的描邊（選中＝墨色、所選格依賴的格＝藍色），設計稿 outline-offset 3px。 */
internal fun Modifier.outlineRing(color: Color, width: Dp, radius: Dp, inset: Dp): Modifier = drawWithContent {
    drawContent()
    val off = inset.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(-off, -off),
        size = Size(size.width + off * 2f, size.height + off * 2f),
        cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(width = width.toPx()),
    )
}

/** 做錯過的手寫圈：繞著文字的一圈紅線。 */
internal fun Modifier.redLoop(color: Color): Modifier = drawWithContent {
    drawContent()
    val x = 5.dp.toPx()
    val y = 3.dp.toPx()
    drawOval(
        color = color,
        topLeft = Offset(-x, -y),
        size = Size(size.width + x * 2f, size.height + y * 2f),
        style = Stroke(width = 2.4.dp.toPx()),
    )
}

/** 定義寫過多次時，卡片下面露出的兩層紙角（設計稿的堆疊陰影）。 */
internal fun DrawScope.drawStack(c: LearnColors, stack: Int) {
    if (stack <= 1) return
    val w = size.width
    val h = size.height
    val r = CornerRadius(16.dp.toPx())
    val stroke = Stroke(1.dp.toPx())
    val deepY = h - 7.dp.toPx()
    val deep = Size(w - 4.dp.toPx(), 7.dp.toPx())
    drawRoundRect(c.paper, Offset(2.dp.toPx(), deepY), deep, r)
    drawRoundRect(c.line, Offset(2.dp.toPx(), deepY), deep, r, style = stroke)
    val nearY = h - 13.dp.toPx()
    val near = Size(w - 2.dp.toPx(), 7.dp.toPx())
    drawRoundRect(c.paper, Offset(1.dp.toPx(), nearY), near, r)
    drawRoundRect(c.line, Offset(1.dp.toPx(), nearY), near, r, style = stroke)
}

/** 自動換行的橫向排列（不用實驗性的 FlowRow，避免編譯警告）。 */
@Composable
internal fun WrapRow(modifier: Modifier = Modifier, gap: Dp = 8.dp, lineGap: Dp = gap, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val linePx = lineGap.roundToPx()
        val bounded = constraints.hasBoundedWidth
        val maxWidth = if (bounded) constraints.maxWidth else Constraints.Infinity
        val placeables = measurables.map { it.measure(Constraints(maxWidth = maxWidth)) }
        val xs = IntArray(placeables.size)
        val ys = IntArray(placeables.size)
        var x = 0
        var y = 0
        var lineHeight = 0
        for (i in placeables.indices) {
            val p = placeables[i]
            if (x > 0 && x + p.width > maxWidth) {
                x = 0
                y += lineHeight + linePx
                lineHeight = 0
            }
            xs[i] = x
            ys[i] = y
            x += p.width + gapPx
            if (p.height > lineHeight) lineHeight = p.height
        }
        val width = if (bounded) constraints.maxWidth else placeables.maxOfOrNull { it.width } ?: 0
        val height = if (placeables.isEmpty()) 0 else y + lineHeight
        layout(width, height) {
            for (i in placeables.indices) placeables[i].place(xs[i], ys[i])
        }
    }
}

/** 卡片左邊的原筆跡：F-core 若給了 data URI 快照就顯示圖，否則顯示文字。 */
@Composable
internal fun rememberSnapshot(uri: String?): ImageBitmap? = remember(uri) {
    if (uri.isNullOrBlank()) null else decodeDataUri(uri)
}

private fun decodeDataUri(uri: String): ImageBitmap? = try {
    val comma = uri.indexOf(',')
    if (comma < 0 || !uri.substring(0, comma).contains(";base64")) {
        null
    } else {
        val bytes = Base64.decode(uri.substring(comma + 1), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }
} catch (_: Exception) {
    null
}

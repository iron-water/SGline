package sgline.app.editor

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing
import sgline.app.design.sgClickable
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W

/** Animate the curl in its own draw pass. Never transform or snapshot a native wet-ink surface. */
@Composable
internal fun BoxScope.FoldCorner(back: Boolean, position: () -> Float, onFlip: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = if (back) "正面" else "背面"
    // The curl can travel across the sheet. Its independent hit target stays in the top 48 dp.
    Canvas(Modifier.matchParentSize().clipToBounds()) {
        val t = position()
        val remaining = if (back) 1f - t else t
        val bend = sin(remaining * Math.PI).toFloat()
        val rest = 36.dp.toPx()
        // Cover the incoming face before its first frame. Sweep the diagonal past the lower-left
        // corner in either direction, revealing the real native surface as the sheet settles.
        val edge = rest + (size.width + size.height - rest).coerceAtLeast(0f) * remaining
        val x = size.width - edge
        val turn = Path().apply {
            moveTo(x, 0f)
            lineTo(size.width, edge)
            quadraticTo(x - bend * edge * .2f, edge, x, 0f)
            close()
        }
        val corner = Path().apply {
            moveTo(x, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, edge)
            close()
        }
        drawPath(corner, colors.surface)
        drawPath(turn, Brush.linearGradient(listOf(colors.outline, colors.surfaceContainerHighest, colors.surface),
            start = Offset(x, edge), end = Offset(size.width, 0f)))
        drawLine(colors.outline, Offset(x, 0f), Offset(size.width, edge), 1.dp.toPx())
        if (t > 0f) drawCircle(colors.primary, 2.5.dp.toPx() * t, Offset(size.width - edge * .69f, edge * .67f))
    }
    Box(Modifier.align(Alignment.TopEnd).size(SGlineSpacing.touch).semantics { contentDescription = label }
        .sgClickable(onClickLabel = if (back) "回到正面" else "翻到背面草稿", onClick = onFlip))
}

@Composable
internal fun PinnedQuestion(
    pin: String,
    expanded: Boolean,
    back: Boolean,
    image: (String) -> Bitmap?,
    collapse: () -> Unit,
    remove: () -> Unit,
    modifier: Modifier,
) {
    AnimatedVisibility(expanded, modifier,
        enter = expandVertically(SGlineMotion.tween(), expandFrom = Alignment.Top) + fadeIn(SGlineMotion.tween()),
        exit = shrinkVertically(SGlineMotion.tween(), shrinkTowards = Alignment.Top) + fadeOut(SGlineMotion.tween())) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 2.dp) {
            Row(Modifier.widthIn(max = 480.dp).padding(start = SGlineSpacing.sm),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f, fill = false).padding(vertical = SGlineSpacing.xs)) {
                    if (pin.startsWith("@asset:")) {
                        key(pin, image) {
                            var loading by remember { mutableStateOf(true) }
                            val bitmap by produceState<Bitmap?>(null) {
                                this.value = try {
                                    withContext(Dispatchers.IO) { image(pin.removePrefix("@asset:")) }
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (_: Exception) {
                                    null
                                }
                                loading = false
                            }
                            val current = bitmap
                            if (current != null) Image(current.asImageBitmap(), "釘住的題目", Modifier.fillMaxWidth(),
                                contentScale = ContentScale.Fit)
                            else Text(if (loading) "讀取題目…" else "無法讀取題目圖片")
                        }
                    } else {
                        Text(pin, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                IconButton(onClick = collapse) { Icon(SGlineIcons.ChevronDown, "收成一行") }
                if (!back) IconButton(onClick = remove) { Icon(SGlineIcons.Trash, "移除題目") }
            }
        }
    }
}

/** Render the adjacent page off the UI thread. Only the active page owns a wet-ink layer and a log writer. */
@Composable
internal fun NeighborPage(nav: EditorNavigation, state: EditorState, paper: EditorPaper, number: Int, modifier: Modifier) {
    val exists = number <= nav.book.pages
    val label = if (exists) "切換到第 $number 頁書寫" else "新增第 $number 頁"
    Surface(modifier.fillMaxHeight().semantics { contentDescription = label }.sgClickable {
        if (exists) nav.open(nav.book.id, number) else nav.command("newPage")
    }, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (!exists) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(SGlineIcons.PageAdd, null, Modifier.size(32.dp))
                    Text(label, Modifier.padding(SGlineSpacing.md), style = MaterialTheme.typography.titleMedium)
                }
            } else key(paper, number, state.paper, state.dark, state.mine) {
                var loading by remember { mutableStateOf(true) }
                val bitmap by produceState<Bitmap?>(null) {
                    value = try {
                        withContext(Dispatchers.IO) { paper.preview(number, state.paper, state.dark, state.mine) }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    loading = false
                }
                val preview = bitmap
                if (preview != null) {
                    Image(preview.asImageBitmap(), null, Modifier.align(Alignment.TopCenter).fillMaxWidth()
                        .aspectRatio(PAGE_W / PAGE_H), contentScale = ContentScale.Fit)
                } else if (loading) CircularProgressIndicator(Modifier.size(24.dp))
                else Text("預覽無法載入，點選開啟第 $number 頁", Modifier.padding(SGlineSpacing.md))
                Surface(Modifier.align(Alignment.TopCenter).padding(SGlineSpacing.sm),
                    shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Text("第 $number 頁 · 點選書寫", Modifier.padding(horizontal = SGlineSpacing.sm, vertical = SGlineSpacing.xs),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

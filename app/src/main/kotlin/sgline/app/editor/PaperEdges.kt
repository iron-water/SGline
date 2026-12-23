package sgline.app.editor

import sgline.app.i18n.LocalUiLanguage
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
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
    val ui = LocalUiLanguage.current
    val colors = MaterialTheme.colorScheme
    val label = if (back) ui.front else ui.backPage
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val lift = animateFloatAsState(if (pressed) 1f else 0f, SGlineMotion.tween(80), label = "cornerPress")
    // The curl can travel across the sheet. Its independent hit target stays in the top 48 dp.
    Canvas(Modifier.matchParentSize().clipToBounds()) {
        val t = position()
        val remaining = if (back) 1f - t else t
        val bend = sin(remaining * Math.PI).toFloat()
        val rest = (36f + 8f * lift.value).dp.toPx()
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
        if (bend > 0f) clipPath(corner) {
            val grid = colors.outlineVariant.copy(alpha = bend * .38f)
            val step = 20.dp.toPx()
            var pos = 0f
            while (pos < size.maxDimension) {
                if (pos < size.height) drawLine(grid, Offset(0f, pos), Offset(size.width, pos), 1f)
                if (pos < size.width) drawLine(grid, Offset(pos, 0f), Offset(pos, size.height), 1f)
                pos += step
            }
        }
        val ridge = Offset(size.width - edge * .5f, edge * .5f)
        val depth = edge * (.16f + bend * .15f)
        drawPath(turn, Brush.linearGradient(listOf(colors.surface, colors.surfaceContainerHighest, colors.outline),
            start = ridge + Offset(-depth, depth), end = ridge))
        drawLine(colors.outline, Offset(x, 0f), Offset(size.width, edge), 1.dp.toPx())
    }
    Box(Modifier.align(Alignment.TopEnd).size(SGlineSpacing.touch).semantics { contentDescription = label }
        .clickable(interactionSource = interaction, indication = null, role = Role.Button,
            onClickLabel = if (back) ui.flipToFront else ui.flipToBack, onClick = onFlip))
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
    val ui = LocalUiLanguage.current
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
                            if (current != null) Image(current.asImageBitmap(), ui.pinnedQuestion, Modifier.fillMaxWidth(),
                                contentScale = ContentScale.Fit)
                            else Text(if (loading) ui.loadingQuestion else ui.questionError)
                        }
                    } else {
                        Text(pin, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                IconButton(onClick = collapse) { Icon(SGlineIcons.ChevronDown, ui.minimizePin) }
                if (!back) IconButton(onClick = remove) { Icon(SGlineIcons.Trash, ui.unpin) }
            }
        }
    }
}

/** Render the adjacent page off the UI thread. Only the active page owns a wet-ink layer and a log writer. */
@Composable
internal fun NeighborPage(nav: EditorNavigation, state: EditorState, paper: EditorPaper, number: Int, modifier: Modifier) {
    val ui = LocalUiLanguage.current
    val exists = number <= nav.book.pages
    val label = if (exists) ui.editPage(number) else ui.addNumberedPage(number)
    Surface(modifier.fillMaxHeight().semantics { contentDescription = label }.sgClickable {
        if (exists) nav.open(nav.book.id, number) else nav.command("newPage")
    }, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (!exists) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(SGlineIcons.PageAdd, null, Modifier.size(32.dp))
                    Text(label, Modifier.padding(SGlineSpacing.md), style = MaterialTheme.typography.titleMedium)
                }
            } else key(paper, number, state.paper, state.dark, state.mine, ui) {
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
                else Text(ui.previewFailed(number), Modifier.padding(SGlineSpacing.md))
            }
        }
    }
}

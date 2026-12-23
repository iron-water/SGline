package sgline.app.editor

import sgline.app.i18n.LocalUiLanguage
import android.animation.TimeInterpolator
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import sgline.app.chrome.Tools
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing
import sgline.app.disk.Disk
import sgline.app.disk.DiskModel
import sgline.app.route.EditorPanel
import sgline.canvas.PaperView
import sgline.scene.Brush
import sgline.scene.Item
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Paper
import sgline.scene.Pt
import sgline.scene.Side

internal data class EditorState(
    val panel: EditorPanel,
    val side: Side,
    val brush: Brush,
    val paper: Paper,
    val ready: Boolean,
    val left: Boolean,
    val dark: Boolean,
    val mine: Boolean,
    val diskEnabled: Boolean,
    val aiBusy: Boolean,
    val recorded: Boolean,
    val aiPreview: () -> String,
    val autoEvery: Int?,
    val pin: String,
    val selection: List<Item>,
    val answer: List<Item>,
    val needsKey: Boolean = false,
    val notice: String = "",
    val savingError: Boolean = false,
)

/** A binding lives for one document. The native view observes ink changes without rebuilding the shell. */
internal class EditorPaper(
    val bind: (PaperView) -> Unit,
    val update: (PaperView) -> Unit,
    val cursor: () -> Pt?,
    val cursorSeam: () -> Float?,
    val rewind: (Int) -> Unit,
    val clearSelection: () -> Unit,
    val unpin: () -> Unit,
    val image: (String) -> Bitmap?,
    val preview: (Int, Paper, Boolean, Boolean) -> Bitmap,
)

@Composable
internal fun EditorShell(
    nav: EditorNavigation,
    state: EditorState,
    paper: EditorPaper,
    diskAction: (String, Float) -> Unit,
) {
    val ui = LocalUiLanguage.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    // Keyboard insets can shorten a portrait window without changing its orientation.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Sample the top of a newly opened page once. Writing must never toggle the pin or recompose the shell.
    val answerId = state.answer.firstOrNull()?.qa.orEmpty()
    var expanded by rememberSaveable(nav.book.id, nav.number, state.pin, state.side, answerId, landscape) {
        val occupied = state.pin.isNotBlank() && state.side == Side.FRONT && Snapshot.withoutReadObservation {
            val top = if (landscape || state.pin.startsWith("@asset:") || '\n' in state.pin) PAGE_H * .16f else 48f
            nav.currentPage().items.any { it.side == Side.FRONT && !it.folded && it.box.top < top }
        }
        mutableStateOf(state.side == Side.BACK || (answerId.isBlank() && !occupied))
    }
    var view by remember(paper, state.side) { mutableStateOf<PaperView?>(null) }
    val back = state.side == Side.BACK
    val destination = if (back) 1f else 0f
    val flip = key(paper) {
        animateFloatAsState(destination, SGlineMotion.tween(SGlineMotion.Slow), label = "turnPage")
    }
    val skipTurn = remember(paper, back) { mutableStateOf(false) }
    EditorDrawer(nav, state) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
            val ready = state.ready && !back
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                EditorHeader(nav, state, expanded, { expanded = !expanded }, paper.clearSelection)
                if (!landscape) Tools(state.brush, false, ready, nav.command, paper.rewind)
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (landscape) Tools(state.brush, true, ready, nav.command, paper.rewind)
                    val margin = if (landscape) SGlineSpacing.lg else 0.dp
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(start = margin, end = margin, top = margin),
                        contentAlignment = Alignment.TopCenter) {
                        val captionStyle = MaterialTheme.typography.labelSmall
                        val footer = if (landscape) with(LocalDensity.current) {
                            captionStyle.lineHeight.toDp() + SGlineSpacing.sm
                        } else 0.dp
                        val height = (maxHeight - footer).coerceAtLeast(1.dp)
                        val spreadWidth = if (landscape) {
                            minOf(maxWidth, height * (2f * PAGE_W / PAGE_H) + SGlineSpacing.sm)
                        } else maxWidth
                        val pair = pagePair(nav.number)
                        val pinHeight = (height * .16f).coerceIn(SGlineSpacing.touch, 112.dp)
                        Row(Modifier.width(spreadWidth).height(height), horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm)) {
                            if (landscape && pair.first != nav.number) {
                                NeighborPage(nav, state, paper, pair.first, Modifier.weight(1f))
                            }
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                // Only a document or face change may retire a native ink layer. Contextual
                                // actions, answers, drawer animation, Pin and folds leave this slot untouched.
                                key(paper, state.side) {
                                    AndroidView(
                                        factory = { context ->
                                            PaperView(context).also { p ->
                                                p.seamDurationMillis = SGlineMotion.Standard.toLong()
                                                p.seamInterpolator = TimeInterpolator { SGlineMotion.Emphasized.transform(it) }
                                                paper.bind(p)
                                                val contact = p.onContact
                                                p.onContact = { down ->
                                                    contact(down)
                                                    if (down && flip.value != destination) skipTurn.value = true
                                                }
                                                view = p
                                            }
                                        },
                                        modifier = Modifier.fillMaxSize().semantics { contentDescription = ui.writingArea },
                                        update = { surface ->
                                            if (surface.contentDescription != ui.writingArea) surface.contentDescription = ui.writingArea
                                            paper.update(surface)
                                        },
                                    )
                                }
                                if (state.pin.isNotBlank()) {
                                    // The active half owns the pin on either side of the spread. Its overlay never
                                    // measures the page and leaves the upper-right fold target unobstructed.
                                    PinnedQuestion(state.pin, expanded, back, paper.image, { expanded = false }, paper.unpin,
                                        Modifier.align(Alignment.TopStart).padding(start = SGlineSpacing.sm, end = SGlineSpacing.touch, top = SGlineSpacing.sm)
                                            .heightIn(max = pinHeight).graphicsLayer {
                                                val remaining = kotlin.math.abs(flip.value - destination)
                                                alpha = if (skipTurn.value) 1f else (1f - remaining * 10f).coerceIn(0f, 1f)
                                            })
                                }
                                FoldCorner(back, { if (skipTurn.value) destination else flip.value }) { nav.command("back") }
                            }
                            if (landscape && pair.second != nav.number) {
                                NeighborPage(nav, state, paper, pair.second, Modifier.weight(1f))
                            }
                        }
                        if (landscape) {
                            Row(Modifier.align(Alignment.BottomCenter).width(spreadWidth).height(footer),
                                horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm),
                                verticalAlignment = Alignment.CenterVertically) {
                                for (number in listOf(pair.first, pair.second)) {
                                    val caption = when {
                                        number == nav.number -> ui.page(number)
                                        number <= nav.book.pages -> ui.tapPage(number)
                                        else -> ""
                                    }
                                    Text(caption, Modifier.weight(1f), textAlign = TextAlign.Center, maxLines = 1,
                                        style = captionStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            if (state.panel == EditorPanel.Disk) {
                if (state.diskEnabled) {
                    val surface = view ?: return@Box
                    val center = with(LocalDensity.current) {
                        val location = IntArray(2).also(surface::getLocationInWindow)
                        val pageOrigin = Offset(location[0].toFloat(), location[1].toFloat()) - origin
                        val margin = DiskModel.SCREEN_MARGIN.dp.toPx()
                        val point = paper.cursor()?.let { surface.screenPoint(it, paper.cursorSeam()) }
                        // A toolbar invocation without a pen position starts away from the first lines.
                        val anchor = if (point == null) pageOrigin + Offset(
                            maxOf(surface.width / 2f, surface.width - margin), surface.height / 2f,
                        ) else Offset(point.x, point.y) - origin
                        val pin = if (expanded && state.pin.isNotBlank()) 112.dp.toPx() else 0f
                        anchor.copy(y = anchor.y.coerceAtLeast(pageOrigin.y + margin + pin + SGlineSpacing.sm.toPx()))
                    }
                    Disk(center, state.left, diskAction) { nav.panel(EditorPanel.None) }
                } else LaunchedEffect(Unit) { nav.panel(EditorPanel.None) }
            }
        }
    }
}

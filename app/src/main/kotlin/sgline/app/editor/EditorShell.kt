package sgline.app.editor

import android.animation.TimeInterpolator
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import sgline.app.chrome.Tools
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing
import sgline.app.disk.Disk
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
    val cursor: () -> Pt,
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
    var origin by remember { mutableStateOf(Offset.Zero) }
    // A response can use the very first blank line under the corner. Collapse the
    // pin into the header for that response only. The draft side keeps its own pin.
    val answerId = state.answer.firstOrNull()?.qa.orEmpty()
    var expanded by rememberSaveable(nav.book.id, nav.number, state.pin, state.side, answerId) {
        mutableStateOf(state.side == Side.BACK || answerId.isBlank())
    }
    var view by remember(paper, state.side) { mutableStateOf<PaperView?>(null) }
    val back = state.side == Side.BACK
    val destination = if (back) 1f else 0f
    val flip = key(paper) {
        animateFloatAsState(destination, SGlineMotion.tween(SGlineMotion.Slow), label = "翻面")
    }
    val skipTurn = remember(paper, back) { mutableStateOf(false) }
    EditorDrawer(nav, state) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
            // IME insets can shorten a portrait window while entering a search. Keep the writing layout.
            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val ready = state.ready && !back
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                EditorHeader(nav, state, expanded, { expanded = !expanded }, paper.clearSelection)
                if (!landscape) Tools(state.brush, false, ready, nav.command, paper.rewind)
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (landscape) Tools(state.brush, true, ready, nav.command, paper.rewind)
                    val margin = if (landscape) SGlineSpacing.lg else 0.dp
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(margin), contentAlignment = Alignment.TopCenter) {
                        val spreadWidth = if (landscape) {
                            minOf(maxWidth, maxHeight * (2f * PAGE_W / PAGE_H) + SGlineSpacing.sm)
                        } else maxWidth
                        val pair = pagePair(nav.number)
                        val pinHeight = (maxHeight * .16f).coerceIn(SGlineSpacing.touch, 112.dp)
                        Row(Modifier.width(spreadWidth).fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm)) {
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
                                                p.contentDescription = "A4 書寫區"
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
                                        modifier = Modifier.fillMaxSize().semantics { contentDescription = "A4 書寫區" },
                                        update = paper.update,
                                    )
                                }
                                if (state.pin.isNotBlank()) {
                                    // The active half owns the pin on either side of the spread. Its overlay never
                                    // measures the page and leaves the upper-right fold target unobstructed.
                                    PinnedQuestion(state.pin, expanded, back, paper.image, { expanded = false }, paper.unpin,
                                        Modifier.align(Alignment.TopStart).padding(start = SGlineSpacing.sm, end = SGlineSpacing.touch, top = SGlineSpacing.sm)
                                            .heightIn(max = pinHeight))
                                }
                                FoldCorner(back, { if (skipTurn.value) destination else flip.value }) { nav.command("back") }
                            }
                            if (landscape && pair.second != nav.number) {
                                NeighborPage(nav, state, paper, pair.second, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            if (state.panel == EditorPanel.Disk) {
                if (state.diskEnabled) {
                    val point = view?.screenPoint(paper.cursor(), paper.cursorSeam())
                    val center = if (point == null) Offset.Zero else Offset(point.x, point.y) - origin
                    val inset = with(androidx.compose.ui.platform.LocalDensity.current) {
                        val bar = sgline.app.chrome.headerHeight + if (landscape) 0.dp else sgline.app.chrome.toolbarHeight
                        (bar + (sgline.app.disk.DiskModel.SCREEN_MARGIN + 8).dp).toPx()
                    }
                    Disk(center.copy(y = center.y.coerceAtLeast(inset)), state.left, diskAction) { nav.panel(EditorPanel.None) }
                } else LaunchedEffect(Unit) { nav.panel(EditorPanel.None) }
            }
        }
    }
}

package sgline.app.shelf

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import sgline.app.design.SGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing
import sgline.app.design.sgClickable

@Composable
internal fun ContinueCard(book: Book, c: SGlineColors, onOpen: () -> Unit) {
    val ui = LocalUiLanguage.current
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(c.paper).sgClickable(onClick = onOpen),
    ) {
        PagePreview(book, c, Modifier.fillMaxWidth().height(152.dp), maxWidthPx = 1200)
        Row(
            Modifier.fillMaxWidth().background(c.cover).padding(horizontal = SGlineSpacing.lg, vertical = SGlineSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(ui.resume, color = c.onCover, style = MaterialTheme.typography.titleMedium)
            Text(
                ShelfLogic.continueCaption(book, ui),
                color = c.onCover.copy(alpha = 0.84f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(SGlineIcons.ChevronRight, contentDescription = null, tint = c.paper)
        }
    }
}

/** 快照、書卡與回收筒經同一個顯示路徑。固定外框，載入前後不移動文字與觸控區。 */
@Composable
internal fun PagePreview(book: Book, c: SGlineColors, modifier: Modifier, maxWidthPx: Int) {
    val bitmap = rememberPreview(book, maxWidthPx)
    val opacity = animateFloatAsState(
        targetValue = if (bitmap == null) 0f else 1f,
        animationSpec = SGlineMotion.tween(SGlineMotion.Fast),
        label = "preview",
    )
    val filter = remember(c) {
        if (c.dark) ColorFilter.colorMatrix(ColorMatrix(previewMatrix(c.paper.red * 255f, c.ink.red * 255f))) else null
    }
    Box(modifier.background(c.paper), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().testTag("cover-${book.id}-$maxWidthPx").graphicsLayer { alpha = opacity.value },
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                colorFilter = filter,
            )
        } else {
            Icon(SGlineIcons.Shelf, contentDescription = null, modifier = Modifier.size(32.dp), tint = c.line)
        }
    }
}

@Composable
internal fun BookCard(
    book: Book,
    c: SGlineColors,
    now: Long,
    zone: ZoneId,
    onOpen: (String) -> Unit,
    onAction: (String, String) -> Unit,
) {
    val ui = LocalUiLanguage.current
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(c.paper).sgClickable { onOpen(book.id) }) {
        Box(Modifier.matchParentSize()) {
            Spacer(Modifier.width(SGlineSpacing.sm).fillMaxHeight().background(c.spines[ShelfLogic.spineTone(book)]))
        }
        Column(Modifier.fillMaxWidth().padding(start = SGlineSpacing.sm)) {
            Box(Modifier.fillMaxWidth().height(132.dp)) {
                PagePreview(book, c, Modifier.fillMaxSize(), maxWidthPx = 512)
                BookMenu(book, c, onAction, Modifier.align(Alignment.TopEnd).padding(SGlineSpacing.xs))
            }
            Spacer(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            Column(Modifier.padding(SGlineSpacing.lg), verticalArrangement = Arrangement.spacedBy(SGlineSpacing.xs)) {
                Text(
                    ShelfLogic.displayTitle(book, ui),
                    color = c.ink,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    ShelfLogic.meta(book, now, zone, ui),
                    color = c.mute,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BookMenu(book: Book, c: SGlineColors, onAction: (String, String) -> Unit, modifier: Modifier) {
    val ui = LocalUiLanguage.current
    var open by remember(book.id) { mutableStateOf(false) }
    Box(modifier) {
        Box(
            Modifier.size(SGlineSpacing.touch).clip(CircleShape).background(c.paper).sgClickable { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(SGlineIcons.More, ui.bookOptions(ShelfLogic.displayTitle(book, ui)), tint = c.mute)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(ui.rename) },
                onClick = {
                    open = false
                    onAction(ShelfAction.RENAME, book.id)
                },
            )
            DropdownMenuItem(
                text = { Text(ui.moveToTrash) },
                onClick = {
                    open = false
                    onAction(ShelfAction.TRASH, book.id)
                },
            )
        }
    }
}

@Composable
internal fun EmptyShelf(c: SGlineColors) {
    val ui = LocalUiLanguage.current
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(c.paper).padding(SGlineSpacing.xxl),
        verticalArrangement = Arrangement.spacedBy(SGlineSpacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(SGlineIcons.Shelf, contentDescription = null, modifier = Modifier.size(40.dp), tint = c.mute)
        Text(ui.emptyShelf, color = c.ink, style = MaterialTheme.typography.titleLarge)
        Text(ui.startWriting, color = c.mute, style = MaterialTheme.typography.bodyMedium)
    }
}

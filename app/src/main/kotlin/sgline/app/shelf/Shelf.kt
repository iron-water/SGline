package sgline.app.shelf

import sgline.app.i18n.LocalUiLanguage
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import sgline.app.design.LocalSGlineColors
import sgline.app.design.SGlineColors
import sgline.app.design.SGlineIcons
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing
import sgline.app.design.sgClickable

/** 全域導覽由外層提供。書架只持有回收站層級、捲動位置與書卡選單。 */
@Composable
fun Shelf(
    books: List<Book>,
    onOpen: (String) -> Unit,
    onAction: (String, String) -> Unit,
) {
    val ui = LocalUiLanguage.current
    val c = LocalSGlineColors.current
    var view by rememberSaveable { mutableStateOf(ShelfView.SHELF) }
    val grid = rememberLazyGridState()
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val alive = remember(books) { ShelfLogic.alive(books) }
    val trashed = remember(books) { ShelfLogic.trashed(books) }
    val today = remember(alive, zone, java.time.LocalDate.now(zone)) {
        ShelfLogic.writtenToday(books, now, zone).size
    }
    BackHandler(enabled = view == ShelfView.TRASH) { view = ShelfView.SHELF }
    Column(Modifier.fillMaxSize().background(c.bar)) {
        ShelfHeader(
            view, trashed.size, c,
            onBack = { view = ShelfView.SHELF },
            onTrash = { view = ShelfView.TRASH },
        )
        Crossfade(
            targetState = view,
            modifier = Modifier.weight(1f),
            animationSpec = SGlineMotion.tween(SGlineMotion.Fast),
            label = "shelfTrash",
        ) { layer ->
            when (layer) {
                ShelfView.SHELF -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(212.dp),
                    modifier = Modifier.fillMaxSize(),
                    state = grid,
                    contentPadding = PaddingValues(horizontal = SGlineSpacing.lg, vertical = SGlineSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(SGlineSpacing.lg),
                    horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.lg),
                ) {
                    val latest = alive.firstOrNull()
                    if (latest == null) {
                        item(span = { GridItemSpan(maxLineSpan) }) { EmptyShelf(c) }
                    } else {
                        item(key = "continue", span = { GridItemSpan(maxLineSpan) }) {
                            ContinueCard(latest, c) { onOpen(latest.id) }
                        }
                        item(key = "heading", span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(ui.allNotes, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = c.ink)
                                Text(ShelfLogic.todayHeadline(today, ui), style = MaterialTheme.typography.bodyMedium, color = c.mute)
                            }
                        }
                        items(alive, key = { "book/${it.id}" }) { book ->
                            BookCard(book, c, now, zone, onOpen, onAction)
                        }
                    }
                }
                ShelfView.TRASH -> TrashBody(trashed, c, now, zone) { onAction(ShelfAction.RESTORE, it) }
            }
        }
    }
}

@Composable
private fun ShelfHeader(
    view: ShelfView,
    trashedCount: Int,
    c: SGlineColors,
    onBack: () -> Unit,
    onTrash: () -> Unit,
) {
    val ui = LocalUiLanguage.current
    val inTrash = view == ShelfView.TRASH
    Row(
        Modifier.fillMaxWidth().padding(horizontal = SGlineSpacing.lg, vertical = SGlineSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (inTrash) {
            Box(Modifier.size(SGlineSpacing.touch).clip(MaterialTheme.shapes.medium).sgClickable(onClick = onBack),
                contentAlignment = Alignment.Center) {
                Icon(SGlineIcons.ChevronLeft, ui.backShelf, tint = c.ink)
            }
        }
        Text(
            text = if (inTrash) ui.trash else ui.shelf,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.headlineMedium,
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!inTrash && trashedCount > 0) {
            Box(Modifier.size(SGlineSpacing.touch).clip(MaterialTheme.shapes.medium).sgClickable(onClick = onTrash),
                contentAlignment = Alignment.Center) {
                Icon(SGlineIcons.Trash, "${ui.trash} $trashedCount", tint = c.mute)
            }
        }
    }
}

package sgline.app.shelf

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import sgline.app.design.SGlineColors
import sgline.app.design.SGlineSpacing
import sgline.app.design.sgClickable

@Composable
internal fun TrashBody(
    trashed: List<Book>,
    c: SGlineColors,
    now: Long,
    zone: ZoneId,
    onRestore: (String) -> Unit,
) {
    val ui = LocalUiLanguage.current
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(SGlineSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(SGlineSpacing.md),
    ) {
        item {
            Text(
                if (trashed.isEmpty()) ui.emptyTrash else ui.restoreWindow,
                color = c.mute,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        items(trashed, key = { it.id }) { book ->
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(c.paper).padding(SGlineSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val shape = MaterialTheme.shapes.small
                PagePreview(
                    book, c, Modifier.width(56.dp).height(74.dp).clip(shape).border(1.dp, c.line, shape),
                    maxWidthPx = 160,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SGlineSpacing.xs)) {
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
                Box(
                    Modifier.heightIn(min = SGlineSpacing.touch).clip(MaterialTheme.shapes.medium).background(c.sel)
                        .sgClickable { onRestore(book.id) }.padding(horizontal = SGlineSpacing.lg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(ui.restore, color = c.ink, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

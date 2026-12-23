package sgline.app.route

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import sgline.app.design.*

private val destinations = listOf(AppRoute.Shelf, AppRoute.Courses, null, AppRoute.Search, AppRoute.Settings)

@Composable
internal fun DeskNavigation(route: AppRoute, onSelect: (AppRoute) -> Unit, newPage: () -> Unit) {
    val ui = LocalUiLanguage.current
    val colors = MaterialTheme.colorScheme
    val labels = listOf(ui.shelf, ui.courses, ui.newPage, ui.search, ui.settings)
    val icons = listOf(SGlineIcons.Shelf, SGlineIcons.Courses, SGlineIcons.Plus, SGlineIcons.Search, SGlineIcons.Settings)
    Surface(color = colors.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = SGlineSpacing.sm)) {
            val width = maxWidth / destinations.size
            val pill = minOf(70.dp, (width - SGlineSpacing.sm).coerceAtLeast(1.dp))
            val x by animateDpAsState(width * destinations.indexOf(route).coerceAtLeast(0),
                SGlineMotion.spring(), label = "selected tab")
            Box(Modifier.offset(y = 6.dp).width(pill).height(34.dp).graphicsLayer {
                translationX = (x + (width - pill) / 2).toPx()
                val distance = kotlin.math.abs((x - width * 2).toPx())
                alpha = ((distance / width.toPx().coerceAtLeast(1f) - .42f) * 3f).coerceIn(0f, 1f)
            }.background(colors.secondaryContainer, MaterialTheme.shapes.large))
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                destinations.forEachIndexed { index, target ->
                    val create = target == null
                    val action = if (target == null) Modifier.sgClickable(onClick = newPage)
                        else Modifier.sgSelectable(route == target, role = Role.Tab) { onSelect(target) }
                    Column(Modifier.weight(1f).clip(MaterialTheme.shapes.large).then(action).padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.width(minOf(56.dp, pill)).height(34.dp).then(if (create)
                            Modifier.background(colors.primary, MaterialTheme.shapes.large) else Modifier), Alignment.Center) {
                            Icon(icons[index], null, tint = if (create) colors.onPrimary else colors.onSurface)
                        }
                        Spacer(Modifier.height(SGlineSpacing.xs))
                        Text(labels[index], style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (route == target || create) colors.onSurface else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

package sgline.app.editor

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import sgline.app.design.LocalSGlineColors
import sgline.app.design.SGlineMotion
import sgline.app.design.SGlineSpacing
import sgline.app.design.sgClickable
import sgline.app.design.sgSelectable
import sgline.app.library.Library
import sgline.app.notes.Found
import sgline.app.notes.Notes
import sgline.app.route.EditorPanel
import sgline.app.shelf.Book
import sgline.app.shelf.PagePreview
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page
import sgline.scene.Paper
import sgline.scene.Side
import sgline.store.PageLog

/** Page reads stay behind the drawer so that a closed drawer never subscribes to pen-up changes. */
internal class EditorNavigation(
    val library: Library,
    val book: Book,
    val number: Int,
    val currentPage: () -> Page,
    val open: (String?, Int?) -> Unit,
    val jump: (String, Int, String) -> Unit,
    val chooseAnswer: (String) -> Unit,
    val panel: (EditorPanel) -> Unit,
    val command: (String) -> Unit,
)

@Composable
internal fun EditorDrawer(
    nav: EditorNavigation,
    state: EditorState,
    content: @Composable () -> Unit,
) {
    val requested = DrawerPage.from(state.panel)
    val close by rememberUpdatedState { if (requested != null) nav.panel(EditorPanel.None) }
    val drawer = rememberDrawerState(DrawerValue.Closed) { target ->
        if (target == DrawerValue.Closed) close()
        true
    }
    var last by remember { mutableStateOf(requested ?: DrawerPage.Pages) }
    LaunchedEffect(requested) { if (requested != null) last = requested }
    LaunchedEffect(requested != null) {
        if (requested != null) drawer.open() else drawer.close()
    }
    ModalNavigationDrawer(
        drawerState = drawer,
        scrimColor = LocalSGlineColors.current.shade.copy(alpha = if (state.dark) .64f else .40f),
        // An edge-to-edge pen stroke must never start a drawer swipe.
        gesturesEnabled = drawer.isOpen && requested != null,
        drawerContent = {
            ModalDrawerSheet(Modifier.width(420.dp).fillMaxHeight(), windowInsets = WindowInsets(0, 0, 0, 0)) {
                if (requested != null || drawer.isOpen || drawer.isAnimationRunning) {
                    DrawerContents(nav, state, requested ?: last)
                }
            }
        },
        content = content,
    )
}

@Composable
private fun DrawerContents(nav: EditorNavigation, state: EditorState, tab: DrawerPage) {
    val ui = LocalUiLanguage.current
    val colors = MaterialTheme.colorScheme
    var query by rememberSaveable(nav.book.id) { mutableStateOf("") }
    val index = key(nav.library, nav.book.id, nav.book.pages, nav.number, ui) {
        var snapshot by remember { mutableStateOf<BookIndexSnapshot?>(null) }
        val needed = tab == DrawerPage.Outline || (tab == DrawerPage.Answers && state.side == Side.FRONT)
        LaunchedEffect(needed) {
            if (needed && snapshot == null) {
                snapshot = withContext(Dispatchers.IO) {
                    BookIndexSnapshot.read(nav.book.pages, nav.number, ui) { number ->
                        ensureActive()
                        PageLog(nav.library.page(nav.book.id, number)).readPage()
                    }
                }
            }
        }
        snapshot
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = SGlineSpacing.md), verticalAlignment = Alignment.CenterVertically) {
            Text(nav.book.title.ifBlank { ui.untitled }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { nav.panel(EditorPanel.None) }) { Text(ui.close) }
        }
        HorizontalDivider()
        Row(Modifier.weight(1f)) {
            Column(Modifier.width(if (ui == sgline.app.i18n.UiLanguage.English) 104.dp else 84.dp).fillMaxHeight().verticalScroll(rememberScrollState())
                .padding(SGlineSpacing.xs), verticalArrangement = Arrangement.spacedBy(SGlineSpacing.xs)) {
                for (page in DrawerPage.entries) {
                    val active = tab == page
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
                        .background(if (active) colors.secondaryContainer else colors.surfaceContainerLow)
                        .sgSelectable(selected = active, role = Role.Tab) { nav.panel(page.panel) },
                        contentAlignment = Alignment.Center) {
                        Text(page.label(ui), style = MaterialTheme.typography.labelLarge,
                            color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
            VerticalDivider()
            AnimatedContent(tab, Modifier.weight(1f).fillMaxHeight(), transitionSpec = {
                fadeIn(SGlineMotion.enter()) togetherWith fadeOut(SGlineMotion.tween(SGlineMotion.Exit))
            }, label = "drawerPage") { page ->
                when (page) {
                    DrawerPage.Pages -> PageList(nav)
                    DrawerPage.Outline -> BookIndex(nav, index, answers = false)
                    DrawerPage.Books -> NotebookList(nav)
                    DrawerPage.Search -> QuickSearch(nav, query) { query = it }
                    DrawerPage.Answers -> if (state.side == Side.BACK) {
                        DrawerRow(ui.seeAnswers) { nav.command("back") }
                    } else BookIndex(nav, index, answers = true, active = state.answer.firstOrNull()?.qa)
                    DrawerPage.More -> MoreActions(nav, state)
                }
            }
        }
    }
}

@Composable
private fun DrawerRow(title: String, detail: String = "", active: Boolean? = null, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val selectedColor = if (active == true) colors.onSecondaryContainer else colors.onSurface
    val interaction = if (active == null) Modifier.sgClickable(onClick = click)
        else Modifier.sgSelectable(selected = active, onClick = click)
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = SGlineSpacing.xs)
        .clip(MaterialTheme.shapes.medium)
        .then(if (active == true) Modifier.background(colors.secondaryContainer) else Modifier)
        .then(interaction)
        .padding(horizontal = SGlineSpacing.md, vertical = SGlineSpacing.sm), verticalArrangement = Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = selectedColor,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
            color = if (active == true) selectedColor else colors.onSurfaceVariant)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, Modifier.padding(SGlineSpacing.md), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PageList(nav: EditorNavigation) {
    val ui = LocalUiLanguage.current
    val scroll = rememberLazyGridState(initialFirstVisibleItemIndex = (nav.number - 2).coerceAtLeast(0))
    val colors = LocalSGlineColors.current
    Column(Modifier.fillMaxSize()) {
        DrawerRow(ui.addPage, ui.pagesCount(nav.book.pages)) { nav.command("newPage") }
        HorizontalDivider()
        LazyVerticalGrid(columns = GridCells.Adaptive(104.dp), modifier = Modifier.weight(1f), state = scroll,
            contentPadding = PaddingValues(SGlineSpacing.sm), verticalArrangement = Arrangement.spacedBy(SGlineSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(SGlineSpacing.sm)) {
            items(nav.book.pages) { index ->
                val n = index + 1
                val here = n == nav.number
                val page by produceState(nav.book.copy(preview = null), nav.book, n) {
                    val file = try {
                        withContext(Dispatchers.IO) { nav.library.preview(nav.book.id, n) }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                    value = nav.book.copy(preview = file)
                }
                Column(Modifier.clip(MaterialTheme.shapes.medium).background(if (here) colors.sel else colors.bar)
                    .sgSelectable(here) { if (here) nav.panel(EditorPanel.None) else nav.open(nav.book.id, n) }
                    .padding(SGlineSpacing.sm), horizontalAlignment = Alignment.CenterHorizontally) {
                    PagePreview(page, colors, Modifier.fillMaxWidth().aspectRatio(PAGE_W / PAGE_H)
                        .clip(MaterialTheme.shapes.small), maxWidthPx = 320)
                    Text(ui.page(n), Modifier.padding(top = SGlineSpacing.xs), style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (here) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun NotebookList(nav: EditorNavigation) {
    val ui = LocalUiLanguage.current
    val books by produceState<List<Book>?>(null, nav.library) {
        value = try {
            withContext(Dispatchers.IO) { nav.library.list().filterNot(Book::trashed) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            emptyList()
        }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { DrawerRow(ui.backShelf) { nav.command("shelf") } }
        item { DrawerRow(ui.newNotebook) { nav.open(null, null) } }
        if (books == null) item { Hint(ui.readingBooks) }
        if (books?.isEmpty() == true) item { Hint(ui.bookListError) }
        items(books.orEmpty(), key = Book::id) { book ->
            val here = book.id == nav.book.id
            DrawerRow(book.title.ifBlank { ui.untitled }, ui.pagesCount(book.pages), here) {
                if (here) nav.panel(EditorPanel.None) else nav.open(book.id, null)
            }
        }
    }
}

@Composable
private fun BookIndex(nav: EditorNavigation, index: BookIndexSnapshot?, answers: Boolean, active: String? = null) {
    val ui = LocalUiLanguage.current
    if (index == null) {
        Hint(ui.readingFront)
        return
    }
    val current = nav.currentPage()
    val rows = remember(index, current, answers) { index.rows(current, answers) }
    LazyColumn(Modifier.fillMaxSize()) {
        if (index.failed > 0) item { Hint(ui.failedPages(index.failed)) }
        if (rows.isEmpty()) item { Hint(if (answers) ui.emptyAnswers else ui.emptyOutline) }
        items(rows) { row ->
            val detail = if (answers) "${ui.page(row.number)} · ${row.answer}" else ui.page(row.number)
            DrawerRow(row.label, detail, row.number == nav.number && (!answers || row.answer == active)) {
                if (answers && row.number == nav.number) nav.chooseAnswer(row.answer)
                else nav.jump(nav.book.id, row.number, row.id)
            }
        }
    }
}

@Composable
private fun QuickSearch(nav: EditorNavigation, query: String, onQuery: (String) -> Unit) {
    val ui = LocalUiLanguage.current
    var hits by remember(query) { mutableStateOf<List<Found>?>(null) }
    var failed by remember(query) { mutableStateOf(false) }
    LaunchedEffect(query, nav.library) {
        if (query.isNotBlank()) {
            delay(250)
            try {
                hits = withContext(Dispatchers.IO) { Notes.find(nav.library, query, emptyList(), ui) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(query, { onQuery(it.take(120)) }, Modifier.fillMaxWidth().padding(SGlineSpacing.sm),
            singleLine = true, label = { Text(ui.searchNotes) })
        TextButton(onClick = { nav.command("search") }) { Text(ui.fullSearch) }
        LazyColumn(Modifier.weight(1f)) {
            if (failed) item { Hint(ui.searchIncomplete) }
            else if (query.isNotBlank() && hits == null) item { Hint(ui.searching) }
            if (hits?.isEmpty() == true) item { Hint(ui.noFrontMatch) }
            items(hits.orEmpty()) { result ->
                val hit = result.hit
                val location = result.title.ifBlank { ui.untitled }
                DrawerRow(hit.snippet, "$location · ${ui.page(hit.number)}") { nav.jump(hit.book, hit.number, hit.id) }
            }
        }
    }
}

@Composable
private fun MoreActions(nav: EditorNavigation, state: EditorState) {
    val ui = LocalUiLanguage.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        @Composable fun action(label: String, key: String) = DrawerRow(label) { nav.command(key) }
        action(ui.backShelf, "shelf")
        action(ui.courses, "courses")
        action(ui.settings, "settings")
        if (state.side == Side.FRONT) action(ui.makeDraft, "organize")
        HorizontalDivider()
        if (state.diskEnabled) action(ui.disk, "disk")
        action(ui.allTools, "diskMenu")
        action(ui.rewind, "rewind")
        action(ui.partialEraser, "partial")
        action(ui.panZoom, "pan")
        if (state.side == Side.FRONT) {
            action(ui.pinProblem, "pin")
            val paper = when (state.paper) {
                Paper.DOTS -> ui.dots
                Paper.GRID -> ui.grid
                Paper.LINES -> ui.ruled
                Paper.PLAIN -> ui.plain
            }
            action(ui.switchPaper(paper), "paper")
        }
        action(if (state.dark) ui.lightMode else ui.darkMode, "dark")
        action(if (state.left) ui.rightHanded else ui.leftHanded, "left")
        HorizontalDivider()
        if (state.side == Side.FRONT) {
            action(ui.toComputer, "transfer")
            action(ui.exportPdf, "pdf")
            action(ui.exportMd, "md")
        }
        action(ui.backupFolder, "backup")
    }
}

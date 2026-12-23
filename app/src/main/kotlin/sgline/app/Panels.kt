package sgline.app

import sgline.app.i18n.LocalUiLanguage
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.editor.*
import sgline.app.quiz.Quiz
import sgline.app.route.EditorPanel
import sgline.canvas.PaperRaster
import sgline.scene.*
import sgline.store.PageLog

/** Keep the editor independent of the Activity and the notebook's storage and session lifetimes. */
@Composable
internal fun Editor(vm: Notebook, doc: Document, command: (String) -> Unit) {
    val nav = EditorNavigation(
        library = vm.library,
        book = doc.book,
        number = doc.number,
        currentPage = { vm.page },
        open = { book, number -> vm.open(book, number) },
        jump = vm::jump,
        chooseAnswer = { answer ->
            vm.panel = EditorPanel.None
            vm.resetSelection()
            vm.mine = false
            vm.answer = answer
            val item = vm.answerItems.run { firstOrNull { !it.folded } ?: firstOrNull() }
            if (item != null) {
                if (item.folded) item.seam?.let(vm::toggleSeam)
                vm.flash(item.id, item.box)
            }
        },
        panel = { vm.panel = it },
        command = command,
    )
    val answer by remember(vm, doc) { derivedStateOf { vm.answerItems } }
    val state = EditorState(
        panel = vm.panel, side = vm.side, brush = vm.brush, paper = vm.paper,
        ready = vm.ready, left = vm.left, dark = vm.dark, mine = vm.mine, diskEnabled = vm.diskEnabled,
        aiBusy = vm.aiBusy, recorded = vm.recorded, aiPreview = { vm.aiPreview },
        needsKey = vm.needsKey, notice = vm.message, savingError = vm.savingError,
        autoEvery = if (vm.auto) vm.every else null, pin = vm.pin, selection = vm.selected, answer = answer,
    )
    val binding = remember(doc) { vm.bindEditor(doc) }
    EditorShell(nav, state, binding) { key, amount ->
        if (vm.doc === doc && vm.panel == EditorPanel.Disk) {
            vm.panel = EditorPanel.None
            if (vm.diskEnabled) {
                if (key == "image") command(key)
                else vm.action(key, if (key == "rewind") -amount else amount, true)
            }
        }
    }
}

private fun Notebook.bindEditor(document: Document): EditorPaper {
    val cache = objects
    val bookId = document.book.id
    return EditorPaper(
        bind = { view ->
            val face = side
            fun active() = doc === document && side == face
            view.onContact = { document.contact.value = it }
            view.onCursor = { if (active()) { cursor = it; cursorSeam = view.inputSeam } }
            view.onDisk = { point ->
                if (active() && diskEnabled && panel == EditorPanel.None) {
                    cursor = point
                    cursorSeam = view.inputSeam
                    panel = EditorPanel.Disk
                }
            }
            view.onTap = { active() && tap(it, view.inputSeam) }
            view.onTryHold = { active() && hold(it, view.inputSeam) }
            view.onControlDrag = { start, end -> active() && controlDrag(start, end, view.inputSeam) }
            view.onToggleSeam = { if (active()) toggleSeam(it) }
            view.onInk = { points, style, started, seam ->
                if (active()) stroke(points, style, started, seam) else null
            }
        },
        update = { view ->
            if (doc === document) {
                if (view.tag != revision) {
                    view.tag = revision
                    view.drawObject = { canvas, obj -> cache.draw(canvas, obj, dark) }
                }
                val items = visible
                val at = if (highlight == null) null else {
                    val id = target?.substringBefore('.')
                    selected.firstOrNull()?.seam ?: items.firstOrNull { it.targetId() == id || it.id == id }?.seam
                }
                view.show(items, brush, if (side == Side.BACK) Paper.GRID else paper, dark, highlight, at)
            }
        },
        cursor = { cursor }, cursorSeam = { cursorSeam }, rewind = { rewind(-it) },
        clearSelection = this::resetSelection, unpin = { pin("") }, image = cache::image,
        preview = { number, style, night, onlyMine ->
            val page = PageLog(library.page(bookId, number)).readPage()
            val items = page.visible(Side.FRONT, onlyMine).filter { it.seam == null }
            // The neighbor must not evict prepared ink-page assets from the active page cache.
            val adjacent = Objects(app, document.dir).also { it.language = cache.language }
            for (obj in items.filterIsInstance<Obj>()) {
                try {
                    adjacent.prepare(obj)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // A broken asset should not hide the remaining ink.
                }
            }
            PaperRaster.render(items, style, { canvas, obj -> adjacent.draw(canvas, obj, night) },
                maxEdge = 1536, scale = 2f, dark = night)
        },
    )
}

@Composable
internal fun Panel(vm: Notebook, command: (String) -> Unit, close: () -> Unit) {
    val ui = LocalUiLanguage.current
    val panel = vm.panel
    val front = vm.side == Side.FRONT
    when (panel) {
        EditorPanel.Insert -> InsertOptions(front, componentNames(ui), command, close)
        EditorPanel.AskOptions -> AskOptions(front, vm.aiBusy, vm.mine, vm.recorded, command, close)
        EditorPanel.CustomLibrary -> ComponentLibraryPanel(vm, close)
        EditorPanel.Width -> WidthDialog(vm.brush.width, close) { mm -> vm.action("width", mm) }
        EditorPanel.Rewind -> RewindDialog(vm.doc?.history?.depth ?: 0, close) { count ->
            close()
            vm.rewind(count)
        }
        EditorPanel.Formula, EditorPanel.Convert, EditorPanel.Text, EditorPanel.Title,
        EditorPanel.Pin, EditorPanel.EditObject, EditorPanel.FillAnswer -> {
            InputDialog(panel, vm.input, { vm.input = it }, { command("pinImage") }, close) { data ->
                close()
                vm.saveInput(panel, data)
            }
        }
        else -> Unit // Drawer, transfer, selection, disk and disk menu have their own hosts.
    }
}

private fun Notebook.saveInput(panel: EditorPanel, data: String) {
    when (panel) {
        EditorPanel.Title -> manage("rename", renameId, data)
        EditorPanel.Pin -> pin(data)
        EditorPanel.Text -> insert("text", data)
        EditorPanel.Formula, EditorPanel.Convert -> insert("formula", data)
        EditorPanel.FillAnswer, EditorPanel.EditObject -> {
            val obj = editing ?: return
            val cache = objects
            val part = fillPart
            updateObject(obj) {
                when {
                    panel == EditorPanel.FillAnswer && obj.kind == "component" -> cache.custom.fill(obj, part, data)
                    panel == EditorPanel.FillAnswer -> Quiz.fill(obj, data)
                    else -> {
                        if (obj.kind in componentNames(ui)) org.json.JSONObject(data)
                        obj.copy(body = data)
                    }
                }
            }
        }
        else -> Unit
    }
}

@Composable
private fun ComponentLibraryPanel(vm: Notebook, close: () -> Unit) {
    val ui = LocalUiLanguage.current
    val document = vm.doc ?: return
    val face = vm.side
    val cache = vm.objects
    key(document) {
        ComponentPicker({ cache.custom.list() }, close) { name ->
            close()
            vm.task {
                val body = try {
                    withContext(Dispatchers.IO) { cache.custom.load(name) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    vm.notice(ui.pickAgain)
                    return@task
                }
                if (vm.doc === document && vm.side == face) vm.insertNow("component", body)
            }
        }
    }
}

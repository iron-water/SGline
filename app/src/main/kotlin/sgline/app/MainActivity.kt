package sgline.app

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import sgline.app.courses.CourseJobs
import sgline.app.design.*
import sgline.app.disk.DiskMenu
import sgline.app.i18n.LanguageProvider
import sgline.app.notes.Search
import sgline.app.route.*
import sgline.app.settings.SettingsScreen
import sgline.app.shelf.Shelf
import sgline.scene.Side

internal val SGlineFontFamily = sglineFontFamily(R.font.noto_sans_sc)

class MainActivity : ComponentActivity() {
    private val notebook by viewModels<Notebook>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = notebook.settings.value
        CourseJobs.configure(application, prefs.idle, prefs.charging)
        setContent {
            val dark = notebook.dark
            DisposableEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                enableEdgeToEdge(bars, bars)
                onDispose { }
            }
            LanguageProvider(notebook.settings.value.language) {
                SGlineTheme(dark, SGlineFontFamily) { Desk(notebook) }
            }
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        CourseJobs.noteActivity(application)
    }

    override fun onStop() {
        if (notebook.panel in listOf(EditorPanel.Transfer, EditorPanel.Sync)) notebook.panel = EditorPanel.None
        CourseJobs.noteActivity(application)
        notebook.pause()
        super.onStop()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (notebook.route == AppRoute.Editor && notebook.panel == EditorPanel.None && event.repeatCount == 0) {
            val command = when {
                keyCode == KeyEvent.KEYCODE_F2 || keyCode == KeyEvent.KEYCODE_MENU -> "disk"
                event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_Z -> if (event.isShiftPressed) "redo" else "undo"
                event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_ENTER -> "ask"
                keyCode == KeyEvent.KEYCODE_PAGE_DOWN -> "next"
                keyCode == KeyEvent.KEYCODE_PAGE_UP -> "prev"
                else -> null
            }
            if (command != null) { notebook.action(command); return true }
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
private fun Desk(vm: Notebook) {
    val doc = vm.doc
    val close = { vm.panel = EditorPanel.None }
    val pick = rememberLauncherForActivityResult(OpenDocument()) { vm.importFile(it) }
    val tree = rememberLauncherForActivityResult(OpenDocumentTree()) { uri -> if (uri != null) vm.task { vm.backup(uri) } }
    val pdf = rememberLauncherForActivityResult(CreateDocument("application/pdf")) { it?.let { uri -> vm.export(uri, "pdf") } }
    val md = rememberLauncherForActivityResult(CreateDocument("text/markdown")) { it?.let { uri -> vm.export(uri, "md") } }
    val command: (String) -> Unit = { key ->
        close()
        when (key) {
            "image", "pinImage", "record" -> if (doc != null) {
                vm.pendingImport = ImportTarget(doc, vm.side, key)
                pick.launch(if (key == "record") arrayOf("application/json", "text/*", "application/octet-stream") else arrayOf("image/*", "application/pdf"))
            }
            "sample" -> vm.sample()
            "backup" -> tree.launch(null)
            "pdf" -> pdf.launch("SGline.pdf")
            "md" -> md.launch("SGline.md")
            else -> vm.action(key)
        }
    }
    BackHandler(vm.route != AppRoute.Shelf || vm.panel != EditorPanel.None, vm::back)
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column {
                AnimatedContent(vm.route, Modifier.weight(1f).fillMaxWidth(), transitionSpec = {
                    if (initialState == AppRoute.Editor && doc == null) {
                        // The outgoing view is already detached after flushing the document.
                        fadeIn(SGlineMotion.tween(SGlineMotion.Fast), initialAlpha = .75f) togetherWith
                            androidx.compose.animation.ExitTransition.None
                    } else {
                        (fadeIn(SGlineMotion.enter()) + slideInHorizontally(SGlineMotion.enter()) { it / 48 }) togetherWith
                            fadeOut(SGlineMotion.tween(SGlineMotion.Exit))
                    }
                }, label = "page") { route ->
                    when (route) {
                        AppRoute.Editor -> if (doc != null) Editor(vm, doc, command)
                        AppRoute.Shelf -> Shelf(vm.books, { vm.open(it) }) { key, id ->
                            when (key) {
                                "rename" -> {
                                    vm.renameId = id
                                    vm.input = vm.books.find { it.id == id }?.title.orEmpty()
                                    vm.panel = EditorPanel.Title
                                }
                                "trash", "restore" -> vm.manage(key, id)
                                else -> command(key)
                            }
                        }
                        AppRoute.Search -> Search(vm.library, vm::jump, vm::back)
                        AppRoute.Courses -> Study(vm)
                        AppRoute.Settings -> SettingsScreen(vm.settings.value, vm::configure,
                            hasBook = doc != null && vm.side == Side.FRONT, backup = vm.backupUri != null,
                            transferOpen = vm.panel == EditorPanel.Transfer,
                            onTransfer = { vm.panel = EditorPanel.Transfer }, onBackup = { tree.launch(null) },
                            onHistory = { vm.navigate(AppRoute.Courses, history = true) },
                            onModelChanged = { vm.needsKey = false; vm.dialog?.cancel(); vm.dialog?.configure() },
                            onBack = vm::back)
                    }
                }
                if (vm.route != AppRoute.Editor) DeskNavigation(vm.route, { vm.navigate(it) }) {
                    if (doc != null) vm.open(doc.book.id, doc.book.pages + 1) else vm.open()
                }
            }
            if (vm.busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
            if (vm.route != AppRoute.Editor && vm.message.isNotBlank()) {
                Surface(Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp).sgClickable { vm.message = "" },
                    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Text(vm.message, Modifier.padding(SGlineSpacing.md))
                }
            }
            when (vm.panel) {
                EditorPanel.DiskMenu -> DiskMenu({ k, v -> close(); if (k == "image") command(k) else vm.action(k, if (k == "rewind") -v else v, true) }, close)
                EditorPanel.Transfer, EditorPanel.Sync -> if (doc != null) Transfer(vm, doc, close)
                EditorPanel.None, EditorPanel.Disk, EditorPanel.Correct -> Unit
                else -> Panel(vm, command, close)
            }
        }
    }
}

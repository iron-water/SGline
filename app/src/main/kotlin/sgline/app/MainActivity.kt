package sgline.app

import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sgline.app.chrome.Header
import sgline.app.chrome.Tools
import sgline.app.disk.Disk
import sgline.app.disk.DiskMenu
import sgline.app.shelf.Shelf
import sgline.canvas.PaperView
import sgline.scene.Obj
import sgline.scene.Paper
import sgline.scene.Side

class MainActivity : ComponentActivity() {
    private val notebook by viewModels<Notebook>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Desk(notebook) }
    }
    override fun onStop() {
        if (notebook.panel == "transfer" || notebook.panel == "sync") notebook.panel = ""
        notebook.pause()
        super.onStop()
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (notebook.doc != null && notebook.panel.isBlank() && event.repeatCount == 0) {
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
        return super.onKeyDown(keyCode,event)
    }
}

@Composable private fun Desk(vm: Notebook) {
    val doc = vm.doc
    val ink = if (vm.dark) Color(0xfff4f4f4) else Color(0xff1a1a1a)
    val paper = if (vm.dark) Color(0xff212121) else Color.White
    val gray = if (vm.dark) Color(0xff363636) else Color(0xffebebeb)
    val palette = (if (vm.dark) darkColorScheme() else lightColorScheme()).copy(
        primary = ink, onPrimary = paper, secondary = ink, onSecondary = paper, tertiary = ink,
        primaryContainer = gray, onPrimaryContainer = ink, secondaryContainer = gray, onSecondaryContainer = ink,
        surface = paper, background = paper, surfaceContainerHigh = gray, surfaceVariant = gray,
        onSurface = ink, onSurfaceVariant = ink, onBackground = ink, outline = Color.Gray,
    )
    val close: () -> Unit = { vm.panel = "" }
    val pick = rememberLauncherForActivityResult(OpenDocument()) { uri -> vm.importFile(uri) }
    val tree = rememberLauncherForActivityResult(OpenDocumentTree()) { uri -> if (uri != null) vm.task { vm.backup(uri) } }
    val pdf = rememberLauncherForActivityResult(CreateDocument("application/pdf")) { uri -> if (uri != null) vm.export(uri,"pdf") }
    val md = rememberLauncherForActivityResult(CreateDocument("text/markdown")) { uri -> if (uri != null) vm.export(uri,"md") }
    val command: (String) -> Unit = { key ->
        close()
        when (key) {
            "image", "pinImage", "record" -> {
                if (doc != null) vm.pendingImport = ImportTarget(doc, vm.side, key)
                pick.launch(if (key == "record") arrayOf("application/json", "text/*", "application/octet-stream") else arrayOf("image/*","application/pdf"))
            }
            "sample" -> vm.sample()
            "backup" -> tree.launch(null)
            "pdf" -> pdf.launch("SGline.pdf")
            "md" -> md.launch("SGline.md")
            else -> vm.action(key)
        }
    }
    BackHandler(doc != null || vm.panel.isNotBlank()) {
        when {
            vm.panel.isNotBlank() -> close()
            vm.selected.isNotEmpty() -> vm.resetSelection()
            vm.side == Side.BACK -> vm.action("back")
            else -> vm.shelf()
        }
    }
    MaterialTheme(colorScheme = palette) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (doc != null) Editor(vm, doc, command)
                else if (!vm.busy) Shelf(vm.books, { vm.open(it) }, { vm.open() }) { key,id ->
                    when (key) {
                        "rename" -> { vm.renameId = id; vm.input = vm.books.find { it.id == id }?.title.orEmpty(); vm.panel = "title" }
                        "trash", "restore" -> vm.manage(key,id)
                        else -> vm.panel = key
                    }
                }
                if (vm.busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
                if (vm.message.isNotBlank() || vm.savingError) {
                    Surface(Modifier.align(Alignment.TopCenter).padding(8.dp).clickable { vm.message = "" },
                        shape = RoundedCornerShape(16.dp), color = ink, contentColor = paper) {
                        Text(if (vm.savingError) "存檔失敗，請釋放空間後重試" else vm.message, Modifier.padding(12.dp), fontSize = 13.sp)
                    }
                }
                when (vm.panel) {
                    "diskMenu" -> DiskMenu({ k,v -> if (k == "image") command(k) else vm.action(k, if (k == "rewind") -v else v, true) }, close)
                    "courses", "topic", "memory", "search" -> Study(vm)
                    "transfer", "sync" -> if (doc != null) Transfer(vm,doc,close)
                    "", "disk", "correct" -> Unit
                    else -> Panel(vm,command,close)
                }
            }
        }
    }
}

@Composable private fun Editor(vm: Notebook, doc: Document, command: (String) -> Unit) {
    var view by remember { mutableStateOf<PaperView?>(null) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        val wide = maxWidth > maxHeight
        Column {
            Header(doc.book.title,doc.number,doc.book.pages,command)
            if (!wide) Tools(vm.brush,false,vm.ready,command) { vm.rewind(-it) }
            Row(Modifier.weight(1f)) {
                if (wide) Tools(vm.brush,true,vm.ready,command) { vm.rewind(-it) }
                Column(Modifier.weight(1f)) {
                    if (vm.pin.isNotBlank() && vm.side == Side.FRONT) Pin(vm)
                    if (vm.auto || vm.mine || vm.side == Side.BACK || vm.panel == "correct") {
                        val text = when {
                            vm.side == Side.BACK -> "背面草稿 · 不送出、不匯出、不沉澱"
                            vm.panel == "correct" -> "輕點正確的行或子式"
                            else -> listOfNotNull(if (vm.auto) "主動 · 每 ${vm.every} 筆" else null, if (vm.mine) "只看我寫的" else null).joinToString("    ")
                        }
                        Text(text,Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 18.dp, vertical = 5.dp),fontSize=13.sp)
                    }
                    ActionStrip(vm,command)
                    Box(Modifier.fillMaxSize()) {
                        key(doc,vm.side) {
                            AndroidView(factory = { context -> PaperView(context).also { p ->
                                view = p
                                p.contentDescription = "A4 書寫區"
                                p.onCursor = { vm.cursor = it }
                                p.onDisk = { vm.cursor = it; vm.panel = "disk" }
                                p.onTap = vm::tap
                                p.onHold = vm::hold
                                p.onControlDrag = vm::controlDrag
                                p.onContact = { doc.contact.value = it }
                                p.onStroke = { points, style, started -> if (vm.doc === doc) vm.stroke(points, style, started) }
                            } }, modifier = Modifier.fillMaxSize().semantics { contentDescription = "A4 書寫區" }, update = { p ->
                                if (p.tag != vm.revision) {
                                    p.tag = vm.revision
                                    val cache = vm.objects
                                    p.drawObject = { c,o -> cache.draw(c,o,vm.dark) }
                                }
                                p.show(vm.shown, vm.brush, if (vm.side == Side.BACK) Paper.GRID else vm.paper, vm.dark, vm.seam, vm.gap, vm.highlight)
                            })
                        }
                        Row(Modifier.align(Alignment.TopEnd)) {
                            SmallAction("圓盤") { command("disk") }
                            SmallAction(if (vm.side == Side.BACK) "正面" else "背面") { command("back") }
                        }
                    }
                }
            }
        }
        if (vm.panel == "disk") {
            val pt = view?.screenPoint(vm.cursor)
            val center = if (pt == null) Offset.Zero else Offset(pt.x,pt.y) - origin
            Disk(center,vm.left,{ k,v -> if (k == "image") command(k) else vm.action(k, if (k == "rewind") -v else v, true) }, { vm.panel = "" })
        }
    }
}

@Composable private fun Pin(vm: Notebook) {
    var collapsed by remember(vm.pin) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (vm.pin.startsWith("@asset:") && !collapsed) {
            val image by produceState<Bitmap?>(null,vm.pin) { value = withContext(Dispatchers.IO) { vm.objects.image(vm.pin.removePrefix("@asset:")) } }
            image?.let { Image(it.asImageBitmap(),"題目", Modifier.weight(1f).heightIn(max = 130.dp)) }
        } else Text(if (vm.pin.startsWith("@asset:")) "釘住的題目" else vm.pin, Modifier.weight(1f),maxLines = if (collapsed) 1 else 5)
        SmallAction(if (collapsed) "展開題目" else "收成一行") { collapsed = !collapsed }
        SmallAction("移除") { vm.pin("") }
    }
}

@Composable private fun ActionStrip(vm: Notebook, command: (String) -> Unit) {
    val selected = vm.selected.isNotEmpty()
    val answer = vm.answerItems
    if (!selected && answer.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment = Alignment.CenterVertically) {
        if (selected) {
            SmallAction("取消選取") { vm.resetSelection() }
            vm.selected.filterIsInstance<Obj>().singleOrNull()?.let { item ->
                if (item.kind != "image") SmallAction("編輯") { command("editObject") }
                if (item.source.contains('#')) SmallAction("回原頁") { command("source") }
                if (item.kind == "component") SmallAction("存到元件庫") { command("saveComponent") }
            }
            if (vm.side == Side.FRONT) SmallAction("主題") { command("courses") }
            for ((key,label) in listOf("ask" to "問", "convert" to "轉公式", "move" to "移動", "copy" to "複製", "pin" to "釘住", "delete" to "刪除")) SmallAction(label) { command(key) }
        } else {
            Text(if (vm.recorded) "本機回放" else "離線示例", Modifier.padding(horizontal=12.dp),fontSize=12.sp, color = Color.Gray)
            val sheets = answer.filterIsInstance<Obj>().filter { it.seam != null }
            if (sheets.isNotEmpty()) SmallAction(if (sheets.any { it.folded }) "展開說明" else "收起說明") { command("fold") }
            if (answer.any { !it.kept }) SmallAction("留下") { command("keep") }
            SmallAction("改指向") { command("correct") }
            SmallAction("刪除回答") { command("drop") }
        }
    }
}

@Composable internal fun SmallAction(label:String, onClick:()->Unit) {
    Text(label,Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha=.92f),RoundedCornerShape(9.dp))
        .clickable(onClick=onClick).padding(horizontal=12.dp,vertical=10.dp),fontWeight=FontWeight.Medium,fontSize=14.sp,maxLines=1)
}

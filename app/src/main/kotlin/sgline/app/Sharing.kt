package sgline.app

import sgline.app.i18n.LocalUiLanguage
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*
import sgline.app.export.Export
import sgline.app.route.EditorPanel
import sgline.app.snapshot.Sheets
import sgline.app.sync.DesktopSync
import sgline.app.sync.PreviewFactory
import sgline.app.transfer.Exchange
import sgline.scene.*

private fun Notebook.previews(style: Paper): PreviewFactory = { staging ->
    val cache = Objects(app, staging).also { it.language = ui }
    fun render(page: Page, output: File) {
        page.items.filterIsInstance<Obj>().forEach(cache::prepare)
        val bitmap = Sheets.render(page.items, style) { canvas, obj -> cache.draw(canvas, obj, false) }
        try {
            output.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw java.io.IOException("無法建立頁面預覽")
            }
        } finally { bitmap.recycle() }
    }
    ::render
}

private fun Notebook.sharedContent(d: Document, type: String): ByteArray = runBlocking {
    val (items,cache) = withContext(Dispatchers.Main) {
        check(doc === d && side == Side.FRONT && panel == EditorPanel.Transfer)
        val ids = selected.map { it.id }.toSet()
        page.exportable().filter { ids.isEmpty() || it.id in ids } to objects
    }
    if (items.isEmpty()) return@runBlocking ByteArray(0)
    val current = Page(items)
    val draw: (android.graphics.Canvas, Obj)->Unit = { canvas, obj -> cache.draw(canvas,obj,false) }
    items.filterIsInstance<Obj>().forEach(cache::prepare)
    when (type) {
        "md" -> Export.markdown(listOf(current), d.book.title, cache.language).encodeToByteArray()
        "tex" -> items.filterIsInstance<Obj>().filter { it.kind == "formula" }.joinToString("\n") { it.body }.encodeToByteArray()
        "png" -> ByteArrayOutputStream().use { out ->
            val bitmap = Sheets.render(items,paper,draw)
            try { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,out)) } finally { bitmap.recycle() }
            out.toByteArray()
        }
        "pdf" -> ByteArrayOutputStream().use { out ->
            Export.pdfPages(out) { consume ->
                Sheets.forEachSheet(current, paper, draw) { image ->
                    try { consume(image) } finally { image.recycle() }
                }
            }
            out.toByteArray()
        }
        else -> ByteArray(0)
    }
}

private fun Notebook.receiveShared(d: Document, bytes: ByteArray, mime: String, pinned: Boolean) = runBlocking {
    withContext(Dispatchers.Main) { check(doc === d && side == Side.FRONT && panel == EditorPanel.Transfer) }
    val text = if (mime == "text/plain") bytes.decodeToString(throwOnInvalidSequence = true).trim() else null
    val photos = if (text == null) Export.importBytes(bytes,File(d.dir,"assets")) else emptyList()
    require(text == null || text.isNotBlank() && text.length <= 4096)
    withContext(Dispatchers.Main) {
        check(doc === d && side == Side.FRONT && panel == EditorPanel.Transfer)
        when {
            text == null && pinned -> pin("@asset:${photos.first()}")
            text != null && pinned -> pin(text)
            text != null -> insertNow("text",text)
            else -> placeImages(photos,false)
        }
    }
    withContext(storage) { d.flush(); check(!d.failed) }
    withContext(Dispatchers.Main) { notice(ui.received(pinned)) }
}

@Composable internal fun Transfer(vm: Notebook, d: Document, close: ()->Unit) {
    val ui = LocalUiLanguage.current
    if (vm.side != Side.FRONT) {
        LaunchedEffect(d) { close(); vm.notice(ui.privateTransfer) }
        return
    }
    val sync = vm.panel == EditorPanel.Sync
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var warning by remember { mutableStateOf("") }
    var continuation by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(d,sync) {
        address = ""; code = ""; warning = ""
        if (!sync) {
            val exchange = Exchange(vm.app, { bytes,mime,pin -> vm.receiveShared(d,bytes,mime,pin) }, { type -> vm.sharedContent(d,type) }, ui)
            try {
                address = withContext(Dispatchers.IO) { exchange.start() }
                code = exchange.code
                delay(600000L)
                warning = ui.expired
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { warning = ui.transferError }
            finally { withContext(NonCancellable + Dispatchers.IO) { exchange.close() } }
        }
    }
    AlertDialog(onDismissRequest=close,title={Text(if (sync) ui.syncDesktop else ui.toComputer)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if (sync) {
                Text(ui.syncHint(d.book.title))
                OutlinedTextField(address,{ address = it },label={Text(ui.localAddress)},singleLine=true)
                OutlinedTextField(code,{ code=it },label={Text(ui.pairCode)},singleLine=true)
                Button(onClick={
                    working=true; warning=""
                    scope.launch {
                        try {
                            withContext(storage) { d.flush(); check(!d.failed) }
                            val result = withContext(Dispatchers.IO) { DesktopSync.sync(vm.app, address, code, vm.library, d.book.id, vm.previews(vm.paper), ui) }
                            continuation = result.continuation
                            warning = if (result.error == null) ui.synced else ui.syncError
                        } catch (e: Exception) { warning = ui.syncError }
                        finally { working = false }
                    }
                }, enabled=!working && code.isNotBlank() && address.isNotBlank()) { Text(if (working) ui.syncing else ui.syncBook) }
                if (continuation.isNotEmpty()) {
                    Text(continuation)
                    TextButton(onClick={vm.insert("text",continuation);close()}) { Text(ui.appendText) }
                }
            } else {
                Text(ui.pairInstructions)
                Text(address,fontSize=17.sp)
                Text(code,fontSize=32.sp,letterSpacing=4.sp)
                Text(if (vm.selected.isEmpty()) ui.sharePage else ui.shareSelection)
                Text(ui.pairLimit)
                TextButton(onClick={vm.panel = EditorPanel.Sync}) { Text(ui.syncDesktop) }
            }
            if (warning.isNotBlank()) Text(warning)
        }
    },confirmButton={TextButton(onClick=close){Text(ui.close)}})
}

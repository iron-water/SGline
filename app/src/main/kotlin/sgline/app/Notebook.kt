package sgline.app

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONObject
import sgline.ai.record.Recording
import sgline.app.chrome.InkColors
import sgline.app.export.Backup
import sgline.app.export.Export
import sgline.app.library.Library
import sgline.app.shelf.Book
import sgline.app.snapshot.Sheets
import sgline.scene.*
import sgline.store.PageLog

internal class Notebook(val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("desk", 0)
    val library = Library(File(app.filesDir, "notes"))
    var books by mutableStateOf(emptyList<Book>())
    var doc by mutableStateOf<Document?>(null)
    var page by mutableStateOf(Page())
    var side by mutableStateOf(Side.FRONT)
    var paper by mutableStateOf(Paper.DOTS)
    var brush by mutableStateOf(Brush())
    var dark by mutableStateOf(prefs.getBoolean("dark", false))
    var left by mutableStateOf(false)
    var mine by mutableStateOf(false)
    var auto by mutableStateOf(prefs.getBoolean("auto", false))
    var every by mutableIntStateOf(prefs.getInt("every", 40))
    var talk by mutableStateOf(prefs.getString("talk", "quiet") ?: "quiet")
    var pin by mutableStateOf("")
    var ready by mutableStateOf(false)
    var panel by mutableStateOf("")
    var input by mutableStateOf("")
    var message by mutableStateOf("")
    var savingError by mutableStateOf(false)
    var busy by mutableStateOf(true)
    var revision by mutableIntStateOf(0)
    var answer by mutableStateOf("")
    var target by mutableStateOf<String?>(null)
    var selected by mutableStateOf<List<Item>>(emptyList())
    var highlight by mutableStateOf<Box?>(null)
    var cursor = Pt(260f, 150f)
    var dialog: Dialogue? = null
    lateinit var objects: Objects
    var renameId = ""
    var pendingJump: String? = null
    var pendingImport: ImportTarget? = null
    var editing: Obj? = null
    var fillPart = ""
    var recorded by mutableStateOf(File(app.filesDir, "response.json").isFile)
    private var status: Job? = null
    private var fade: Job? = null
    private var move = false
    val answerItems get() = if (answer.isBlank() || mine || side == Side.BACK) emptyList() else page.items.filter { it.qa == answer }
    val visible get() = page.visible(side, mine).filterNot { it is Obj && it.folded }
    val seam get() = visible.filterIsInstance<Obj>().firstOrNull { it.seam != null }?.seam
    val shown get() = visible.filterNot { it is Obj && it.seam != null && it.seam != seam }
    val gap get() = seam?.let { at -> (shown.filterIsInstance<Obj>().filter { it.seam == at }.maxOfOrNull { it.box.bottom } ?: at) - at + 12f } ?: 0f

    init {
        val last = prefs.getString("last", null)
        if (last != null) open(last) else refresh()
    }
    fun notice(text: String) {
        message = text; status?.cancel()
        status = viewModelScope.launch { delay(3800); message = "" }
    }
    fun flash(key: String, box: Box?) {
        target = key; highlight = box; fade?.cancel()
        fade = viewModelScope.launch { delay(900); if (selected.isEmpty()) highlight = null }
    }
    fun task(work: suspend () -> Unit) = viewModelScope.launch {
        try { work() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice(e.message?.take(90) ?: "操作未完成") }
        catch (_: LinkageError) { notice("此引擎未能載入") }
    }
    fun refresh() = task {
        try { books = withContext(Dispatchers.IO) { library.list() } } finally { busy = false }
    }
    fun manage(action: String, id: String, title: String = "") = task {
        withContext(storage) {
            when (action) {
                "trash" -> library.trash(id)
                "restore" -> library.restore(id)
                "rename" -> library.rename(id, title)
            }
        }
        if (doc?.book?.id == id) open(id, doc?.number) else refresh()
    }
    fun open(id: String? = null, number: Int? = null) {
        if (number != null && number < 1) return
        val old = doc
        if (busy && old != null) return
        busy = true; panel = ""
        task {
            try {
                val d = withContext(storage) {
                    old?.let { it.flush(); check(!it.failed) { "原稿尚未存檔，請重試" } }
                    Document.open(library, id, number, old)
                }
                if (old != null) {
                    old.awaitSaved()
                    archive(old)
                }
                dialog?.close()
                objects = Objects(app, d.dir)
                doc = d; page = d.history.page; pin = d.pinned
                side = Side.FRONT; mine = false; savingError = false; ready = false; resetSelection()
                cursor = Pt(164f, 104f)
                answer = page.items.lastOrNull { it.qa.isNotBlank() }?.qa.orEmpty()
                prefs.edit().putString("last", d.book.id).apply()
                dialog = Dialogue(app, this@Notebook, d)
                prepare(page.items)
                pendingJump?.let { id ->
                    val box = Targets.index(visible)[id] ?: visible.firstOrNull { it.id == id }?.box
                    if (box != null) flash(id,box) else notice("此落點已移除，已開啟原頁")
                    pendingJump = null
                }
            } catch (e: Exception) {
                if (old == null) { prefs.edit().remove("last").apply(); refresh() }
                throw e
            } finally { busy = false }
        }
    }
    fun shelf() {
        val d = doc ?: return
        if (busy) return
        busy = true
        task {
            try {
                d.awaitSaved()
                archive(d)
                dialog?.close(); dialog = null; doc = null; page = Page(); panel = ""; resetSelection()
                prefs.edit().remove("last").apply()
                books = withContext(Dispatchers.IO) { library.list() }
            } finally { busy = false }
        }
    }
    fun allPages(d: Document) = (1..library.open(d.book.id).pages).map { PageLog(library.page(d.book.id, it)).readPage() }
    private fun archive(d: Document) {
        val cache = objects
        val style = paper
        val snapshot = page
        val backup = prefs.getString("backup", null)
        val readyToRead = writer.async { d.flush(); !d.failed }
        task {
            if (!readyToRead.await()) return@task
            withContext(Dispatchers.IO) {
                d.log.snapshot()
                val pages = allPages(d)
                File(d.dir, "note.md").replaceAtomically(Export.markdown(pages, d.book.title).encodeToByteArray())
                val contents = snapshot.exportable().filterNot { it is Obj && it.seam != null }
                contents.filterIsInstance<Obj>().forEach { runCatching { cache.prepare(it) } }
                val img = Sheets.render(contents, style) { c, o -> cache.draw(c, o, false) }
                val bytes = ByteArrayOutputStream()
                img.compress(Bitmap.CompressFormat.PNG, 100, bytes); img.recycle()
                library.preview(d.book.id, d.number).replaceAtomically(bytes.toByteArray())
                if (!backup.isNullOrEmpty()) Backup.sync(app, Uri.parse(backup), d.dir)
            }
        }
    }
    fun pause() { doc?.let(::archive) }
    fun backup(tree: Uri) {
        app.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        prefs.edit().putString("backup", tree.toString()).apply(); pause()
    }
    fun configure() {
        prefs.edit().putBoolean("dark", dark).putBoolean("auto", auto).putInt("every", every).putString("talk", talk).apply()
        dialog?.configure()
    }
    fun prepare(items: List<Item>) {
        val cache = objects
        val list = items.filterIsInstance<Obj>()
        if (list.isEmpty()) return
        task {
            withContext(Dispatchers.Default) { list.forEach { runCatching { cache.prepare(it) } } }
            if (cache === objects) revision++
        }
    }
    fun resetSelection() { target = null; highlight = null; selected = emptyList(); move = false }
    fun commit(edit: Edit, ai: Boolean = false) {
        val d = doc ?: return
        if (edit.put.isEmpty() && edit.remove.isEmpty() && edit.answer == null) return
        val before = page
        d.append(edit) { failed -> if (doc === d) savingError = failed }
        page = d.history.page
        if (!ai) {
            resetSelection(); ready = false
            if (side == Side.FRONT) dialog?.edited(before, edit)
        }
        prepare(edit.put)
    }
    fun stroke(points: List<Pt>, style: Brush, started: Long) {
        val d = doc ?: return
        if (points.isEmpty()) return
        if (move && selected.isNotEmpty()) {
            val delta = points.last()
            val b = selected.map { it.box }.reduce(Box::union)
            val edit = Editing.move(selected, delta.x - b.cx, delta.y - b.cy)
            if (edit.put.isEmpty()) notice("請移到紙張範圍內") else commit(edit)
            return
        }
        when (style.tool) {
            Tool.ERASER, Tool.PARTIAL -> commit(Editing.erase(shown, points, style.tool == Tool.PARTIAL) { d.fresh("S") })
            Tool.LASSO -> select(Editing.lasso(shown, points))
            Tool.PAN -> Unit
            else -> {
                val raw = Stroke(d.fresh("S"), points, style, started, side = side)
                val stroke = raw.copy(line = Targets.line(page.items, raw, d.fresh("L")))
                commit(Edit(listOf(stroke), action = "ink"))
            }
        }
    }
    fun select(items: List<Item>) {
        resetSelection(); selected = items
        highlight = items.map { it.box }.reduceOrNull(Box::union)
        target = items.firstOrNull()?.targetId()
        if (items.isEmpty()) notice("沒有選到內容")
    }
    fun tap(p: Pt): Boolean {
        cursor = p
        if (move) return false
        val at = shown.filterIsInstance<Obj>().lastOrNull { it.box.contains(p.x, p.y) }
        if (at != null && panel != "correct" && interact(at,p)) return true
        if (at != null && at.qa.isNotEmpty()) { answer = at.qa; return true }
        if (panel == "correct" || target != null) {
            val parts = objects.parts(shown)
            val id = parts.entries.asSequence().filter { it.value.contains(p.x, p.y) }
                .minByOrNull { it.value.width * it.value.height }?.key
                ?: Targets.pick(shown, emptyList(), p)
            if (id != null) {
                val correcting = panel == "correct"; panel = ""
                flash(id, parts[id] ?: Targets.index(shown)[id]); if (correcting) dialog?.ask("ask")
                return true
            }
        }
        return false
    }
    fun hold(p: Pt) { select(shown.filter { it.box.pad(3f).contains(p.x,p.y) }.takeLast(1)) }
    fun rewind(count: Int) {
        val d = doc ?: return
        val steps = count.coerceIn(-100000, d.history.depth)
        repeat(kotlin.math.abs(steps)) {
            val edit = (if (steps >= 0) d.history.undo() else d.history.redo()) ?: return
            commit(edit)
        }
    }
    fun pin(value: String) {
        val d = doc ?: return
        if (side == Side.BACK) return
        pin = value
        task { withContext(storage) { library.pin(d.book.id, value) } }
    }
    fun insert(kind: String, body: String) = task { insertNow(kind, body) }
    suspend fun insertNow(kind: String, body: String) {
        val d = checkNotNull(doc)
        val at = cursor; val face = side; val cache = objects
        require(kind != "text" || body.isNotBlank())
        withContext(Dispatchers.Main.immediate) {
            val (width,height) = withContext(Dispatchers.Default) {
                when (kind) {
                    "formula" -> cache.formula(body).let { f -> val s = minOf(1f, 547f / f.width, 740f / f.height); (f.width * s + 2f) to (f.height * s + 2f) }
                    "image" -> requireNotNull(cache.image(body)).let { img -> val s = minOf(460f / img.width, 420f / img.height); img.width * s to img.height * s }
                    "text" -> 380f to (28f + 23f * (body.length / 23)) .coerceAtMost(790f)
                    else -> 460f to 198f
                }
            }
            check(doc === d && face == side) { "頁面已改變，請重新插入" }
            val x = (at.x - width / 2f).coerceIn(14f, PAGE_W - width - 14f)
            val y = (at.y + 14f).coerceIn(12f, PAGE_H - height - 12f)
            val initial = Box(x,y,x+width,y+height)
            val pos = if (visible.none { it.box.intersects(initial) }) initial else Targets.blank(visible, initial, width, height) ?: initial
            val item = Obj(d.fresh(when(kind) { "formula" -> "F"; "image", "plot", "figure" -> "P"; else -> "C" }), kind, pos, body, side = face)
            withContext(Dispatchers.Default) { cache.prepare(item) }
            check(doc === d && face == side) { "頁面已改變，請重新插入" }
            commit(Edit(listOf(item), action = if (kind == "image") "asset" else "insert"))
            cursor = Pt(pos.cx, pos.bottom)
            flash(item.id, pos)
        }
    }
    fun importFile(uri: Uri?) = task {
        val target = pendingImport ?: return@task
        pendingImport = null
        if (uri == null) return@task
        val d = target.checkCurrent(doc, side)
        val kind = target.kind
        if (kind == "record") {
            withContext(Dispatchers.IO) {
                val data = requireNotNull(app.contentResolver.openInputStream(uri)).use { stream ->
                    val out = ByteArrayOutputStream(); val chunk = ByteArray(8192)
                    while (true) {
                        val n = stream.read(chunk); if (n < 0) break
                        require(out.size() + n <= 512 * 1024); out.write(chunk, 0, n)
                    }
                    out.toByteArray()
                }
                require(Recording.parse(data.decodeToString(), "L1").isNotEmpty())
                File(app.filesDir, "response.json").replaceAtomically(data)
            }
            recorded = true; notice("已選用本機回放")
        } else {
            val images = withContext(Dispatchers.IO) { Export.importAsset(app, uri, File(d.dir,"assets")) }
            target.checkCurrent(doc, side)
            placeImages(images, kind == "pinImage")
        }
    }
    suspend fun placeImages(names: List<String>, pinned: Boolean) {
        require(names.isNotEmpty())
        val d = checkNotNull(doc)
        val face = side
        if (pinned) {
            check(face == Side.FRONT)
            pin("@asset:${names.first()}")
            return
        }
        insertNow("image", names.first())
        if (names.size > 1) {
            d.appendImages(library, names.drop(1), face)
            if (doc === d) notice("另 ${names.size - 1} 頁已附在末尾")
        }
    }
    fun sample() = task {
        withContext(Dispatchers.IO) { File(app.filesDir,"response.json").delete() }; recorded = false
    }
    fun export(uri: Uri, kind: String) = task {
        val d = doc ?: return@task
        val cache = objects
        val pages = withContext(storage) { allPages(d) }
        withContext(Dispatchers.IO) {
            requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { out ->
                if (kind == "md") out.write(Export.markdown(pages,d.book.title).encodeToByteArray())
                else {
                    val images = pages.flatMap { p ->
                        p.exportable().filterIsInstance<Obj>().forEach(cache::prepare)
                        Sheets.export(p, paper) { c,o -> cache.draw(c,o,false) }
                    }
                    try { Export.pdf(images,out) } finally { images.forEach(Bitmap::recycle) }
                }
            }
        }
        notice("已匯出正面與留下的回答")
    }
    fun query(effect: JSONObject, snapshot: JSONObject): JSONObject {
        val args = effect.getJSONObject("arguments")
        val value = when (effect.optString("name")) {
            "look" -> snapshot
            "read_page" -> doc?.let { d -> args.optInt("page").takeIf { it in 1..d.book.pages }?.let { n ->
                Export.markdown(listOf(PageLog(library.page(d.book.id,n)).readPage()), "第 $n 頁")
            } }
            "search_notes" -> library.list().filterNot { it.trashed }.mapNotNull { b ->
                val md = File(library.directory(b.id),"note.md")
                if (md.isFile) md.useLines { lines -> lines.firstOrNull { it.contains(args.optString("query"),true) } } else null
            }.take(8).joinToString("\n")
            else -> null
        }
        return json("req" to effect.getInt("req"), "id" to effect.getString("id"), "ok" to (value != null), "value" to value)
    }
    fun action(key: String, amount: Float = 0f, disk: Boolean = false) {
        val d = doc ?: return
        val mark = cursor
        panel = ""
        val line = if (disk || selected.isEmpty()) Targets.pick(shown, emptyList(), mark) else selected.firstOrNull()?.targetId()
        val relevant = selected.ifEmpty { shown.filter { it.targetId() == line } }
        when (key) {
            "ask", "check", "draw", "hint", "explain" -> if (side == Side.FRONT) { mine = false; dialog?.ask(key, if (disk) mark else null) } else notice("背面草稿不送出")
            "undo" -> rewind(1)
            "redo" -> rewind(-1)
            "rewind" -> if (amount == 0f) panel = "rewind" else rewind(amount.toInt())
            "newPage" -> open(d.book.id,d.book.pages + 1)
            "prev" -> open(d.book.id,d.number - 1)
            "next" -> open(d.book.id,d.number + 1)
            "shelf" -> shelf()
            "organize" -> organize()
            "editObject", "source", "saveComponent" -> editSelection(key)
            in componentNames -> insertComponent(key)
            "back" -> { dialog?.cancel(); resetSelection(); side = if (side == Side.FRONT) Side.BACK else Side.FRONT }
            "black", "red", "blue", "highlight" -> {
                val color = when (key) { "red" -> InkColors.RED; "blue" -> InkColors.BLUE; "highlight" -> InkColors.HIGHLIGHT; else -> InkColors.BLACK }
                if (selected.isNotEmpty()) {
                    commit(Edit(selected.filterIsInstance<Stroke>().filter { it.author == Author.USER }.map { it.copy(brush = it.brush.copy(color = color)) }, action = "color"))
                } else if (color == brush.color && brush.tool in listOf(Tool.PEN,Tool.HIGHLIGHTER)) panel = "width"
                else brush = if (key == "highlight") Brush(Tool.HIGHLIGHTER,color,10f) else Brush(Tool.PEN,color,if (brush.tool == Tool.PEN) brush.width else 1.6f)
            }
            "width" -> if (amount > 0f) brush = brush.copy(width = amount * 72f / 25.4f) else panel = "width"
            "erase", "partial", "lasso", "pan" -> { resetSelection(); brush = brush.copy(tool = when(key) { "erase" -> Tool.ERASER; "partial" -> Tool.PARTIAL; "pan" -> Tool.PAN; else -> Tool.LASSO }) }
            "line" -> select(relevant)
            "copy" -> commit(Editing.move(relevant,10f,18f) { d.fresh("C") })
            "move" -> { move = true; notice("拖到新的位置") }
            "delete", "eraseLine" -> commit(Edit(remove = relevant.map(Item::id), action = "erase"))
            "eraseAI" -> commit(Edit(remove = visible.filter { it.author == Author.AI }.map(Item::id), action = "erase"))
            "keep" -> commit(Edit(answerItems.map { it.retain(true) }, action = "keep"))
            "drop" -> { commit(Edit(remove = answerItems.map(Item::id), action = "erase")); answer = "" }
            "fold" -> {
                val strip = answerItems.filterIsInstance<Obj>().filter { it.seam != null }
                val opening = strip.any { it.folded }
                val changed = visible.filterIsInstance<Obj>().filter { it.seam != null && it.qa != answer }.map { it.copy(folded = true) }
                commit(Edit(changed + strip.map { it.copy(folded = !opening) }, action = "fold"))
            }
            "convert", "formula", "text", "title", "pin" -> {
                val o = relevant.filterIsInstance<Obj>().firstOrNull()
                input = when (key) {
                    "title" -> d.book.title
                    "pin" -> if (o?.kind == "image") "@asset:${o.body}" else o?.body ?: pin
                    "convert", "formula" -> if (o?.kind == "formula") o.body else if (key == "convert") "" else SAMPLE_FORMULA
                    else -> ""
                }
                renameId = d.book.id; panel = key
            }
            "mine" -> { mine = !mine; resetSelection() }
            "dark" -> { dark = !dark; configure() }
            "left" -> left = !left
            "paper" -> paper = Paper.entries[(paper.ordinal + 1) % Paper.entries.size]
            else -> panel = key
        }
    }
    override fun onCleared() { dialog?.close(); super.onCleared() }
}

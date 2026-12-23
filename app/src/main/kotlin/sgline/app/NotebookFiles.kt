package sgline.app

import android.graphics.Bitmap
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import sgline.ai.record.Recording
import sgline.app.export.Backup
import sgline.app.export.Export
import sgline.app.snapshot.Sheets
import sgline.scene.*
import sgline.store.PageLog

internal fun Notebook.allPages(d: Document) = (1..library.open(d.book.id).pages).map { PageLog(library.page(d.book.id, it)).readPage() }
internal fun Notebook.archive(d: Document) {
    val style = paper
    val language = ui
    val snapshot = page
    val backup = backupUri
    val readyToRead = writer.async { d.flush(); !d.failed }
    task {
        if (!readyToRead.await()) return@task
        archiveLock.withLock {
            withContext(Dispatchers.IO) { d.log.snapshot() }
            withContext(Dispatchers.IO) {
                val cache = Objects(app, d.dir).also { it.language = language }
                val pages = allPages(d)
                File(d.dir, "note.md").replaceAtomically(Export.markdown(pages, d.book.title, language).encodeToByteArray())
                val contents = snapshot.exportable()
                contents.filterIsInstance<Obj>().forEach { runCatching { cache.prepare(it) } }
                val img = Sheets.render(contents, style) { c, o -> cache.draw(c, o, false) }
                val bytes = ByteArrayOutputStream()
                try { check(img.compress(Bitmap.CompressFormat.PNG, 100, bytes)) } finally { img.recycle() }
                library.preview(d.book.id, d.number).replaceAtomically(bytes.toByteArray())
            }
            if (doc == null) refresh()
            if (!backup.isNullOrEmpty()) withContext(Dispatchers.IO) { Backup.sync(app, Uri.parse(backup), d.dir, language) }
        }
    }
}
internal fun Notebook.pause() { doc?.let(::archive) }
internal fun Notebook.backup(tree: Uri) {
    app.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    backupUri = tree.toString()
    app.getSharedPreferences("desk", 0).edit().putString("backup", backupUri).apply()
    pause()
}
internal fun Notebook.pin(value: String) {
    val d = doc ?: return
    if (side == Side.BACK) return
    task {
        withContext(storage) { library.pin(d.book.id, value) }
        if (doc === d) pin = value
    }
}
internal fun Notebook.insert(kind: String, body: String) = task { insertNow(kind, body) }
internal suspend fun Notebook.insertNow(kind: String, body: String) {
    val d = checkNotNull(doc)
    val at = cursor ?: Pt(164f, 104f)
    val face = side; val cache = objects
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
        check(doc === d && face == side) { ui.pageChanged }
        val x = (at.x - width / 2f).coerceIn(14f, PAGE_W - width - 14f)
        val y = (at.y + 14f).coerceIn(12f, PAGE_H - height - 12f)
        val initial = Box(x,y,x+width,y+height)
        val base = visible.filter { it.seam == null }
        val pos = if (base.none { it.box.intersects(initial) }) initial else Targets.blank(base, initial, width, height) ?: initial
        val item = Obj(d.fresh(when(kind) { "formula" -> "F"; "image", "plot", "figure" -> "P"; else -> "C" }), kind, pos, body, side = face)
        withContext(Dispatchers.Default) { cache.prepare(item) }
        check(doc === d && face == side) { ui.pageChanged }
        commit(Edit(listOf(item), action = if (kind == "image") "asset" else "insert"))
        cursor = Pt(pos.cx, pos.bottom)
        flash(item.id, pos)
    }
}
internal fun Notebook.importFile(uri: Uri?) = task {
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
        dialog?.cancel()
        recorded = true
        dialog?.configure()
        notice(ui.recordSelected)
    } else {
        val images = withContext(Dispatchers.IO) { Export.importAsset(app, uri, File(d.dir,"assets")) }
        target.checkCurrent(doc, side)
        placeImages(images, kind == "pinImage")
    }
}
internal suspend fun Notebook.placeImages(names: List<String>, pinned: Boolean) {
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
        if (doc === d) notice(ui.appended(names.size - 1))
    }
}
internal fun Notebook.sample() = task {
    dialog?.cancel()
    withContext(Dispatchers.IO) {
        val file = File(app.filesDir, "response.json")
        check(!file.exists() || file.delete()) { ui.exitReplayError }
    }
    recorded = false
    dialog?.configure()
}
internal fun Notebook.export(uri: Uri, kind: String) = task {
    val d = doc ?: return@task
    val style = paper
    val language = ui
    require(side == Side.FRONT) { ui.frontFirst }
    d.awaitSaved()
    withContext(Dispatchers.IO) {
        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { out ->
            if (kind == "md") out.write(Export.markdown(allPages(d), d.book.title, language).encodeToByteArray())
            else {
                val cache = Objects(app, d.dir).also { it.language = language }
                Export.pdfPages(out) { consume ->
                    for (number in 1..library.open(d.book.id).pages) {
                        val p = PageLog(library.page(d.book.id, number)).readPage()
                        p.exportable().filterIsInstance<Obj>().forEach(cache::prepare)
                        Sheets.forEachSheet(p, style, { c, o -> cache.draw(c, o, false) }) { image ->
                            try { consume(image) } finally { image.recycle() }
                        }
                    }
                }
            }
        }
    }
    notice(ui.exported)
}

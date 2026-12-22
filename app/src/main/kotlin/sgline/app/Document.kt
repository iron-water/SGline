package sgline.app

import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import sgline.app.library.Library
import sgline.app.shelf.Book
import sgline.scene.*
import sgline.store.PageLog
import java.io.File
import java.util.concurrent.Executors

// Keep in-flight pen-up writes independent from the Activity lifecycle and AI queues.
internal val storage = Executors.newSingleThreadExecutor { Thread(it, "SGline-pages") }.asCoroutineDispatcher()
internal val writer = CoroutineScope(SupervisorJob() + storage)

internal fun File.replaceAtomically(bytes: ByteArray) {
    parentFile?.mkdirs()
    val atomic = AtomicFile(this)
    val out = atomic.startWrite()
    try {
        out.write(bytes)
        atomic.finishWrite(out)
    } catch (e: Throwable) {
        atomic.failWrite(out)
        throw e
    }
}

/** Ids are reserved before opening the page, including ranges unused after a crash. */
internal class Document private constructor(
    initialBook: Book, val dir: File, val number: Int, val pinned: String,
    val log: PageLog, val history: History, private val block: Long,
) {
    var book by mutableStateOf(initialBook)
        private set
    val contact = MutableStateFlow(false)
    private var sequence = 0

    // Main thread. If a pen-up arrives while IO is pending, include that transaction too.
    suspend fun awaitSaved() {
        do {
            contact.first { !it }
            val observed = history.page
            withContext(storage) { flush(); check(!failed) { "存檔失敗，請釋放空間後重試" } }
        } while (contact.value || history.page !== observed)
    }

    suspend fun appendImages(library: Library, names: List<String>, face: Side) {
        if (names.isEmpty()) return
        val id = book.id
        val latest = withContext(storage) {
            val first = library.open(id).pages + 1
            for ((offset, name) in names.withIndex()) {
                val n = first + offset
                library.ensurePage(id, n)
                val image = Obj(fresh("P"), "image", Box(16f,16f,579f,826f), name, side = face)
                PageLog(library.page(id,n)).append(Edit(listOf(image),action="asset"))
            }
            library.open(id)
        }
        if (latest.pages > book.pages) book = latest
    }
    @Synchronized fun fresh(prefix: String): String {
        check(++sequence < BLOCK)
        return "$prefix${block + sequence}"
    }
    private val pending = ArrayDeque<Edit>()
    @Volatile var failed = false
        private set

    fun append(edit: Edit, report: (Boolean) -> Unit) {
        history.record(edit)
        writer.launch {
            pending.addLast(edit)
            flush()
            withContext(Dispatchers.Main) { report(failed) }
        }
    }

    // Only accessed on storage. A failed append stays queued, before subsequent edits.
    fun flush() {
        try {
            while (pending.isNotEmpty()) {
                log.append(pending.first())
                pending.removeFirst()
            }
            failed = false
        } catch (_: Exception) { failed = true }
    }

    companion object {
        private const val BLOCK = 1_000_000L
        fun open(library: Library, id: String?, page: Int?, active: Document? = null): Document {
            val first = if (id == null) library.create() else library.open(id)
            val n = page ?: library.current(first.id)
            library.ensurePage(first.id, n)
            val dir = library.directory(first.id)
            val reserve = File(dir, "numbers")
            val from = AtomicFile(reserve).let { if (it.baseFile.exists()) it.readFully().decodeToString().toLong() else 0L }
            reserve.replaceAtomically((from + BLOCK).toString().encodeToByteArray())
            val log = PageLog(library.page(first.id, n))
            // Same-page reloads share the original history through the final pen-up.
            val history = active?.takeIf { it.book.id == first.id && it.number == n }?.history ?: History(log.read())
            library.remember(first.id, n)
            return Document(library.open(first.id), dir, n, library.pinned(first.id), log, history, from)
        }
    }
}

internal class ImportTarget(private val document: Document, private val face: Side, val kind: String) {
    fun checkCurrent(current: Document?, currentFace: Side): Document {
        check(document === current && face == currentFace) { "已切換頁面，請重新選擇要匯入的檔案" }
        check(kind != "pinImage" || face == Side.FRONT) { "背面不能釘住題目" }
        return document
    }
}

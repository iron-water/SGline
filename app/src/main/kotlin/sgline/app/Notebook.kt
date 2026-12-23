package sgline.app

import sgline.app.i18n.problem

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import sgline.app.courses.CourseJobs
import sgline.app.library.Library
import sgline.app.route.AppRoute
import sgline.app.route.EditorPanel
import sgline.app.settings.Preferences
import sgline.app.settings.PreferencesStore
import sgline.app.shelf.Book
import sgline.scene.*

internal class Notebook(val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("desk", 0)
    val library = Library(File(app.filesDir, "notes"))
    var books by mutableStateOf(emptyList<Book>())
    var doc by mutableStateOf<Document?>(null)
    var page by mutableStateOf(Page())
    var side by mutableStateOf(Side.FRONT)
    val settings = PreferencesStore(app)
    val dark get() = settings.value.dark
    val left get() = settings.value.left
    val paper get() = settings.value.paper
    val diskEnabled get() = settings.value.disk
    val auto get() = settings.value.auto
    val every get() = settings.value.every
    val talk get() = settings.value.talk
    var brush: Brush
        get() = settings.value.brush
        set(value) = configure(settings.value.copy(brush = value))
    var mine by mutableStateOf(false)
    var aiBusy by mutableStateOf(false)
    var aiPreview by mutableStateOf("")
    var needsKey by mutableStateOf(false)
    var courseHistory by mutableStateOf(false)
    var route by mutableStateOf(AppRoute.Shelf)
    var panel by mutableStateOf(EditorPanel.None)
    var cursorSeam: Float? = null
    var backupUri by mutableStateOf(prefs.getString("backup", null))
    val archiveLock = Mutex()
    var listVersion = 0L
    var pin by mutableStateOf("")
    var ready by mutableStateOf(false)
    var input by mutableStateOf("")
    val ui get() = settings.value.language
    var message by mutableStateOf("")
    var savingError by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    var answer by mutableStateOf("")
    var target by mutableStateOf<String?>(null)
    var selected by mutableStateOf<List<Item>>(emptyList())
    var highlight by mutableStateOf<Box?>(null)
    // A toolbar command before first contact must not target a fabricated pen position.
    var cursor: Pt? = null
    var dialog: Dialogue? = null
    lateinit var objects: Objects
    var renameId = ""
    var pendingImport: ImportTarget? = null
    var editing: Obj? = null
    var fillPart = ""
    var recorded by mutableStateOf(false)
    private var status: Job? = null
    private var fade: Job? = null
    var move = false
    val answerItems get() = if (answer.isBlank() || mine || side == Side.BACK) emptyList() else page.items.filter { it.side == Side.FRONT && it.qa == answer }
    val visible get() = page.visible(side, mine)
    val shown get() = visible.filterNot { it.folded }

    fun configure(next: Preferences) {
        val old = settings.value
        settings.update(next)
        if (old.language != next.language) {
            message = ""
            if (::objects.isInitialized) objects.language = next.language
        }
        if (next.idle != old.idle || next.charging != old.charging) CourseJobs.configure(app, next.idle, next.charging)
        if (next.auto != old.auto || next.every != old.every || next.talk != old.talk) dialog?.configure()
    }

    fun navigate(next: AppRoute, history: Boolean = false) {
        if (busy || doc?.contact?.value == true) return
        panel = EditorPanel.None
        courseHistory = history
        if (next == AppRoute.Shelf && doc != null) return shelf()
        if (next == AppRoute.Editor && doc == null) return
        if (next != AppRoute.Editor) dialog?.cancel()
        route = next
    }

    fun back() {
        when {
            panel != EditorPanel.None -> panel = EditorPanel.None
            route != AppRoute.Editor -> navigate(if (doc != null) AppRoute.Editor else AppRoute.Shelf)
            needsKey -> needsKey = false
            selected.isNotEmpty() -> resetSelection()
            side == Side.BACK -> action("back")
            else -> shelf()
        }
    }

    init {
        task { recorded = withContext(Dispatchers.IO) { File(app.filesDir, "response.json").isFile } }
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
        catch (e: Exception) { notice(ui.problem(e, ui.operationFailed)) }
        catch (_: LinkageError) { notice(ui.engineFailed) }
    }
    fun refresh() {
        val version = ++listVersion
        task {
            val result = withContext(Dispatchers.IO) { library.list() }
            if (version == listVersion) books = result
        }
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
    fun open(id: String? = null, number: Int? = null, jumpTo: String? = null) {
        if (number != null && number < 1) return
        val old = doc
        if (busy) return
        busy = true; panel = EditorPanel.None
        task {
            try {
                old?.awaitSaved()
                dialog?.cancel()
                val d = withContext(storage) {
                    Document.open(library, id, number, old)
                }
                if (old != null) {
                    old.awaitSaved()
                    archive(old)
                }
                dialog?.close()
                objects = Objects(app, d.dir)
                objects.language = ui
                doc = d; page = d.history.page; pin = d.pinned
                side = Side.FRONT; mine = false; savingError = false; ready = false; resetSelection()
                route = AppRoute.Editor; cursorSeam = null; aiPreview = ""; aiBusy = false; needsKey = false
                cursor = null
                answer = page.items.lastOrNull { it.qa.isNotBlank() }?.qa.orEmpty()
                prefs.edit().putString("last", d.book.id).apply()
                dialog = Dialogue(app, this@Notebook, d)
                prepare(page.items)
                jumpTo?.let { id ->
                    val match = visible.firstOrNull { it.id == id || it.targetId() == id || it.qa == id }
                    if (match?.folded == true) match.seam?.let(::toggleSeam)
                    match?.qa?.takeIf { it.isNotBlank() }?.let { answer = it }
                    val box = Targets.index(visible)[id] ?: visible.firstOrNull { it.id == id }?.box
                    if (box != null || match != null) flash(match?.targetId() ?: id,box ?: match?.box) else notice(ui.targetGone)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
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
                dialog?.close(); dialog = null; doc = null; page = Page(); panel = EditorPanel.None; resetSelection()
                prefs.edit().remove("last").apply()
                route = AppRoute.Shelf; refresh()
            } finally { busy = false }
        }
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
    override fun onCleared() { dialog?.close(); super.onCleared() }
}

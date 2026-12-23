package sgline.app

import sgline.app.i18n.problem
import sgline.app.i18n.modelError

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import sgline.ai.record.Recording
import java.util.concurrent.atomic.AtomicLong
import sgline.ai.network.ChatException
import sgline.app.settings.AiService
import sgline.app.settings.MissingKey
import sgline.app.route.AppRoute
import sgline.app.courses.courseMemory
import sgline.ai.session.Session
import sgline.app.operations.Operations
import sgline.app.snapshot.Sheets
import sgline.scene.*
import java.io.File

internal fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

/** A single reader orders events, including model chunks, cancels and durable paper receipts. */
internal class Dialogue(private val context: Context, private val vm: Notebook, private val doc: Document) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val session by lazy { Session(context, doc.dir, File(doc.dir, "harness")) }
    private val service by lazy { AiService(context) }
    // Only the event reader starts a journal. A desk with no model and no recording
    // must be able to write without running QuickJS or preparing page images.
    @Volatile private var available: Boolean? = null
    private var initialized = false
    private val ui get() = vm.ui
    private val generation = AtomicLong()
    @Volatile private var closed = false
    private var requestGeneration = 0L
    private val events = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    @Volatile private var model: Job? = null
    @Volatile private var timer: Job? = null
    private var focus = ""
    private var original = emptyMap<String, Box>()
    private var atRequest = emptyList<Item>()
    private var prepared: Pair<Frame, JSONObject>? = null
    private var prepareJob: Job? = null
    private val objects = vm.objects
    private val recording = File(context.filesDir, "response.json")
    private val front get() = !closed && vm.doc === doc && vm.side == Side.FRONT && vm.route == AppRoute.Editor

    init {
        scope.launch {
            for (work in events) try { work() } catch (e: Exception) {
                if (e is CancellationException) throw e
                val site = e.stackTrace.firstOrNull { it.className.startsWith("sgline.") }
                val reason = when ((e.cause ?: e).message) {
                    "JavaScript execution timed out" -> "timeout"
                    "JavaScript result exceeds the JSON output limit" -> "output-limit"
                    else -> e.javaClass.simpleName
                }
                android.util.Log.w("SGlineDialogue", "$reason at $site")
                withContext(Dispatchers.Main) { if (front) { vm.aiBusy = false; vm.aiPreview = ""; vm.notice(ui.assistantPaused) } }
            } catch (_: LinkageError) {
                withContext(Dispatchers.Main) { if (front) { vm.aiBusy = false; vm.aiPreview = ""; vm.notice(ui.jsFailed) } }
            }
        }
        configure()
    }

    private fun submit(work: suspend () -> Unit) { events.trySend(work) }
    fun close() {
        closed = true
        generation.incrementAndGet()
        prepareJob?.cancel()
        model?.cancel()
        timer?.cancel()
        submit { try { if (initialized) session.event("cancel") } finally { scope.cancel() } }
        events.close()
    }
    private suspend fun activate(): Boolean {
        val enabled = recording.isFile || service.configured()
        available = enabled
        if (!enabled || closed) {
            prepared = null
            return false
        }
        if (!initialized) {
            handle(session.event("restart"))
            handle(session.event("page", json("page" to doc.number)))
            initialized = true
        }
        return true
    }
    fun configure() {
        val settings = json("auto" to vm.auto, "every" to vm.every, "talk" to vm.talk)
        available = null
        submit { if (activate()) handle(session.event("config", settings)) }
    }
    fun cancel() {
        generation.incrementAndGet()
        vm.aiBusy = false; vm.aiPreview = ""; vm.needsKey = false; vm.ready = false
        model?.cancel(); timer?.cancel(); prepareJob?.cancel()
        submit { prepared = null; if (initialized) handle(session.event("cancel")) }
    }
    fun edited(before: Page, change: Edit) {
        if (!front || change.action == "fold" || available == false) return
        val removed = before.visible(Side.FRONT).filter { it.id in change.remove }.map(Item::targetId)
        val added = change.put.filter { it.side == Side.FRONT && it.author == Author.USER }
        val count = when {
            change.action in listOf("asset", "answer") -> vm.every
            change.action == "ink" -> added.count { it is Stroke && it.brush.tool == Tool.PEN }
            else -> 0
        }
        submit {
            if (available != true || !front || !initialized) return@submit
            if (removed.isNotEmpty()) handle(session.event("erase", json("lines" to JSONArray(removed))))
            if (added.isNotEmpty()) handle(session.event("ink", json("lines" to JSONArray(added.map(Item::targetId)), "strokes" to count)))
        }
        prepareJob?.cancel()
        val revision = generation.get()
        prepareJob = scope.launch {
            delay(600)
            submit {
                if (available != true || !initialized || revision != generation.get()) return@submit
                val scene = current() ?: return@submit
                val chosen = scene.chosen ?: scene.items.lastOrNull { it.author == Author.USER }?.targetId()
                val frame = scene.copy(chosen = chosen)
                prepared = frame to capture(frame)
                withContext(Dispatchers.Main) { if (front && revision == generation.get()) vm.ready = true }
            }
        }
    }
    private data class Frame(val items: List<Item>, val pinned: String, val paper: Paper, val chosen: String?)
    private suspend fun current() = withContext(Dispatchers.Main) {
        if (!front) null else Frame(vm.page.visible(Side.FRONT), vm.pin, vm.paper, vm.target)
    }
    private fun index(items: List<Item>) = Targets.index(items) + objects.parts(items)
    private fun capture(scene: Frame, cropOnly: Boolean = false): JSONObject {
        scene.items.filterIsInstance<Obj>().forEach(objects::prepare)
        val table = index(scene.items)
        val recent = scene.chosen?.let { table[it] } ?: scene.items.lastOrNull { it.author == Author.USER }?.box
        return Sheets.captureTarget(scene.items, table, scene.pinned, doc.number, recent, scene.chosen, scene.paper,
            { canvas, obj -> objects.draw(canvas, obj, false) }, cropOnly)
    }
    fun ask(action: String, cursor: Pt? = null) {
        if (!front) return
        val layer = vm.cursorSeam
        val epoch = generation.incrementAndGet()
        model?.cancel(); prepareJob?.cancel()
        vm.aiPreview = ""; vm.needsKey = false; vm.aiBusy = false
        submit {
            if (epoch != generation.get()) return@submit
            if (!activate()) {
                withContext(Dispatchers.Main) { if (front && epoch == generation.get()) vm.needsKey = true }
                return@submit
            }
            val scene = current() ?: return@submit
            val items = if (cursor == null) scene.items else scene.items.filter { it.seam == layer && !it.folded }
            val last = items.filterIsInstance<Stroke>().lastOrNull { it.author == Author.USER && it.brush.tool == Tool.PEN }
            val table = index(items)
            val key = scene.chosen?.takeIf { cursor == null && it in table }
                ?: cursor?.let { p -> table.entries.filter { it.key.contains('.') && it.value.contains(p.x,p.y) }.minByOrNull { it.value.width * it.value.height }?.key }
                ?: Targets.pick(items, listOfNotNull(last), cursor)
                ?: items.lastOrNull { it.author == Author.USER && it.targetId() in table }?.targetId()
                ?: table.keys.lastOrNull()
            if (key == null) {
                withContext(Dispatchers.Main) { vm.notice(ui.writeFirst) }
                return@submit
            }
            val frame = scene.copy(chosen = key)
            val data = prepared?.takeIf { it.first == frame }?.second ?: capture(frame)
            withContext(Dispatchers.Main) { if (front) vm.flash(key, table[key]) }
            val contextData = data.getJSONObject("snapshot")
            val query = items.filterIsInstance<Obj>().find { it.id == key.substringBefore('.') }?.body ?: doc.book.title
            val memory = courseMemory(context, query)
            if (epoch != generation.get() || current() == null) return@submit
            focus = key
            requestGeneration = epoch
            handle(session.event("ask", json("page" to doc.number, "verb" to action, "target" to key,
                "context" to contextData.put("course", memory), "crop" to data.opt("crop"))))
        }
    }
    private suspend fun handle(actions: List<JSONObject>) {
        if (actions.isEmpty()) return
        val groups = actions.filter { it.optString("type") == "apply" }.groupBy {
            Triple(it.getInt("req"), it.has("batch"), it.optString("batch", it.getString("id")))
        }
        for (batch in groups.values) {
            val error = runCatching { land(batch) }.exceptionOrNull()
            for (effect in batch) {
                val receipt = json("req" to effect.getInt("req"), "id" to effect.getString("id"), "ok" to (error == null), "error" to error?.message)
                handle(session.event("result", receipt))
            }
            if (error != null) withContext(Dispatchers.Main) { if (front) vm.notice(ui.problem(error, ui.targetChanged)) }
        }
        for (action in actions) when (action.getString("type")) {
            "cancel" -> model?.cancel()
            "timer" -> {
                timer?.cancel()
                val epoch = generation.get()
                timer = scope.launch {
                    delay(action.optLong("ms",600))
                    submit {
                        val scene = current() ?: return@submit
                        if (generation.get() != epoch || !vm.auto || (!recording.isFile && !service.configured())) return@submit
                        requestGeneration = epoch
                        focus = scene.items.lastOrNull { it.author == Author.USER }?.targetId().orEmpty()
                        val capture = capture(scene)
                        session.event("page", json("page" to doc.number, "snapshot" to capture.getJSONObject("snapshot")))
                        handle(session.event("timer", json("id" to action.get("id"), "crop" to capture.opt("crop"))))
                    }
                }
            }
            "model" -> start(action)
            "script", "query" -> {
                val scene = current()
                val result = when {
                    scene == null || requestGeneration != generation.get() -> json("req" to action.getInt("req"),
                        "id" to action.getString("id"), "ok" to false, "error" to "page closed")
                    action.getString("type") == "script" -> session.runScript(action,
                        capture(scene).getJSONObject("snapshot").apply { remove("image") })
                    else -> vm.query(doc, action) { target ->
                        if (target !in index(scene.items)) null else {
                            val image = capture(scene.copy(chosen = target), cropOnly = true).opt("crop") as? String
                            image?.let { json("target" to target, "image" to it, "page" to doc.number) }
                        }
                    }
                }
                handle(session.event("result", result))
            }
        }
    }
    private suspend fun start(action: JSONObject) {
        val req = action.getInt("id")
        val epoch = requestGeneration
        val scene = current()
        if (epoch != generation.get() || scene == null || action.optInt("page", doc.number) != doc.number) {
            session.event("error", json("req" to req, "error" to "page closed")); return
        }
        atRequest = scene.items
        original = index(atRequest)
        if (focus !in original) focus = atRequest.lastOrNull { it.author == Author.USER && it.targetId() in original }?.targetId().orEmpty()
        val target = focus
        model?.cancel()
        withContext(Dispatchers.Main) { if (front && generation.get() == epoch) { vm.aiBusy = true; vm.aiPreview = "" } }
        model = scope.launch {
            val running = coroutineContext.job
            val calls = mutableListOf<JSONObject>()
            val end = json("req" to req)
            try {
                if (epoch != generation.get()) return@launch
                if (recording.isFile) {
                    Recording.parse(recording.readText(), target).forEachIndexed { i, call -> calls += call.put("id", "c$i") }
                } else {
                    val preview = StringBuilder()
                    var lastUpdate = 0L
                    val result = service.request(action.getJSONArray("messages"), action.getJSONArray("tools"), onText = { delta ->
                        preview.append(delta)
                        val now = System.nanoTime()
                        if (now - lastUpdate >= 50_000_000L) {
                            lastUpdate = now
                            val text = preview.takeLast(120).toString()
                            scope.launch(Dispatchers.Main) {
                                if (front && running.isActive && epoch == generation.get()) vm.aiPreview = text
                            }
                        }
                    }, onCall = { calls += it })
                    end.put("tokens", result.tokens).put("cachedTokens", result.cachedTokens)
                    if (calls.isEmpty() && result.text.isNotBlank() && target.isNotBlank()) {
                        calls += json("name" to "write", "id" to "reply$req",
                            "arguments" to json("near" to target, "text" to result.text))
                    }
                }
                ensureActive()
                // A truncated stream must never leave half a tool invocation on paper.
                submit {
                    if (epoch != generation.get() || current() == null) return@submit
                    try {
                        for (call in calls) {
                            if (epoch != generation.get()) return@submit
                            handle(session.event("call", call.put("req", req)))
                        }
                        handle(session.event("end", end))
                    } finally { clearPreview(epoch, running) }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                submit {
                    if (epoch != generation.get()) return@submit
                    try { handle(session.event("error", json("req" to req, "error" to "model unavailable"))) }
                    finally { clearPreview(epoch, running) }
                    withContext(Dispatchers.Main) {
                        if (front && epoch == generation.get()) when (error) {
                            is MissingKey -> vm.needsKey = true
                            is ChatException -> vm.notice(ui.modelError(error))
                            else -> vm.notice(ui.replyFailed)
                        }
                    }
                }
            }
        }
    }

    private suspend fun clearPreview(epoch: Long, running: Job) = withContext(Dispatchers.Main) {
        if (front && generation.get() == epoch && model === running) { vm.aiBusy = false; vm.aiPreview = "" }
    }

    private suspend fun land(batch: List<JSONObject>) {
        val scene = current() ?: error("頁面已關閉")
        require(batch.all { it.optInt("page", doc.number) == doc.number }) { "頁碼已改變" }
        val table = index(scene.items)
        val req = batch.first().getInt("req")
        val keys = batch.map { it.getString("id") }.toSet()
        if (withContext(Dispatchers.Main) {
                vm.page.answers.any { qa ->
                    qa.id.startsWith("Q$req:") && runCatching {
                        val calls = JSONArray(qa.calls)
                        (0 until calls.length()).map { calls.getJSONObject(it).getString("id") }.containsAll(keys)
                    }.getOrDefault(false)
                }
            }) return
        val touched = batch.map { it.getJSONObject("arguments").let { a -> a.optString("target", a.optString("near", focus)) } }
        fun unchanged(items: List<Item>) = touched.all { keyName ->
            val id = keyName.substringBefore('.')
            fun matches(item: Item) = item.targetId() == id
            atRequest.isEmpty() || (original[keyName] == table[keyName] && atRequest.filter(::matches) == items.filter(::matches))
        }
        require(unchanged(scene.items)) { "指向的內容已變動，請重新提問" }
        val proposed = Operations.plan(batch, scene.items, table, doc::fresh)
        val edit = proposed.copy(put = proposed.put.map { item ->
            if (item is Obj && item.kind == "component") item.copy(body = objects.custom.materialize(item.body)) else item
        })
        edit.put.filterIsInstance<Obj>().forEach(objects::prepare)
        withContext(Dispatchers.Main) {
            require(front && requestGeneration == generation.get() && unchanged(vm.page.items)) { "指向的內容已變動" }
            vm.commit(edit, ai = true)
            vm.answer = edit.put.firstOrNull()?.qa.orEmpty()
        }
        withContext(storage) { doc.flush(); check(!doc.failed) { "未能寫入回答" } }
    }
}

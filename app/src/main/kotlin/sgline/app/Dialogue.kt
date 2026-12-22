package sgline.app

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import sgline.ai.record.Recording
import sgline.ai.replay.Replay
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
    private val replay by lazy { Replay(context) }
    private val events = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var model: Job? = null
    private var timer: Job? = null
    private var focus = ""
    private var verb = "ask"
    private var original = emptyMap<String, Box>()
    private var atRequest = emptyList<Item>()
    private var prepared: Pair<Frame, JSONObject>? = null
    private var prepareJob: Job? = null
    private val objects = vm.objects
    private val recording = File(context.filesDir, "response.json")
    private val front get() = vm.doc === doc && vm.side == Side.FRONT

    init {
        scope.launch {
            for (work in events) try { work() } catch (e: Exception) {
                if (e is CancellationException) throw e
                withContext(Dispatchers.Main) { if (vm.doc === doc) vm.notice("離線助理暫停 · ${e.message?.take(75)}") }
            } catch (_: LinkageError) {
                withContext(Dispatchers.Main) { vm.notice("JS 引擎無法載入，仍可書寫") }
            }
        }
        submit {
            handle(session.event("restart"))
            handle(session.event("page", json("page" to doc.number)))
        }
        configure()
    }

    private fun submit(work: suspend () -> Unit) { events.trySend(work) }
    fun close() {
        prepareJob?.cancel()
        model?.cancel()
        timer?.cancel()
        submit { try { session.event("cancel") } finally { scope.cancel() } }
        events.close()
    }
    fun configure() {
        val settings = json("auto" to vm.auto, "every" to vm.every, "talk" to vm.talk)
        submit { handle(session.event("config", settings)) }
    }
    fun cancel() {
        model?.cancel(); timer?.cancel(); prepareJob?.cancel()
        submit { handle(session.event("cancel")) }
    }
    fun edited(before: Page, change: Edit) {
        if (!front) return
        val removed = before.visible(Side.FRONT).filter { it.id in change.remove }.map(Item::targetId)
        val added = change.put.filter { it.side == Side.FRONT && it.author == Author.USER }
        val count = when {
            change.action in listOf("asset", "answer") -> vm.every
            change.action == "ink" -> added.count { it is Stroke && it.brush.tool == Tool.PEN }
            else -> 0
        }
        submit {
            if (removed.isNotEmpty()) handle(session.event("erase", json("lines" to JSONArray(removed))))
            if (added.isNotEmpty()) handle(session.event("ink", json("lines" to JSONArray(added.map(Item::targetId)), "strokes" to count)))
        }
        prepareJob?.cancel()
        prepareJob = scope.launch {
            delay(600)
            submit {
                val scene = current() ?: return@submit
                val chosen = scene.chosen ?: scene.items.lastOrNull { it.author == Author.USER }?.targetId()
                val frame = scene.copy(chosen = chosen)
                prepared = frame to capture(frame)
                withContext(Dispatchers.Main) { if (front) vm.ready = true }
            }
        }
    }
    private data class Frame(val items: List<Item>, val pinned: String, val paper: Paper, val chosen: String?)
    private suspend fun current() = withContext(Dispatchers.Main) {
        if (!front) null else Frame(vm.page.visible(Side.FRONT), vm.pin, vm.paper, vm.target)
    }
    private fun index(items: List<Item>) = Targets.index(items) + objects.parts(items)
    private fun capture(scene: Frame): JSONObject {
        val table = index(scene.items)
        val recent = scene.chosen?.let { table[it] } ?: scene.items.lastOrNull { it.author == Author.USER }?.box
        return Sheets.capture(scene.items, table, scene.pinned, doc.number, recent, scene.paper) { canvas, obj -> objects.draw(canvas, obj, false) }
    }
    fun ask(action: String, cursor: Pt? = null) {
        if (!front) return
        prepareJob?.cancel()
        submit {
            val scene = current() ?: return@submit
            val items = scene.items
            val last = items.filterIsInstance<Stroke>().lastOrNull { it.author == Author.USER && it.brush.tool == Tool.PEN }
            val table = index(items)
            val key = scene.chosen?.takeIf { cursor == null && it in table }
                ?: cursor?.let { p -> table.entries.filter { it.key.contains('.') && it.value.contains(p.x,p.y) }.minByOrNull { it.value.width * it.value.height }?.key }
                ?: Targets.pick(items, listOfNotNull(last), cursor)
                ?: items.lastOrNull { it.author == Author.USER && it.targetId() in table }?.targetId()
                ?: table.keys.lastOrNull()
            if (key == null) {
                withContext(Dispatchers.Main) { vm.notice("先寫一筆或插入公式，再點問") }
                return@submit
            }
            val frame = scene.copy(chosen = key)
            val data = prepared?.takeIf { it.first == frame }?.second ?: capture(frame)
            withContext(Dispatchers.Main) { if (front) vm.flash(key, table[key]) }
            focus = key; verb = action
            handle(session.event("ask", json("page" to doc.number, "verb" to verb, "target" to key,
                "context" to data.optJSONObject("snapshot"), "crop" to data.opt("crop"))))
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
            if (error != null) withContext(Dispatchers.Main) { if (front) vm.notice(error.message ?: "目標已改變") }
        }
        for (action in actions) when (action.getString("type")) {
            "cancel" -> model?.cancel()
            "timer" -> {
                timer?.cancel()
                timer = scope.launch {
                    delay(action.optLong("ms",600))
                    submit {
                        val scene = current() ?: return@submit
                        if (!vm.auto) return@submit
                        focus = scene.items.lastOrNull { it.author == Author.USER }?.targetId().orEmpty()
                        verb = "ask"
                        val capture = capture(scene)
                        session.event("page", json("page" to doc.number, "snapshot" to capture.getJSONObject("snapshot")))
                        handle(session.event("timer", json("id" to action.get("id"), "crop" to capture.opt("crop"))))
                    }
                }
            }
            "model" -> start(action)
            "script", "query" -> {
                val scene = current()
                val snapshot = scene?.let { capture(it).getJSONObject("snapshot").apply { remove("image") } } ?: JSONObject()
                val result = if (action.getString("type") == "script") session.runScript(action, snapshot)
                else vm.query(action, snapshot)
                handle(session.event("result", result))
            }
        }
    }
    private suspend fun start(action: JSONObject) {
        val req = action.getInt("id")
        val scene = current()
        if (scene == null || action.optInt("page", doc.number) != doc.number) {
            session.event("error", json("req" to req, "error" to "page closed")); return
        }
        atRequest = scene.items
        original = index(atRequest)
        if (focus !in original) focus = atRequest.lastOrNull { it.author == Author.USER && it.targetId() in original }?.targetId().orEmpty()
        val target = focus
        val choice = verb
        model?.cancel()
        model = scope.launch {
            try {
                val calls = when {
                    target.isBlank() -> emptyList()
                    recording.exists() -> Recording.parse(recording.readText(), target)
                    else -> replay.calls(choice, target)
                }
                for ((i, call) in calls.withIndex()) {
                    delay(if (i == 0) 90 else 170)
                    submit { handle(session.event("call", call.put("req", req).put("id", "c$i"))) }
                }
                submit { handle(session.event("end", json("req" to req, "tokens" to 0))) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                submit {
                    handle(session.event("error", json("req" to req, "error" to error.message)))
                    withContext(Dispatchers.Main) { if (front) vm.notice("回放失敗 · ${error.message}") }
                }
            }
        }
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
            require(front && unchanged(vm.page.items)) { "指向的內容已變動" }
            vm.commit(edit, ai = true)
            vm.answer = edit.put.firstOrNull()?.qa.orEmpty()
        }
        withContext(storage) { check(!doc.failed) { "未能寫入回答" } }
    }
}

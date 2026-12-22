package sgline.app.knowledge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import sgline.ai.QuickJs
import sgline.scene.Author
import sgline.scene.Item
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Tool
import java.io.File
import java.util.UUID

/** Local Starry bridge. Call from a background thread. */
class Knowledge internal constructor(
    root: File,
    private val asset: (String) -> String,
    private val evaluate: (String) -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context, root: File) : this(
        root,
        { path -> context.assets.open(path).bufferedReader().use { it.readText() } },
        { source -> QuickJs.eval(source, 200) },
    )

    private val journal = StarryJournal(root)
    private val script by lazy { asset("starry/starry.js") }
    private val sample by lazy { loadSample() }

    fun state(): JSONObject = synchronized(lock) {
        val data = read()
        val state = rebuild(data)
        val graph = state.getJSONObject("graph")
        val chapters = JSONObject()
        if (graph.has(SAMPLE_CHAPTER)) {
            chapters.put(SAMPLE_CHAPTER, JSONArray(SAMPLE_TOPICS.filter(graph::has)))
        }
        state.put("sources", JSONObject().apply { data.raw.forEach { (id, source) -> put(id, source) } })
            .put("chapterMembers", chapters)
    }

    fun record(book: String, number: Int, items: List<Item>, topic: String, nature: String) = synchronized(lock) {
        require(book.isNotBlank() && number > 0) { "請先開啟原稿" }
        val name = editText(topic)
        val kind = nature.substringBefore(':')
        require(kind in NATURES) { "這個證據類型無法辨識" }
        val cond = if (':' in nature) {
            requireNotNull(condition(nature.substringAfter(':'))) { "請指定條件位置" }
        } else null
        val targets = items.asSequence()
            .filter { it.side == Side.FRONT && it.author == Author.USER && it.kept }
            .map { item ->
                val line = (item as? Stroke)?.takeIf { it.brush.tool == Tool.PEN }?.line.orEmpty()
                line.ifBlank { item.id }
            }
            .filter(String::isNotBlank)
            .distinct()
            .toList()
        require(targets.isNotEmpty()) { "請選取正面自己留下的筆跡或物件" }

        val data = read()
        val state = rebuild(data)
        val topicId = findTopic(state, name)
        require(topicId != null || cond == null) { "請先選擇有這個條件的命題" }
        val batch = Batch(data)
        val time = data.now
        val sources = targets.map { target ->
            batch.source("page", time).put("book", book).put("number", number).put("itemId", target)
        }
        val node = topicId ?: "topic-${UUID.randomUUID()}".also { id ->
            batch.op("node").put("node", id).put("kind", "question").put("name", name)
                .put("ask", name).put("src", JSONArray(listOf(sources.first().getString("id"))))
        }
        for (raw in sources) batch.spot(node, raw, kind, cond, time)
        batch.commit()
    }

    fun update(id: String, action: String, value: String) = synchronized(lock) {
        val data = read()
        if (id.startsWith(MEMORY_PREFIX)) {
            editMemory(data, id.removePrefix(MEMORY_PREFIX), action, value)
            return@synchronized
        }
        val batch = Batch(data)
        if (action == "undo") {
            val target = data.ops.firstOrNull { it.optString("id") == id }
                ?: data.ops.lastOrNull { it.optString("node") == id && it.optString("do") == "rename" }
            requireNotNull(target) { "找不到要撤回的操作" }
            batch.op("undo").put("undo", target.getString("id"))
            batch.commit()
            return@synchronized
        }
        if (action == "delete" && data.ops.any { it.optString("id") == id }) {
            batch.op("undo").put("undo", id)
            batch.commit()
            return@synchronized
        }
        val state = rebuild(data)
        val node = requireNotNull(findTopic(state, id)) { "找不到這個主題" }
        when (action) {
            "rename" -> batch.op("rename").put("node", node).put("name", editText(value))
            "mastered" -> {
                val raw = batch.source("self", data.now).put("text", "我會了")
                batch.spot(node, raw, "right", condition(value), data.now)
            }
            "delete" -> {
                val origin = data.ops.firstOrNull { it.optString("do") == "node" && it.optString("node") == node }
                requireNotNull(origin) { "找不到主題建立記錄" }
                batch.op("undo").put("undo", origin.getString("id"))
            }
            else -> throw IllegalArgumentException("這個主題操作無法辨識")
        }
        batch.commit()
    }

    fun ways(goal: String, known: JSONArray): JSONArray = synchronized(lock) {
        val input = read().payload().put("goal", goal).put("known", known)
        JSONArray(run(input, "Starry.ways(Starry.rebuild(input.ops, input), input.goal, input.known)"))
    }

    fun remember(): JSONArray = synchronized(lock) {
        val data = read()
        val memories = JSONArray(run(data.payload(), """
            (function () {
                const state = Starry.rebuild(input.ops, input);
                return Object.keys(state.graph).map(id => Starry.remember(state, id))
                    .filter(entry => entry.evidence.some(spot => spot.ev === 'me'));
            })()
        """.trimIndent()))
        val edits = memoryHistory(data.memory)
        JSONArray().apply {
            for (row in memories.objects()) {
                val node = row.getString("id")
                val change = edits[node]?.lastOrNull()
                if (change?.optString("action") == "delete") continue
                val revised = change?.optString("action") == "rename"
                row.put("generatedSummary", !revised)
                if (revised) row.put("text", requireNotNull(change).getString("text"))
                put(row.put("node", node).put("id", "$MEMORY_PREFIX$node"))
            }
        }
    }

    private fun editMemory(data: Data, node: String, action: String, value: String) {
        val entry = JSONObject().put("node", node).put("action", action)
        if (action == "undo") {
            require(!memoryHistory(data.memory)[node].isNullOrEmpty()) { "沒有可撤回的記憶編修" }
        } else {
            val spots = rebuild(data).getJSONObject("graph").optJSONObject(node)?.optJSONArray("spots")
            require(spots?.objects()?.any { it.optString("ev") == "me" } == true) { "找不到這條記憶" }
            when (action) {
                "rename" -> entry.put("text", editText(value))
                "delete" -> Unit
                else -> throw IllegalArgumentException("這個記憶操作無法辨識")
            }
        }
        journal.append(memory = entry)
    }

    private fun read(): Data {
        val entries = journal.read()
        return Data(indexSources(sample.raw + entries.raw), sample.ops + entries.ops, entries.memory, clock())
    }

    private fun rebuild(data: Data): JSONObject = JSONObject(run(data.payload(), "Starry.rebuild(input.ops, input)"))

    private fun run(input: JSONObject, expression: String): String {
        // The only executable text is the bundled file and the fixed expression.
        val encoded = JSONObject.quote(input.toString())
        return evaluate("$script\nconst input = JSON.parse($encoded);\n$expression;")
    }

    private fun findTopic(state: JSONObject, name: String): String? {
        val graph = state.getJSONObject("graph")
        if (graph.has(name)) return name
        val alias = state.getJSONObject("alias").optString(name)
        if (graph.has(alias)) return alias
        val matches = graph.keys().asSequence().filter { graph.getJSONObject(it).getString("name") == name }.toList()
        require(matches.size <= 1) { "有同名主題，請先選一個" }
        return matches.firstOrNull()
    }

    private fun loadSample(): Sample {
        val raw = JSONArray(asset("starry/samples/calc.raw.json")).objects()
            .filter { it.optString("by") == "article" && it.optString("side") == "front" }
            .map { it.put("sample", true) }
        // The upstream fixture also exercises deliberate rejections and simulated
        // personal history. Seed the sourced course material and its relations.
        val ops = JSONArray(asset("starry/samples/calc.ops.json")).objects().filter { it.optString("id") in SAMPLE_OPS }
        return Sample(raw, ops)
    }

    private inner class Batch(private val data: Data) {
        private val device by lazy { journal.device() }
        private var time = data.ops.maxOfOrNull { it.optLong("t") } ?: 0
        private val raw = mutableListOf<JSONObject>()
        private val ops = mutableListOf<JSONObject>()

        fun source(kind: String, now: Long): JSONObject = JSONObject()
            .put("id", "$device-raw-${UUID.randomUUID()}")
            .put("kind", kind).put("by", "me").put("side", "front").put("at", now)
            .also { raw.add(it) }

        fun op(action: String): JSONObject {
            check(time in 0 until MAX_JS_INTEGER) { "沉澱記錄的時序超出可用範圍" }
            time++
            return JSONObject().put("id", "$device-$time").put("t", time).put("d", device)
                .put("by", "me").put("do", action).also { ops.add(it) }
        }

        fun spot(node: String, source: JSONObject, nature: String, cond: Int?, at: Long) {
            op("spot").put("node", node).put("raw", source.getString("id")).put("nature", nature).put("at", at)
                .apply { if (cond != null) put("cond", cond) }
        }

        fun commit() {
            val input = data.payload(raw).put("batch", JSONArray(ops))
            val result = JSONObject(run(input, "Starry.check(input.batch, { raw: input.raw, base: input.ops })"))
            require(result.getBoolean("ok")) {
                result.getJSONArray("problems").optJSONObject(0)?.optString("hint") ?: "證據無法加入"
            }
            journal.append(raw, ops)
        }
    }

    private data class Sample(val raw: List<JSONObject>, val ops: List<JSONObject>)

    private data class Data(
        val raw: Map<String, JSONObject>,
        val ops: List<JSONObject>,
        val memory: List<JSONObject>,
        val now: Long,
    ) {
        fun payload(additional: List<JSONObject> = emptyList()): JSONObject {
            val sources = JSONArray()
            for (source in raw.values + additional) sources.put(JSONObject()
                .put("id", source.getString("id")).put("by", source.getString("by")).put("side", "front"))
            return JSONObject().put("raw", sources).put("ops", JSONArray(ops)).put("now", now)
        }
    }

    private companion object {
        private val lock = Any()
        private const val MEMORY_PREFIX = "memory:"
        private const val MAX_JS_INTEGER = 9_007_199_254_740_991L
        private val NATURES = setOf("def", "example", "asked", "wrong", "fix", "right", "wrote")
        private val SPEAKERS = setOf("article", "me", "ai")
        private const val SAMPLE_CHAPTER = "n-ch"
        private val SAMPLE_TOPICS = listOf("c-cont", "c-uni", "c-sum", "p-pp", "p-int", "p-ws", "p-cmp", "p-dini", "p-diff", "n-m")
        private val SAMPLE_OPS = setOf("pad1", "pad2", "pad3", "pad4", "pad5", "pad6", "pad7", "pad12", "pad13",
            "pc2", "pc3", "pc4", "pc5", "pc6", "pc7", "pc8", "pc9", "pc10")

        fun editText(value: String) = value.trim().also { require(it.isNotBlank()) { "請輸入文字" } }

        fun condition(value: String): Int? {
            if (value.isEmpty()) return null
            val index = value.toIntOrNull()
            return requireNotNull(index?.takeIf { it >= 0 }) { "這個條件位置無法辨識" }
        }

        fun indexSources(raw: List<JSONObject>): Map<String, JSONObject> = buildMap {
            for (entry in raw) {
                val id = entry.optString("id")
                if (id.isBlank() || entry.optString("side") != "front" || entry.optString("by") !in SPEAKERS) continue
                putIfAbsent(id, entry)
            }
        }

        fun memoryHistory(records: List<JSONObject>): Map<String, ArrayDeque<JSONObject>> = buildMap {
            for (record in records) {
                val history = getOrPut(record.getString("node")) { ArrayDeque() }
                when (record.getString("action")) {
                    "rename", "delete" -> history.addLast(record)
                    "undo" -> history.removeLastOrNull()
                }
            }
        }

        fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    }
}

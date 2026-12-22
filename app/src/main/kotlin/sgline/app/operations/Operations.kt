package sgline.app.operations

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Brush
import sgline.scene.Edit
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Pt
import sgline.scene.QA
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Targets
import sgline.scene.targetId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object Operations {
    private const val SHORT_LIMIT = 48
    private const val STRIP_PAD = 12f
    private const val STRIP_LEFT = 24f
    private const val STRIP_WIDTH = PAGE_W - 2 * STRIP_LEFT
    private const val INLINE_WIDTH = 300f
    private const val MAX_REQUEST = 9_007_199_254_740_991L
    private val markBrush = Brush(color = 0xff00725a.toInt(), width = 1.8f)

    private data class Content(val kind: String, val body: String)
    private data class Call(val id: String, val target: String?, val style: String?, val content: List<Content>)
    private data class Anchor(val box: Box, val seam: Float?)
    private sealed interface Position {
        data class Ready(val item: Item) : Position
        data class Strip(val obj: Obj, val anchor: Anchor?) : Position
    }

    /** Plans one transaction. The owner persists it and checks its answer ID when replaying effects. */
    fun plan(effects: List<JSONObject>, items: List<Item>, index: Map<String, Box>, fresh: (String) -> String): Edit {
        require(effects.isNotEmpty()) { "沒有落紙操作" }
        val request = requestId(effects.first())
        val calls = effects.map { readCall(it, request) }
        require(calls.map { it.id }.toSet().size == calls.size) { "落紙操作編號重複" }
        val qa = "Q$request"
        val answer = QA("$qa:${calls.joinToString(",") { it.id }}", calls.firstNotNullOfOrNull { it.target }.orEmpty(),
            encode { JSONArray(effects).toString() })

        val front = items.filter { it.side == Side.FRONT }
        val owners = front.associateBy(Item::targetId)
        val strips = front.filterIsInstance<Obj>().filter { it.seam != null }
        val paper = front.filterNot { it is Obj && it.seam != null }.toMutableList()
        // The expanded strip boxes use a different coordinate space from paper content.
        val blankObstacles = strips.distinctBy { it.seam }.map { obj ->
            val seam = requireNotNull(obj.seam)
            obj.copy(box = Box(0f, seam, PAGE_W, seam))
        }

        var lastAnchor: Anchor? = null
        val positions = buildList {
            for (call in calls) {
                val anchor = call.target?.let { resolve(it, index, owners).also { resolved -> lastAnchor = resolved } }
                    ?: lastAnchor
                if (call.style != null) {
                    val marked = requireNotNull(anchor)
                    require(marked.seam == null) { "無法在紙縫內圈畫" }
                    for (path in markPaths(marked.box, call.style)) {
                        val stroke = Stroke("", path, markBrush, author = Author.AI, qa = qa, kept = false)
                        paper.add(stroke)
                        add(Position.Ready(stroke))
                    }
                }
                for (content in call.content) {
                    val box = if (anchor != null && anchor.seam == null && content.isShort()) {
                        val (width, height) = size(content, INLINE_WIDTH)
                        Targets.blank(paper + blankObstacles, anchor.box, width, height)
                    } else null
                    val obj = Obj("", content.kind, box ?: Box(0f, 0f, STRIP_WIDTH, size(content, STRIP_WIDTH).second),
                        content.body, author = Author.AI, qa = qa, kept = false)
                    if (box != null) {
                        paper.add(obj)
                        add(Position.Ready(obj))
                    } else {
                        add(Position.Strip(obj, anchor))
                    }
                }
            }
        }

        val stripBottoms = strips.groupBy { it.seam }.mapValues { (_, contents) -> contents.maxOf { it.box.bottom } }.toMutableMap()
        val put = positions.map { placed ->
            when (placed) {
                is Position.Ready -> placed.item
                is Position.Strip -> {
                    val seam = placed.anchor?.seam ?: findSeam(paper, placed.anchor?.box)
                    val top = maxOf(seam, stripBottoms[seam] ?: seam) + STRIP_PAD
                    val bottom = top + placed.obj.box.height
                    require(bottom.isFinite() && bottom > top) { "紙縫尺寸無效" }
                    stripBottoms[seam] = bottom
                    placed.obj.copy(seam = seam, box = Box(STRIP_LEFT, top, STRIP_LEFT + STRIP_WIDTH, bottom))
                }
            }
        }
        val used = items.mapTo(HashSet()) { it.id }
        val time = System.currentTimeMillis()
        return Edit(put = put.map { item ->
            val prefix = when (item) {
                is Stroke -> "S"
                is Obj -> when (item.kind) {
                    "text" -> "T"
                    "formula" -> "F"
                    "plot", "figure", "mindmap" -> "P"
                    else -> "C"
                }
            }
            val id = fresh(prefix)
            require(id.isNotBlank() && used.add(id)) { "無法分配新的紙面編號" }
            when (item) {
                is Stroke -> item.copy(id = id, started = time)
                is Obj -> item.copy(id = id)
            }
        }, answer = answer, action = "answer", time = time)
    }

    private fun requestId(effect: JSONObject): Long {
        val number = effect.required<Number>("req").toString().toBigDecimalOrNull()?.stripTrailingZeros()
        require(number != null && number.scale() <= 0 && number.signum() > 0 && number <= MAX_REQUEST.toBigDecimal()) {
            "請求編號無效"
        }
        return number.toLong()
    }

    private fun readCall(effect: JSONObject, request: Long): Call {
        require(effect.opt("type") == "apply" && requestId(effect) == request) { "落紙操作必須屬於同一請求" }
        val id = effect.required<String>("id")
        require(',' !in id) { "落紙操作編號不能包含逗號" }
        val name = effect.required<String>("name")
        val args = effect.required<JSONObject>("arguments")
        return when (name) {
            "mark" -> {
                args.keysAre("target", "style")
                val style = args.optional<String>("style") ?: "circle"
                require(style in setOf("circle", "underline", "question", "?")) { "未知的圈畫樣式" }
                Call(id, args.required("target"), style, emptyList())
            }
            "write" -> {
                args.keysAre("near", "text", "latex")
                val content = listOfNotNull(
                    args.optional<String>("text")?.let { Content("text", it) },
                    args.optional<String>("latex")?.let { Content("formula", bareLatex(it)) },
                )
                require(content.isNotEmpty()) { "write 需要 text 或 latex" }
                Call(id, args.required("near"), null, content)
            }
            else -> Call(id, args.optional("near"), null, listOf(component(name, args)))
        }
    }

    private fun component(name: String, args: JSONObject): Content {
        when (name) {
            "plot" -> {
                args.keysAre("near", "expr", "expression", "x", "series")
                val expr = args.optional<String>("expr")
                val expression = args.optional<String>("expression")
                val series = args.optional<JSONArray>("series")
                args.optional<JSONArray>("x")
                require(expr != null || expression != null || series != null) { "plot 缺少函數或數列" }
            }
            "figure", "mindmap" -> {
                val points = if (name == "figure") "points" else "nodes"
                args.keysAre("near", points, "edges")
                args.required<JSONArray>(points)
                args.optional<JSONArray>("edges")
            }
            "choice", "fill" -> {
                val entries = if (name == "choice") "options" else "blanks"
                args.keysAre("near", "question", entries)
                args.required<String>("question")
                args.required<JSONArray>(entries)
            }
            "steps" -> {
                args.keysAre("near", "steps")
                args.required<JSONArray>("steps")
            }
            "component" -> {
                args.keysAre("near", "id", "state")
                args.required<String>("id")
                args.optional<JSONObject>("state")
            }
            else -> throw IllegalArgumentException("未知的落紙工具")
        }
        return Content(name, encode { args.toString() })
    }

    private inline fun encode(json: () -> String?): String = try {
        requireNotNull(json()) { "操作無法存成 JSON" }
    } catch (error: JSONException) {
        throw IllegalArgumentException("操作無法存成 JSON", error)
    }

    private inline fun <reified T : Any> JSONObject.optional(key: String): T? {
        if (!has(key)) return null
        val value = opt(key)
        require(value is T && (value !is String || value.isNotBlank())) { "參數 $key 格式錯誤" }
        return value
    }

    private inline fun <reified T : Any> JSONObject.required(key: String): T =
        optional<T>(key) ?: throw IllegalArgumentException("缺少參數 $key")

    private fun JSONObject.keysAre(vararg allowed: String) {
        require(keys().asSequence().all { it in allowed }) { "工具含未宣告的參數" }
    }

    private fun resolve(id: String, index: Map<String, Box>, owners: Map<String, Item>): Anchor {
        val owner = owners[id] ?: owners[id.substringBefore('.')]
        val box = index[id]
        require(owner != null && box != null) { "目標不在目前的正面" }
        val seam = (owner as? Obj)?.seam
        require(box.left.isFinite() && box.top.isFinite() && box.right.isFinite() && box.bottom.isFinite() &&
            box.left <= box.right && box.top <= box.bottom && box.right > 0f && box.left < PAGE_W &&
            (seam?.let { it > 0f && it < PAGE_H } ?: (box.bottom > 0f && box.top < PAGE_H))) { "目標位置無效" }
        return Anchor(box, seam)
    }

    private fun bareLatex(source: String): String {
        val trimmed = source.trim()
        val delimiters = listOf("\$\$" to "\$\$", "\\(" to "\\)", "\\[" to "\\]", "\$" to "\$")
        val pair = delimiters.firstOrNull { (left, right) ->
            trimmed.length >= left.length + right.length && trimmed.startsWith(left) && trimmed.endsWith(right)
        }
        val latex = pair?.let { (left, right) -> trimmed.substring(left.length, trimmed.length - right.length).trim() } ?: trimmed
        require(latex.isNotBlank()) { "LaTeX 內容為空" }
        return latex
    }

    private fun Content.isShort() = (kind == "text" || kind == "formula") && body.codePointCount(0, body.length) <= SHORT_LIMIT

    private fun size(content: Content, limit: Float): Pair<Float, Float> {
        val columns = ((limit - 8f) / 16f).toInt()
        val lengths = content.body.lineSequence().map { it.codePointCount(0, it.length) }.toList()
        val width = (lengths.max().coerceAtMost(columns) * 16f + 8f).coerceAtLeast(32f)
        val rows = lengths.sumOf { ((it.toLong() + columns - 1) / columns).coerceAtLeast(1) }
        val height = rows * 22f + 8f
        return when (content.kind) {
            "text" -> width to height
            "formula" -> width to 52f
            else -> limit to maxOf(176f, height)
        }
    }

    private fun findSeam(paper: List<Item>, anchor: Box?): Float {
        val bottom = anchor?.bottom ?: paper.maxOfOrNull { it.box.bottom } ?: 0f
        val limit = Math.nextDown(PAGE_H)
        val below = Targets.seam(paper, (bottom + 6f).coerceIn(1f, limit))
        if (below < PAGE_H) return below

        // A target at the foot of the page may need the last usable gap above it.
        var seam = limit
        val boxes = paper.map { it.box } + Targets.index(paper).values
        for (box in boxes.sortedByDescending { it.bottom }) {
            if (box.top < seam && seam < box.bottom) seam = box.top
        }
        require(seam > 0f) { "此頁沒有可展開的紙縫" }
        return seam
    }

    private fun markPaths(target: Box, style: String): List<List<Pt>> {
        val edge = markBrush.width / 2
        val box = target.pad(4f)
        val l = box.left.coerceIn(edge, PAGE_W - edge)
        val r = box.right.coerceIn(edge, PAGE_W - edge)
        val t = box.top.coerceIn(edge, PAGE_H - edge)
        val b = box.bottom.coerceIn(edge, PAGE_H - edge)
        return when (style) {
            "underline" -> listOf(listOf(Pt(l, b), Pt(r, b)))
            "circle" -> {
                val oval = List(32) { i ->
                    val angle = i * 2 * PI / 32
                    Pt((l + r) / 2 + (r - l) / 2 * cos(angle).toFloat(),
                        (t + b) / 2 + (b - t) / 2 * sin(angle).toFloat())
                }
                listOf(oval + oval.first())
            }
            else -> {
                val x = (if (r + 14f < PAGE_W) r + 2f else l - 14f).coerceIn(edge, PAGE_W - 12f - edge)
                val y = (target.cy - 8f).coerceIn(edge, PAGE_H - 16f - edge)
                listOf(
                    listOf(Pt(x, y + 4), Pt(x + 3, y), Pt(x + 9, y), Pt(x + 12, y + 4),
                        Pt(x + 11, y + 7), Pt(x + 6, y + 10), Pt(x + 6, y + 12)),
                    listOf(Pt(x + 6, y + 16)),
                )
            }
        }.map { path -> path.mapIndexed { i, point -> point.copy(ms = i) } }
    }
}

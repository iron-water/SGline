package sgline.app.learn

import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** 五級掌握程度的名稱，取自《總設計》畫面 15 的圖例（繁體，與畫面一致）。 */
internal val LEARN_LEVELS = listOf("沒碰過", "讀過", "問過", "自己寫過", "獨立做對")

/** 指回原稿的落點：對應 `onJump(book, number, itemId)`。 */
internal data class Jump(val book: String, val number: Int, val item: String)

/** 原始紀錄的後設資料，即 F-core 契約的 `state.sources[raw]`（也接受舊名 `raws`）。 */
internal data class RawInfo(
    val id: String,
    val kind: String = "",
    val by: String = "",
    val book: String = "",
    val number: Int = 0,
    val text: String = "",
    val at: Long? = null,
    val item: String = "",
    val image: String = "",
    val file: String = "",
    val sample: Boolean = false,
    val title: String = "",
)

internal data class LearnCond(val text: String, val of: String, val level: Int, val wrong: Boolean)

internal data class LearnClaim(
    val id: String,
    val by: String,
    val text: String,
    val src: List<String>,
    val fact: Boolean,
    val status: String,
    val replacedBy: String,
)

internal data class LearnRel(val id: String, val to: String, val rel: String, val why: String, val by: String)

internal data class LearnSpot(
    val id: String,
    val raw: String,
    val nature: String,
    val cond: String,
    val ts: Long?,
    val text: String,
    val book: String,
    val number: Int,
    val item: String,
    val image: String?,
    val title: String = "",
) {
    /** 這個落點指得回原稿時給出跳轉目標（book／number／itemId 任一有值）；範例來源沒有本機落點。 */
    val jump: Jump?
        get() {
            if (book.isBlank() && number <= 0 && item.isBlank()) return null
            return Jump(book, number, item)
        }
}

/**
 * 知識圖上的一個節點，即 Starry `rebuild` 的 `state.graph[id]`
 * （見 `ai/src/main/assets/starry/PROTOCOL.md` §5）。
 * 只讀，不改資料層；缺欄位一律當空。
 */
internal data class LearnNode(
    val id: String,
    val kind: String,
    val name: String,
    val def: String = "",
    val whenUse: String = "",
    val how: String = "",
    val ask: String = "",
    val plain: String = "",
    val stuck: String = "",
    val solved: Boolean = false,
    val course: String = "",
    val order: Int = 0,
    val concl: String = "",
    val conds: List<LearnCond> = emptyList(),
    val level: Int = 0,
    val wrong: Boolean = false,
    val stale: Boolean = false,
    val needs: List<String> = emptyList(),
    val claims: List<LearnClaim> = emptyList(),
    val spots: List<LearnSpot> = emptyList(),
    val rels: List<LearnRel> = emptyList(),
    val src: List<String> = emptyList(),
    /** 節點自己宣告的所屬章節（F-core 若加 `chapters` / `chapter` 欄位）。 */
    val chapters: List<String> = emptyList(),
    /** 章節節點宣告的成員（F-core 若加 `members` / `cells` 欄位）。 */
    val members: List<String> = emptyList(),
)

/** 解析後的 state：節點表、舊編號別名、原始紀錄後設資料、章節成員映射。 */
internal class LearnState(
    val nodes: Map<String, LearnNode>,
    val alias: Map<String, String>,
    val raws: Map<String, RawInfo>,
    val chapterMembers: Map<String, List<String>>,
) {
    /** 舊編號（合併／拆開前）沿 alias 追到現行節點 id。 */
    fun resolve(id: String): String {
        var cur = id
        val seen = HashSet<String>()
        while (cur.isNotEmpty() && seen.add(cur)) {
            val next = alias[cur] ?: break
            if (next == cur) break
            cur = next
        }
        return cur
    }

    fun node(id: String?): LearnNode? = id?.takeIf { it.isNotBlank() }?.let { nodes[resolve(it)] }

    fun raw(id: String?): RawInfo? = id?.takeIf { it.isNotBlank() }?.let { raws[it] ?: raws[resolve(it)] }

    /**
     * 節點屬於哪些章節。F-core 契約的 `chapterMembers` 是「章節 id → 主題 id 陣列」（正向）；
     * 寫成「主題 id → 章節 id 陣列」的舊形狀也認（看鍵是不是章節節點）。
     */
    fun chaptersOf(nodeId: String): List<String> {
        val out = LinkedHashSet<String>()
        for ((key, value) in chapterMembers) {
            val keyId = resolve(key)
            val keyKind = nodes[keyId]?.kind
            val forward = keyKind == "chapter" || (keyKind == null && keyId != nodeId)
            if (forward) {
                if (value.any { resolve(it) == nodeId }) out += keyId
            } else if (keyId == nodeId) {
                for (ref in value) {
                    val id = resolve(ref)
                    if (nodes[id]?.kind == "chapter") out += id
                }
            }
        }
        return out.toList()
    }
}

internal data class LearnChapter(val id: String, val name: String, val order: Int, val cells: List<LearnNode>)

/** 沒有章節的內容按問題分列（畫面 15 說明：一個問題一列）。 */
internal data class LearnRow(val id: String, val title: String, val cells: List<LearnNode>)

internal data class LearnCourse(
    val name: String,
    val chapters: List<LearnChapter>,
    val rows: List<LearnRow>,
) {
    val cells: List<LearnNode> get() = chapters.flatMap { it.cells } + rows.flatMap { it.cells }
    val total: Int get() = cells.size
    val seen: Int get() = cells.count { it.level > 0 || it.wrong }
}

internal data class LearnCatalog(val courses: List<LearnCourse>)

internal data class LearnCardRow(val text: String, val label: String, val warn: Boolean)

internal data class LearnCard(
    val name: String,
    val kind: String,
    val rows: List<LearnCardRow>,
    val then: String,
    val ways: String,
)

/** 主題頁的一張卡：原筆跡（或文字）＋出處。 */
internal data class TopicCard(
    val id: String,
    val lines: List<String>,
    val from: String,
    val note: String = "",
    val ai: Boolean = false,
    val red: Boolean = false,
    val jump: Jump? = null,
    val image: String? = null,
    val ts: Long? = null,
    val stack: Int = 1,
)

internal data class TopicGroup(val title: String, val twoCols: Boolean, val cards: List<TopicCard>)

/** 「AI 記得的」一條：畫面 17 的一列（F-core `remember()` 的一列，`id` 是 `memory:<節點ID>`）。 */
internal data class MemoryItem(
    val id: String,
    val node: String,
    val name: String,
    val what: String,
    val from: String,
    val lines: List<String>,
    val image: String?,
    val wrong: Boolean,
    val jump: Jump? = null,
)

internal enum class LearnView { COURSES, TOPIC, MEMORY }

/**
 * F-ui 的純資料層：把 Starry state JSON 與 F-core `remember()` 陣列讀成畫面要用的視圖模型。
 * 不碰檔案、不碰網路、不寫資料；Android 與 JVM 單測都能跑。
 */
internal object LearnModel {

    // ---------- 解析 ----------

    fun parse(state: JSONObject): LearnState {
        val graph = state.optJSONObject("graph") ?: state
        val alias = LinkedHashMap<String, String>()
        state.optJSONObject("alias")?.let { a ->
            for (k in a.keys()) {
                val v = a.text(k)
                if (v.isNotBlank()) alias[k] = v
            }
        }
        val raws = LinkedHashMap<String, RawInfo>()
        for (key in listOf("sources", "raws")) {
            state.optJSONObject(key)?.let { o ->
                for (k in o.keys()) o.optJSONObject(k)?.let { raws[k] = parseRaw(k, it) }
            }
            state.optJSONArray(key)?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.text("id")
                    if (id.isNotBlank()) raws[id] = parseRaw(id, o)
                }
            }
        }
        val chapterMembers = LinkedHashMap<String, List<String>>()
        state.optJSONObject("chapterMembers")?.let { o ->
            for (k in o.keys()) chapterMembers[k] = o.optJSONArray(k)?.texts().orEmpty()
        }
        val nodes = LinkedHashMap<String, LearnNode>()
        for (key in graph.keys()) {
            val o = graph.optJSONObject(key) ?: continue
            nodes[key] = parseNode(key, o, raws)
        }
        return LearnState(nodes, alias, raws, chapterMembers)
    }

    private fun parseRaw(id: String, o: JSONObject): RawInfo = RawInfo(
        id = id,
        kind = o.text("kind"),
        by = o.text("by"),
        book = o.text("book").ifBlank { o.text("title") },
        number = o.num("number").takeIf { it > 0 } ?: o.num("page").takeIf { it > 0 } ?: 0,
        text = o.text("text"),
        at = o.long("at") ?: o.long("ts"),
        item = o.text("itemId").ifBlank { o.text("item") },
        image = o.text("image").ifBlank { o.text("crop") },
        file = o.text("file"),
        sample = o.flag("sample"),
        title = if (o.has("bookTitle")) o.text("bookTitle").ifBlank { "未命名" } else "",
    )

    private fun parseNode(key: String, o: JSONObject, raws: Map<String, RawInfo>): LearnNode {
        val conds = ArrayList<LearnCond>()
        o.optJSONArray("conds")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                conds += LearnCond(c.text("text"), c.text("of"), c.num("level"), c.flag("wrong"))
            }
        }
        val claims = ArrayList<LearnClaim>()
        o.optJSONArray("claims")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val by = c.text("by")
                claims += LearnClaim(
                    id = c.text("id"),
                    by = by,
                    text = c.text("text"),
                    src = c.optJSONArray("src")?.texts().orEmpty(),
                    fact = if (c.has("fact") && !c.isNull("fact")) c.flag("fact") else by != "ai",
                    status = c.text("status").ifBlank { "live" },
                    replacedBy = c.text("replacedBy"),
                )
            }
        }
        val spots = ArrayList<LearnSpot>()
        o.optJSONArray("spots")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                spots += parseSpot(s, raws)
            }
        }
        val rels = ArrayList<LearnRel>()
        o.optJSONArray("rels")?.let { arr ->
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                rels += LearnRel(r.text("id"), r.text("to"), r.text("rel"), r.text("why"), r.text("by"))
            }
        }
        val chapters = ArrayList<String>()
        o.optJSONArray("chapters")?.texts()?.let { chapters += it }
        o.text("chapter").takeIf { it.isNotBlank() }?.let { chapters += it }
        val members = ArrayList<String>()
        o.optJSONArray("members")?.texts()?.let { members += it }
        o.optJSONArray("cells")?.texts()?.let { members += it }
        return LearnNode(
            id = o.text("id").ifBlank { key },
            kind = o.text("kind"),
            name = o.text("name").ifBlank { o.optJSONArray("names")?.texts()?.firstOrNull().orEmpty() }.ifBlank { key },
            def = o.text("def"),
            whenUse = o.text("when"),
            how = o.text("how"),
            ask = o.text("ask"),
            plain = o.text("plain"),
            stuck = o.text("stuck"),
            solved = o.flag("solved"),
            course = o.text("course"),
            order = o.num("order"),
            concl = o.text("concl"),
            conds = conds,
            level = o.num("level").coerceIn(0, 4),
            wrong = o.flag("wrong"),
            stale = o.flag("stale"),
            needs = o.optJSONArray("needs")?.texts().orEmpty(),
            claims = claims,
            spots = spots,
            rels = rels,
            src = o.optJSONArray("src")?.texts().orEmpty(),
            chapters = chapters,
            members = members,
        )
    }

    private fun parseSpot(s: JSONObject, raws: Map<String, RawInfo>): LearnSpot {
        val nested = s.optJSONObject("raw")
        val rawId = nested?.text("id").orEmpty().ifBlank { if (nested == null) s.text("raw") else "" }
        val raw = raws[rawId]
        val text = s.text("text").ifBlank { nested?.text("text").orEmpty() }.ifBlank { raw?.text.orEmpty() }
        val book = s.text("book").ifBlank { nested?.text("book").orEmpty() }.ifBlank { raw?.book.orEmpty() }
        val number = s.num("number").takeIf { it > 0 }
            ?: nested?.num("number")?.takeIf { it > 0 }
            ?: nested?.num("page")?.takeIf { it > 0 }
            ?: raw?.number?.takeIf { it > 0 }
            ?: 0
        val ts = s.long("ts") ?: s.long("at") ?: nested?.long("ts") ?: nested?.long("at") ?: raw?.at
        val item = s.text("item").ifBlank { s.text("itemId") }.ifBlank { nested?.text("item").orEmpty() }
            .ifBlank { nested?.text("itemId").orEmpty() }.ifBlank { raw?.item.orEmpty() }
        val image = s.text("image").ifBlank { nested?.text("image").orEmpty() }.ifBlank { raw?.image.orEmpty() }
        return LearnSpot(
            title = raw?.title.orEmpty(),
            id = s.text("id"),
            raw = rawId,
            nature = s.text("nature"),
            cond = s.text("cond"),
            ts = ts,
            text = text,
            book = book,
            number = number,
            item = item,
            image = image.ifBlank { null },
        )
    }

    // ---------- 章節與課程 ----------

    /** 節點屬於哪些章節：節點自報、章節列成員、或兩者之間有 rel（任一方向）都算。 */
    fun chapterIds(node: LearnNode, state: LearnState): List<String> {
        val out = LinkedHashSet<String>()
        for (ref in node.chapters) {
            val id = state.resolve(ref)
            if (state.nodes[id]?.kind == "chapter") out += id
        }
        for (r in node.rels) {
            val id = state.resolve(r.to)
            if (state.nodes[id]?.kind == "chapter") out += id
        }
        for (cid in state.chaptersOf(node.id)) out += cid
        for (ch in state.nodes.values) {
            if (ch.kind != "chapter" || ch.id == node.id) continue
            if (ch.members.any { state.resolve(it) == node.id } || ch.rels.any { state.resolve(it.to) == node.id }) out += ch.id
        }
        return out.toList()
    }

    private val cellOrder: Comparator<LearnNode> = compareBy({ kindRank(it.kind) }, { it.name }, { it.id })

    private fun kindRank(kind: String): Int = when (kind) {
        "concept" -> 0
        "proposition" -> 1
        "method" -> 2
        "question" -> 3
        else -> 4
    }

    fun catalog(state: LearnState): LearnCatalog {
        val chapters = state.nodes.values.filter { it.kind == "chapter" }
            .sortedWith(compareBy<LearnNode>({ it.order }, { it.name }, { it.id }))
        val cellsOf = LinkedHashMap<String, MutableList<LearnNode>>()
        val placed = HashSet<String>()
        for (n in state.nodes.values) {
            if (n.kind == "chapter") continue
            for (cid in chapterIds(n, state)) {
                if (state.nodes[cid]?.kind != "chapter") continue
                cellsOf.getOrPut(cid) { ArrayList() } += n
                placed += n.id
            }
        }
        val byCourse = LinkedHashMap<String, MutableList<LearnChapter>>()
        for (ch in chapters) {
            val course = ch.course.ifBlank { "沒有課程" }
            byCourse.getOrPut(course) { ArrayList() } += LearnChapter(
                id = ch.id,
                name = ch.name.ifBlank { ch.id },
                order = ch.order,
                cells = cellsOf[ch.id].orEmpty().sortedWith(cellOrder),
            )
        }
        val courses = byCourse.map { (name, chs) -> LearnCourse(name, chs, emptyList()) }.toMutableList()
        val loose = state.nodes.values.filter { it.kind != "chapter" && it.id !in placed }
        if (loose.isNotEmpty()) courses += LearnCourse("沒有章節", emptyList(), looseRows(loose, state))
        return LearnCatalog(courses)
    }

    private fun looseRows(loose: List<LearnNode>, state: LearnState): List<LearnRow> {
        val taken = HashSet<String>()
        val rows = ArrayList<LearnRow>()
        val questions = loose.filter { it.kind == "question" }.sortedWith(compareBy({ it.name }, { it.id }))
        for (q in questions) {
            // 一個問題一列；別的問題各自成列，不互相吞掉
            val related = loose.filter { n -> n.kind != "question" && n.id !in taken && relatedTo(q, n, state) }
            val cells = (listOf(q) + related).sortedWith(cellOrder)
            taken += related.map { it.id }
            rows += LearnRow(q.id, q.name.ifBlank { q.id }, cells)
        }
        val rest = loose.filter { it.kind != "question" && it.id !in taken }.sortedWith(cellOrder)
        if (rest.isNotEmpty()) rows += LearnRow("", "沒有章節", rest)
        return rows
    }

    private fun relatedTo(q: LearnNode, n: LearnNode, state: LearnState): Boolean {
        if (q.needs.any { state.resolve(it) == n.id } || n.needs.any { state.resolve(it) == q.id }) return true
        if (q.rels.any { state.resolve(it.to) == n.id } || n.rels.any { state.resolve(it.to) == q.id }) return true
        if (q.conds.any { it.of.isNotBlank() && state.resolve(it.of) == n.id }) return true
        if (n.conds.any { it.of.isNotBlank() && state.resolve(it.of) == q.id }) return true
        return false
    }

    // ---------- 課程格下方卡片 ----------

    /** 命題的條件；rebuild 沒給 conds 時用 needs 補（每條當一個未碰過的條件）。 */
    fun condsOf(node: LearnNode, state: LearnState): List<LearnCond> {
        if (node.conds.isNotEmpty()) return node.conds
        return node.needs.map { id ->
            val t = state.node(id)
            LearnCond(t?.name ?: id, id, t?.level ?: 0, t?.wrong ?: false)
        }
    }

    private fun rowFor(cond: LearnCond): LearnCardRow {
        val label: String
        val warn: Boolean
        when {
            cond.wrong -> {
                label = "做錯過，還沒做對"
                warn = true
            }
            cond.level > 0 -> {
                label = LEARN_LEVELS[cond.level.coerceIn(0, 4)]
                warn = false
            }
            cond.of.isBlank() -> {
                label = "看題目"
                warn = false
            }
            else -> {
                label = LEARN_LEVELS[0]
                warn = false
            }
        }
        return LearnCardRow(cond.text, label, warn)
    }

    /** 點一格時要標出來的格子：它依賴的節點（needs、條件、rel 指向）。 */
    fun dependencies(node: LearnNode, state: LearnState): Set<String> {
        val out = LinkedHashSet<String>()
        for (n in node.needs) {
            val id = state.resolve(n)
            if (id.isNotBlank() && id != node.id) out += id
        }
        for (c in node.conds) {
            if (c.of.isNotBlank()) {
                val id = state.resolve(c.of)
                if (id != node.id) out += id
            }
        }
        for (r in node.rels) {
            val id = state.resolve(r.to)
            if (id.isNotBlank() && id != node.id) out += id
        }
        return out
    }

    fun kindLabel(node: LearnNode): String = when (node.kind) {
        "proposition" -> "命題，要同時滿足"
        "concept" -> "概念"
        "method" -> "方法"
        "question" -> "問題"
        "chapter" -> "章節"
        else -> "知識"
    }

    fun statusLabel(node: LearnNode): String =
        if (node.wrong) "做錯過，還沒做對" else LEARN_LEVELS[node.level.coerceIn(0, 4)]

    private fun conceptDeps(node: LearnNode, state: LearnState): List<LearnNode> {
        val out = ArrayList<LearnNode>()
        val seen = HashSet<String>()
        for (r in node.rels) {
            if (r.rel != "def" && r.rel != "cond" && r.rel != "proof" && r.rel != "equiv") continue
            val t = state.node(r.to) ?: continue
            if (t.id != node.id && seen.add(t.id)) out += t
        }
        if (out.isEmpty()) {
            for (id in node.needs) {
                val t = state.node(id) ?: continue
                if (t.id != node.id && seen.add(t.id)) out += t
            }
        }
        return out
    }

    /** 能得到這個概念的定理：rel（cond／proof）指向它、以它為條件、或結論就是它的命題。 */
    private fun waysOf(node: LearnNode, state: LearnState): String {
        val key = fold(node.name)
        val names = state.nodes.values.asSequence()
            .filter { it.kind == "proposition" && it.id != node.id }
            .filter { p ->
                p.rels.any { (it.rel == "cond" || it.rel == "proof") && state.resolve(it.to) == node.id } ||
                    condsOf(p, state).any { it.of.isNotBlank() && state.resolve(it.of) == node.id } ||
                    (key.isNotEmpty() && fold(p.concl) == key)
            }
            .map { it.name.ifBlank { it.id } }
            .distinct()
            .sorted()
            .toList()
        if (names.isEmpty()) return ""
        val head = names.take(4).joinToString("、")
        return if (names.size > 4) "能得到它的定理：$head 等 ${names.size} 條" else "能得到它的定理：$head"
    }

    fun card(node: LearnNode, state: LearnState): LearnCard {
        val name = node.name.ifBlank { node.id }
        return when (node.kind) {
            "proposition" -> LearnCard(
                name = name,
                kind = kindLabel(node),
                rows = condsOf(node, state).map { rowFor(it) },
                then = if (node.concl.isBlank()) "" else "那麼：${node.concl}",
                ways = "",
            )
            "concept" -> LearnCard(
                name = name,
                kind = kindLabel(node),
                rows = conceptDeps(node, state).map { t ->
                    LearnCardRow("先要${t.name.ifBlank { t.id }}", statusLabel(t), t.wrong)
                },
                then = if (node.def.isBlank()) "" else "意思是：${node.def}",
                ways = waysOf(node, state),
            )
            "method" -> LearnCard(
                name = name,
                kind = kindLabel(node),
                rows = listOfNotNull(
                    node.whenUse.takeIf { it.isNotBlank() }?.let { LearnCardRow("什麼情況用：$it", "", false) },
                    node.how.takeIf { it.isNotBlank() }?.let { LearnCardRow("怎麼做：$it", "", false) },
                ),
                then = "",
                ways = "",
            )
            "question" -> LearnCard(
                name = name,
                kind = kindLabel(node),
                rows = listOfNotNull(
                    node.ask.takeIf { it.isNotBlank() }?.let { LearnCardRow("真正想問的：$it", "", false) },
                    node.stuck.takeIf { it.isNotBlank() }?.let { LearnCardRow("卡在哪：$it", "", false) },
                    node.plain.takeIf { it.isNotBlank() }?.let { LearnCardRow("最後懂了：$it", "", false) },
                ),
                then = if (node.solved) "已經解決" else "還沒解決",
                ways = "",
            )
            else -> LearnCard(name, kindLabel(node), emptyList(), "", "")
        }
    }

    // ---------- 主題頁 ----------

    fun topicGroups(node: LearnNode, state: LearnState): List<TopicGroup> {
        val groups = ArrayList<TopicGroup>()
        val defs = ArrayList<TopicCard>()
        when (node.kind) {
            "concept" -> if (node.def.isNotBlank()) {
                defs += textCard("def", node.def, sourceMeta(node.src, state), jumpOfRaw(node.src.firstOrNull(), state))
            }
            "proposition" -> {
                val arts = node.claims.filter { it.by == "article" && it.status != "void" }
                if (arts.isNotEmpty()) {
                    arts.forEach { defs += claimCard(it, state) }
                } else if (node.concl.isNotBlank() || node.conds.isNotEmpty()) {
                    val text = listOfNotNull(
                        condsOf(node, state).takeIf { it.isNotEmpty() }?.joinToString("，") { it.text },
                        node.concl.takeIf { it.isNotBlank() }?.let { "⊢ $it" },
                    ).joinToString("\n")
                    defs += textCard("def", text, sourceMeta(node.src, state), jumpOfRaw(node.src.firstOrNull(), state))
                }
            }
            "method" -> {
                if (node.whenUse.isNotBlank()) defs += textCard("when", node.whenUse, "什麼情況用", null)
                if (node.how.isNotBlank()) defs += textCard("how", node.how, "怎麼做", null)
            }
        }
        node.spots.filter { it.nature == "def" }.forEach { defs += spotCard(it, node) }
        if (defs.isNotEmpty()) {
            val sorted = defs.sortedByDescending { it.ts ?: 0L }
            val stackable = node.kind == "concept" || node.kind == "proposition"
            if (stackable && sorted.size > 1) {
                groups += TopicGroup(
                    "定義",
                    false,
                    listOf(sorted.first().copy(note = "寫過 ${sorted.size} 次，顯示最新的", stack = sorted.size)),
                )
            } else {
                groups += TopicGroup("定義", false, sorted)
            }
        }
        val talk = node.claims.filter { it.by != "article" && it.status != "void" }.map { claimCard(it, state) }
        if (talk.isNotEmpty()) groups += TopicGroup("懂的說法", false, talk)

        val wrong = node.spots.filter { it.nature == "wrong" || it.nature == "fix" }
            .sortedByDescending { it.ts ?: 0L }.map { spotCard(it, node) }
        if (wrong.isNotEmpty()) groups += TopicGroup("做錯過", true, wrong)

        val examples = node.spots.filter { it.nature == "example" }
            .sortedByDescending { it.ts ?: 0L }.map { spotCard(it, node) }
        if (examples.isNotEmpty()) groups += TopicGroup("例子", true, examples)

        val done = node.spots.filter { it.nature == "right" || it.nature == "wrote" }
            .sortedByDescending { it.ts ?: 0L }.map { spotCard(it, node) }
        if (done.isNotEmpty()) groups += TopicGroup("做對、寫過", true, done)

        val asked = ArrayList<TopicCard>()
        if (node.kind == "question") {
            val lines = listOfNotNull(
                node.ask.ifBlank { node.name }.takeIf { it.isNotBlank() },
                node.plain.ifBlank { node.stuck }.takeIf { it.isNotBlank() },
            )
            asked += TopicCard(
                id = "ask",
                lines = lines.ifEmpty { listOf(node.name) },
                from = if (node.solved) "已經解決" else "真正想問的，還沒解決",
            )
        }
        node.spots.filter { it.nature == "asked" }.sortedByDescending { it.ts ?: 0L }
            .forEach { asked += spotCard(it, node) }
        if (asked.isNotEmpty()) groups += TopicGroup("問過的", false, asked)
        return groups
    }

    private fun textCard(id: String, text: String, from: String, jump: Jump?): TopicCard =
        TopicCard(id = id, lines = splitLines(text), from = from, jump = jump)

    private fun claimCard(claim: LearnClaim, state: LearnState): TopicCard {
        val raw = state.raw(claim.src.firstOrNull())
        val ts = raw?.at
        val ai = claim.by == "ai"
        val from = when {
            ai -> joinMeta("AI 說的（不算事實）", date(ts))
            claim.by == "me" -> joinMeta("你寫的說法", date(ts))
            else -> sourceMeta(raw, ts).ifBlank { sourceMeta(claim.src, state) }
        }
        return TopicCard(
            id = claim.id,
            lines = splitLines(claim.text),
            from = from,
            ai = ai,
            jump = jumpOfRaw(claim.src.firstOrNull(), state),
            ts = ts,
        )
    }

    private fun spotCard(spot: LearnSpot, node: LearnNode): TopicCard {
        val cond = condText(spot, node.conds)
        val lines = if (spot.text.isNotBlank()) splitLines(spot.text) else listOfNotNull(
            natureWord(spot.nature) + if (cond.isNotBlank()) "：$cond" else "",
            node.name.ifBlank { node.id },
        )
        return TopicCard(
            id = spot.id.ifBlank { spot.raw },
            lines = lines.ifEmpty { listOf(node.name.ifBlank { node.id }) },
            from = metaFrom(spot.title.ifBlank { spot.book }, spot.number, spot.ts),
            note = natureNote(spot.nature),
            red = spot.nature == "wrong",
            jump = spot.jump,
            image = spot.image,
            ts = spot.ts,
        )
    }

    /** `spot.cond` 可能是條件下標（0 起）也可能是條件文字，都翻成文字。 */
    private fun condText(spot: LearnSpot, conds: List<LearnCond>): String {
        val raw = spot.cond
        if (raw.isBlank()) return ""
        if (raw.all { it.isDigit() }) {
            val i = raw.toIntOrNull() ?: return raw
            return conds.getOrNull(i)?.text ?: raw
        }
        return raw
    }

    private fun natureWord(nature: String): String = when (nature) {
        "def" -> "讀過"
        "example" -> "例子"
        "asked" -> "問過"
        "wrong" -> "做錯"
        "fix" -> "訂正"
        "right" -> "做對"
        "wrote" -> "寫過"
        else -> nature
    }

    private fun natureNote(nature: String): String = when (nature) {
        "fix" -> "訂正"
        "right" -> "做對"
        "wrote" -> "寫過"
        else -> ""
    }

    // ---------- AI 記得的 ----------

    /**
     * 讀 F-core `remember()` 的陣列：每列一個主題摘要
     * `{id:"memory:<節點ID>", node, name, kind, text, claims, evidence, needs}`。
     * 扁平的舊形狀（一列一筆：id/node/nature/raw/text/at/book/number）也吃。
     * 改刪作用在這一列上：`onEdit(item.id, "rename"/"delete", …)`。
     */
    fun memoryItems(items: JSONArray?, state: LearnState): List<MemoryItem> {
        if (items == null) return emptyList()
        val out = LinkedHashMap<String, MemoryItem>()
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val evidence = o.optJSONArray("evidence")
            val grouped = evidence != null || o.has("claims") || o.has("needs")
            if (!grouped) {
                val item = flatMemory(o, state, o.text("node"), o.text("name"))
                out.putIfAbsent(item.id.ifBlank { "mem$i" }, item)
                continue
            }
            val rawNode = o.text("node").ifBlank { o.text("id").removePrefix("memory:") }
            val node = state.node(rawNode)
            val name = o.text("name").ifBlank { node?.name.orEmpty() }.ifBlank { rawNode }
            val spots = ArrayList<LearnSpot>()
            evidence?.let { arr ->
                for (j in 0 until arr.length()) {
                    val e = arr.optJSONObject(j) ?: continue
                    spots += parseSpot(e, state.raws)
                }
            }
            val newest = spots.sortedByDescending { it.ts ?: 0L }.firstOrNull()
            val src = newest?.let { state.raw(it.raw) }
            val text = o.text("text")
            val what = if (newest != null && o.optBoolean("generatedSummary")) {
                val actions = spots.map { natureWord(it.nature) }.distinct().joinToString("、")
                "$name · $actions（${spots.size} 個落點）"
            } else text.ifBlank { name }.ifBlank { newest?.text.orEmpty() }
            if (what.isBlank() && spots.isEmpty()) continue
            val lines = splitLines(src?.text.orEmpty())
                .ifEmpty { listOfNotNull(name, newest?.let { natureWord(it.nature) + condText(it, node?.conds.orEmpty()).let { c -> if (c.isNotBlank()) "：$c" else "" } }.orEmpty()).filter { s -> s.isNotBlank() } }
                .ifEmpty { splitLines(what) }
                .ifEmpty { listOf(name) }
            val id = o.text("id").ifBlank { if (rawNode.isNotBlank()) "memory:$rawNode" else "" }
            val item = MemoryItem(
                id = id.ifBlank { "mem$i" },
                node = rawNode,
                name = name,
                what = what.ifBlank { name },
                from = sourceMeta(src, newest?.ts ?: src?.at),
                lines = lines,
                image = src?.image?.ifBlank { null } ?: newest?.image,
                wrong = spots.any { it.nature == "wrong" },
                jump = jumpOfRaw(newest?.raw, state),
            )
            out.putIfAbsent(item.id, item)
        }
        return out.values.toList()
    }

    private fun flatMemory(o: JSONObject, state: LearnState, inheritedNode: String, inheritedName: String): MemoryItem {
        val nodeId = o.text("node").ifBlank { inheritedNode }
        val node = state.node(nodeId)
        val name = o.text("name").ifBlank { inheritedName }.ifBlank { node?.name.orEmpty() }
        val nature = o.text("nature")
        val rawId = o.text("raw").ifBlank { o.optJSONArray("src")?.texts()?.firstOrNull().orEmpty() }
        val raw = state.raw(rawId)
        val text = o.text("text")
        val what = o.text("what").ifBlank { o.text("title") }.ifBlank { o.text("claim") }.ifBlank { text }
            .ifBlank { listOf(natureWord(nature), name).filter { it.isNotBlank() }.joinToString("：") }
        val book = o.text("book").ifBlank { raw?.book.orEmpty() }
        val number = o.num("number").takeIf { it > 0 } ?: o.num("page").takeIf { it > 0 } ?: raw?.number?.takeIf { it > 0 } ?: 0
        val ts = o.long("at") ?: o.long("ts") ?: raw?.at
        val by = o.text("by")
        val label = raw?.title.orEmpty().ifBlank { book }
        val base = o.text("from").ifBlank { metaFrom(label, number, ts).ifBlank { rawId } }
        val from = if (by == "ai") joinMeta("AI 說的（不算事實）", base) else base
        val image = o.text("image").ifBlank { o.text("snapshot") }.ifBlank { o.text("crop") }.ifBlank { raw?.image.orEmpty() }
        val a = o.text("a")
        val b = o.text("b")
        val lines = if (a.isNotBlank()) {
            listOf(a, b).filter { it.isNotBlank() }
        } else {
            splitLines(raw?.text.orEmpty()).ifEmpty { splitLines(text.ifBlank { what }) }
        }
        return MemoryItem(
            id = o.text("id").ifBlank { o.text("spot") }.ifBlank { o.text("claim") }.ifBlank { rawId }.ifBlank { nodeId },
            node = nodeId,
            name = name,
            what = what,
            from = from,
            lines = lines.ifEmpty { listOf(what) },
            image = image.ifBlank { null },
            wrong = nature == "wrong" || o.flag("wrong"),
            jump = jumpOfRaw(rawId, state),
        )
    }

    // ---------- 小工具 ----------

    fun screenOf(raw: String): LearnView = when (raw.trim().lowercase()) {
        "topic" -> LearnView.TOPIC
        "memory" -> LearnView.MEMORY
        else -> LearnView.COURSES
    }

    /** 日期（月/日），沒有時間就回 null。 */
    fun date(ts: Long?, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (ts == null || ts <= 0L) return null
        val z = Instant.ofEpochMilli(ts).atZone(zone)
        return "${z.monthValue}/${z.dayOfMonth}"
    }

    private fun joinMeta(vararg parts: String?): String =
        parts.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }.joinToString("，")

    private fun metaFrom(book: String, number: Int, ts: Long?): String {
        val parts = ArrayList<String>()
        if (book.isNotBlank()) parts += book
        if (number > 0) parts += "第 $number 頁"
        date(ts)?.let { parts += it }
        return parts.joinToString("，")
    }

    private fun sourceMeta(src: List<String>, state: LearnState): String {
        if (src.isEmpty()) return ""
        val labels = src.mapNotNull { id ->
            val r = state.raw(id) ?: return@mapNotNull null
            sourceMeta(r, null).ifBlank { null }
        }.distinct().take(2)
        if (labels.isNotEmpty()) return labels.joinToString("、")
        return "出處：${src.take(2).joinToString("、")}"
    }

    /** 一個來源的出處文字：本機落點是「書名，第 N 頁，月/日」，範例來源是「範例 檔名」。 */
    private fun sourceMeta(src: RawInfo?, ts: Long?): String {
        if (src == null) return date(ts) ?: ""
        if (src.sample) {
            val head = listOfNotNull("範例", src.file.takeIf { it.isNotBlank() }).joinToString(" ")
            return joinMeta(head, date(src.at ?: ts))
        }
        val where = metaFrom(src.title.ifBlank { src.book }, src.number, src.at ?: ts)
        return where.ifBlank { src.file }.ifBlank { date(ts) ?: "" }
    }

    private fun jumpOfRaw(rawId: String?, state: LearnState): Jump? {
        if (rawId.isNullOrBlank()) return null
        val r = state.raw(rawId) ?: return null
        if (r.book.isBlank() && r.number <= 0 && r.item.isBlank()) return null
        return Jump(r.book, r.number, r.item)
    }

    private fun splitLines(text: String): List<String> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(2)

    /** 文字比對用的摺疊：轉小寫、去空白與標點（與 Starry 的 fold 一致，不裁定理／引理後綴）。 */
    private fun fold(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    // ---------- JSON 小工具（org.json 對 NULL 的 optString 會回 "null"，所以先看 isNull） ----------

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key, "").trim()

    private fun JSONObject.num(key: String, fallback: Int = 0): Int = if (isNull(key)) fallback else optInt(key, fallback)

    private fun JSONObject.long(key: String): Long? = if (isNull(key)) null else optLong(key, 0L).takeIf { it > 0L }

    private fun JSONObject.flag(key: String): Boolean = !isNull(key) && optBoolean(key, false)

    private fun JSONArray.texts(): List<String> {
        val out = ArrayList<String>(length())
        for (i in 0 until length()) {
            if (isNull(i)) continue
            val s = optString(i, "").trim()
            if (s.isNotEmpty()) out += s
        }
        return out
    }
}

package sgline.app.notes

import sgline.app.i18n.UiLanguage
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import sgline.app.library.Library
import sgline.app.shelf.Book
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Edit
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Page
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.Tool
import sgline.store.PageLog
import kotlin.math.max
import kotlin.math.min

/** 一條搜尋命中：書 id、頁碼（1 起）、命中的項目編號與可讀片段。 */
data class Hit(val book: String, val number: Int, val id: String, val snippet: String)

/** 搜尋的內部結果：公開的 [Hit] 加上介面預覽需要的書名、筆跡與查詢詞。 */
internal data class Found(
    val hit: Hit,
    val title: String,
    val strokes: List<Stroke>,
    val terms: List<String>,
)

/**
 * F-notes：整理稿與搜尋（總設計「整理」「搜尋」）。
 *
 * ## 整理稿
 *
 * [organize] 把原稿頁讀成一份**全新的一頁 A4 草稿**（595×842 pt，左緣 24，內容寬 547）：
 * - 原頁一筆不動：只讀 [Page]，回傳的 [Edit] 只 put 新物件，remove 為空、answer 為 null。
 * - 內容：文字、圖、公式、元件與**用戶筆跡**（整行一項），以及**留下的回答**（`kept == true`）。
 *   臨時回答（`kept == false`）、AI 圈畫、背面草稿一律不進整理稿。
 * - 出處：每個引用原稿的物件 `source = "頁碼#項目id"`，例如 `"3#F4"`；
 *   用戶筆跡按行（[Stroke.line]，如 `L17`）整行引用，`source = "3#L17"`，沒有行號的筆跡用筆跡 id。
 *   原稿的項目 id 都能在 [sgline.scene.Targets.index] 找到外框，可直接跳回原稿。
 * - AI 補充：標題「整理稿 · 第 N 頁」與每頁的分節行由本地規則產生（離線，無模型），
 *   `author = Author.AI`、`source = ""`，介面以 AI 綠色顯示，不會混成使用者寫的。
 * - 排版：標題 → 每頁分節 → 依原稿閱讀順序（上到下、左到右）流式排列，區塊不重疊。
 *   放不下時停止並在頁尾加一行 AI 說明「版面已滿，其餘 N 項未排入」，所有外框都在頁內。
 * - 沒有任何可整理內容（含全部是背面或臨時回答）時回傳空的 [Edit]（`action = "organize"`）。
 *
 * ## 搜尋
 *
 * [search] 逐本（排除回收筒）、逐頁（1..書的頁數）讀正面內容：
 * - 文字：頁面上已有的轉寫——文字/引用/公式（LaTeX）與元件 JSON 內的字串；
 *   查詢詞以空白分開，全部命中才算（不分大小寫）；公式另外做寬鬆比對（`\frac` 等於 `frac`、忽略花括號）。
 * - 手寫：沒有識別模型，改用 [InkShape] 的筆形相似度。候選是使用者鋼筆筆跡按行（[Stroke.line]）的分組，
 *   行內再按左右間隙切成符號組，對連續符號組窗口（最多 6 組）比形狀，取最高分；
 *   分數達到 [InkShape.THRESHOLD] 才算命中。手寫命中排在文字命中之前（分數高到低）。
 * - 嚴格只看正面（`Side.FRONT`）：背面草稿不讀、不比較、不出現在任何 [Hit]。
 * - 損壞或讀不到的頁跳過，不讓整次搜尋失敗；結果上限 60 條。
 * - [Hit.id]：文字/元件命中是 [Obj.id]；手寫命中是行號（如 `L17`）或沒有行號時的筆跡 id。
 * - [Hit.snippet]：文字命中是命中詞附近的一段原文（折疊空白、加省略號）；
 *   手寫命中是「手寫 · L17 · 3 筆」這樣的可讀占位。
 */
object Notes {

    // ---------------------------------------------------------------- search

    fun search(library: Library, text: String, ink: List<Stroke>): List<Hit> =
        find(library, text, ink).map { it.hit }

    internal fun find(library: Library, text: String, ink: List<Stroke>, ui: UiLanguage = UiLanguage.Chinese): List<Found> {
        val terms = terms(text)
        val query = ink.filter { it.points.isNotEmpty() }
        val queryShape = if (query.isEmpty()) null else InkShape.shape(query)
        if (terms.isEmpty() && queryShape == null) return emptyList()
        val books = try {
            library.list().filterNot { it.trashed }
        } catch (_: Exception) {
            return emptyList()
        }
        val textHits = ArrayList<Found>()
        val inkHits = ArrayList<Pair<Float, Found>>()
        for (book in books) {
            for (number in 1..book.pages) {
                val page = readPage(library, book.id, number) ?: continue
                val front = page.items.filter { it.side == Side.FRONT }
                if (terms.isNotEmpty()) collectText(front, book, number, terms, textHits)
                if (queryShape != null) collectInk(front, book, number, queryShape, inkHits, ui)
            }
        }
        val byInk = inkHits.sortedByDescending { it.first }.map { it.second }
        return (byInk + textHits).take(MAX_HITS)
    }

    private fun readPage(library: Library, id: String, number: Int): Page? = try {
        PageLog(library.page(id, number)).readPage()
    } catch (_: Exception) {
        null
    }

    private fun collectText(front: List<Item>, book: Book, number: Int, terms: List<String>, out: MutableList<Found>) {
        for (obj in readingOrder(front.filterIsInstance<Obj>())) {
            val text = searchableText(obj) ?: continue
            if (!containsAll(text, obj.kind, terms)) continue
            out.add(Found(Hit(book.id, number, obj.id, snippet(text, terms)), book.title, emptyList(), terms))
        }
    }

    private fun collectInk(
        front: List<Item>,
        book: Book,
        number: Int,
        query: InkShape.Shape,
        out: MutableList<Pair<Float, Found>>,
        ui: UiLanguage,
    ) {
        for (row in rows(front)) {
            val score = row.score(query)
            if (score < InkShape.THRESHOLD) continue
            val snippet = "${ui.ink} · ${row.id} · ${ui.strokes(row.strokes.size)}"
            out.add(score to Found(Hit(book.id, number, row.id, snippet), book.title, row.strokes, emptyList()))
        }
    }

    private fun readingOrder(objects: List<Obj>): List<Obj> {
        val onPage = objects.filter { it.seam == null }.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        val onSeam = objects.filter { it.seam != null }
            .sortedWith(compareBy({ it.seam ?: 0f }, { it.box.top }, { it.box.left }))
        return onPage + onSeam
    }

    private fun searchableText(obj: Obj): String? = when (obj.kind) {
        "image" -> null
        "text", "source", "formula" -> obj.body
        else -> componentText(obj.body)
    }

    private fun componentText(body: String): String {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return body
        return try {
            val values = ArrayList<String>()
            collectStrings(JSONObject(trimmed), values)
            if (values.isEmpty()) body else values.joinToString("\n")
        } catch (_: Exception) {
            body
        }
    }

    private fun collectStrings(value: Any?, out: MutableList<String>) {
        when (value) {
            is JSONObject -> {
                for (key in value.keys()) {
                    if (key == "near") continue
                    collectStrings(value.opt(key), out)
                }
            }
            is JSONArray -> for (i in 0 until value.length()) collectStrings(value.opt(i), out)
            is String -> if (value.isNotBlank()) out.add(value)
        }
    }

    private fun terms(text: String): List<String> {
        val folded = fold(text)
        if (folded.isEmpty()) return emptyList()
        return folded.split(' ').filter { it.isNotEmpty() }.distinct()
    }

    private fun fold(text: String): String = text.lowercase(Locale.ROOT).replace(WHITESPACE, " ").trim()

    private fun containsAll(text: String, kind: String, terms: List<String>): Boolean {
        val folded = fold(text)
        val loose = if (kind == "formula") fold(looseFormula(text)) else ""
        for (term in terms) {
            if (folded.contains(term)) continue
            if (loose.isNotEmpty() && loose.contains(term)) continue
            return false
        }
        return true
    }

    private fun looseFormula(body: String): String =
        body.replace(COMMAND) { it.value.drop(1) }.replace("{", "").replace("}", "")

    private fun snippet(text: String, terms: List<String>): String {
        val flat = text.replace(WHITESPACE, " ").trim()
        if (flat.isEmpty()) return ""
        var start = -1
        var end = -1
        for (term in terms) {
            val at = flat.indexOf(term, ignoreCase = true)
            if (at >= 0 && (start < 0 || at < start)) {
                start = at
                end = at + term.length
            }
        }
        if (start < 0) {
            val head = flat.take(SNIPPET_BEFORE + SNIPPET_AFTER)
            return if (flat.length > head.length) "$head…" else head
        }
        val from = max(0, start - SNIPPET_BEFORE)
        val to = min(flat.length, end + SNIPPET_AFTER)
        val head = if (from > 0) "…" else ""
        val tail = if (to < flat.length) "…" else ""
        return head + flat.substring(from, to) + tail
    }

    // ------------------------------------------------------------- ink rows

    private fun rows(items: List<Item>): List<Row> {
        val pen = items.filterIsInstance<Stroke>().filter {
            it.side == Side.FRONT && it.author == Author.USER && it.brush.tool == Tool.PEN
        }
        val out = ArrayList<Row>()
        val lines = LinkedHashMap<String, MutableList<Stroke>>()
        for (stroke in pen) {
            if (stroke.line.isNotBlank()) lines.getOrPut(stroke.line) { ArrayList() }.add(stroke)
        }
        for ((id, strokes) in lines) out.add(Row(id, strokes, unionBox(strokes)))
        for (stroke in pen) {
            if (stroke.line.isBlank()) out.add(Row(stroke.id, listOf(stroke), stroke.box))
        }
        return out.sortedWith(compareBy({ it.box.top }, { it.box.left }, { it.id }))
    }

    private fun unionBox(strokes: List<Stroke>): Box = strokes.map { it.box }.reduce(Box::union)

    private class Row(val id: String, val strokes: List<Stroke>, val box: Box) {
        private val symbols: List<InkShape.Shape> = symbolsOf(strokes)

        /** 查詢與這一行的最高相似度：對行內連續符號組窗口比對。 */
        fun score(query: InkShape.Shape): Float {
            var best = 0f
            for (i in symbols.indices) {
                val window = ArrayList<InkShape.Shape>()
                for (j in i until min(symbols.size, i + MAX_WINDOW)) {
                    window.add(symbols[j])
                    val shape = InkShape.merge(window) ?: continue
                    val score = InkShape.similarity(query, shape)
                    if (score > best) best = score
                }
            }
            return best
        }
    }

    /** 與 [sgline.scene.Targets] 相同的左右間隙分組：行內每個符號一組。 */
    private fun symbolsOf(strokes: List<Stroke>): List<InkShape.Shape> {
        val sorted = strokes.sortedWith(compareBy({ it.box.left }, { it.box.top }, { it.id }))
        if (sorted.isEmpty()) return emptyList()
        val heights = sorted.map { it.box.height }.sorted()
        val unit = heights[heights.size / 2]
        val gap = max(6f, unit * 0.5f)
        val groups = ArrayList<List<Stroke>>()
        var current = ArrayList<Stroke>()
        var right = -Float.MAX_VALUE
        for (stroke in sorted) {
            if (current.isEmpty()) {
                current.add(stroke)
                right = stroke.box.right
            } else if (stroke.box.left - right > gap) {
                groups.add(current)
                current = ArrayList()
                current.add(stroke)
                right = stroke.box.right
            } else {
                current.add(stroke)
                if (stroke.box.right > right) right = stroke.box.right
            }
        }
        if (current.isNotEmpty()) groups.add(current)
        return groups.mapNotNull { InkShape.shape(it) }
    }

    // ------------------------------------------------------------- organize

    fun organize(pages: Map<Int, Page>, fresh: (String) -> String): Edit =
        organize(pages, UiLanguage.Chinese, fresh)

    internal fun organize(pages: Map<Int, Page>, ui: UiLanguage, fresh: (String) -> String): Edit {
        val ordered = pages.toSortedMap()
        val blocks = ArrayList<Block>()
        for ((number, page) in ordered) blocks.addAll(blocksOf(number, page))
        if (blocks.isEmpty()) return Edit(action = "organize")

        val put = ArrayList<Item>()
        var y = TOP
        var overflow = 0
        var stopped = false
        // The English overflow notice may wrap. Reserve its measured rows before placing any content.
        val limit = BOTTOM - textSize(ui.overflow(blocks.size)).second - GAP

        val withBlocks = blocks.map { it.page }.distinct().sorted()
        put.add(
            Obj(
                id = fresh("T"),
                kind = "text",
                box = Box(MARGIN, y, PAGE_W - MARGIN, y + TITLE_H),
                body = ui.studyDraft(rangeLabel(withBlocks, ui)),
                author = Author.AI,
                side = Side.FRONT,
                qa = "",
                kept = true,
                source = "",
            ),
        )
        y += TITLE_H + GAP

        for (number in ordered.keys) {
            val pageBlocks = blocks.filter { it.page == number }
            if (pageBlocks.isEmpty()) continue
            if (stopped) {
                overflow += pageBlocks.size
                continue
            }
            val heading = "${ui.page(number)} · ${summary(pageBlocks, ui)}"
            val headingHeight = textSize(heading).second
            if (y + headingHeight + GAP + sizeOf(pageBlocks.first()).second > limit) {
                stopped = true
                overflow += pageBlocks.size
                continue
            }
            put.add(
                Obj(
                    id = fresh("T"),
                    kind = "text",
                    box = Box(MARGIN, y, PAGE_W - MARGIN, y + headingHeight),
                    body = heading,
                    author = Author.AI,
                    side = Side.FRONT,
                    qa = "",
                    kept = true,
                    source = "",
                ),
            )
            y += headingHeight + GAP
            for (block in pageBlocks) {
                if (stopped) {
                    overflow++
                    continue
                }
                val (width, height) = sizeOf(block)
                if (y + height > limit) {
                    stopped = true
                    overflow++
                    continue
                }
                put.add(place(block, Box(MARGIN, y, MARGIN + width, y + height), ui, fresh))
                y += height + GAP
            }
        }

        if (overflow > 0) {
            val note = ui.overflow(overflow)
            val (width, height) = textSize(note)
            if (y + height <= BOTTOM) {
                put.add(
                    Obj(
                        id = fresh("T"),
                        kind = "text",
                        box = Box(MARGIN, y, MARGIN + width, y + height),
                        body = note,
                        author = Author.AI,
                        side = Side.FRONT,
                        qa = "",
                        kept = true,
                        source = "",
                    ),
                )
            }
        }
        return Edit(put = put, action = "organize")
    }

    private sealed interface Block {
        val page: Int
        val box: Box

        data class Ref(override val page: Int, val obj: Obj) : Block {
            override val box: Box get() = obj.box
        }

        data class Ink(override val page: Int, val id: String, val strokes: List<Stroke>, override val box: Box) : Block
    }

    /** 一頁的可整理內容：正面的保留項目（含留下的回答與使用者的筆跡行），按閱讀順序。 */
    private fun blocksOf(number: Int, page: Page): List<Block> {
        val front = page.items.filter { it.side == Side.FRONT && it.kept }
        val out = ArrayList<Block>()
        val lines = LinkedHashMap<String, MutableList<Stroke>>()
        for (item in front) {
            if (item is Obj) {
                out.add(Block.Ref(number, item))
            } else if (item is Stroke && item.author == Author.USER) {
                if (item.line.isNotBlank()) {
                    lines.getOrPut(item.line) { ArrayList() }.add(item)
                } else {
                    out.add(Block.Ink(number, item.id, listOf(item), item.box))
                }
            }
        }
        for ((id, strokes) in lines) out.add(Block.Ink(number, id, strokes, unionBox(strokes)))
        return out.sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    private fun rangeLabel(pages: List<Int>, ui: UiLanguage): String {
        val first = pages.firstOrNull() ?: return ui.page(0)
        val last = pages.lastOrNull() ?: first
        return if (first == last) ui.page(first) else ui.pageRange(first, last)
    }

    private fun summary(blocks: List<Block>, ui: UiLanguage): String {
        val counts = LinkedHashMap<String, Int>()
        for (block in blocks) {
            val label = when (block) {
                is Block.Ink -> ui.ink
                is Block.Ref -> labelOf(block.obj, ui)
            }
            counts[label] = (counts[label] ?: 0) + 1
        }
        return counts.entries.joinToString(ui.separator) { "${it.key} ${it.value}" }
    }

    private fun labelOf(obj: Obj, ui: UiLanguage): String = when {
        obj.kind == "text" && obj.author == Author.AI -> ui.answer
        obj.kind == "text" -> ui.text
        obj.kind == "formula" -> ui.formula
        obj.kind == "image" -> ui.graphic
        obj.kind == "source" -> ui.reference
        else -> ui.component
    }

    private fun sizeOf(block: Block): Pair<Float, Float> = when (block) {
        is Block.Ink -> inkSize(block.box)
        is Block.Ref -> when (block.obj.kind) {
            "text", "source" -> textSize(block.obj.body)
            "formula" -> formulaWidth(block.obj.body) to FORMULA_H
            "image" -> imageSize(block.obj.box)
            else -> minOf(COMPONENT_W, CONTENT_W) to COMPONENT_H
        }
    }

    private fun textSize(body: String): Pair<Float, Float> {
        val columns = ((CONTENT_W - 8f) / 16f).toInt().coerceAtLeast(8)
        val lengths = body.lineSequence().map { it.codePointCount(0, it.length) }.toList().ifEmpty { listOf(0) }
        val widest = lengths.maxOrNull() ?: 0
        val rows = lengths.sumOf { ((it + columns - 1) / columns).coerceAtLeast(1) }
        val width = (widest * 16f + 8f).coerceIn(48f, CONTENT_W)
        return width to rows * 22f + 8f
    }

    private fun formulaWidth(body: String): Float = (body.length * 12f + 24f).coerceIn(64f, CONTENT_W)

    private fun imageSize(box: Box): Pair<Float, Float> {
        val width = box.width
        val height = box.height
        if (width < 8f || height < 8f) return 240f to 160f
        val scale = min(300f / width, 200f / height)
        return (width * scale).coerceAtLeast(48f) to (height * scale).coerceAtLeast(32f)
    }

    private fun inkSize(box: Box): Pair<Float, Float> {
        val width = box.width
        val height = box.height
        if (width < 4f || height < 4f) return 120f to 28f
        val scale = min(300f / width, 80f / height)
        return (width * scale).coerceIn(48f, 300f) to (height * scale).coerceIn(20f, 80f)
    }

    private fun place(block: Block, box: Box, ui: UiLanguage, fresh: (String) -> String): Item = when (block) {
        is Block.Ref -> Obj(
            id = fresh(prefixOf(block.obj.kind)),
            kind = block.obj.kind,
            box = box,
            body = block.obj.body,
            author = block.obj.author,
            side = Side.FRONT,
            qa = "",
            kept = true,
            source = "${block.page}#${block.obj.id}",
        )

        is Block.Ink -> Obj(
            id = fresh("C"),
            kind = "source",
            box = box,
            body = "${ui.ink} · ${ui.page(block.page)} · ${block.id}",
            author = Author.USER,
            side = Side.FRONT,
            qa = "",
            kept = true,
            source = "${block.page}#${block.id}",
        )
    }

    private fun prefixOf(kind: String): String = when (kind) {
        "text" -> "T"
        "formula" -> "F"
        "image", "plot", "figure", "mindmap" -> "P"
        else -> "C"
    }

    // -------------------------------------------------------------- constants

    private const val MAX_HITS = 60
    private const val MAX_WINDOW = 6
    private const val SNIPPET_BEFORE = 12
    private const val SNIPPET_AFTER = 24

    private const val MARGIN = 24f
    private const val CONTENT_W = PAGE_W - 2f * MARGIN
    private const val TOP = 28f
    private const val BOTTOM = PAGE_H - 24f
    private const val GAP = 8f
    private const val TITLE_H = 34f
    private const val FORMULA_H = 52f
    private const val COMPONENT_H = 198f
    private const val COMPONENT_W = 460f

    private val WHITESPACE = Regex("\\s+")
    private val COMMAND = Regex("\\\\[A-Za-z]+")
}

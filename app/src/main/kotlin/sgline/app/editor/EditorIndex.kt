package sgline.app.editor

import java.util.concurrent.CancellationException
import sgline.app.route.EditorPanel
import sgline.scene.Author
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.targetId

internal enum class DrawerPage(val panel: EditorPanel, val title: String) {
    Pages(EditorPanel.Pages, "頁面"), Outline(EditorPanel.Outline, "目錄"), Books(EditorPanel.Books, "筆記本"),
    Search(EditorPanel.Find, "搜尋"), Answers(EditorPanel.Qa, "問答"), More(EditorPanel.More, "更多");

    companion object {
        fun from(panel: EditorPanel): DrawerPage? = if (panel == EditorPanel.Menu) Pages else entries.find { it.panel == panel }
    }
}

/** Tapping the facing page must keep the same two sheets in front of the writer. */
internal fun pagePair(number: Int): Pair<Int, Int> {
    val left = number - (number - 1) % 2
    return left to left + 1
}

internal data class IndexEntry(val number: Int, val id: String, val label: String, val answer: String = "")

/** Keep only captions for inactive pages. Both drawer tabs share this single scan. */
internal class BookIndexSnapshot private constructor(
    private val number: Int,
    private val outline: List<IndexEntry>,
    private val answers: List<IndexEntry>,
    val failed: Int,
) {
    fun rows(current: Page, showAnswers: Boolean): List<IndexEntry> {
        val stored = if (showAnswers) answers else outline
        val live = current.indexEntries(number, showAnswers)
        if (live.isEmpty()) return stored
        val split = stored.indexOfFirst { it.number > number }.let { if (it < 0) stored.size else it }
        return buildList(stored.size + live.size) {
            addAll(stored.subList(0, split))
            addAll(live)
            addAll(stored.subList(split, stored.size))
        }
    }

    companion object {
        fun read(pages: Int, number: Int, load: (Int) -> Page): BookIndexSnapshot {
            val outline = mutableListOf<IndexEntry>()
            val answers = mutableListOf<IndexEntry>()
            var failed = 0
            for (n in 1..pages) {
                if (n == number) continue
                try {
                    val page = load(n)
                    outline += page.indexEntries(n, false)
                    answers += page.indexEntries(n, true)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed++
                }
            }
            return BookIndexSnapshot(number, outline, answers, failed)
        }
    }
}

/** Derive the index from live front-page items. Deleting an answer leaves its log receipt behind. */
internal fun Page.indexEntries(number: Int, answers: Boolean): List<IndexEntry> {
    val front = visible(Side.FRONT)
    if (answers) {
        return front.filter { it.qa.isNotBlank() }.groupBy(Item::qa).map { (id, group) ->
            val lead = group.filterIsInstance<Obj>().firstOrNull { it.kind == "text" || it.kind == "formula" }
                ?: group.first()
            IndexEntry(number, lead.id, lead.caption(), id)
        }
    }
    // A book has no separate heading store. Use the first title-like object and fall back to ink.
    val contents = front.filter { it.kept && it.seam == null }
    val first = contents.filterIsInstance<Obj>()
        .filter { it.kind == "text" || it.kind == "formula" || it.kind == "source" }
        .minByOrNull { it.box.top } ?: contents.minByOrNull { it.box.top } ?: return emptyList()
    return listOf(IndexEntry(number, first.targetId(), first.caption()))
}

private fun Item.caption(): String = when (this) {
    is Stroke -> if (author == Author.AI) "圈畫批註" else "手寫筆記"
    is Obj -> when (kind) {
        "text", "formula", "source" -> body.trim().lineSequence().first().take(90).ifBlank { "文字" }
        "image" -> "圖片"
        "choice" -> "選擇題"
        "fill" -> "填空題"
        "steps" -> "分步提示"
        "plot" -> "函數圖"
        "figure" -> "幾何圖"
        "mindmap" -> "思維導圖"
        else -> "元件"
    }
}

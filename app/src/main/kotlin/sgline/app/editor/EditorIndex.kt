package sgline.app.editor

import sgline.app.i18n.UiLanguage
import java.util.concurrent.CancellationException
import sgline.app.route.EditorPanel
import sgline.scene.Author
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Side
import sgline.scene.Stroke
import sgline.scene.targetId

internal enum class DrawerPage(val panel: EditorPanel, val label: (UiLanguage) -> String) {
    Pages(EditorPanel.Pages, UiLanguage::pages), Outline(EditorPanel.Outline, UiLanguage::outline), Books(EditorPanel.Books, UiLanguage::notebooks),
    Search(EditorPanel.Find, UiLanguage::search), Answers(EditorPanel.Qa, UiLanguage::answers), More(EditorPanel.More, UiLanguage::more);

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
    private val ui: UiLanguage,
    private val outline: List<IndexEntry>,
    private val answers: List<IndexEntry>,
    val failed: Int,
) {
    fun rows(current: Page, showAnswers: Boolean): List<IndexEntry> {
        val stored = if (showAnswers) answers else outline
        val live = current.indexEntries(number, showAnswers, ui)
        if (live.isEmpty()) return stored
        val split = stored.indexOfFirst { it.number > number }.let { if (it < 0) stored.size else it }
        return buildList(stored.size + live.size) {
            addAll(stored.subList(0, split))
            addAll(live)
            addAll(stored.subList(split, stored.size))
        }
    }

    companion object {
        fun read(pages: Int, number: Int, load: (Int) -> Page): BookIndexSnapshot =
            read(pages, number, UiLanguage.Chinese, load)

        fun read(pages: Int, number: Int, ui: UiLanguage, load: (Int) -> Page): BookIndexSnapshot {
            val outline = mutableListOf<IndexEntry>()
            val answers = mutableListOf<IndexEntry>()
            var failed = 0
            for (n in 1..pages) {
                if (n == number) continue
                try {
                    val page = load(n)
                    outline += page.indexEntries(n, false, ui)
                    answers += page.indexEntries(n, true, ui)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed++
                }
            }
            return BookIndexSnapshot(number, ui, outline, answers, failed)
        }
    }
}

/** Derive the index from live front-page items. Deleting an answer leaves its log receipt behind. */
internal fun Page.indexEntries(number: Int, answers: Boolean, ui: UiLanguage = UiLanguage.Chinese): List<IndexEntry> {
    val front = visible(Side.FRONT)
    if (answers) {
        return front.filter { it.qa.isNotBlank() }.groupBy(Item::qa).map { (id, group) ->
            val lead = group.filterIsInstance<Obj>().firstOrNull { it.kind == "text" || it.kind == "formula" }
                ?: group.first()
            IndexEntry(number, lead.id, lead.caption(ui), id)
        }
    }
    // A book has no separate heading store. Use the first title-like object and fall back to ink.
    val contents = front.filter { it.kept && it.seam == null }
    val first = contents.filterIsInstance<Obj>()
        .filter { it.kind == "text" || it.kind == "formula" || it.kind == "source" }
        .minByOrNull { it.box.top } ?: contents.minByOrNull { it.box.top } ?: return emptyList()
    return listOf(IndexEntry(number, first.targetId(), first.caption(ui)))
}

private fun Item.caption(ui: UiLanguage): String = when (this) {
    is Stroke -> if (author == Author.AI) ui.annotation else ui.handwriting
    is Obj -> when (kind) {
        "text", "formula", "source" -> body.trim().lineSequence().first().take(90).ifBlank { ui.text }
        "image" -> ui.image
        "choice" -> ui.choice
        "fill" -> ui.fill
        "steps" -> ui.steps
        "plot" -> ui.plot
        "figure" -> ui.figure
        "mindmap" -> ui.mindMap
        else -> ui.component
    }
}

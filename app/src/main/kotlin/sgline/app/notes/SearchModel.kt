package sgline.app.notes

import sgline.app.i18n.UiLanguage
import sgline.scene.Stroke

/** 搜尋介面的純邏輯（不依賴 Compose / Android，可單元測試）。 */
internal object SearchModel {

    /** 文字與手寫都空時不搜尋。 */
    fun isBlank(text: String, ink: List<Stroke>): Boolean = text.isBlank() && ink.isEmpty()

    /**
     * 在 [snippet] 中標出所有查詢詞的範圍（不分大小寫、重疊或相鄰的合併），供介面高亮。
     * 回傳依位置排序、互不重疊的 [IntRange]。
     */
    fun highlight(snippet: String, terms: List<String>): List<IntRange> {
        if (snippet.isEmpty() || terms.isEmpty()) return emptyList()
        val found = ArrayList<IntRange>()
        for (term in terms) {
            if (term.isEmpty() || term.length > snippet.length) continue
            var from = 0
            while (from <= snippet.length - term.length) {
                val at = snippet.indexOf(term, from, ignoreCase = true)
                if (at < 0) break
                found.add(at until at + term.length)
                from = at + term.length
            }
        }
        if (found.isEmpty()) return emptyList()
        found.sortWith(compareBy({ it.first }, { it.last }))
        val merged = ArrayList<IntRange>()
        for (range in found) {
            val last = merged.lastOrNull()
            if (last != null && range.first <= last.last + 1) {
                merged[merged.size - 1] = last.first..maxOf(last.last, range.last)
            } else {
                merged.add(range)
            }
        }
        return merged
    }

    /** 結果下方的來源標籤：「數學分析，第 3 頁」。 */
    fun from(title: String, number: Int, ui: UiLanguage = UiLanguage.Chinese): String =
        ui.sourcePage(title.trim().ifEmpty { ui.untitledBook }, number)

    /** 結果數的副標題。 */
    fun summary(searching: Boolean, done: Boolean, failed: Boolean, count: Int, ui: UiLanguage = UiLanguage.Chinese): String = when {
        failed -> ui.searchFailed
        searching -> ui.searching
        !done -> ui.searchHelp
        count == 0 -> ui.noMatches
        else -> ui.matchCount(count)
    }
}

package sgline.app.export

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Stroke

internal fun noteMarkdown(pages: List<Page>, title: String): String =
    numberedNoteMarkdown(pages.mapIndexed { index, page -> (index + 1) to page }, title)

internal fun numberedNoteMarkdown(pages: List<Pair<Int, Page>>, title: String): String = buildString {
    val heading = title.lineSequence().joinToString(" ").trim().ifBlank { "笔记" }
    appendLine("# ${escapeInline(heading)}")
    for ((number, page) in pages) {
        appendLine()
        appendLine("## 第 $number 页")
        val items = page.exportable()
        if (items.any { it is Stroke }) {
            appendLine()
            appendLine("> 手写笔迹见本页原稿。")
        }
        val (onPage, onSeam) = items.filterIsInstance<Obj>().partition { it.seam == null }
        for (obj in onPage.sortedWith(readingOrder)) appendObject(obj)
        if (onSeam.isNotEmpty()) {
            appendLine()
            appendLine("### 纸缝附页")
            for (obj in onSeam.sortedWith(compareBy<Obj> { it.seam }.then(readingOrder))) appendObject(obj)
        }
    }
}

private val readingOrder = compareBy<Obj>({ it.box.top }, { it.box.left })

private fun StringBuilder.appendObject(obj: Obj) {
    val body = obj.body.trim()
    if (body.isEmpty() && obj.kind != "image") return
    appendLine()
    when (obj.kind) {
        "text", "source" -> appendLine(body)
        "formula" -> {
            appendLine("\$\$")
            appendLine(body)
            appendLine("\$\$")
        }
        "image" -> appendLine(if (isPngAssetName(obj.body)) "![图片](assets/${obj.body})" else "[图片不可用]")
        else -> appendComponent(obj.kind, body)
    }
}

private val componentLabels = mapOf(
    "choice" to "选择题", "fill" to "填空题", "steps" to "分步提示", "plot" to "函数图",
    "figure" to "图形", "mindmap" to "思维导图", "component" to "元件",
)

private fun StringBuilder.appendComponent(kind: String, body: String) {
    appendLine("**${componentLabels[kind] ?: "元件"}**")
    if (!body.startsWith('{')) {
        appendLine()
        appendLine(body)
        return
    }
    val data = try {
        JSONObject(body)
    } catch (_: JSONException) {
        return
    }
    data.firstText("text", "question", "prompt", "title", "label", "latex")?.let {
        appendLine()
        appendLine(it)
    }
    val list = when (kind) {
        "choice" -> data.optJSONArray("options") ?: data.optJSONArray("choices")
        "steps" -> data.optJSONArray("steps")
        "figure" -> data.optJSONArray("points") ?: data.optJSONArray("nodes")
        "mindmap" -> data.optJSONArray("nodes")
        "plot" -> data.optJSONArray("functions")
        else -> null
    }
    if (kind == "plot") {
        data.firstText("expression", "expr", "formula", "function")?.let {
            appendLine()
            appendLine(escapeInline(it))
        }
    }
    if (kind == "fill") {
        appendLine()
        appendLine(data.firstText("value", "response")?.let(::escapeInline) ?: "\\_\\_\\_\\_")
    }
    if (list != null) appendList(kind, list, data.opt("selected"))
}

private fun StringBuilder.appendList(kind: String, list: JSONArray, selected: Any?) {
    appendLine()
    for (index in 0 until list.length()) {
        val entry = list.opt(index)
        val text = when (entry) {
            is String -> entry
            is JSONObject -> entry.firstText("text", "label", "title", "latex", "name", "expr")
            is Number -> entry.toString()
            else -> null
        }?.takeIf { it.isNotBlank() } ?: continue
        val mark = when (kind) {
            "steps" -> "${index + 1}."
            "choice" -> if (selected == index || selected == text || (entry is JSONObject && entry.optBoolean("selected"))) {
                "- [x]"
            } else {
                "- [ ]"
            }
            else -> "-"
        }
        appendLine("$mark ${escapeInline(text.lineSequence().joinToString(" "))}")
    }
}

private fun JSONObject.firstText(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun escapeInline(text: String): String = buildString {
    for (char in text) {
        if (char in "\\`*_[]<>#~") append('\\')
        append(char)
    }
}

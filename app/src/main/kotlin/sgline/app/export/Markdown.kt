package sgline.app.export

import java.io.File
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import sgline.app.custom.Custom
import sgline.app.i18n.UiLanguage
import sgline.scene.Obj
import sgline.scene.Page
import sgline.scene.Stroke

internal fun noteMarkdown(
    pages: List<Page>,
    title: String,
    ui: UiLanguage = UiLanguage.Chinese,
    component: (Obj) -> String? = { renderComponentMarkdown(it, ui) },
): String = numberedNoteMarkdown(pages.mapIndexed { index, page -> (index + 1) to page }, title, ui, component)

internal fun numberedNoteMarkdown(
    pages: List<Pair<Int, Page>>,
    title: String,
    ui: UiLanguage = UiLanguage.Chinese,
    component: (Obj) -> String? = { renderComponentMarkdown(it, ui) },
): String = buildString {
    val heading = title.lineSequence().joinToString(" ").trim().ifBlank { ui.note }
    appendLine("# ${escapeInline(heading)}")
    for ((number, page) in pages) {
        appendLine()
        appendLine("## ${ui.page(number)}")
        val items = page.exportable()
        if (items.any { it is Stroke }) {
            appendLine()
            appendLine("> ${ui.inkOnOriginal}")
        }
        val (onPage, onSeam) = items.filterIsInstance<Obj>().partition { it.seam == null }
        for (obj in onPage.sortedWith(readingOrder)) appendObject(obj, ui, component)
        if (onSeam.isNotEmpty()) {
            appendLine()
            appendLine("### ${ui.seamAppendix}")
            for (obj in onSeam.sortedWith(compareBy<Obj> { it.seam }.then(readingOrder))) appendObject(obj, ui, component)
        }
    }
}

/**
 * Runs the same QuickJS sandbox as the paper (current blocks, not the stored script) so a
 * component degrades to its readable text and control values. Full definitions open on their
 * own; a library reference that cannot be read degrades through the caller's fallback.
 */
private val exportComponents: Custom by lazy { Custom(File(".sgline-export-no-library")) }
private val exportComponentsLock = Any()

private fun renderComponentMarkdown(obj: Obj, ui: UiLanguage): String? = synchronized(exportComponentsLock) {
    runCatching { exportComponents.markdown(obj, ui) }.getOrNull()?.takeIf { it.isNotBlank() }
}

private val readingOrder = compareBy<Obj>({ it.box.top }, { it.box.left })

private fun StringBuilder.appendObject(obj: Obj, ui: UiLanguage, component: (Obj) -> String?) {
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
        "image" -> appendLine(if (isPngAssetName(obj.body)) "![${ui.image}](assets/${obj.body})" else "[${ui.imageError}]")
        "component" -> appendCustom(obj, body, ui, component)
        else -> appendComponent(obj.kind, body, ui)
    }
}

private fun StringBuilder.appendCustom(obj: Obj, body: String, ui: UiLanguage, component: (Obj) -> String?) {
    val unavailable = "[${ui.componentError}]"
    val rendered = component(obj)?.trim().orEmpty()
    if (rendered.isNotEmpty() && rendered != unavailable) {
        appendLine(rendered)
        return
    }
    appendLine("**${ui.component}**")
    val data = parseObject(body)
    if (data != null) {
        data.firstText("title", "label", "name", "id")?.let {
            appendLine()
            appendLine(inlineMarkdown(it))
        }
    } else if (body.isNotEmpty()) {
        appendLine()
        appendLine(body)
    }
    appendLine()
    appendLine(unavailable)
}

private fun StringBuilder.appendComponent(kind: String, body: String, ui: UiLanguage) {
    val label = when (kind) {
        "choice" -> ui.choice
        "fill" -> ui.fill
        "steps" -> ui.steps
        "plot" -> ui.plot
        "figure" -> ui.shape
        "mindmap" -> ui.mindMap
        else -> ui.component
    }
    appendLine("**$label**")
    val data = if (body.startsWith('{')) parseObject(body) else null
    if (data == null) {
        if (body.isNotEmpty()) {
            appendLine()
            appendLine(body)
        }
        return
    }
    when (kind) {
        "choice" -> appendChoice(data)
        "fill" -> appendFill(data, ui)
        "steps" -> appendSteps(data)
        "plot" -> appendPlot(data, ui)
        "figure" -> appendFigure(data)
        "mindmap" -> appendMindmap(data)
        else -> appendGeneric(data, body)
    }
}

private fun StringBuilder.appendGeneric(data: JSONObject, body: String) {
    val text = data.firstText("text", "question", "prompt", "title", "label", "latex")
    if (text != null) {
        appendLine()
        appendLine(text)
    } else {
        appendLine()
        appendLine(body)
    }
}

// ── choice ────────────────────────────────────────────────────────────────

private fun StringBuilder.appendChoice(data: JSONObject) {
    data.firstText("question", "text", "prompt", "title", "label")?.let {
        appendLine()
        appendLine(it)
    }
    val options = data.optJSONArray("options") ?: data.optJSONArray("choices") ?: return
    if (options.length() == 0) return
    val selected = data.opt("selected") ?: data.opt("picked")
    appendLine()
    for (index in 0 until options.length()) {
        val entry = options.opt(index)
        val text = entryText(entry) ?: continue
        val chosen = when {
            entry is JSONObject && entry.optBoolean("selected") -> true
            selected is Number && selected.toInt() == index -> true
            selected is String && selected.trim() == text.trim() -> true
            else -> false
        }
        appendLine("- [${if (chosen) "x" else " "}] ${inlineMarkdown(oneLine(text))}")
    }
}

// ── fill ──────────────────────────────────────────────────────────────────

/**
 * The paper stores the question (`question`), the blank hints (`blanks`) and the user's current
 * answers (`answers`; `value`/`response` are older single-answer fields). Every blank is listed
 * even when it is still empty so the exported Markdown never drops the answer the user wrote.
 */
private fun StringBuilder.appendFill(data: JSONObject, ui: UiLanguage) {
    val question = data.firstText("question", "text", "prompt", "title", "label")
    if (question != null) {
        appendLine()
        appendLine(question)
    }
    val hints = data.optJSONArray("blanks")?.let(::textList).orEmpty()
    val answers = data.optJSONArray("answers")?.let(::textList).orEmpty()
    val legacy = data.firstText("value", "response")
    if (hints.isEmpty() && answers.isEmpty() && legacy != null) {
        appendLine()
        appendLine(inlineMarkdown(legacy))
        return
    }
    val count = listOf(hints.size, answers.size, countBlanks(question.orEmpty()), if (legacy != null) 1 else 0, 1).max()
    appendLine()
    for (index in 0 until count) {
        val hint = hints.getOrElse(index) { "" }
        val answer = answers.getOrElse(index) { "" }.ifBlank { if (index == 0) legacy.orEmpty() else "" }
        val value = when {
            answer.isNotEmpty() && hint.isNotEmpty() && answer != hint ->
                ui.answerWithHint(inlineMarkdown(answer), inlineMarkdown(hint))
            answer.isNotEmpty() -> inlineMarkdown(answer)
            hint.isNotEmpty() -> ui.blankWithHint(BLANK, inlineMarkdown(hint))
            else -> BLANK
        }
        appendLine("${index + 1}. $value")
    }
}

private const val BLANK = "\\_\\_\\_\\_"

private fun textList(array: JSONArray): List<String> =
    List(array.length()) { index -> entryText(array.opt(index)).orEmpty() }

/** Counts `___` placeholders the same way the quiz layout scans them, skipping math spans. */
private fun countBlanks(question: String): Int {
    var count = 0
    var index = 0
    while (index < question.length) {
        val char = question[index]
        if (char == '\\' && index + 1 < question.length) {
            val next = question[index + 1]
            if (next == '(' || next == '[') {
                val close = if (next == '(') "\\)" else "\\]"
                val end = question.indexOf(close, index + 2)
                if (end > index + 2) {
                    index = end + close.length
                    continue
                }
            }
            index += 2
            continue
        }
        if (char == '$') {
            val doubled = index + 1 < question.length && question[index + 1] == '$'
            val close = if (doubled) "$$" else "$"
            val start = index + if (doubled) 2 else 1
            val end = question.indexOf(close, start)
            if (end > start) {
                index = end + close.length
                continue
            }
            index += 1
            continue
        }
        if (char == '_' || char == '＿') {
            var end = index
            while (end < question.length && (question[end] == '_' || question[end] == '＿')) end++
            if (end - index >= 2) count++
            index = end
            continue
        }
        index += 1
    }
    return count.coerceAtMost(8)
}

// ── steps ─────────────────────────────────────────────────────────────────

/** Step entries keep both their label and their body text, whether stored as objects or strings. */
private fun StringBuilder.appendSteps(data: JSONObject) {
    val steps = data.optJSONArray("steps") ?: data.optJSONArray("hints") ?: return
    if (steps.length() == 0) return
    appendLine()
    var number = 0
    for (index in 0 until steps.length()) {
        val (label, content) = stepParts(steps.opt(index))
        if (label.isBlank() && content.isBlank()) continue
        number += 1
        appendStep(number, label, content)
    }
}

private fun stepParts(entry: Any?): Pair<String, String> = when (entry) {
    null, JSONObject.NULL -> "" to ""
    is JSONObject -> {
        val label = entry.firstText("label", "title", "name").orEmpty()
        val body = entry.firstText("body", "text", "content")
        val math = entry.firstText("latex", "tex", "formula")
        when {
            body != null -> label to body
            math != null -> label to "\$$math\$"
            label.isEmpty() -> "" to (entryText(entry) ?: "")
            else -> label to ""
        }
    }
    else -> "" to (entryText(entry) ?: "")
}

private fun StringBuilder.appendStep(number: Int, label: String, content: String) {
    val marker = "$number. "
    val indent = " ".repeat(marker.length)
    val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
    when {
        label.isNotEmpty() && lines.isNotEmpty() -> {
            appendLine("$marker**${inlineMarkdown(oneLine(label))}**")
            for (line in lines) appendLine("$indent${inlineMarkdown(line)}")
        }
        label.isNotEmpty() -> appendLine("$marker**${inlineMarkdown(oneLine(label))}**")
        lines.isNotEmpty() -> {
            appendLine("$marker${inlineMarkdown(lines.first())}")
            for (line in lines.drop(1)) appendLine("$indent${inlineMarkdown(line)}")
        }
    }
}

// ── plot ─────────────────────────────────────────────────────────────────

private fun StringBuilder.appendPlot(data: JSONObject, ui: UiLanguage) {
    val lines = ArrayList<String>()
    data.firstText("expression", "expr", "formula", "function")?.let { lines += it }
    val series = data.optJSONArray("series")
    if (series != null && series.length() > 0) {
        if ((0 until series.length()).any { isPoint(series.opt(it)) }) {
            lines += ui.plotPoints(ui.dataSeries, series.length())
        } else {
            for (index in 0 until series.length()) {
                when (val entry = series.opt(index)) {
                    is String -> entry.trim().takeIf { it.isNotEmpty() }?.let { lines += it }
                    is JSONObject -> {
                        val expr = entry.firstText("expr", "expression")
                        val label = entry.firstText("label", "name")
                        val points = entry.optJSONArray("points")
                        when {
                            expr != null && !label.isNullOrEmpty() && label != expr -> lines += ui.labeledValue(label, expr)
                            expr != null -> lines += expr
                            points != null -> lines += ui.plotPoints(label ?: ui.dataSeries, points.length())
                        }
                    }
                    is JSONArray -> lines += ui.plotPoints(ui.dataSeries, entry.length())
                }
            }
        }
    }
    lines += plotSliders(data, ui)
    if (lines.isEmpty()) return
    appendLine()
    for (line in lines) appendLine(line)
}

private fun plotSliders(data: JSONObject, ui: UiLanguage): List<String> {
    val values = data.optJSONObject("values")
    val out = ArrayList<String>()
    fun add(item: Any?) {
        val slider = item as? JSONObject ?: return
        val name = slider.firstText("id", "name") ?: return
        val label = slider.firstText("label") ?: name
        val value = numberText(values?.opt(name)) ?: numberText(slider.opt("value"))
            ?: numberText(slider.opt("min")) ?: return
        out += ui.labeledValue(label, value)
    }
    data.optJSONArray("sliders")?.let { array -> for (index in 0 until array.length()) add(array.opt(index)) }
    data.optJSONArray("series")?.let { array ->
        for (index in 0 until array.length()) {
            val inner = (array.opt(index) as? JSONObject)?.optJSONArray("sliders") ?: continue
            for (slide in 0 until inner.length()) add(inner.opt(slide))
        }
    }
    return out
}

private fun isPoint(entry: Any?): Boolean = when (entry) {
    is JSONArray -> entry.length() == 2 && numberText(entry.opt(0)) != null && numberText(entry.opt(1)) != null
    is JSONObject -> numberText(entry.opt("x")) != null && numberText(entry.opt("y")) != null
    else -> false
}

// ── figure & mindmap ─────────────────────────────────────────────────────

private val graphId = Regex("[\\p{L}\\p{N}_-]{1,48}")

private fun StringBuilder.appendFigure(data: JSONObject) {
    val points = data.optJSONArray("points") ?: data.optJSONArray("nodes") ?: return
    val ids = MutableList(points.length()) { "" }
    val labels = LinkedHashMap<String, String>()
    val rows = ArrayList<String>()
    for (index in 0 until points.length()) {
        val entry = points.opt(index) ?: continue
        val item = entry as? JSONObject
        val rawId = item?.firstText("id", "label", "name")?.takeIf { graphId.matches(it) }
        val id = rawId ?: "point${index + 1}"
        ids[index] = id
        val fallback = if (index < 26) ('A' + index).toString() else "${index + 1}"
        val label = item?.firstText("label", "id", "name") ?: fallback
        labels[id] = label
        val coordinates = pointText(entry)
        rows += if (coordinates != null) "$label ($coordinates)" else label
    }
    if (rows.isNotEmpty()) {
        appendLine()
        for (row in rows) appendLine("- ${inlineMarkdown(row)}")
    }
    appendEdges(data, ids, labels)
}

private fun StringBuilder.appendMindmap(data: JSONObject) {
    val nodes = data.optJSONArray("nodes") ?: return
    val ids = MutableList(nodes.length()) { "" }
    val labels = LinkedHashMap<String, String>()
    val rows = ArrayList<String>()
    for (index in 0 until nodes.length()) {
        val entry = nodes.opt(index)
        val item = entry as? JSONObject
        val rawId = item?.firstText("id")?.takeIf { graphId.matches(it) }
        val id = rawId ?: "node${index + 1}"
        ids[index] = id
        val label = (entry as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: item?.firstText("label", "text", "title", "name", "id")
            ?: continue
        labels[id] = label
        rows += label
    }
    if (rows.isNotEmpty()) {
        appendLine()
        for (row in rows) appendLine("- ${inlineMarkdown(oneLine(row))}")
    }
    val seen = HashSet<Pair<String, String>>()
    appendEdges(data, ids, labels, seen)
    for (index in 0 until nodes.length()) {
        val from = edgeRef((nodes.opt(index) as? JSONObject)?.opt("parent"), ids) ?: continue
        val target = ids.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: continue
        if (from == target || !seen.add(from to target)) continue
        appendLine("- ${inlineMarkdown(labels[from] ?: from)} → ${inlineMarkdown(labels[target] ?: target)}")
    }
}

private fun StringBuilder.appendEdges(
    data: JSONObject,
    ids: List<String>,
    labels: Map<String, String>,
    seen: MutableSet<Pair<String, String>> = HashSet(),
) {
    val edges = data.optJSONArray("edges") ?: return
    for (index in 0 until edges.length()) {
        val item = edges.opt(index)
        val from = edgeRef(when (item) {
            is JSONArray -> item.opt(0)
            is JSONObject -> item.opt("from")
            else -> null
        }, ids)
        val target = edgeRef(when (item) {
            is JSONArray -> item.opt(1)
            is JSONObject -> item.opt("to")
            else -> null
        }, ids)
        if (from == null || target == null || from == target) continue
        if (!seen.add(from to target)) continue
        appendLine("- ${inlineMarkdown(labels[from] ?: from)} → ${inlineMarkdown(labels[target] ?: target)}")
    }
}

private fun edgeRef(ref: Any?, ids: List<String>): String? = when (ref) {
    is String -> ref.trim().takeIf { it.isNotEmpty() }
    is Number -> {
        val index = ref.toInt()
        ids.getOrNull(index)?.takeIf { ref.toDouble() == index.toDouble() && it.isNotEmpty() }
    }
    else -> null
}

private fun pointText(entry: Any?): String? {
    val x: String?
    val y: String?
    when (entry) {
        is JSONArray -> {
            x = numberText(entry.opt(0))
            y = numberText(entry.opt(1))
        }
        is JSONObject -> {
            x = numberText(entry.opt("x"))
            y = numberText(entry.opt("y"))
        }
        else -> return null
    }
    return if (x != null && y != null) "$x, $y" else null
}

private fun numberText(value: Any?): String? = when (value) {
    is Number -> {
        val double = value.toDouble()
        when {
            !double.isFinite() -> null
            double == Math.floor(double) && Math.abs(double) < 1e15 -> double.toLong().toString()
            else -> double.toString()
        }
    }
    is String -> {
        val parsed = value.trim().toDoubleOrNull()
        if (parsed == null) null else numberText(parsed)
    }
    else -> null
}

// ── shared text helpers ───────────────────────────────────────────────────

/** Display text for one option, blank hint, step or dataset entry. */
private fun entryText(entry: Any?): String? = when (entry) {
    null, JSONObject.NULL -> null
    is String -> entry.trim().takeIf { it.isNotEmpty() }
    is Number, is Boolean -> entry.toString()
    is JSONObject -> {
        val text = entry.firstText("text")
        val math = entry.firstText("latex", "tex", "formula")
        val label = entry.firstText("label", "title", "hint", "placeholder", "body", "content", "value", "name", "expr")
        when {
            text != null -> text
            math != null -> "\$$math\$"
            label != null -> label
            else -> null
        }
    }
    is JSONArray -> (0 until entry.length()).mapNotNull { entryText(entry.opt(it)) }
        .joinToString(" ").takeIf { it.isNotEmpty() }
    else -> null
}

private fun JSONObject.firstText(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
}

private fun parseObject(body: String): JSONObject? = try {
    JSONObject(body)
} catch (_: JSONException) {
    null
}

private fun oneLine(text: String): String =
    text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

private val markdownSpecials = "`*_[]<>#~".toSet()

/**
 * Escapes Markdown control characters outside math spans while leaving `$…$`, `$$…$$`,
 * `\(…\)` and `\[…\]` (and ordinary LaTeX backslashes) untouched so formulas stay readable.
 */
private fun inlineMarkdown(text: String): String = buildString {
    var index = 0
    while (index < text.length) {
        val char = text[index]
        if (char == '\\' && index + 1 < text.length) {
            val next = text[index + 1]
            if (next == '(' || next == '[') {
                val close = if (next == '(') "\\)" else "\\]"
                val end = text.indexOf(close, index + 2)
                if (end > index + 2) {
                    append(text, index, end + close.length)
                    index = end + close.length
                    continue
                }
            }
            append(char)
            append(next)
            index += 2
            continue
        }
        if (char == '$') {
            val doubled = index + 1 < text.length && text[index + 1] == '$'
            val close = if (doubled) "$$" else "$"
            val start = index + if (doubled) 2 else 1
            val end = text.indexOf(close, start)
            if (end > start) {
                append(text, index, end + close.length)
                index = end + close.length
                continue
            }
            append('\\')
            append('$')
            index += 1
            continue
        }
        if (char in markdownSpecials) append('\\')
        append(char)
        index += 1
    }
}

private fun escapeInline(text: String): String = buildString {
    for (char in text) {
        if (char in "\\`*_[]<>#~") append('\\')
        append(char)
    }
}

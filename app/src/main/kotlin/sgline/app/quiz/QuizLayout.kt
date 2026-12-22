package sgline.app.quiz

import org.json.JSONArray
import org.json.JSONObject
import sgline.scene.Box
import kotlin.math.max

/**
 * 題目元件（choice / fill / steps）的版面引擎。
 *
 * 這一層只做解析、排版、命中測試與狀態推導，不碰任何 Android 繪圖類別，
 * 所以可以在 JVM 單元測試裡直接驗證。實際畫到畫布由 [Quiz.draw] 負責。
 *
 * 座標一律是相對於 `Obj.box` 左上角的區域座標；[Quiz.parts] 再依 `o.box` 平移到頁面絕對座標。
 */

internal interface TextMetrics {
    fun width(text: String, size: Float): Float
    fun ascent(size: Float): Float
    fun descent(size: Float): Float
}

/** 已排版的公式。正式環境包住 sgline.math.Formula，測試用假物件。 */
internal interface MathBox {
    val width: Float
    val height: Float
}

internal enum class Tone { INK, MUTED, LINE, SURFACE, ACCENT, ACCENT_SOFT, ON_ACCENT }

internal sealed interface Shape {
    data class Rect(val box: Box, val radius: Float, val fill: Tone?, val stroke: Tone?, val strokeWidth: Float) : Shape
    data class Text(val text: String, val x: Float, val baseline: Float, val size: Float, val tone: Tone) : Shape
    data class Math(val box: MathBox, val x: Float, val y: Float, val scale: Float, val tone: Tone) : Shape
    data class Dot(val cx: Float, val cy: Float, val r: Float, val fill: Tone?, val stroke: Tone?, val strokeWidth: Float) : Shape
    data class Check(val cx: Float, val cy: Float, val r: Float, val tone: Tone) : Shape
    data class Chevron(val cx: Float, val cy: Float, val size: Float, val down: Boolean, val tone: Tone) : Shape
}

internal enum class HitType { OPTION, BLANK, STEP }

internal data class Hit(val type: HitType, val index: Int, val box: Box)

internal class QuizLayout(
    val kind: String,
    val shapes: List<Shape>,
    val parts: Map<String, Box>,
    val hits: List<Hit>,
    val active: Int,
) {
    fun scaled(factor: Float): QuizLayout = QuizLayout(
        kind,
        shapes.map { it.scaled(factor) },
        parts.mapValues { (_, box) -> box.scale(factor) },
        hits.map { Hit(it.type, it.index, it.box.scale(factor)) },
        active,
    )
}

private fun Box.scale(factor: Float) = Box(left * factor, top * factor, right * factor, bottom * factor)

private fun Shape.scaled(factor: Float): Shape = when (this) {
    is Shape.Rect -> Shape.Rect(box.scale(factor), radius * factor, fill, stroke, strokeWidth * factor)
    is Shape.Text -> Shape.Text(text, x * factor, baseline * factor, size * factor, tone)
    is Shape.Math -> Shape.Math(box, x * factor, y * factor, scale * factor, tone)
    is Shape.Dot -> Shape.Dot(cx * factor, cy * factor, r * factor, fill, stroke, strokeWidth * factor)
    is Shape.Check -> Shape.Check(cx * factor, cy * factor, r * factor, tone)
    is Shape.Chevron -> Shape.Chevron(cx * factor, cy * factor, size * factor, down, tone)
}

// ── 版面常數（pt） ──────────────────────────────────────────────────────────

internal const val QUIZ_PAD_X = 14f
private const val PAD_Y = 12f
private const val Q_SIZE = 15f
private const val BODY_SIZE = 14.5f
private const val LABEL_SIZE = 13f
private const val HINT_SIZE = 12.5f
private const val BLANK_SIZE = 13.5f
private const val STEP_LABEL_SIZE = 14f
private const val GAP_QUESTION = 8f
private const val GAP_ROW = 5f
private const val OPTION_MIN_H = 28f
private const val OPTION_PAD = 6f
private const val ROW_RADIUS = 8f
private const val MARKER_R = 5.5f
private const val STEP_H = 28f
private const val STEP_INDENT = 16f
private const val STEP_GAP = 6f
private const val BLANK_MIN_W = 62f
private const val BLANK_H = 22f
private const val MIN_SCALE = 0.55f
private const val MAX_MATH_H = 46f

internal const val MAX_QUESTION = 1200
internal const val MAX_OPTION = 300
internal const val MAX_STEP = 800
internal const val MAX_HINT = 40
internal const val MAX_OPTIONS = 12
internal const val MAX_BLANKS = 8
internal const val MAX_STEPS = 12
internal const val MAX_ANSWER = 120

// ── 解析 ────────────────────────────────────────────────────────────────────

internal fun clipText(text: String, max: Int): String {
    if (max <= 0) return ""
    if (text.codePointCount(0, text.length) <= max) return text
    return text.substring(0, text.offsetByCodePoints(0, max - 1)) + "…"
}

/** 把單一答案字串洗乾淨：去頭尾、折疊空白、限制長度。 */
internal fun cleanAnswer(text: String): String = clipText(text.trim().replace(WHITESPACE, " "), MAX_ANSWER)

internal fun answerText(value: Any?): String = when (value) {
    is String -> value
    is Number -> value.toString()
    else -> ""
}

private val WHITESPACE = Regex("\\s+")

/** 選項／步驟／提示共用的文字萃取，容忍字串、數字與物件形式。 */
private fun entryText(value: Any?, max: Int): String {
    val raw = when (value) {
        null, JSONObject.NULL -> ""
        is String -> value
        is Number, is Boolean -> value.toString()
        is JSONObject -> {
            val text = (value.opt("text") as? String)?.trim().orEmpty()
            val latex = firstText(value, "latex", "tex", "formula")
            when {
                text.isNotEmpty() -> text
                latex != null -> "\$$latex\$"
                else -> firstText(value, "label", "title", "hint", "placeholder", "body", "content") ?: value.toString()
            }
        }
        is JSONArray -> (0 until value.length()).joinToString(" ") { entryText(value.opt(it), max) }
        else -> value.toString()
    }
    return clipText(raw.trim(), max)
}

private fun firstText(value: JSONObject, vararg keys: String): String? {
    for (key in keys) {
        val text = (value.opt(key) as? String)?.trim()
        if (!text.isNullOrEmpty()) return text
    }
    return null
}

private class Entry(val text: String, val mathOnly: Boolean = false)

private fun entryOf(value: Any?, maxText: Int): Entry {
    if (value is JSONObject) {
        val text = (value.opt("text") as? String)?.trim().orEmpty()
        val latex = firstText(value, "latex", "tex", "formula")
        if (text.isNotEmpty()) return Entry(clipText(text, maxText))
        if (latex != null) return Entry(clipText(latex, maxText), mathOnly = true)
        val label = firstText(value, "label", "title", "hint", "value")
        return Entry(clipText(label ?: value.toString(), maxText))
    }
    return Entry(entryText(value, maxText))
}

private fun entriesOf(value: Any?, max: Int, maxText: Int): List<Entry> {
    val array = value as? JSONArray ?: return emptyList()
    return (0 until minOf(array.length(), max)).map { entryOf(array.opt(it), maxText) }
}

private fun hintsOf(value: Any?): List<String> {
    val array = value as? JSONArray ?: return emptyList()
    return (0 until minOf(array.length(), MAX_BLANKS)).map { entryText(array.opt(it), MAX_HINT) }
}

private class Step(val label: String, val content: String)

private fun stepsOf(value: Any?): List<Step> {
    val array = value as? JSONArray ?: return emptyList()
    return (0 until minOf(array.length(), MAX_STEPS)).map { index ->
        val item = array.opt(index)
        if (item is JSONObject) {
            val label = firstText(item, "label", "title", "name").orEmpty()
            val content = firstText(item, "body", "text", "content")
            Step(clipText(label, 24), clipText(content ?: if (label.isEmpty()) item.toString() else "", MAX_STEP))
        } else {
            Step("", clipText(entryText(item, MAX_STEP), MAX_STEP))
        }
    }
}

internal fun readOpen(json: JSONObject): Set<Int> {
    val array = json.opt("open") as? JSONArray ?: return emptySet()
    val out = LinkedHashSet<Int>()
    for (i in 0 until array.length()) {
        val n = (array.opt(i) as? Number)?.toInt() ?: continue
        if (n >= 0) out += n
    }
    return out
}

// ── 行內內容（文字、公式、填空） ─────────────────────────────────────────────

private sealed interface Inline {
    class Text(val text: String) : Inline
    class Math(val tex: String) : Inline
    class Blank(val index: Int) : Inline
}

private class Scanned(val items: List<Inline>, val blanks: Int)

/** 掃出 `$…$`、`$$…$$`、`\(…\)`、`\[…\]` 內的公式；placeholders 開啟時 `___` 視為填空。 */
private fun scanInline(source: String, placeholders: Boolean, maxBlanks: Int = 0): Scanned {
    val items = ArrayList<Inline>()
    val text = StringBuilder()
    var blanks = 0
    fun flush() {
        if (text.isNotEmpty()) {
            items += Inline.Text(text.toString())
            text.setLength(0)
        }
    }
    var i = 0
    while (i < source.length) {
        val c = source[i]
        if (c == '\\' && i + 1 < source.length) {
            val n = source[i + 1]
            if (n == '(' || n == '[') {
                val close = if (n == '(') "\\)" else "\\]"
                val end = source.indexOf(close, i + 2)
                if (end > i + 2) {
                    val tex = source.substring(i + 2, end).trim()
                    if (tex.isNotEmpty()) {
                        flush(); items += Inline.Math(tex); i = end + 2; continue
                    }
                }
            }
            if (n == '$') {
                text.append('$'); i += 2; continue
            }
            text.append(c); i += 1; continue
        }
        if (c == '$') {
            val doubled = i + 1 < source.length && source[i + 1] == '$'
            val start = i + if (doubled) 2 else 1
            val close = if (doubled) "$$" else "$"
            val end = source.indexOf(close, start)
            if (end > start) {
                val tex = source.substring(start, end)
                if (tex.isNotBlank() && (doubled || '\n' !in tex)) {
                    flush(); items += Inline.Math(tex.trim()); i = end + close.length; continue
                }
            }
            text.append(c); i += 1; continue
        }
        if (placeholders && (c == '_' || c == '＿')) {
            var j = i
            while (j < source.length && (source[j] == '_' || source[j] == '＿')) j += 1
            if (j - i >= 2 && blanks < maxBlanks) {
                flush(); items += Inline.Blank(blanks); blanks += 1; i = j; continue
            }
        }
        text.append(c); i += 1
    }
    flush()
    return Scanned(items, blanks)
}

// ── 原子與折行 ───────────────────────────────────────────────────────────────

private sealed interface Atom {
    val width: Float
    val height: Float
}

private class TextAtom(val text: String, override val width: Float, override val height: Float, val size: Float) : Atom
private class MathAtom(val box: MathBox, override val width: Float, override val height: Float, val scale: Float) : Atom
private class BlankAtom(val index: Int, val hint: String, val answer: String, override val width: Float, override val height: Float) : Atom

private class Placed(val atom: Atom, val dx: Float, val dy: Float)
private class Line(val atoms: List<Placed>, val width: Float, val height: Float)

private fun textHeight(size: Float, m: TextMetrics): Float = m.ascent(size) + m.descent(size)

private fun isCjk(cp: Int): Boolean =
    cp in 0x2E80..0x9FFF || cp in 0xF900..0xFAFF || cp in 0xFE30..0xFE4F ||
        cp in 0xFF00..0xFFEF || cp in 0x20000..0x2FA1F

private fun atomsOf(text: String, size: Float, m: TextMetrics, maxWidth: Float = Float.MAX_VALUE): List<Atom> {
    val out = ArrayList<Atom>()
    val height = textHeight(size, m)
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val step = Character.charCount(cp)
        when {
            Character.isWhitespace(cp) -> {
                var j = i
                while (j < text.length && Character.isWhitespace(text.codePointAt(j))) {
                    j += Character.charCount(text.codePointAt(j))
                }
                out += TextAtom(" ", m.width(" ", size), height, size)
                i = j
            }
            isCjk(cp) -> {
                val s = text.substring(i, i + step)
                out += TextAtom(s, m.width(s, size), height, size)
                i += step
            }
            else -> {
                var j = i
                while (j < text.length) {
                    val c = text.codePointAt(j)
                    if (Character.isWhitespace(c) || isCjk(c)) break
                    j += Character.charCount(c)
                }
                val s = text.substring(i, j)
                val w = m.width(s, size)
                if (w > maxWidth && s.length > 1) {
                    var k = 0
                    while (k < s.length) {
                        val c = s.codePointAt(k)
                        val n = Character.charCount(c)
                        val piece = s.substring(k, k + n)
                        out += TextAtom(piece, m.width(piece, size), height, size)
                        k += n
                    }
                } else {
                    out += TextAtom(s, w, height, size)
                }
                i = j
            }
        }
    }
    return out
}

private fun mathAtom(tex: String, maxWidth: Float, size: Float, m: TextMetrics, math: (String) -> MathBox?): Atom {
    val box = runCatching { math(tex) }.getOrNull()
    if (box == null || !box.width.isFinite() || !box.height.isFinite() || box.width <= 0f || box.height <= 0f) {
        val fallback = clipText(tex, 120)
        return TextAtom(fallback, m.width(fallback, size), textHeight(size, m), size)
    }
    val scale = minOf(1f, maxWidth / box.width, MAX_MATH_H / box.height)
    return MathAtom(box, box.width * scale, box.height * scale, scale)
}

private class BlankSpec(val hint: String, val answer: String)

private fun blankWidth(hint: String, answer: String, m: TextMetrics): Float {
    val hw = if (hint.isBlank()) 0f else m.width(hint, HINT_SIZE)
    val aw = if (answer.isBlank()) 0f else m.width(answer, BLANK_SIZE)
    return max(BLANK_MIN_W, max(hw, aw) + 18f)
}

private fun inlineAtoms(
    items: List<Inline>, size: Float, maxWidth: Float, m: TextMetrics,
    math: (String) -> MathBox?, blanks: List<BlankSpec>,
): List<Atom> {
    val out = ArrayList<Atom>()
    for (item in items) {
        when (item) {
            is Inline.Text -> out += atomsOf(item.text, size, m, maxWidth)
            is Inline.Math -> out += mathAtom(item.tex, maxWidth, size, m, math)
            is Inline.Blank -> {
                val spec = blanks.getOrNull(item.index)
                val hint = spec?.hint.orEmpty()
                val answer = spec?.answer.orEmpty()
                val width = minOf(blankWidth(hint, answer, m), maxWidth)
                out += BlankAtom(item.index, hint, answer, width, BLANK_H)
            }
        }
    }
    return out
}

private fun entryAtoms(entry: Entry, size: Float, maxWidth: Float, m: TextMetrics, math: (String) -> MathBox?): List<Atom> {
    val items = if (entry.mathOnly) listOf(Inline.Math(entry.text)) else scanInline(entry.text, placeholders = false).items
    return inlineAtoms(items, size, maxWidth, m, math, emptyList())
}

private const val CLOSING = "，。、；：？！）」』】》〉〕”’…,.;:?!)]}"
private const val OPENING = "（「『【《〈〔“‘([{"

private fun isClosingPunct(text: String) = text.length == 1 && text[0] in CLOSING
private fun isOpeningPunct(text: String) = text.length == 1 && text[0] in OPENING

private fun wrap(atoms: List<Atom>, maxWidth: Float, size: Float, m: TextMetrics): List<Line> {
    val lines = ArrayList<Line>()
    var current = ArrayList<Atom>()
    var width = 0f
    val limit = max(16f, maxWidth)

    fun emit() {
        while (current.isNotEmpty()) {
            val last = current.last()
            if (last is TextAtom && last.text == " ") {
                current.removeAt(current.lastIndex); width -= last.width
            } else break
        }
        if (current.isNotEmpty()) {
            val height = current.maxOf { it.height }.coerceAtLeast(textHeight(size, m))
            val placed = ArrayList<Placed>(current.size)
            var x = 0f
            for (atom in current) {
                placed += Placed(atom, x, (height - atom.height) / 2f)
                x += atom.width
            }
            lines += Line(placed, x, height)
        }
        current = ArrayList()
        width = 0f
    }

    for (atom in atoms) {
        val space = atom is TextAtom && atom.text == " "
        if (space && current.isEmpty()) continue
        if (current.isEmpty() || width + atom.width <= limit) {
            current += atom; width += atom.width; continue
        }
        if (space) { emit(); continue }
        if (atom is TextAtom && isClosingPunct(atom.text) && width + atom.width <= limit + size * 0.9f) {
            current += atom; width += atom.width; emit(); continue
        }
        val carry = ArrayList<Atom>()
        while (current.isNotEmpty()) {
            val last = current.last()
            if (last is TextAtom && isOpeningPunct(last.text)) {
                current.removeAt(current.lastIndex); width -= last.width; carry.add(0, last)
            } else break
        }
        emit()
        current.addAll(carry)
        width = carry.sumOf { it.width.toDouble() }.toFloat()
        current += atom
        width += atom.width
    }
    emit()
    return lines
}

// ── 版面組裝 ────────────────────────────────────────────────────────────────

private class Builder(val width: Float, val metrics: TextMetrics) {
    val shapes = ArrayList<Shape>()
    val parts = LinkedHashMap<String, Box>()
    val hits = ArrayList<Hit>()
    var active = -1
}

private class Built(val kind: String, val builder: Builder, val used: Float, val active: Int)

private fun fitText(text: String, size: Float, maxWidth: Float, m: TextMetrics): String {
    if (maxWidth <= 0f) return ""
    if (m.width(text, size) <= maxWidth) return text
    var end = text.length
    while (end > 1 && m.width(text.substring(0, end) + "…", size) > maxWidth) end -= 1
    return text.substring(0, end) + "…"
}

private fun emitBlank(b: Builder, atom: BlankAtom, box: Box) {
    val selected = atom.index == b.active
    val answered = atom.answer.isNotBlank()
    val stroke = if (selected) Tone.ACCENT else if (answered) Tone.INK else Tone.LINE
    b.shapes += Shape.Rect(box, 4f, Tone.SURFACE, stroke, if (selected) 1.4f else 1f)
    val display = if (answered) atom.answer else atom.hint
    if (display.isNotBlank()) {
        val size = if (answered) BLANK_SIZE else HINT_SIZE
        val tone = if (answered) Tone.INK else Tone.MUTED
        val text = fitText(display, size, box.width - 10f, b.metrics)
        val baseline = box.top + (box.height - textHeight(size, b.metrics)) / 2f + b.metrics.ascent(size)
        b.shapes += Shape.Text(text, box.left + 5f, baseline, size, tone)
    }
    b.parts["blank${atom.index + 1}"] = box
    b.hits += Hit(HitType.BLANK, atom.index, box)
}

private fun emitLines(b: Builder, lines: List<Line>, x0: Float, top: Float, tone: Tone) {
    var y = top
    for (line in lines) {
        for (placed in line.atoms) {
            val ax = x0 + placed.dx
            when (val atom = placed.atom) {
                is TextAtom -> b.shapes += Shape.Text(atom.text, ax, y + placed.dy + b.metrics.ascent(atom.size), atom.size, tone)
                is MathAtom -> b.shapes += Shape.Math(atom.box, ax, y + placed.dy, atom.scale, tone)
                is BlankAtom -> emitBlank(b, atom, Box(ax, y + placed.dy, ax + atom.width, y + placed.dy + atom.height))
            }
        }
        y += line.height
    }
}

private fun linesHeight(lines: List<Line>): Float = lines.sumOf { it.height.toDouble() }.toFloat()

private fun choice(json: JSONObject, width: Float, m: TextMetrics, math: (String) -> MathBox?): Built {
    val b = Builder(width, m)
    val contentW = width - 2 * QUIZ_PAD_X
    val question = entryText(json.opt("question"), MAX_QUESTION)
    val options = entriesOf(json.opt("options"), MAX_OPTIONS, MAX_OPTION)
    val picked = ((json.opt("selected") ?: json.opt("picked")) as? Number)?.toInt()?.takeIf { it in options.indices } ?: -1
    b.active = -1

    var y = PAD_Y
    if (question.isNotBlank()) {
        val inline = inlineAtoms(scanInline(question, placeholders = false).items, Q_SIZE, contentW, m, math, emptyList())
        val lines = wrap(inline, contentW, Q_SIZE, m)
        val height = linesHeight(lines)
        emitLines(b, lines, QUIZ_PAD_X, y, Tone.INK)
        b.parts["question"] = Box(QUIZ_PAD_X, y, width - QUIZ_PAD_X, y + height)
        y += height + GAP_QUESTION
    }

    val labelW = m.width("A", LABEL_SIZE) + 2f
    val markerX = QUIZ_PAD_X + 15f
    val labelX = QUIZ_PAD_X + 27f
    val textX = labelX + labelW + 6f
    val textW = (width - QUIZ_PAD_X - 8f - textX).coerceAtLeast(40f)

    for ((i, entry) in options.withIndex()) {
        val lines = wrap(entryAtoms(entry, BODY_SIZE, textW, m, math), textW, BODY_SIZE, m)
        val textH = linesHeight(lines)
        val rowH = max(OPTION_MIN_H, textH + 2 * OPTION_PAD)
        val row = Box(QUIZ_PAD_X, y, width - QUIZ_PAD_X, y + rowH)
        val selected = i == picked
        b.shapes += Shape.Rect(
            row, ROW_RADIUS,
            if (selected) Tone.ACCENT_SOFT else Tone.SURFACE,
            if (selected) Tone.ACCENT else Tone.LINE,
            if (selected) 1.4f else 0.9f,
        )
        val cy = row.cy
        if (selected) {
            b.shapes += Shape.Dot(markerX, cy, MARKER_R, Tone.ACCENT, null, 0f)
            b.shapes += Shape.Check(markerX, cy, MARKER_R * 0.95f, Tone.ON_ACCENT)
        } else {
            b.shapes += Shape.Dot(markerX, cy, MARKER_R, null, Tone.LINE, 1.2f)
        }
        val label = ('A' + i).toString()
        val baseline = cy + (m.ascent(LABEL_SIZE) - m.descent(LABEL_SIZE)) / 2f
        b.shapes += Shape.Text(label, labelX, baseline, LABEL_SIZE, if (selected) Tone.ACCENT else Tone.MUTED)
        emitLines(b, lines, textX, row.top + (rowH - textH) / 2f, Tone.INK)
        b.parts["option${i + 1}"] = row
        b.hits += Hit(HitType.OPTION, i, row)
        y += rowH
        if (i < options.lastIndex) y += GAP_ROW
    }
    return Built("choice", b, y + PAD_Y, -1)
}

private fun fill(json: JSONObject, width: Float, m: TextMetrics, math: (String) -> MathBox?): Built {
    val b = Builder(width, m)
    val contentW = width - 2 * QUIZ_PAD_X
    val question = entryText(json.opt("question"), MAX_QUESTION)
    val hints = hintsOf(json.opt("blanks"))
    val scanned = scanInline(question, placeholders = true, maxBlanks = MAX_BLANKS)
    val count = max(scanned.blanks, hints.size)

    val rawAnswers = json.opt("answers") as? JSONArray
    val answers = MutableList(count) { i -> cleanAnswer(answerText(rawAnswers?.opt(i))) }
    val requested = (json.opt("active") as? Number)?.toInt() ?: -1
    val active = when {
        count == 0 -> -1
        requested in 0 until count -> requested
        else -> answers.indexOfFirst { it.isBlank() }.let { if (it >= 0) it else 0 }
    }
    b.active = active
    val specs = List(count) { i -> BlankSpec(hints.getOrElse(i) { "" }, answers[i]) }

    var y = PAD_Y
    val top = y
    val lines = wrap(inlineAtoms(scanned.items, Q_SIZE, contentW, m, math, specs), contentW, Q_SIZE, m)
    if (lines.isNotEmpty()) {
        emitLines(b, lines, QUIZ_PAD_X, y, Tone.INK)
        y += linesHeight(lines)
    }
    if (count > scanned.blanks) {
        if (lines.isNotEmpty()) y += 8f
        var x = QUIZ_PAD_X
        for (i in scanned.blanks until count) {
            val spec = specs[i]
            val w = minOf(blankWidth(spec.hint, spec.answer, m), contentW)
            if (x > QUIZ_PAD_X && x + w > width - QUIZ_PAD_X) {
                x = QUIZ_PAD_X; y += BLANK_H + 8f
            }
            val box = Box(x, y, x + w, y + BLANK_H)
            emitBlank(b, BlankAtom(i, spec.hint, spec.answer, w, BLANK_H), box)
            x += w + 12f
        }
        y += BLANK_H
    }
    if (question.isNotBlank() || count > 0) b.parts["question"] = Box(QUIZ_PAD_X, top, width - QUIZ_PAD_X, y)
    return Built("fill", b, y + PAD_Y, active)
}

private fun steps(json: JSONObject, width: Float, m: TextMetrics, math: (String) -> MathBox?): Built {
    val b = Builder(width, m)
    val contentW = width - 2 * QUIZ_PAD_X
    val items = stepsOf(json.opt("steps"))
    val open = readOpen(json)
    b.active = -1
    var y = PAD_Y
    for ((i, step) in items.withIndex()) {
        val header = Box(QUIZ_PAD_X, y, width - QUIZ_PAD_X, y + STEP_H)
        val expanded = i in open
        b.shapes += Shape.Rect(header, 6f, if (expanded) Tone.SURFACE else null, Tone.LINE, 0.8f)
        val label = fitText(step.label.ifBlank { "步驟 ${i + 1}" }, STEP_LABEL_SIZE, header.width - 40f, m)
        val baseline = header.cy + (m.ascent(STEP_LABEL_SIZE) - m.descent(STEP_LABEL_SIZE)) / 2f
        b.shapes += Shape.Text(label, QUIZ_PAD_X + 10f, baseline, STEP_LABEL_SIZE, Tone.INK)
        b.shapes += Shape.Chevron(header.right - 16f, header.cy, 4.5f, expanded, Tone.MUTED)
        b.parts["step${i + 1}"] = header
        b.hits += Hit(HitType.STEP, i, header)
        y += STEP_H
        if (expanded && step.content.isNotBlank()) {
            val innerW = (contentW - STEP_INDENT - 2f).coerceAtLeast(40f)
            val lines = wrap(inlineAtoms(scanInline(step.content, placeholders = false).items, BODY_SIZE, innerW, m, math, emptyList()), innerW, BODY_SIZE, m)
            val height = linesHeight(lines)
            val top = y + 5f
            emitLines(b, lines, QUIZ_PAD_X + STEP_INDENT, top, Tone.INK)
            b.parts["step${i + 1}.body"] = Box(QUIZ_PAD_X + STEP_INDENT, top, width - QUIZ_PAD_X, top + height)
            y = top + height + 2f
        }
        if (i < items.lastIndex) y += STEP_GAP
    }
    return Built("steps", b, y + PAD_Y, -1)
}

private fun plain(body: String, width: Float, m: TextMetrics): Built {
    val b = Builder(width, m)
    val contentW = width - 2 * QUIZ_PAD_X
    val text = clipText(body.trim(), 2000)
    var y = PAD_Y
    if (text.isNotEmpty()) {
        val lines = wrap(atomsOf(text, Q_SIZE, m, contentW), contentW, Q_SIZE, m)
        val height = linesHeight(lines)
        emitLines(b, lines, QUIZ_PAD_X, y, Tone.MUTED)
        b.parts["question"] = Box(QUIZ_PAD_X, y, width - QUIZ_PAD_X, y + height)
        y += height
    }
    return Built("plain", b, y + PAD_Y, -1)
}

internal fun buildQuizLayout(
    kind: String, body: String, width: Float, height: Float,
    metrics: TextMetrics, math: (String) -> MathBox?,
): QuizLayout? {
    if (!width.isFinite() || !height.isFinite() || width < 48f || height < 32f) return null
    val json = runCatching { JSONObject(body) }.getOrNull()
    val built = when {
        json == null || width < 120f -> plain(body, width, metrics)
        kind == "choice" -> choice(json, width, metrics, math)
        kind == "fill" -> fill(json, width, metrics, math)
        kind == "steps" -> steps(json, width, metrics, math)
        else -> plain(body, width, metrics)
    }
    val used = built.used
    val limit = height - 2f
    val factor = if (used > limit && used > 0f && limit > 0f) (limit / used).coerceAtLeast(MIN_SCALE) else 1f
    val layout = QuizLayout(
        built.kind,
        built.builder.shapes.toList(),
        built.builder.parts.toMap(),
        built.builder.hits.toList(),
        built.active,
    )
    return if (factor < 1f) layout.scaled(factor) else layout
}

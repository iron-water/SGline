package sgline.app.graphs

import sgline.app.i18n.UiLanguage
import android.graphics.Canvas
import android.graphics.Paint
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import sgline.scene.Author
import sgline.scene.Box
import sgline.scene.Obj
import sgline.scene.Pt
import java.math.BigDecimal
import java.math.MathContext

object Graphs {
    private const val MAX_BODY = 65_536
    private val cache = object : LinkedHashMap<Key, GraphLayout>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, GraphLayout>?) = size > 64
    }

    private data class Key(val kind: String, val body: String, val width: Float, val height: Float)

    fun sample(kind: String, ui: UiLanguage = UiLanguage.Chinese): String = when (kind) {
        "plot" -> """{"expr":"x^n","x":[0,1],"y":[0,1.1],"sliders":[{"id":"n","min":1,"max":30,"step":1,"value":20}]}"""
        "figure" -> """{"points":[{"id":"A","x":0,"y":0,"fixed":true},{"id":"B","x":6,"y":0,"fixed":true},{"id":"C","x":2,"y":3},{"id":"D","x":3,"y":0,"constraint":{"type":"segment","from":"A","to":"B"}}],"edges":[["A","B"],["B","C"],["C","A"],["C","D"]]}"""
        "mindmap" -> """{"nodes":[{"id":"limit","label":"${ui.limits}"},{"id":"pointwise","label":"${ui.pointwise}"},{"id":"uniform","label":"${ui.uniform}"},{"id":"sup","label":"${ui.supremum}"},{"id":"integral","label":"${ui.integrate}"}],"edges":[["limit","pointwise"],["limit","uniform"],["uniform","sup"],["uniform","integral"]]}"""
        else -> throw IllegalArgumentException("未知的圖形類型")
    }

    /** Prepare once on a worker. Canvas draws and hit tests only read the resulting layout. */
    fun prepare(o: Obj) {
        val key = key(o) ?: return
        if (synchronized(cache) { cache.containsKey(key) }) return
        val layout = try {
            val data = graphJson(key.body)
            when (o.kind) {
                "plot" -> plot(data, key.width, key.height)
                "figure" -> figure(data, key.width, key.height)
                else -> mindmap(data, key.width, key.height)
            }
        } catch (_: JSONException) {
            unavailable(key.width, key.height)
        } catch (_: IllegalArgumentException) {
            unavailable(key.width, key.height)
        }
        synchronized(cache) { cache[key] = layout }
    }

    fun draw(c: Canvas, o: Obj, dark: Boolean, ui: UiLanguage = UiLanguage.Chinese) {
        val layout = ready(o) ?: return
        layout.draw(c, o, dark, ui)
    }

    fun parts(o: Obj): Map<String, Box> {
        val parts = ready(o)?.parts ?: return emptyMap()
        return parts.entries.associate { (name, box) -> "${o.id}.$name" to box.translate(o.box.left, o.box.top) }
    }

    fun canDrag(o: Obj, p: Pt): Boolean = ready(o)?.controlAt(o.local(p)) != null

    fun drag(o: Obj, start: Pt, end: Pt): Obj? {
        val from = o.local(start)
        val to = o.local(end)
        if (!to.x.isFinite() || !to.y.isFinite()) return null
        val control = ready(o)?.controlAt(from) ?: return null
        return try {
            val body = control.drag(o.body, from, to) ?: return null
            if (body.length <= MAX_BODY) o.copy(body = body) else null
        } catch (_: JSONException) {
            null
        }
    }

    private fun key(o: Obj): Key? {
        val b = o.box
        if (o.kind !in kinds || b.width < 80f || b.height < 56f ||
            !b.left.isFinite() || !b.top.isFinite() || !b.width.isFinite() || !b.height.isFinite()) return null
        return Key(o.kind, if (o.body.length <= MAX_BODY) o.body else "", b.width, b.height)
    }

    private fun ready(o: Obj) = key(o)?.let { synchronized(cache) { cache[it] } }

    private fun Obj.local(p: Pt) = Pt(p.x - box.left, p.y - box.top)

    private val kinds = setOf("plot", "figure", "mindmap")
}

private fun graphJson(body: String): JSONObject {
    // Limit nesting before calling the platform parser on incoming tool arguments.
    var depth = 0
    var quoted = false
    var escaped = false
    for (ch in body) {
        if (quoted) {
            when {
                escaped -> escaped = false
                ch == '\\' -> escaped = true
                ch == '"' -> quoted = false
            }
        } else {
            when (ch) {
                '"' -> quoted = true
                '{', '[' -> require(++depth <= 24)
                '}', ']' -> require(--depth >= 0)
                '\'' -> throw IllegalArgumentException("圖形資料需要 JSON 字串")
            }
        }
    }
    require(depth == 0 && !quoted)
    return JSONObject(body)
}

internal class GraphLayout {
    val parts = linkedMapOf<String, Box>()
    private val controls = mutableListOf<GraphControl>()
    private val drawing = mutableListOf<GraphPaint.() -> Unit>()

    fun line(x1: Float, y1: Float, x2: Float, y2: Float, tone: Tone = Tone.INK, width: Float = 1.4f) {
        lines(floatArrayOf(x1, y1, x2, y2), tone, width)
    }

    fun lines(segments: FloatArray, tone: Tone = Tone.INK, width: Float = 1.4f) {
        drawing += { canvas.drawLines(segments, paint(tone, width)) }
    }

    fun outline(box: Box, radius: Float = 0f, tone: Tone = Tone.MID) {
        drawing += { canvas.drawRoundRect(box.left, box.top, box.right, box.bottom, radius, radius, paint(tone, 1f)) }
    }

    fun dot(x: Float, y: Float, radius: Float, filled: Boolean) {
        drawing += { canvas.drawCircle(x, y, radius, paint(Tone.INK, if (filled) 0f else 1.6f)) }
    }

    fun label(text: String, x: Float, y: Float, size: Float, maxWidth: Float,
              align: Align = Align.LEFT, tone: Tone = Tone.INK) {
        if (text.isEmpty() || maxWidth <= 0f) return
        drawing += { drawLabel(text, x, y, size, maxWidth, align, tone) }
    }

    fun caption(text: (UiLanguage) -> String, x: Float, y: Float, size: Float, maxWidth: Float,
                align: Align = Align.LEFT) {
        if (maxWidth > 0f) drawing += { drawLabel(text(ui), x, y, size, maxWidth, align, Tone.INK) }
    }

    fun control(name: String, hit: Box, drag: (String, Pt, Pt) -> String?) {
        parts[name] = hit
        controls += GraphControl(hit, drag)
    }

    fun controlAt(p: Pt): GraphControl? = controls.asSequence()
        .filter { it.hit.contains(p.x, p.y) }
        .minByOrNull { (it.hit.cx - p.x) * (it.hit.cx - p.x) + (it.hit.cy - p.y) * (it.hit.cy - p.y) }

    fun draw(c: Canvas, o: Obj, dark: Boolean, ui: UiLanguage = UiLanguage.Chinese) {
        val painter = GraphPaint(c, o, dark, ui)
        drawing.forEach { painter.it() }
    }
}

internal data class GraphControl(val hit: Box, val drag: (String, Pt, Pt) -> String?)
internal enum class Tone { INK, MID, GRID }
internal enum class Align { LEFT, CENTER, RIGHT }

private class GraphPaint(val canvas: Canvas, o: Obj, dark: Boolean, val ui: UiLanguage) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val colors = sgline.app.design.PaperColors.forMode(dark)
    private val ink = colors.ink(o)
    private val middle = colors.muted
    private val grid = colors.line

    fun paint(tone: Tone, width: Float): Paint = pen.apply {
        color = when (tone) {
            Tone.INK -> ink
            Tone.MID -> middle
            Tone.GRID -> grid
        }
        style = if (width > 0f) Paint.Style.STROKE else Paint.Style.FILL
        strokeWidth = width
    }

    fun drawLabel(text: String, x: Float, y: Float, size: Float, maxWidth: Float, align: Align, tone: Tone) {
        val paint = paint(tone, 0f).apply {
            textSize = size
            textAlign = when (align) {
                Align.LEFT -> Paint.Align.LEFT
                Align.CENTER -> Paint.Align.CENTER
                Align.RIGHT -> Paint.Align.RIGHT
            }
        }
        if (paint.measureText(text) <= maxWidth) {
            canvas.drawText(text, x, y, paint)
            return
        }
        val available = maxWidth - paint.measureText("…")
        if (available <= 0f) return
        var end = paint.breakText(text, true, available, null)
        if (end > 0 && text[end - 1].isHighSurrogate()) end--
        canvas.drawText(text.take(end) + "…", x, y, paint)
    }
}

internal fun unavailable(width: Float, height: Float) = GraphLayout().apply {
    caption(UiLanguage::graphError, 12f, 24f, 12f, (width - 24f).coerceAtLeast(0f).takeIf { height >= 24f } ?: 0f)
}

internal data class XY(val x: Double, val y: Double)
internal data class Span(val low: Double, val high: Double) {
    val length get() = high - low
    fun at(fraction: Double) = if (fraction == 1.0) high else low + length * fraction
    fun clamp(value: Double) = value.coerceIn(low, high)
    fun fraction(value: Double) = (value - low) / length
}

internal data class Plane(val area: Box, val x: Span, val y: Span) {
    fun project(p: XY) = Pt(sx(p.x), sy(p.y))
    fun sx(value: Double) = area.left + (x.fraction(value) * area.width).toFloat()
    fun sy(value: Double) = area.bottom - (y.fraction(value) * area.height).toFloat()
    fun input(p: Pt) = XY(x.at(((p.x - area.left) / area.width).toDouble().coerceIn(0.0, 1.0)),
        y.at(((area.bottom - p.y) / area.height).toDouble().coerceIn(0.0, 1.0)))
}

internal fun JSONArray.entries(limit: Int): List<Any?> = List(length().coerceAtMost(limit)) { opt(it) }
internal fun Any?.number(): Double? = when (this) {
    is Number -> toDouble()
    is String -> toDoubleOrNull()
    else -> null
}?.takeIf { it.isFinite() && kotlin.math.abs(it) <= 1e30 }

internal fun JSONObject.word(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun Any?.graphId(): String? = (this as? String)?.takeIf { graphIdPattern.matches(it) }
private val graphIdPattern = Regex("[\\p{L}\\p{N}_-]{1,48}")

internal fun Any?.pair(): XY? = when (this) {
    is JSONArray -> xy(opt(0), opt(1))
    is JSONObject -> xy(opt("x"), opt("y"))
    else -> null
}

private fun xy(x: Any?, y: Any?): XY? {
    return XY(x.number() ?: return null, y.number() ?: return null)
}

internal fun JSONArray.span(): Span? {
    val lo = opt(0).number() ?: return null
    val hi = opt(1).number() ?: return null
    return if (lo < hi) Span(lo, hi) else null
}

internal fun readable(value: Double): String {
    val rounded = BigDecimal.valueOf(value).round(MathContext(4)).stripTrailingZeros()
    return if (value == 0.0 || kotlin.math.abs(value) in .001..9999.0) rounded.toPlainString() else rounded.toString().lowercase()
}

internal fun Pt.bounds(other: Pt, pad: Float = 0f) = Box(
    minOf(x, other.x) - pad, minOf(y, other.y) - pad, maxOf(x, other.x) + pad, maxOf(y, other.y) + pad,
)

internal fun Box.clippedTo(limit: Box) = Box(maxOf(left, limit.left), maxOf(top, limit.top),
    minOf(right, limit.right), minOf(bottom, limit.bottom)).takeIf { it.width > 0f && it.height > 0f }

package sgline.app.graphs

import org.json.JSONArray
import org.json.JSONObject
import sgline.ai.QuickJs
import sgline.scene.Box
import sgline.scene.Pt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round

private const val MAX_SERIES = 6
private const val MAX_POINTS = 2048
private const val MAX_SLIDERS = 4
private val variable = Regex("[A-Za-z_][A-Za-z_0-9]{0,31}")

private data class Series(val label: String, val expression: String?, val points: List<XY?> = emptyList())
private data class Slider(val id: String, val label: String, val range: Span, val step: Double?, val value: Double) {
    fun snap(raw: Double): Double {
        if (raw <= range.low || raw >= range.high) return range.clamp(raw)
        return step?.let { range.clamp(range.low + round((raw - range.low) / it) * it) } ?: raw
    }
}

internal fun plot(data: JSONObject, width: Float, height: Float): GraphLayout {
    val input = data.optJSONArray("series")
    val series = readSeries(data, input)
    require(series.isNotEmpty())
    val sliders = readSliders(data, input)
    val x = data.optJSONArray("x")?.span() ?: domain(series.asSequence().flatMap { it.points.asSequence() }.mapNotNull { it?.x })
    val sampled = sampleSeries(series, x, sliders)
    val y = data.optJSONArray("y")?.span() ?: rangeOfValues(sampled)
    val controlsHeight = if (sliders.isEmpty()) 0f else 31f
    val area = Box(44f, 26f, width - 16f, height - 23f - controlsHeight)
    if (area.width < 16f || area.height < 12f) return unavailable(width, height)
    val plane = Plane(area, x, y)
    return GraphLayout().apply {
        plotAxes(plane)
        val legendWidth = area.width / series.size
        var visibleCurve = false
        for ((index, inputSeries) in series.withIndex()) {
            val tone = if (index % 2 == 0) Tone.INK else Tone.MID
            val left = area.left + index * legendWidth
            val weight = if (index < 2) 1.65f else 1.15f
            if (inputSeries.label.isNotBlank()) {
                line(left, 13f, left + 9f, 13f, tone, weight)
                label(inputSeries.label, left + 14f, 17f, 11f, legendWidth - 17f, tone = tone)
            }
            val source = sampled[index]
            var curveBounds: Box? = null
            val segments = FloatArray(4 * (source.size - 1).coerceAtLeast(0))
            var length = 0
            for (i in 1 until source.size) {
                val a = source[i - 1] ?: continue
                val b = source[i] ?: continue
                // Opposite signs growing towards the same interval indicate a likely pole.
                if (inputSeries.expression != null && a.y * b.y < 0 && abs(a.y - b.y) > y.length * .85 &&
                    abs(a.y) > abs(source.getOrNull(i - 2)?.y ?: a.y) &&
                    abs(b.y) > abs(source.getOrNull(i + 1)?.y ?: b.y)) continue
                val (start, end) = plane.visibleSegment(a, b) ?: continue
                segments[length++] = start.x
                segments[length++] = start.y
                segments[length++] = end.x
                segments[length++] = end.y
                val lineBox = start.bounds(end, 3f)
                curveBounds = curveBounds?.union(lineBox) ?: lineBox
            }
            if (length > 0) lines(segments.copyOf(length), tone, weight)
            if (inputSeries.expression == null && length == 0) {
                for (point in source.filterNotNull()) {
                    if (point.x !in x.low..x.high || point.y !in y.low..y.high) continue
                    val p = plane.project(point)
                    dot(p.x, p.y, 2.1f, filled = true)
                    val dotBox = p.bounds(p, 3f)
                    curveBounds = curveBounds?.union(dotBox) ?: dotBox
                }
            }
            curveBounds?.clippedTo(area)?.let {
                parts["curve${index + 1}"] = it
                visibleCurve = true
            }
        }
        if (!visibleCurve) caption(sgline.app.i18n.UiLanguage::noCurve, area.cx, area.cy, 12f, area.width - 12f, Align.CENTER)
        if (sliders.isNotEmpty()) plotSliders(sliders, area, height)
    }
}

private fun readSeries(data: JSONObject, series: JSONArray?): List<Series> = buildList {
    data.word("expr", "expression")?.let { add(Series(if ('=' in it) it else "y = $it", it)) }
    if (series == null) return@buildList
    val entries = series.entries(MAX_SERIES)
    if (entries.any { it.pair() != null }) {
        add(Series("#1", null, series.entries(MAX_POINTS).map { it.pair() }))
        return@buildList
    }
    for (item in entries) {
        if (size >= MAX_SERIES) break
        when (item) {
            is String -> if (item.isNotBlank()) add(Series(item, item))
            is JSONArray -> {
                val points = item.entries(MAX_POINTS).map { it.pair() }
                if (points.any { it != null }) add(Series("#${size + 1}", null, points))
            }
            is JSONObject -> {
                val expr = item.word("expr", "expression")
                val points = item.optJSONArray("points")?.entries(MAX_POINTS)?.map { it.pair() }.orEmpty()
                if (expr != null || points.any { it != null }) {
                    add(Series(item.word("label", "name") ?: expr ?: "#${size + 1}", expr, points))
                }
            }
        }
    }
}

// Tool calls can put slider definitions inside a series. Inserted components can
// also declare them alongside the top-level expression. Both persist in values.
private fun readSliders(data: JSONObject, series: JSONArray?): List<Slider> {
    val definitions = data.optJSONArray("sliders")?.entries(MAX_SLIDERS).orEmpty() +
        series?.entries(MAX_SERIES).orEmpty().filterIsInstance<JSONObject>()
            .flatMap { it.optJSONArray("sliders")?.entries(MAX_SLIDERS).orEmpty() }
    val state = data.optJSONObject("values")
    return definitions.filterIsInstance<JSONObject>().mapNotNull { definition ->
        val name = definition.word("id", "name")?.takeIf { variable.matches(it) && it !in setOf("x", "PI", "E", "pi") }
            ?: return@mapNotNull null
        val min = definition.opt("min").number() ?: return@mapNotNull null
        val max = definition.opt("max").number()?.takeIf { it > min } ?: return@mapNotNull null
        val step = definition.opt("step").number()?.takeIf { it > 0 && (max - min) / it <= 1e9 }
        val current = state?.opt(name).number() ?: definition.opt("value").number() ?: min
        val slider = Slider(name, definition.word("label") ?: name, Span(min, max), step, current)
        slider.copy(value = slider.snap(current))
    }.distinctBy { it.id }.take(MAX_SLIDERS)
}

private fun sampleSeries(series: List<Series>, domain: Span, sliders: List<Slider>): List<List<XY?>> {
    val parameters = sliders.associate { it.id to it.value }
    val expressions = series.mapNotNull { item ->
        item.expression?.let { exp ->
            try { item to plotExpression(exp, parameters) } catch (_: IllegalArgumentException) { null }
        }
    }
    val values = if (expressions.isEmpty()) null else try {
        QuickJs.curve(curveProgram(expressions.map { it.second }, domain))
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: LinkageError) {
        null
    }
    return series.map { line ->
        val index = expressions.indexOfFirst { it.first === line }
        if (index < 0 || values == null || values.size != CURVE_SAMPLES * expressions.size) line.points
        else List(CURVE_SAMPLES) { i ->
            val y = values[index * CURVE_SAMPLES + i]
            if (y.isFinite()) XY(domain.at(i.toDouble() / (CURVE_SAMPLES - 1)), y.toDouble()) else null
        }
    }
}

private fun domain(points: Sequence<Double>): Span {
    var low = Double.POSITIVE_INFINITY
    var high = Double.NEGATIVE_INFINITY
    points.forEach { low = minOf(low, it); high = maxOf(high, it) }
    return when {
        !low.isFinite() -> Span(-5.0, 5.0)
        low == high -> {
            val pad = maxOf(1.0, abs(low) * .1)
            Span(low - pad, high + pad)
        }
        else -> Span(low, high)
    }
}

private fun rangeOfValues(lines: List<List<XY?>>): Span {
    val values = lines.asSequence().flatMap { it.asSequence() }.mapNotNull { it?.y }
    val data = domain(sequenceOf(0.0) + values)
    val padding = data.length * .05
    return Span(data.low - padding, data.high + padding)
}

private fun GraphLayout.plotAxes(p: Plane) {
    val b = p.area
    outline(b, tone = Tone.GRID)
    for (value in ticks(p.x, b.width, 48f)) {
        val x = p.sx(value)
        line(x, b.top, x, b.bottom, Tone.GRID, .65f)
        label(readable(value), x, b.bottom + 13f, 9f, 43f, Align.CENTER, Tone.MID)
    }
    for (value in ticks(p.y, b.height, 23f)) {
        val y = p.sy(value)
        line(b.left, y, b.right, y, Tone.GRID, .65f)
        label(readable(value), b.left - 5f, y + 3f, 9f, b.left - 7f, Align.RIGHT, Tone.MID)
    }
    if (0.0 in p.y.low..p.y.high) {
        val y = p.sy(0.0)
        line(b.left, y, b.right, y, Tone.MID, 1f)
        Pt(b.left, y).bounds(Pt(b.right, y), 3f).clippedTo(b)?.let { parts["xAxis"] = it }
    }
    if (0.0 in p.x.low..p.x.high) {
        val x = p.sx(0.0)
        line(x, b.top, x, b.bottom, Tone.MID, 1f)
        Pt(x, b.top).bounds(Pt(x, b.bottom), 3f).clippedTo(b)?.let { parts["yAxis"] = it }
    }
}

private fun ticks(span: Span, space: Float, spacing: Float): List<Double> {
    val step = span.length / (space / spacing).toInt().coerceIn(2, 10)
    val unit = 10.0.pow(floor(log10(step)))
    if (unit == 0.0) return emptyList()
    val size = (listOf(1.0, 2.0, 5.0, 10.0).firstOrNull { it * unit >= step } ?: 10.0) * unit
    val origin = ceil(span.low / size) * size
    return List(12) { origin + it * size }.distinct().filter { it in span.low..span.high }
}

private fun GraphLayout.plotSliders(sliders: List<Slider>, area: Box, height: Float) {
    val column = area.width / sliders.size
    for ((index, slider) in sliders.withIndex()) {
        val left = area.left + index * column + 8f
        val right = area.left + (index + 1) * column - 8f
        if (right <= left) continue
        val y = height - 11f
        val x = left + (slider.range.fraction(slider.value) * (right - left)).toFloat()
        label("${slider.label} = ${readable(slider.value)}", left, y - 10f, 10f, right - left)
        line(left, y, right, y, Tone.MID, 1.35f)
        dot(x, y, 4.5f, filled = true)
        control("slider.${slider.id}", Pt(x, y).bounds(Pt(x, y), 9f)) { body, start, end ->
            val fraction = slider.range.fraction(slider.value) + (end.x.toDouble() - start.x) / (right - left)
            val value = slider.snap(slider.range.at(fraction.coerceIn(0.0, 1.0)))
            if (value == slider.value) null else JSONObject(body).apply {
                val values = optJSONObject("values") ?: JSONObject()
                put("values", values.put(slider.id, value))
            }.toString()
        }
    }
}

private fun Plane.visibleSegment(a: XY, b: XY): Pair<Pt, Pt>? {
    var from = 0.0
    var to = 1.0
    fun limit(start: Double, delta: Double, window: Span): Boolean {
        if (delta == 0.0) return start in window.low..window.high
        val lo = (window.low - start) / delta
        val hi = (window.high - start) / delta
        from = maxOf(from, minOf(lo, hi))
        to = minOf(to, maxOf(lo, hi))
        return from <= to
    }
    val dx = b.x - a.x
    val dy = b.y - a.y
    if (!limit(a.x, dx, x) || !limit(a.y, dy, y)) return null
    fun at(t: Double) = project(XY(x.clamp(a.x + dx * t), y.clamp(a.y + dy * t)))
    return at(from) to at(to)
}

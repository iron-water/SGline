package sgline.canvas

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import sgline.scene.Item
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Pt

@ConsistentCopyVisibility
internal data class PaperLayout private constructor(val openings: List<PaperOpening>) {
    val height = PAGE_H + (openings.lastOrNull()?.nextOffset ?: 0f)
    private val bySeam = openings.associateBy { it.seam }
    /** Every section uses its own canonical Y. Its offset is the only transform used for ink, hits and clipping. */
    val sections: List<PaperSection> = buildList {
        var top = 0f
        for (opening in openings) {
            add(PaperSection(top, opening.seam, opening.offset, endsAtOpening = true))
            val start = opening.seam + opening.scroll
            add(PaperSection(start, start + opening.gap, opening.offset - opening.scroll,
                endsAtOpening = true, seam = opening.seam, viewTop = opening.top, viewBottom = opening.bottom))
            top = opening.seam
        }
        add(PaperSection(top, PAGE_H, openings.lastOrNull()?.nextOffset ?: 0f))
    }

    fun lift(y: Float): Float = y + sectionAt(y).offset
    fun sectionAt(pageY: Float): PaperSection = sections.firstOrNull { it.seam == null && pageY < it.bottom } ?: sections.last()
    fun openingAt(seam: Float) = bySeam[seam]
    fun objectOffset(top: Float, seam: Float?): Float = if (seam == null) sectionAt(top).offset
        else openingAt(seam)?.let { it.offset - it.scroll } ?: 0f

    fun inputSection(x: Float, y: Float): PaperSection? {
        if (x !in 0f..PAGE_W || y !in 0f..height) return null
        return sections.firstOrNull { y < it.viewBottom } ?: sections.last()
    }

    fun pagePoint(x: Float, y: Float): Pt? = inputSection(x, y)?.let { Pt(x, it.pageY(y)) }

    fun scroll(seam: Float, delta: Float): PaperLayout {
        val opening = openingAt(seam) ?: return this
        if (!delta.isFinite() || opening.maxScroll <= 0f) return this
        val position = (opening.scroll + delta).coerceIn(0f, opening.maxScroll)
        if (position == opening.scroll) return this
        return PaperLayout(openings.map { if (it == opening) it.copy(scroll = position) else it })
    }

    fun transition(to: PaperLayout, progress: Float): PaperLayout {
        if (progress <= 0f) return this
        if (progress >= 1f) return to
        val anchors = (openings.map { it.seam } + to.openings.map { it.seam }).toSortedSet()
        return build(anchors) { seam, offset ->
            val old = openingAt(seam)
            val next = to.openingAt(seam)
            val source = next ?: requireNotNull(old)
            val fromGap = old?.gap ?: 0f
            val gap = fromGap + ((next?.gap ?: 0f) - fromGap) * progress
            source.copy(gap = gap, offset = offset)
        }
    }

    companion object {
        private val closed = PaperLayout(emptyList())
        const val MAX_GAP = 240f
        private const val MIN_GAP = 108f

        /** Interactive windows leave writing room below objects and remember a separate scroll per anchor. */
        fun windows(items: List<Item>, scroll: Map<Float, Float>): Map<Float, PaperWindow> {
            val windows = sortedMapOf<Float, PaperWindow>()
            for (item in items) {
                val seam = item.seam ?: continue
                if (!(seam > 0f && seam < PAGE_H) || !item.box.bottom.isFinite()) continue
                val previous = windows[seam]
                val extent = maxOf(previous?.extent ?: MIN_GAP, item.box.bottom - seam + 36f)
                windows[seam] = PaperWindow(extent, previous?.open == true || !item.folded, scroll[seam] ?: 0f)
            }
            return windows
        }

        fun expanded(windows: Map<Float, PaperWindow>): PaperLayout = build(windows.keys.sorted()) { seam, offset ->
            val window = windows.getValue(seam)
            val gap = if (window.open) min(window.extent, MAX_GAP) else 0f
            PaperOpening(seam, gap, offset, window.extent, window.scroll.coerceIn(0f, window.extent - gap))
        }

        fun of(seam: Float?, gap: Float): PaperLayout = if (seam == null) closed else of(mapOf(seam to gap))

        /** Raster output opens the full content, with neither a window cap nor a scroll offset. */
        fun of(seams: Map<Float, Float>): PaperLayout = build(seams.keys.sorted()) { seam, offset ->
            PaperOpening(seam, seams.getValue(seam), offset)
        }

        private inline fun build(anchors: Iterable<Float>, make: (Float, Float) -> PaperOpening): PaperLayout {
            val openings = buildList {
                var offset = 0f
                for (seam in anchors) {
                    if (!(seam > 0f && seam < PAGE_H)) continue
                    val opening = make(seam, offset)
                    if (!opening.bottom.isFinite() || opening.bottom <= opening.top ||
                        !(PAGE_H + opening.nextOffset).isFinite()) continue
                    add(opening)
                    offset = opening.nextOffset
                }
            }
            return if (openings.isEmpty()) closed else PaperLayout(openings)
        }
    }
}

internal data class PaperWindow(val extent: Float, val open: Boolean, val scroll: Float)

internal data class PaperOpening(val seam: Float, val gap: Float, val offset: Float,
    val extent: Float = gap, val scroll: Float = 0f) {
    val nextOffset get() = offset + gap
    val top get() = seam + offset
    val bottom get() = seam + nextOffset
    val maxScroll get() = (extent - gap).coerceAtLeast(0f)
}

internal data class PaperSection(val top: Float, val bottom: Float, val offset: Float,
    val endsAtOpening: Boolean = false, val seam: Float? = null,
    val viewTop: Float = top + offset, val viewBottom: Float = bottom + offset) {
    private val lastY = if (endsAtOpening) Math.nextDown(bottom).coerceAtLeast(top) else bottom
    fun pageY(expandedY: Float): Float = (expandedY - offset).coerceIn(top, lastY)
}

/** View-pixel hit geometry, shared by button drawing and input. */
internal class SeamTargets(private val density: Float) {
    data class Button(val seam: Float, val x: Float, val y: Float, val open: Boolean)
    private val positions = mutableListOf<Button>()
    val buttons: List<Button> get() = positions
    private val radius = 24f * density
    // The host rounds its top-right 48 dp control to whole pixels. Round outwards on fractional displays.
    private val corner = ceil(48f * density)
    private var cornerLeft = 0f

    fun position(layout: PaperLayout, anchors: Map<Float, PaperWindow>, viewport: PaperViewport, width: Int, height: Int) {
        positions.clear()
        cornerLeft = width - corner
        val right = minOf(viewport.viewX(PAGE_W), width.toFloat())
        val left = maxOf(viewport.viewX(0f), 0f)
        if (right <= left || height <= 0) return
        val x = maxOf(right - radius, (left + right) / 2f)
        val inset = minOf(radius, height / 2f)
        for ((seam, window) in anchors) {
            val top = layout.openingAt(seam)?.top ?: layout.lift(seam)
            val anchor = viewport.viewY(top)
            if (anchor !in -radius..height + radius) continue
            var cy = anchor.coerceIn(inset, height - inset)
            var cx = x
            // Pack coincident targets into adjacent columns without moving the underlying paper.
            while ((cx + radius > cornerLeft && cy - radius < corner) ||
                positions.any { abs(cx - it.x) < radius * 1.99f && abs(cy - it.y) < radius * 1.99f }) {
                cx -= corner
                if (cx - radius < left) {
                    cx = x
                    cy += corner
                }
            }
            positions.add(Button(seam, cx, cy, window.open))
        }
    }

    fun hit(x: Float, y: Float, stylus: Boolean): Float? {
        if (x >= cornerLeft && y < corner) return null
        return positions.firstOrNull {
            val dx = x - it.x
            val dy = y - it.y
            // A pen can place a dot next to the visible button. Fingers get a larger 48 dp target.
            if (stylus) dx * dx + dy * dy <= 225f * density * density else abs(dx) < radius && abs(dy) < radius
        }?.seam
    }
}

internal class PaperViewport {
    var scale = 1f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    private var fitScale = 1f
    private var width = 0
    private var height = 0

    fun fit(width: Int, height: Int, paperHeight: Float) {
        if (width <= 0 || height <= 0) return
        this.width = width
        this.height = height
        fitScale = if (width > height) min(width / PAGE_W, height / PAGE_H) else width / PAGE_W
        scale = fitScale
        x = 0f
        y = 0f
        constrain(paperHeight)
    }

    /** A toolbar changing height must not reset pan or zoom. Width changes preserve the reading position. */
    fun resize(width: Int, height: Int, paperHeight: Float) {
        if (width <= 0 || height <= 0) return
        if (this.width == 0) return fit(width, height, paperHeight)
        if (width != this.width) {
            val zoom = scale / fitScale
            val center = paperX(this.width / 2f)
            val top = paperY(0f)
            fit(width, height, paperHeight)
            scale = fitScale * zoom
            x = width / 2f - center * scale
            y = -top * scale
        } else {
            this.height = height
        }
        constrain(paperHeight)
    }

    fun paperX(viewX: Float): Float = (viewX - x) / scale
    fun paperY(viewY: Float): Float = (viewY - y) / scale
    fun viewX(paperX: Float): Float = x + paperX * scale
    fun viewY(paperY: Float): Float = y + paperY * scale

    fun move(fromX: Float, fromY: Float, toX: Float, toY: Float, factor: Float, paperHeight: Float) {
        if (!factor.isFinite() || factor <= 0f || !fromX.isFinite() || !fromY.isFinite() ||
            !toX.isFinite() || !toY.isFinite()) return
        val anchorX = paperX(fromX)
        val anchorY = paperY(fromY)
        scale = (scale * factor).coerceIn(fitScale * .5f, fitScale * 6f)
        x = toX - anchorX * scale
        y = toY - anchorY * scale
        constrain(paperHeight)
    }

    fun copy(): PaperViewport = PaperViewport().also {
        it.scale = scale
        it.x = x
        it.y = y
        it.fitScale = fitScale
        it.width = width
        it.height = height
    }

    fun constrain(paperHeight: Float) {
        val horizontal = width - PAGE_W * scale
        val vertical = height - paperHeight * scale
        x = if (horizontal > 0f) horizontal / 2f else x.coerceIn(horizontal, 0f)
        y = if (vertical > 0f) 0f else y.coerceIn(vertical, 0f)
    }
}

package sgline.canvas

import kotlin.math.min
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Pt

@ConsistentCopyVisibility
internal data class PaperLayout private constructor(val openings: List<PaperOpening>) {
    val seam get() = openings.singleOrNull()?.seam
    val gap get() = openings.singleOrNull()?.gap ?: 0f
    val height = PAGE_H + (openings.lastOrNull()?.nextOffset ?: 0f)
    val sections: List<PaperSection> = buildList {
        var top = 0f
        for (opening in openings) {
            add(PaperSection(top, opening.seam, opening.offset, endsAtOpening = true))
            top = opening.seam
        }
        add(PaperSection(top, PAGE_H, openings.lastOrNull()?.nextOffset ?: 0f))
    }

    fun lift(y: Float): Float = y + sectionAt(y).offset

    fun sectionAt(pageY: Float): PaperSection = sections.firstOrNull { pageY < it.bottom } ?: sections.last()

    fun objectOffset(top: Float, seam: Float?): Float =
        if (seam == null) sectionAt(top).offset else openings.firstOrNull { it.seam == seam }?.offset ?: 0f

    fun contains(x: Float, y: Float): Boolean = x in 0f..PAGE_W && y in 0f..height

    fun pagePoint(x: Float, y: Float): Pt? {
        if (!contains(x, y)) return null
        for (section in sections) {
            if (y >= section.top + section.offset &&
                (y < section.bottom + section.offset || !section.endsAtOpening)) return Pt(x, section.pageY(y))
        }
        return null
    }

    fun hitPoint(x: Float, y: Float): Pt? =
        if (contains(x, y)) pagePoint(x, y) ?: Pt(x, y) else null

    companion object {
        private val closed = PaperLayout(emptyList())

        fun of(seam: Float?, gap: Float): PaperLayout =
            if (seam != null && valid(seam, gap)) PaperLayout(listOf(PaperOpening(seam, gap, 0f))) else closed

        fun of(seams: Map<Float, Float>): PaperLayout {
            if (seams.isEmpty()) return closed
            val openings = buildList {
                var offset = 0f
                for ((seam, gap) in seams.toSortedMap()) {
                    if (!valid(seam, gap) || !(PAGE_H + offset + gap).isFinite()) continue
                    val opening = PaperOpening(seam, gap, offset)
                    add(opening)
                    offset = opening.nextOffset
                }
            }
            return if (openings.isEmpty()) closed else PaperLayout(openings)
        }

        private fun valid(seam: Float, gap: Float) = seam > 0f && seam < PAGE_H && gap.isFinite() && seam + gap > seam
    }
}

internal data class PaperOpening(val seam: Float, val gap: Float, val offset: Float) {
    val nextOffset get() = offset + gap
    val top get() = seam + offset
    val bottom get() = seam + nextOffset
}

internal data class PaperSection(val top: Float, val bottom: Float, val offset: Float, val endsAtOpening: Boolean = false) {
    private val lastY = if (endsAtOpening) Math.nextDown(bottom) else bottom
    fun pageY(expandedY: Float): Float = (expandedY - offset).coerceIn(top, lastY)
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

package sgline.app.snapshot

import sgline.scene.Box
import sgline.scene.Item
import sgline.scene.Stroke
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W

private const val STRIP_PAD = 12f

internal class PaperStrip(val seam: Float, val objects: List<Item>) {
    val height = objects.maxOf { it.box.bottom } - seam + STRIP_PAD
}

internal fun paperStrips(items: List<Item>): List<PaperStrip> = items
    .filter { obj -> obj.seam?.let { it > 0f && it < PAGE_H && (obj is Stroke || obj.box.top >= it) } == true && obj.box.hasArea() }
    .groupBy { requireNotNull(it.seam) }
    .toSortedMap()
    .map { (seam, objects) -> PaperStrip(seam, objects) }

internal data class ObjectPlacement(val source: Item, val position: Box, val scale: Float)

/** Each strip begins on a new A4 sheet. Later sheets in the strip break between objects. */
internal fun PaperStrip.appendices(): List<List<ObjectPlacement>> = buildList {
    val ordered = objects.sortedWith(compareBy({ it.box.top }, { it.box.left }))
    val availableHeight = PAGE_H - 2 * STRIP_PAD
    var origin = ordered.first().box.top
    var sheet = mutableListOf<ObjectPlacement>()
    for (obj in ordered) {
        val box = obj.box
        if (sheet.isNotEmpty() && box.bottom - origin > availableHeight) {
            add(sheet)
            sheet = mutableListOf()
            origin = box.top
        }
        val scale = minOf(1f, availableHeight / box.height, (PAGE_W - 2 * STRIP_PAD) / box.width)
        val width = box.width * scale
        val left = box.left.coerceIn(STRIP_PAD, maxOf(STRIP_PAD, PAGE_W - STRIP_PAD - width))
        val top = STRIP_PAD + (box.top - origin)
        sheet.add(ObjectPlacement(obj, Box(left, top, left + width, top + box.height * scale), scale))
    }
    add(sheet)
}

internal class OpenStrips(strips: List<PaperStrip>) {
    private data class Opening(val strip: PaperStrip, val offset: Float)

    private val openings = buildList {
        var offset = 0f
        for (strip in strips) {
            if (!(PAGE_H + offset + strip.height).isFinite()) continue
            add(Opening(strip, offset))
            offset += strip.height
        }
    }

    val height = PAGE_H + (openings.lastOrNull()?.let { it.offset + it.strip.height } ?: 0f)

    val gaps = openings.associate { it.strip.seam to it.strip.height }

    fun projectPage(box: Box): Box {
        val top = box.top + offsetAt(box.top, includeSeam = true)
        val bottom = box.bottom + offsetAt(box.bottom, includeSeam = box.top == box.bottom)
        return Box(box.left, top, box.right, bottom)
    }

    fun projectObject(box: Box, owner: Item): Box {
        val offset = if (owner.seam == null) offsetAt(owner.box.top, includeSeam = true)
        else openings.firstOrNull { it.strip.seam == owner.seam }?.offset ?: 0f
        return box.translate(0f, offset)
    }

    private fun offsetAt(y: Float, includeSeam: Boolean): Float {
        val below = openings.lastOrNull { y > it.strip.seam || includeSeam && y == it.strip.seam } ?: return 0f
        return below.offset + below.strip.height
    }
}

internal fun cropArea(recent: Box, page: Box): Box? {
    if (recent.left > recent.right || recent.top > recent.bottom) return null
    val padded = recent.pad(18f)
    return Box(maxOf(padded.left, page.left), maxOf(padded.top, page.top),
        minOf(padded.right, page.right), minOf(padded.bottom, page.bottom)).takeIf(Box::hasArea)
}

package sgline.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.LruCache
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke as InkStroke
import kotlin.math.ceil
import sgline.scene.Box
import sgline.scene.PAGE_W
import sgline.scene.Stroke

internal class DryInk(private val style: InkStyle, private val renderer: () -> CanvasStrokeRenderer) {
    private class Entry(val source: Stroke, private val dark: Boolean, private val style: InkStyle,
        private val handedOff: InkStroke?) {
        val bounds = source.box.pad(maxOf(2f, source.brush.width.takeIf(Float::isFinite) ?: 0f))
        val ink by lazy(LazyThreadSafetyMode.NONE) {
            style.replay(source, dark, handedOff)
        }

        fun matches(stroke: Stroke, dark: Boolean, ink: InkStroke?): Boolean =
            source == stroke && this.dark == dark && (ink == null || handedOff === ink)
    }

    private data class TileKey(val seam: Float?, val bounds: Box)
    private data class Tile(val scale: Float, val bounds: RectF, val bitmap: Bitmap)

    private val tiles = object : LruCache<TileKey, Tile>(12 * 1024 * 1024) {
        override fun sizeOf(key: TileKey, value: Tile): Int = value.bitmap.allocationByteCount
    }
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private var entries = linkedMapOf<String, Entry>()
    private var layers = emptyMap<Float?, List<Entry>>()
    private var dark = false

    fun update(strokes: List<Stroke>, dark: Boolean, handoffs: Map<String, InkStroke>) {
        val next = linkedMapOf<String, Entry>()
        val changed = mutableListOf<Entry>()
        for (stroke in strokes) {
            val old = entries[stroke.id]
            val ink = handoffs[stroke.id]
            if (old != null && old.matches(stroke, dark, ink)) {
                next[stroke.id] = old
            } else {
                next[stroke.id] = Entry(stroke, dark, style, ink)
                old?.let { changed += it }
                changed += next.getValue(stroke.id)
            }
        }
        changed += entries.values.filter { it.source.id !in next }
        val commonOrder = entries.keys.filter(next::containsKey)
        if (this.dark != dark || commonOrder != next.keys.filter(entries::containsKey)) {
            tiles.evictAll()
        } else if (changed.isNotEmpty()) {
            for (tile in tiles.snapshot().keys) {
                val area = tile.bounds.pad(BLEED)
                if (changed.any { it.source.seam == tile.seam && it.bounds.intersects(area) }) tiles.remove(tile)
            }
        }
        entries = next
        layers = next.values.groupBy { it.source.seam }
        this.dark = dark
    }

    fun draw(canvas: Canvas, scale: Float, seam: Float?) {
        val layer = layers[seam] ?: return
        val clip = Rect()
        if (!canvas.getClipBounds(clip)) return
        // A scrolled strip can extend far beyond the bottom of A4. Only visit visible tile rows.
        val firstRow = clip.top.coerceAtLeast(0) / TILE_SIZE * TILE_SIZE
        for (top in firstRow until clip.bottom step TILE_SIZE) {
            for (left in 0 until PAGE_W.toInt() step TILE_SIZE) {
                val bounds = Box(left.toFloat(), top.toFloat(), minOf(PAGE_W, (left + TILE_SIZE).toFloat()),
                    top.toFloat() + TILE_SIZE)
                if (bounds.right <= clip.left || bounds.left >= clip.right ||
                    bounds.bottom <= clip.top || bounds.top >= clip.bottom) continue
                val key = TileKey(seam, bounds)
                val tile = tiles.get(key)?.takeIf { it.scale == scale }
                    ?: bake(bounds, scale, layer)?.also { tiles.put(key, it) }
                    ?: continue
                val saved = canvas.save()
                canvas.clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom)
                canvas.drawBitmap(tile.bitmap, null, tile.bounds, filter)
                canvas.restoreToCount(saved)
            }
        }
    }

    fun clearTiles() = tiles.evictAll()

    private fun bake(bounds: Box, scale: Float, layer: List<Entry>): Tile? {
        val padded = bounds.pad(BLEED)
        val lines = layer.filter { it.bounds.intersects(padded) }
        if (lines.isEmpty()) return null
        val pixelWidth = ceil(padded.width * scale).toInt()
        val pixelHeight = ceil(padded.height * scale).toInt()
        val bitmap = Bitmap.createBitmap(pixelWidth, pixelHeight, Bitmap.Config.ARGB_8888)
        val rasterBounds = RectF(padded.left, padded.top, padded.left + pixelWidth / scale,
            padded.top + pixelHeight / scale)
        val transform = paperMatrix(scale, -padded.left * scale, -padded.top * scale)
        val canvas = Canvas(bitmap)
        canvas.concat(transform)
        for (line in lines) {
            line.ink?.draw(canvas, renderer(), transform)
        }
        return Tile(scale, rasterBounds, bitmap)
    }

    private companion object {
        const val TILE_SIZE = 192
        const val BLEED = 2f
    }
}

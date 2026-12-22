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
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Stroke

internal class DryInk(private val style: InkStyle, private val renderer: () -> CanvasStrokeRenderer) {
    private class Entry(val source: Stroke, private val dark: Boolean, private val style: InkStyle,
        private val handedOff: InkStroke?) {
        val bounds = source.box.pad(maxOf(2f, source.brush.width.takeIf(Float::isFinite) ?: 0f))
        val ink by lazy(LazyThreadSafetyMode.NONE) {
            if (handedOff == null) style.replay(source, dark)
            else {
                val brush = style.brush(source.brush, dark, source.author, source.kept)
                if (handedOff.brush == brush) handedOff else handedOff.copy(brush)
            }
        }

        fun matches(stroke: Stroke, dark: Boolean, ink: InkStroke?): Boolean =
            source == stroke && this.dark == dark && (ink == null || handedOff === ink)
    }

    private data class Tile(val scale: Float, val bounds: RectF, val bitmap: Bitmap)

    private val tiles = object : LruCache<Box, Tile>(12 * 1024 * 1024) {
        override fun sizeOf(key: Box, value: Tile): Int = value.bitmap.allocationByteCount
    }
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private var entries = linkedMapOf<String, Entry>()
    private var dark = false

    fun update(strokes: List<Stroke>, dark: Boolean, handoffs: Map<String, InkStroke>) {
        val next = linkedMapOf<String, Entry>()
        val changed = mutableListOf<Box>()
        for (stroke in strokes) {
            val old = entries[stroke.id]
            val ink = handoffs[stroke.id]
            if (old != null && old.matches(stroke, dark, ink)) {
                next[stroke.id] = old
            } else {
                next[stroke.id] = Entry(stroke, dark, style, ink)
                old?.let { changed += it.bounds }
                changed += next.getValue(stroke.id).bounds
            }
        }
        changed += entries.values.filter { it.source.id !in next }.map { it.bounds }
        val commonOrder = entries.keys.filter(next::containsKey)
        if (this.dark != dark || commonOrder != next.keys.filter(entries::containsKey)) {
            tiles.evictAll()
        } else if (changed.isNotEmpty()) {
            for (tile in tiles.snapshot().keys) {
                if (changed.any(tile.pad(BLEED)::intersects)) tiles.remove(tile)
            }
        }
        entries = next
        this.dark = dark
    }

    fun draw(canvas: Canvas, scale: Float) {
        if (entries.isEmpty()) return
        val clip = Rect()
        if (!canvas.getClipBounds(clip)) return
        for (top in 0 until PAGE_H.toInt() step TILE_SIZE) {
            for (left in 0 until PAGE_W.toInt() step TILE_SIZE) {
                val bounds = Box(left.toFloat(), top.toFloat(), minOf(PAGE_W, (left + TILE_SIZE).toFloat()),
                    minOf(PAGE_H, (top + TILE_SIZE).toFloat()))
                if (bounds.right <= clip.left || bounds.left >= clip.right ||
                    bounds.bottom <= clip.top || bounds.top >= clip.bottom) continue
                val tile = tiles.get(bounds)?.takeIf { it.scale == scale }
                    ?: bake(bounds, scale)?.also { tiles.put(bounds, it) }
                    ?: continue
                val saved = canvas.save()
                canvas.clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom)
                canvas.drawBitmap(tile.bitmap, null, tile.bounds, filter)
                canvas.restoreToCount(saved)
            }
        }
    }

    fun clearTiles() = tiles.evictAll()

    private fun bake(bounds: Box, scale: Float): Tile? {
        val padded = bounds.pad(BLEED)
        val lines = entries.values.filter { it.bounds.intersects(padded) }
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
            line.ink?.let { renderer().draw(canvas, it, transform) }
        }
        return Tile(scale, rasterBounds, bitmap)
    }

    private companion object {
        const val TILE_SIZE = 192
        const val BLEED = 2f
    }
}

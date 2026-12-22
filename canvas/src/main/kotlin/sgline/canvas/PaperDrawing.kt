package sgline.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke as InkStroke
import kotlin.math.ceil
import sgline.scene.Box
import sgline.scene.Item
import sgline.scene.Obj
import sgline.scene.PAGE_H
import sgline.scene.PAGE_W
import sgline.scene.Paper
import sgline.scene.Stroke
import sgline.scene.Tool

internal class PaperDrawing(private val style: InkStyle) {
    private val renderer by lazy(LazyThreadSafetyMode.NONE) { CanvasStrokeRenderer.create() }
    private val marker = DryInk(style) { renderer }
    private val pen = DryInk(style) { renderer }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var objects = emptyList<Obj>()

    var drawObject: (Canvas, Obj) -> Unit = { _, _ -> }

    fun update(items: List<Item>, dry: List<Stroke>, dark: Boolean, handoffs: Map<String, InkStroke>) {
        objects = items.filterIsInstance<Obj>()
        marker.update(dry.filter { it.brush.tool == Tool.HIGHLIGHTER }, dark, handoffs)
        pen.update(dry.filter { it.brush.tool == Tool.PEN }, dark, handoffs)
    }

    fun draw(canvas: Canvas, layout: PaperLayout, paper: Paper, dark: Boolean, focus: Box?, rasterScale: Float) {
        compose(canvas, layout, paper, dark, objects, focus) { tool ->
            val layer = if (tool == Tool.HIGHLIGHTER) marker else pen
            forEachSection(canvas, layout) { layer.draw(canvas, rasterScale) }
        }
    }

    fun snapshot(items: List<Item>, layout: PaperLayout, paper: Paper, dark: Boolean,
        region: Box = Box(0f, 0f, PAGE_W, layout.height), maxEdge: Int = 2048, scale: Float = 1f): Bitmap {
        require(maxEdge > 0 && scale.isFinite() && scale > 0f)
        require(region.left.isFinite() && region.top.isFinite() &&
            region.width.isFinite() && region.width > 0f && region.height.isFinite() && region.height > 0f)
        val resolution = minOf(scale.toDouble(), maxEdge.toDouble() / maxOf(region.width, region.height))
        val width = ceil(region.width * resolution).toInt().coerceIn(1, maxEdge)
        val height = ceil(region.height * resolution).toInt().coerceIn(1, maxEdge)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val sx = width / region.width
            val sy = height / region.height
            val pageToBitmap = Matrix().apply {
                setScale(sx, sy)
                preTranslate(-region.left, -region.top)
            }
            canvas.concat(pageToBitmap)
            val strokes = items.filterIsInstance<Stroke>()
            compose(canvas, layout, paper, dark, items.filterIsInstance<Obj>(), null) { tool ->
                val layer = strokes.filter { it.brush.tool == tool }.map { stroke ->
                    stroke.box.pad(maxOf(2f, stroke.brush.width)) to lazy { style.replay(stroke, dark) }
                }
                val clip = Rect()
                forEachSection(canvas, layout) { offset ->
                    if (canvas.getClipBounds(clip)) {
                        val area = Box(clip.left.toFloat(), clip.top.toFloat(), clip.right.toFloat(), clip.bottom.toFloat())
                        val transform = Matrix(pageToBitmap).apply { preTranslate(0f, offset) }
                        for ((bounds, stroke) in layer) {
                            if (bounds.intersects(area)) stroke.value?.let { renderer.draw(canvas, it, transform) }
                        }
                    }
                }
            }
            return bitmap
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
    }

    fun clearTiles() {
        marker.clearTiles()
        pen.clearTiles()
    }

    private inline fun compose(canvas: Canvas, layout: PaperLayout, paper: Paper, dark: Boolean,
        visibleObjects: List<Obj>, focus: Box?, strokes: (Tool) -> Unit) {
        val saved = canvas.save()
        if (!canvas.clipRect(0f, 0f, PAGE_W, layout.height)) {
            canvas.restoreToCount(saved)
            return
        }
        drawPaper(canvas, layout, paper, dark)
        if (focus != null) {
            paint.color = if (dark) 0x26ffffff else 0x19232323
            val y = layout.sectionAt(focus.top).offset
            canvas.drawRoundRect(focus.left, focus.top + y, focus.right, focus.bottom + y, 3f, 3f, paint)
        }
        strokes(Tool.HIGHLIGHTER)
        val clip = Rect()
        canvas.getClipBounds(clip)
        for (obj in visibleObjects) {
            val offset = layout.objectOffset(obj.box.top, obj.seam)
            val box = obj.box
            if (box.right < clip.left || box.left > clip.right ||
                box.bottom + offset < clip.top || box.top + offset > clip.bottom) continue
            val objectSave = canvas.save()
            canvas.translate(0f, offset)
            try {
                drawObject(canvas, obj)
            } finally {
                canvas.restoreToCount(objectSave)
            }
        }
        strokes(Tool.PEN)
        canvas.restoreToCount(saved)
    }

    private fun drawPaper(canvas: Canvas, layout: PaperLayout, paper: Paper, dark: Boolean) {
        paint.color = if (dark) 0xff202225.toInt() else if (paper == Paper.GRID) 0xfff3f4f5.toInt() else 0xfffcfcfc.toInt()
        canvas.drawRect(0f, 0f, PAGE_W, layout.height, paint)
        forEachSection(canvas, layout) {
            paint.color = if (dark) 0xff42464c.toInt() else 0xffd2d8de.toInt()
            paint.strokeWidth = .5f
            when (paper) {
                Paper.DOTS -> {
                    paint.strokeWidth = 1.7f
                    paint.strokeCap = Paint.Cap.ROUND
                    canvas.drawPoints(DOTS, paint)
                    paint.strokeCap = Paint.Cap.BUTT
                }
                Paper.LINES, Paper.GRID -> {
                    for (y in GRID_STEP until PAGE_H.toInt() step GRID_STEP) canvas.drawLine(0f, y.toFloat(), PAGE_W, y.toFloat(), paint)
                    if (paper == Paper.GRID) {
                        for (x in GRID_STEP until PAGE_W.toInt() step GRID_STEP) canvas.drawLine(x.toFloat(), 0f, x.toFloat(), PAGE_H, paint)
                    }
                }
                Paper.PLAIN -> Unit
            }
        }
        for (opening in layout.openings) {
            paint.color = if (dark) 0xff2c2f33.toInt() else 0xfff0f2f3.toInt()
            canvas.drawRect(0f, opening.top, PAGE_W, opening.bottom, paint)
            paint.color = if (dark) 0xff42464c.toInt() else 0xffd2d8de.toInt()
            paint.strokeWidth = .8f
            canvas.drawLine(0f, opening.top, PAGE_W, opening.top, paint)
            canvas.drawLine(0f, opening.bottom, PAGE_W, opening.bottom, paint)
        }
    }

    private inline fun forEachSection(canvas: Canvas, layout: PaperLayout, draw: (Float) -> Unit) {
        for (section in layout.sections) {
            val save = canvas.save()
            if (canvas.clipRect(0f, section.top + section.offset, PAGE_W, section.bottom + section.offset)) {
                canvas.translate(0f, section.offset)
                draw(section.offset)
            }
            canvas.restoreToCount(save)
        }
    }

    private companion object {
        const val GRID_STEP = 18
        val DOTS = buildList {
            for (y in 9 until PAGE_H.toInt() step GRID_STEP) {
                for (x in 9 until PAGE_W.toInt() step GRID_STEP) {
                    add(x.toFloat())
                    add(y.toFloat())
                }
            }
        }.toFloatArray()
    }
}

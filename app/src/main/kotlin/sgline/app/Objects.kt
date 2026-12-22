package sgline.app

import android.content.Context
import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import sgline.app.custom.Custom
import sgline.app.graphs.Graphs
import sgline.app.quiz.Quiz
import sgline.math.Formula
import sgline.math.FormulaEngine
import sgline.scene.*
import java.io.File
import kotlin.math.min

internal const val AI_INK = 0xff00725a.toInt()
internal const val BLUE = 0xff2854bd.toInt()
internal const val BLACK = 0xff202124.toInt()
internal const val RED = 0xffbb3038.toInt()
internal const val YELLOW = 0x77ffd33c
internal const val SAMPLE_FORMULA = "\\int_0^1 x^n\\,dx = \\frac{1}{n+1} \\longrightarrow 0"

/** Expensive layout and decoding are prepared on a worker. draw() only consumes ready assets. */
internal class Objects(private val context: Context, private val dir: File) {
    val custom by lazy { Custom(File(context.filesDir,"components"), formula = ::formula) }
    private val engine by lazy { FormulaEngine(context) }
    private val formulas = LruCache<String, Formula>(96)
    private val images = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val paragraphs = LruCache<Pair<Obj, Boolean>, StaticLayout>(160)
    fun formula(body: String): Formula = formulas[body] ?: engine.layout(body, 18f).also { formulas.put(body, it) }
    fun image(name: String): Bitmap? {
        if (name != File(name).name || name.isBlank()) return null
        return images[name] ?: BitmapFactory.decodeFile(File(dir, "assets/$name").path)?.also { images.put(name, it) }
    }
    private fun ink(o: Obj, dark: Boolean): Int = when {
        o.author == Author.AI && !o.kept -> if (dark) 0xff80cbae.toInt() else 0xff438a74.toInt()
        o.author == Author.AI -> if (dark) 0xff65dfaf.toInt() else AI_INK
        dark -> Color.WHITE
        else -> BLACK
    }
    fun prepare(o: Obj) {
        when (o.kind) {
            "formula" -> formula(o.body)
            "image" -> image(o.body)
            "plot", "figure", "mindmap" -> Graphs.prepare(o)
            "choice", "fill", "steps" -> Quiz.prepare(o, ::formula)
            "component" -> custom.prepare(o)
            else -> for (dark in listOf(false, true)) {
                if (paragraphs[o to dark] != null) continue
                val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f; color = ink(o, dark) }
                val layout = StaticLayout.Builder.obtain(o.body, 0, o.body.length, p, o.box.width.toInt().coerceIn(1, 595))
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(2f, 1f).build()
                paragraphs.put(o to dark, layout)
            }
        }
    }
    fun parts(items: List<Item>): Map<String, Box> = buildMap {
        for (o in items.filterIsInstance<Obj>()) {
            when (o.kind) {
                "plot", "figure", "mindmap" -> putAll(Graphs.parts(o))
                "choice", "fill", "steps" -> putAll(Quiz.parts(o))
                "component" -> putAll(custom.parts(o))
            }
            if (o.kind != "formula") continue
            val f = formulas[o.body] ?: continue
            val scale = scale(f, o.box)
            f.parts.forEach { (name, b) ->
                put("${o.id}.$name", Box(b.left * scale, b.top * scale, b.right * scale, b.bottom * scale).translate(o.box.left, o.box.top))
            }
        }
    }
    private fun scale(f: Formula, b: Box) = minOf(1f, b.width / f.width.coerceAtLeast(1f), b.height / f.height.coerceAtLeast(1f))
    fun draw(c: Canvas, o: Obj, dark: Boolean) {
        val b = o.box
        val saved = c.save()
        try {
            c.translate(b.left, b.top)
            c.clipRect(0f, 0f, b.width, b.height)
            when (o.kind) {
                "formula" -> formulas[o.body]?.let { f ->
                    val s = scale(f, b)
                    c.scale(s, s)
                    f.draw(c, 0f, 0f, ink(o, dark))
                }
                "image" -> images[o.body]?.let { image ->
                    val s = min(b.width / image.width, b.height / image.height)
                    c.drawBitmap(image, null, RectF(0f, 0f, image.width * s, image.height * s), Paint(Paint.FILTER_BITMAP_FLAG))
                }
                "plot", "figure", "mindmap" -> Graphs.draw(c, o, dark)
                "choice", "fill", "steps" -> Quiz.draw(c, o, dark)
                "component" -> custom.draw(c, o, dark)
                else -> paragraphs[o to dark]?.draw(c)
            }
        } finally { c.restoreToCount(saved) }
    }
}

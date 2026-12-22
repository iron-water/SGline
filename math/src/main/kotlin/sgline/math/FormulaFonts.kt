package sgline.math

import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.util.LruCache
import com.hrm.latex.renderer.font.GlyphMetrics

internal const val GLYPH_SAMPLE_SIZE = 128f

/** Only used while preparing a formula under the engine lock. */
internal class FormulaFonts(private val assets: AssetManager) {
    private val faces = HashMap<String, Typeface>()
    private val glyphs = LruCache<Pair<String, Int>, Glyph>(1024)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = GLYPH_SAMPLE_SIZE }
    private val bounds = Rect()

    fun fallback(codePoint: Int): GlyphMetrics {
        val text = String(Character.toChars(codePoint))
        paint.typeface = Typeface.DEFAULT
        paint.getTextBounds(text, 0, text.length, bounds)
        return GlyphMetrics(paint.measureText(text) / GLYPH_SAMPLE_SIZE,
            -bounds.top / GLYPH_SAMPLE_SIZE, bounds.bottom / GLYPH_SAMPLE_SIZE)
    }

    fun glyph(font: String, codePoint: Int): Glyph {
        val key = font to codePoint
        return glyphs[key] ?: load(font, codePoint).also { glyphs.put(key, it) }
    }

    private fun load(font: String, codePoint: Int): Glyph {
        val text = String(Character.toChars(codePoint))
        if (font == "System") return Glyph(text, Typeface.DEFAULT, null)
        val face = faces.getOrPut(font) { Typeface.createFromAsset(assets, "sgmath/fonts/KaTeX_$font.ttf") }
        paint.typeface = face
        val path = Path()
        paint.getTextPath(text, 0, text.length, 0f, 0f, path)
        return Glyph(text, face, path.takeUnless { it.isEmpty })
    }

    class Glyph(val text: String, val face: Typeface, val outline: Path?)
}
